package com.fcyber.chat.core.wire

import com.fcyber.chat.core.wire.Primitives.fromB64u
import com.fcyber.chat.core.wire.Primitives.isSafeNonNegative
import com.fcyber.chat.core.wire.Primitives.isU32Range
import com.fcyber.chat.core.wire.Primitives.isValidUuid
import com.fcyber.chat.core.wire.Primitives.lp
import com.fcyber.chat.core.wire.Primitives.sha256
import com.fcyber.chat.core.wire.Primitives.str
import com.fcyber.chat.core.wire.Primitives.u32
import com.fcyber.chat.core.wire.Primitives.u64

/**
 * Wire v2 hybrid prekey bundle (docs/WIRE_SPEC.md W2, W4, W5). Ported from
 * packages/protocol/src/hybrid.ts (bundleSignedBytes, bundleHash) and bundle.ts (serializeBundle,
 * parseBundle). This module only builds and parses bytes -- it never signs or verifies (that is
 * :core:crypto, task A4): `sigC` and `sigPQ` are opaque byte arrays here.
 */
object BundleWire {
    const val MAX_BUNDLE_BYTES = 32 * 1024

    /** The fields that are signed over (everything in a bundle except the two signatures). */
    data class BundleFields(
        val reg: Long, val dev: Long, val uuid: String,
        val ik: ByteArray, val pqik: ByteArray,
        val pkId: Long, val pk: ByteArray,
        val spkId: Long, val spk: ByteArray, val spkSig: ByteArray,
        val kpkId: Long, val kpk: ByteArray, val kpkSig: ByteArray,
        val iat: Long, val exp: Long,
    )

    data class HybridBundle(
        val fields: BundleFields,
        val sigC: ByteArray,
        val sigPQ: ByteArray,
    )

    /** W2: `M`, the bytes that `sigC` and `sigPQ` are computed over. */
    fun bundleSignedBytes(f: BundleFields): ByteArray =
        str("CHAT-HYBRID-BUNDLE-v2") +
            u32(f.reg) + u32(f.dev) + str(f.uuid) +
            lp(f.ik) + lp(f.pqik) +
            u32(f.pkId) + lp(f.pk) +
            u32(f.spkId) + lp(f.spk) + lp(f.spkSig) +
            u32(f.kpkId) + lp(f.kpk) + lp(f.kpkSig) +
            u64(f.iat) + u64(f.exp)

    /** W5: covers the signed bytes and both signatures, computed from the fields, never the JSON text. */
    fun bundleHash(b: HybridBundle): ByteArray =
        sha256(bundleSignedBytes(b.fields), lp(b.sigC), lp(b.sigPQ))

    /** W4: canonical JSON -- exactly these 18 keys, in exactly this order, no whitespace. */
    fun serializeBundle(b: HybridBundle): ByteArray {
        val f = b.fields
        val sb = StringBuilder(512)
        sb.append("{\"v\":2")
        sb.append(",\"reg\":").append(f.reg)
        sb.append(",\"dev\":").append(f.dev)
        sb.append(",\"uuid\":").append(FlatJson.writeString(f.uuid))
        sb.append(",\"ik\":").append(FlatJson.writeString(Primitives.b64u(f.ik)))
        sb.append(",\"pqik\":").append(FlatJson.writeString(Primitives.b64u(f.pqik)))
        sb.append(",\"pk_id\":").append(f.pkId)
        sb.append(",\"pk\":").append(FlatJson.writeString(Primitives.b64u(f.pk)))
        sb.append(",\"spk_id\":").append(f.spkId)
        sb.append(",\"spk\":").append(FlatJson.writeString(Primitives.b64u(f.spk)))
        sb.append(",\"spk_sig\":").append(FlatJson.writeString(Primitives.b64u(f.spkSig)))
        sb.append(",\"kpk_id\":").append(f.kpkId)
        sb.append(",\"kpk\":").append(FlatJson.writeString(Primitives.b64u(f.kpk)))
        sb.append(",\"kpk_sig\":").append(FlatJson.writeString(Primitives.b64u(f.kpkSig)))
        sb.append(",\"iat\":").append(f.iat)
        sb.append(",\"exp\":").append(f.exp)
        sb.append(",\"sig_c\":").append(FlatJson.writeString(Primitives.b64u(b.sigC)))
        sb.append(",\"sig_pq\":").append(FlatJson.writeString(Primitives.b64u(b.sigPQ)))
        sb.append('}')
        return sb.toString().toByteArray(Charsets.UTF_8)
    }

    private val BUNDLE_KEYS = listOf(
        "v", "reg", "dev", "uuid", "ik", "pqik", "pk_id", "pk", "spk_id", "spk", "spk_sig",
        "kpk_id", "kpk", "kpk_sig", "iat", "exp", "sig_c", "sig_pq",
    )

    /**
     * Returns null for anything that is not exactly the expected shape. Does NOT verify
     * signatures (that is :core:crypto). Re-serializing the parsed fields MUST reproduce the
     * input bytes exactly -- this is what makes the bundle canonical (W4): it rejects whitespace,
     * different key order, duplicate keys, "1.0"/"1e3"/"+1"/"01", and non-canonical escapes, all
     * in one check, the same way the TS reference does.
     */
    fun parseBundle(bytes: ByteArray): HybridBundle? {
        if (bytes.isEmpty() || bytes.size > MAX_BUNDLE_BYTES) return null
        val text = try {
            bytes.toString(Charsets.UTF_8)
        } catch (_: Exception) {
            return null
        }
        val o = FlatJson.parseObject(text) ?: return null
        if (o.size != BUNDLE_KEYS.size || !BUNDLE_KEYS.all { o.containsKey(it) }) return null

        fun num(key: String): Long? = (o[key] as? FlatJson.Value.Num)?.value
        fun strField(key: String): String? = (o[key] as? FlatJson.Value.Str)?.value
        fun bytesField(key: String, len: Int? = null): ByteArray? = fromB64u(strField(key), len)

        if (num("v") != 2L) return null
        val ik = bytesField("ik", 33)
        val pqik = bytesField("pqik", 1952)
        val pk = bytesField("pk")
        val spk = bytesField("spk", 33)
        val spkSig = bytesField("spk_sig", 64)
        val kpk = bytesField("kpk", 1569)
        val kpkSig = bytesField("kpk_sig", 64)
        val sigC = bytesField("sig_c", 64)
        val sigPQ = bytesField("sig_pq", 3309)
        if (ik == null || pqik == null || pk == null || spk == null || spkSig == null ||
            kpk == null || kpkSig == null || sigC == null || sigPQ == null
        ) return null
        if (pk.isNotEmpty() && pk.size != 33) return null

        val reg = num("reg"); val dev = num("dev")
        val uuid = strField("uuid")
        if (reg == null || !isU32Range(reg) || dev == null || !isU32Range(dev)) return null
        if (uuid == null || !isValidUuid(uuid)) return null

        val pkId = num("pk_id"); val spkId = num("spk_id"); val kpkId = num("kpk_id")
        val iat = num("iat"); val exp = num("exp")
        if (pkId == null || spkId == null || kpkId == null || iat == null || exp == null) return null
        if ((pk.isEmpty()) != (pkId == 0L)) return null // no one-time EC prekey <=> id 0
        if (!isU32Range(pkId) || !isU32Range(spkId) || !isU32Range(kpkId)) return null
        if (!isSafeNonNegative(iat) || !isSafeNonNegative(exp)) return null

        val fields = BundleFields(
            reg = reg, dev = dev, uuid = uuid, ik = ik, pqik = pqik,
            pkId = pkId, pk = pk, spkId = spkId, spk = spk, spkSig = spkSig,
            kpkId = kpkId, kpk = kpk, kpkSig = kpkSig, iat = iat, exp = exp,
        )
        val bundle = HybridBundle(fields, sigC, sigPQ)
        if (!serializeBundle(bundle).contentEquals(bytes)) return null
        return bundle
    }
}
