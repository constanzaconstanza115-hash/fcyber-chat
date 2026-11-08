package com.fcyber.chat.core.wire

import com.fcyber.chat.core.wire.Primitives.b64u
import com.fcyber.chat.core.wire.Primitives.fromB64u
import com.fcyber.chat.core.wire.Primitives.isSafeNonNegative
import com.fcyber.chat.core.wire.Primitives.isValidUuid
import com.fcyber.chat.core.wire.Primitives.lp
import com.fcyber.chat.core.wire.Primitives.sha256
import com.fcyber.chat.core.wire.Primitives.u64

/**
 * Wire v2 key-request channel: FRAMING ONLY (docs/WIRE_SPEC.md W9). Ported from
 * packages/protocol/src/keyx.ts. The actual AES-256-GCM-SIV seal/open and the libsignal
 * identity-key signature over a request are crypto (:core:crypto, task A5) -- this module builds
 * and parses the envelope bytes and the request/answer JSON shapes around them, and computes the
 * signed-bytes `Q` that :core:crypto signs/verifies. SHA-256 is allowed here (W1).
 */
object KeyxWire {
    const val CTRL_MAGIC: Int = 0xCC
    const val KIND_REQ = 1
    const val KIND_RSP = 2
    const val CTRL_MAX_BYTES = 40 * 1024
    const val REQ_MAX_AGE_MS = 60_000L
    const val REQ_MAX_FUTURE_MS = 5 * 60_000L
    private const val NONCE_LEN = 12
    private const val TAG_LEN = 16

    fun isControl(blob: ByteArray): Boolean = blob.size > 2 && (blob[0].toInt() and 0xFF) == CTRL_MAGIC

    /** `ctrlKey = SHA-256("CHAT-KEYX-KEY-v1" || cs)` -- raw ASCII label, not length-prefixed (frozen, spec issue 5). */
    fun ctrlKey(cs: ByteArray): ByteArray = sha256("CHAT-KEYX-KEY-v1".toByteArray(Charsets.US_ASCII), cs)

    /** The envelope header that goes before the AEAD ciphertext+tag: `[0xCC][kind][nonce(12)]`. Also the AAD. */
    fun envelopeHeader(kind: Int, nonce: ByteArray): ByteArray {
        require(nonce.size == NONCE_LEN) { "bad_nonce" }
        return byteArrayOf(CTRL_MAGIC.toByte(), kind.toByte()) + nonce
    }

    /** Builds the full blob once :core:crypto has produced `ciphertextWithTag` (ct || 16-byte tag). */
    fun buildEnvelope(kind: Int, nonce: ByteArray, ciphertextWithTag: ByteArray): ByteArray =
        envelopeHeader(kind, nonce) + ciphertextWithTag

    data class Envelope(val kind: Int, val nonce: ByteArray, val aad: ByteArray, val ciphertextWithTag: ByteArray)

    /**
     * Splits a blob into its parts without decrypting -- :core:crypto calls this, then does the
     * AEAD open with `ctrlKey(cs)`, the returned `nonce` and `aad`. Returns null on any shape
     * violation (W9: size outside 30..40960, first byte != 0xCC, kind not in {1,2}).
     */
    fun parseEnvelope(blob: ByteArray): Envelope? {
        if (blob.size < 2 + NONCE_LEN + TAG_LEN || blob.size > CTRL_MAX_BYTES) return null
        if ((blob[0].toInt() and 0xFF) != CTRL_MAGIC) return null
        val kind = blob[1].toInt() and 0xFF
        if (kind != KIND_REQ && kind != KIND_RSP) return null
        val nonce = blob.copyOfRange(2, 2 + NONCE_LEN)
        val aad = blob.copyOfRange(0, 2)
        val ciphertextWithTag = blob.copyOfRange(2 + NONCE_LEN, blob.size)
        return Envelope(kind, nonce, aad, ciphertextWithTag)
    }

    // ---- request ------------------------------------------------------------------------------

    data class KeyRequest(val rid: ByteArray, val ts: Long, val uuid: String, val ik: ByteArray, val reply: ByteArray)

    /** `Q`: the bytes `ik`'s owner signs to prove it issued this request to THIS owner (`ownerIk`). */
    fun keyRequestSignedBytes(ownerIk: ByteArray, r: KeyRequest): ByteArray =
        lp("CHAT-KEYREQ-v1".toByteArray(Charsets.UTF_8)) + lp(ownerIk) + lp(r.rid) + u64(r.ts) +
            lp(r.uuid.toByteArray(Charsets.UTF_8)) + lp(r.ik) + lp(r.reply)

    /** Builds the request body JSON; `sig` is supplied by :core:crypto (signs `keyRequestSignedBytes`). */
    fun buildKeyRequestBody(r: KeyRequest, sig: ByteArray): ByteArray {
        val sb = StringBuilder(256)
        sb.append("{\"v\":1")
        sb.append(",\"rid\":").append(FlatJson.writeString(b64u(r.rid)))
        sb.append(",\"ts\":").append(r.ts)
        sb.append(",\"uuid\":").append(FlatJson.writeString(r.uuid))
        sb.append(",\"ik\":").append(FlatJson.writeString(b64u(r.ik)))
        sb.append(",\"reply\":").append(FlatJson.writeString(b64u(r.reply)))
        sb.append(",\"sig\":").append(FlatJson.writeString(b64u(sig)))
        sb.append('}')
        return sb.toString().toByteArray(Charsets.UTF_8)
    }

    data class ParsedKeyRequest(val request: KeyRequest, val sig: ByteArray)

    /**
     * Shape-only parse: exact 7 keys, field sizes, uuid format, `ts` a safe non-negative integer.
     * Does NOT verify `sig` -- the caller (:core:crypto) does that against `keyRequestSignedBytes`.
     */
    fun parseKeyRequestShape(body: ByteArray): ParsedKeyRequest? {
        val text = try {
            body.toString(Charsets.UTF_8)
        } catch (_: Exception) {
            return null
        }
        val o = FlatJson.parseObject(text) ?: return null
        if ((o["v"] as? FlatJson.Value.Num)?.value != 1L || o.size != 7) return null

        fun strField(key: String): String? = (o[key] as? FlatJson.Value.Str)?.value
        val rid = fromB64u(strField("rid"), 16) ?: return null
        val ik = fromB64u(strField("ik"), 33) ?: return null
        val reply = fromB64u(strField("reply"), 32) ?: return null
        val sig = fromB64u(strField("sig")) ?: return null
        val uuid = strField("uuid") ?: return null
        if (!isValidUuid(uuid)) return null
        val ts = (o["ts"] as? FlatJson.Value.Num)?.value ?: return null
        if (!isSafeNonNegative(ts)) return null
        return ParsedKeyRequest(KeyRequest(rid, ts, uuid, ik, reply), sig)
    }

    // ---- answer -------------------------------------------------------------------------------

    sealed class KeyAnswer {
        data class Ok(val rid: ByteArray, val bundle: BundleWire.HybridBundle) : KeyAnswer()
        data class Fail(val rid: ByteArray, val reason: String) : KeyAnswer()
    }

    fun buildKeyAnswer(rid: ByteArray, bundle: BundleWire.HybridBundle?, reason: String?): ByteArray {
        val sb = StringBuilder(256)
        sb.append("{\"v\":1")
        sb.append(",\"rid\":").append(FlatJson.writeString(b64u(rid)))
        if (bundle != null) {
            sb.append(",\"ok\":true")
            sb.append(",\"bundle\":").append(FlatJson.writeString(b64u(BundleWire.serializeBundle(bundle))))
        } else {
            sb.append(",\"ok\":false")
            sb.append(",\"reason\":").append(FlatJson.writeString((reason ?: "").take(40)))
        }
        sb.append('}')
        return sb.toString().toByteArray(Charsets.UTF_8)
    }

    fun parseKeyAnswer(body: ByteArray): KeyAnswer? {
        val text = try {
            body.toString(Charsets.UTF_8)
        } catch (_: Exception) {
            return null
        }
        val o = FlatJson.parseObject(text) ?: return null
        if ((o["v"] as? FlatJson.Value.Num)?.value != 1L || o.size != 4) return null
        val rid = fromB64u((o["rid"] as? FlatJson.Value.Str)?.value, 16) ?: return null
        return when (val ok = o["ok"]) {
            is FlatJson.Value.Bool -> if (ok.value) {
                val bundleBytes = fromB64u((o["bundle"] as? FlatJson.Value.Str)?.value) ?: return null
                val bundle = BundleWire.parseBundle(bundleBytes) ?: return null
                KeyAnswer.Ok(rid, bundle)
            } else {
                val reason = (o["reason"] as? FlatJson.Value.Str)?.value ?: return null
                KeyAnswer.Fail(rid, reason.take(40))
            }
            else -> null
        }
    }
}
