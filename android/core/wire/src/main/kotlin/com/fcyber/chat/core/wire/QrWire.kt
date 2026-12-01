package com.fcyber.chat.core.wire

import com.fcyber.chat.core.wire.Primitives.b64u
import com.fcyber.chat.core.wire.Primitives.fromB64u
import com.fcyber.chat.core.wire.Primitives.isValidAlias
import com.fcyber.chat.core.wire.Primitives.sha256

/**
 * Wire v2 QR payload (docs/WIRE_SPEC.md W8). Ported from packages/client/src/qr.ts. Rendering the
 * actual QR code image is UI work (feature:qr, CameraX + ZXing) -- this is the text format only.
 */
object QrWire {
    const val QR_PREFIX = "CHAT1:"
    const val MAX_TEXT_CHARS = 1000

    // Owner 2026-11-28: the QR now encodes this shareable link instead of the bare CHAT1: token, so
    // ONE thing works for both near and far. The key material lives in the URL FRAGMENT (after '#'),
    // which the browser NEVER sends to the server -- so our own distrib server sees, at most, that
    // someone opened the page, never the keys. A generic phone camera that scans the QR opens this
    // link (-> install page if the app is missing, or straight into the app if installed via App
    // Links); FCyber Chat's own scanner reads the CHAT1: token out of the fragment with no network
    // call at all (parseQr extracts it). The link is also shown as copyable text under the QR.
    const val LINK_BASE = "https://chat-distrib-production.up.railway.app/add"

    data class QrPayload(
        val alias: String,
        val inbox: ByteArray, // 32 bytes
        val ik: ByteArray, // 33 bytes
        val ph: ByteArray, // 32 bytes: SHA-256(pqik)
        val bh: ByteArray, // 32 bytes: bundleHash of the STATIC bundle
        val cs: ByteArray?, // 32 bytes, optional key-request secret (W9)
    )

    fun pqHash(pqik: ByteArray): ByteArray = sha256(pqik)

    /** Producer key order: v, alias, inbox, ik, ph, bh, cs. */
    fun buildQr(alias: String, inboxId: ByteArray, bundle: BundleWire.HybridBundle, secret: ByteArray? = null): String {
        require(isValidAlias(alias)) { "bad_alias" }
        val sb = StringBuilder(256)
        sb.append("{\"v\":1")
        sb.append(",\"alias\":").append(FlatJson.writeString(alias))
        sb.append(",\"inbox\":").append(FlatJson.writeString(b64u(inboxId)))
        sb.append(",\"ik\":").append(FlatJson.writeString(b64u(bundle.fields.ik)))
        sb.append(",\"ph\":").append(FlatJson.writeString(b64u(pqHash(bundle.fields.pqik))))
        sb.append(",\"bh\":").append(FlatJson.writeString(b64u(BundleWire.bundleHash(bundle))))
        if (secret != null) sb.append(",\"cs\":").append(FlatJson.writeString(b64u(secret)))
        sb.append('}')
        val json = sb.toString().toByteArray(Charsets.UTF_8)
        return QR_PREFIX + b64u(json)
    }

    /**
     * The shareable link form of [buildQr]: `<LINK_BASE>#CHAT1:<...>`. The CHAT1 token goes in the
     * URL fragment on purpose (see LINK_BASE) so it never reaches any server. This is what both the
     * QR image and the "copy link" button use now.
     */
    fun buildLink(alias: String, inboxId: ByteArray, bundle: BundleWire.HybridBundle, secret: ByteArray? = null): String {
        return LINK_BASE + "#" + buildQr(alias, inboxId, bundle, secret)
    }

    private val QR_KEYS_NO_CS = listOf("v", "alias", "inbox", "ik", "ph", "bh")
    private val QR_KEYS_WITH_CS = QR_KEYS_NO_CS + "cs"

    /** Consumers accept any key order but the key set must be exact: 6 keys, or 7 when `cs` is present. */
    fun parseQr(text: String): QrPayload? {
        val trimmed = text.trim()
        if (trimmed.length > MAX_TEXT_CHARS) return null
        // Accept either the bare token ("CHAT1:...") or the link-wrapped form
        // ("https://.../add#CHAT1:..."). We locate the token and read from there to the end; the
        // token is always last (it is the URL fragment), so there is nothing after it to strip.
        val idx = trimmed.indexOf(QR_PREFIX)
        if (idx < 0) return null
        val t = trimmed.substring(idx)
        val raw = fromB64u(t.substring(QR_PREFIX.length)) ?: return null
        val jsonText = try {
            raw.toString(Charsets.UTF_8)
        } catch (_: Exception) {
            return null
        }
        val o = FlatJson.parseObject(jsonText) ?: return null
        if ((o["v"] as? FlatJson.Value.Num)?.value != 1L) return null
        val alias = (o["alias"] as? FlatJson.Value.Str)?.value ?: return null
        if (!isValidAlias(alias)) return null
        val hasCs = o.containsKey("cs")
        val expectedKeys = if (hasCs) QR_KEYS_WITH_CS else QR_KEYS_NO_CS
        if (o.size != expectedKeys.size || !expectedKeys.all { o.containsKey(it) }) return null

        fun strField(key: String): String? = (o[key] as? FlatJson.Value.Str)?.value
        val inbox = fromB64u(strField("inbox"), 32) ?: return null
        val ik = fromB64u(strField("ik"), 33) ?: return null
        val ph = fromB64u(strField("ph"), 32) ?: return null
        val bh = fromB64u(strField("bh"), 32) ?: return null
        val cs = if (hasCs) fromB64u(strField("cs"), 32) ?: return null else null
        return QrPayload(alias, inbox, ik, ph, bh, cs)
    }

    /** Returns null when the fetched bundle matches the QR, otherwise a reason code (W8). */
    fun checkBundleAgainstQr(q: QrPayload, b: BundleWire.HybridBundle): String? {
        if (b64u(b.fields.ik) != b64u(q.ik)) return "qr_ik_mismatch"
        if (b64u(pqHash(b.fields.pqik)) != b64u(q.ph)) return "qr_pq_mismatch"
        if (b64u(BundleWire.bundleHash(b)) != b64u(q.bh)) return "qr_hash_mismatch"
        return null
    }
}
