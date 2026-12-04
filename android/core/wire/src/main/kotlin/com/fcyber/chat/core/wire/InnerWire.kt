package com.fcyber.chat.core.wire

import com.fcyber.chat.core.wire.Primitives.fromB64u

/**
 * Wire v2 inner plaintext and padding (docs/WIRE_SPEC.md W10). Ported from
 * packages/protocol/src/inner.ts (encodeInner/decodeInner) and session.ts (pad/unpad).
 */
object InnerWire {
    const val MAX_TEXT_CHARS = 4000
    const val MAX_INNER_META = 1024
    const val PAD_BLOCK = 160

    /**
     * Owner decision 2026-11-09: view-once photos only (no persistent/gallery-style image
     * message) -- the client compresses to under this before encrypting (see `ImageCodec.kt` in
     * `:app`), and the server's own `MAX_BODY` (packages/server/src/wire.ts) was raised with
     * headroom over this same ceiling, not over a raw/uncompressed photo.
     */
    const val MAX_IMAGE_BYTES = 900 * 1024

    /**
     * Owner decision 2026-11-09: voice notes are listen-once, same reasoning as photos -- capped
     * at [MAX_VOICE_SECONDS] of AAC audio (`:app`'s `VoiceCodec.kt`), which at a realistic
     * encoder bitrate lands far under this ceiling.
     */
    const val MAX_VOICE_BYTES = 900 * 1024

    /**
     * Owner decision 2026-11-23: raised to 60s. It is NO LONGER bound by the 20s/30s read-TTL,
     * because a voice note's deletion no longer starts when it is opened -- it starts when playback
     * finishes (`Disappear.openVoice`/`finishVoice`, driven by the voice viewer). So a note can be
     * as long as this without being cut off by the TTL; at the 32 kbps mono AAC the recorder uses
     * (`:app`'s `VoiceRecorder.kt`) 60s is ~240 KB, well under [MAX_VOICE_BYTES]. Text and photos are
     * unchanged -- they still delete on the read-TTL from the moment they are opened.
     */
    const val MAX_VOICE_SECONDS = 60

    /**
     * Owner 2026-12-02: documents (PDF, Word, Excel...) and short videos. Bound by the relay's own
     * MAX_BODY (1.5 MB, packages/server/src/wire.ts) minus sealing/padding headroom -- raising it
     * means raising the relay limit too (and its per-inbox memory), a separate decision.
     */
    const val MAX_FILE_BYTES = 1_300_000
    const val MAX_VIDEO_BYTES = 1_300_000

    /** A delivery receipt carries 1..[MAX_RECEIPT_MIDS] 16-byte message ids, concatenated. */
    const val MAX_RECEIPT_MIDS = 32

    /** A reaction = the 16-byte target message id + the emoji as UTF-8 (empty = reaction removed). */
    const val MAX_REACTION_EMOJI_BYTES = 32

    /** Wire v2 knows exactly these two languages; a new language needs a wire version bump. */
    enum class Lang(val code: String) { EN("en"), ES("es") }

    /**
     * Wire v3 group envelope (docs/PRODUCTION_PLAN.md B.7, mirrors packages/protocol/src/inner.ts):
     * a 16-byte group id plus the group epoch. Appears together or not at all; a message with no
     * group is an ordinary 1:1 message that encodes byte-identically to wire v2. Orthogonal to
     * [Meta.Kind] -- a group carries text/image/voice/wipe like a 1:1 chat. Membership is NOT
     * checked here: a higher layer drops a group message whose sender or epoch is not in the
     * admin-signed roster (`:core:store` `GroupStore`); this layer only parses the bytes.
     */
    data class GroupRef(val id: ByteArray, val epoch: Long) // id is 16 bytes

    /**
     * `qmid` is NOT the id of the quoted message -- it is a fresh random id that only marks "this
     * message carries a quote" (the quote text is copied in, self-contained, so the receiver
     * learns nothing linking the reply to an earlier message id; spec issue 1).
     */
    data class Meta(
        val mid: ByteArray, // 16 bytes
        val kind: Kind,
        val lang: Lang,
        val sent: Long,
        val qmid: ByteArray?, // 16 bytes, null iff ql == 0
        val tl: Int,
        val ql: Int,
        val group: GroupRef? = null, // wire v3 group envelope (gid+gep); null for a 1:1 message
    ) {
        /**
         * `IMAGE` is always view-once (owner decision 2026-11-09: no persistent photo message
         * exists at all) -- `:feature:messaging`'s existing `Disappear.open()`/TTL machinery
         * already deletes any message's bytes after exactly one `open()` plus the normal TTL
         * window, so this reuses that unchanged; only the UI layer treats the bytes as an image
         * instead of UTF-8 text.
         */
        enum class Kind(val wire: String) {
            TEXT("text"), WIPE("wipe"), IMAGE("image"), VOICE("voice"),
            // Owner 2026-12-02 (an older app drops these silently: unknown kind -> not decoded):
            RECEIPT("rcpt"), // "delivered to the phone" (never "read"): body = 16-byte mids
            REACTION("react"), // body = 16-byte target mid || UTF-8 emoji
            FILE("file"), // body = FileWire layout (name, type, bytes)
            VIDEO("video"), // body = an MP4 clip
            SEEN("seen"), // owner 2026-12-03: "the other person OPENED it" (✓✓); body = 16-byte mids
        }
    }

    data class Decoded(val meta: Meta, val text: ByteArray, val quote: ByteArray?)

    /** Key order is fixed so two implementations produce identical bytes. */
    fun encodeInner(meta: Meta, text: ByteArray, quote: ByteArray?): ByteArray {
        val sb = StringBuilder(128)
        sb.append("{\"v\":1")
        sb.append(",\"mid\":").append(FlatJson.writeString(Primitives.b64u(meta.mid)))
        sb.append(",\"kind\":").append(FlatJson.writeString(meta.kind.wire))
        sb.append(",\"lang\":").append(FlatJson.writeString(meta.lang.code))
        sb.append(",\"sent\":").append(meta.sent)
        sb.append(",\"qmid\":").append(if (meta.qmid != null) FlatJson.writeString(Primitives.b64u(meta.qmid)) else "null")
        sb.append(",\"tl\":").append(meta.tl)
        sb.append(",\"ql\":").append(meta.ql)
        // Wire v3 group envelope, appended after ql (additive: a 1:1 message is byte-identical to wire v2).
        meta.group?.let { g ->
            sb.append(",\"gid\":").append(FlatJson.writeString(Primitives.b64u(g.id)))
            sb.append(",\"gep\":").append(g.epoch)
        }
        sb.append('}')
        val m = sb.toString().toByteArray(Charsets.UTF_8)
        val head = Primitives.u32(m.size.toLong())
        return head + m + text + (quote ?: ByteArray(0))
    }

    private val META_KEYS = listOf("v", "mid", "kind", "lang", "sent", "qmid", "tl", "ql")

    fun decodeInner(buf: ByteArray): Decoded? {
        if (buf.size < 5) return null
        val ml = readU32(buf, 0)
        if (ml < 2 || ml > MAX_INNER_META || 4L + ml > buf.size) return null
        val mlInt = ml.toInt()
        val text4 = try {
            buf.copyOfRange(4, 4 + mlInt).toString(Charsets.UTF_8)
        } catch (_: Exception) {
            return null
        }
        val o = FlatJson.parseObject(text4) ?: return null
        // exact key set (spec issue 2); wire v3 (B.7) allows one optional group envelope: gid+gep,
        // present together or not at all. Any other extra key, or a lone gid/gep, is rejected.
        if (!META_KEYS.all { o.containsKey(it) }) return null
        if (!o.keys.all { it in META_KEYS || it == "gid" || it == "gep" }) return null
        val hasGid = o.containsKey("gid"); val hasGep = o.containsKey("gep")
        if (hasGid != hasGep) return null

        fun num(key: String): Long? = (o[key] as? FlatJson.Value.Num)?.value
        fun strField(key: String): String? = (o[key] as? FlatJson.Value.Str)?.value

        if (num("v") != 1L) return null
        val kindStr = strField("kind") ?: return null
        val kind = when (kindStr) {
            "text" -> Meta.Kind.TEXT
            "wipe" -> Meta.Kind.WIPE
            "image" -> Meta.Kind.IMAGE
            "voice" -> Meta.Kind.VOICE
            "rcpt" -> Meta.Kind.RECEIPT
            "react" -> Meta.Kind.REACTION
            "file" -> Meta.Kind.FILE
            "video" -> Meta.Kind.VIDEO
            "seen" -> Meta.Kind.SEEN
            else -> return null
        }
        val langStr = strField("lang") ?: return null
        val lang = when (langStr) {
            "en" -> Lang.EN
            "es" -> Lang.ES
            else -> return null
        }
        val sent = num("sent") ?: return null
        val tl = num("tl") ?: return null
        val ql = num("ql") ?: return null
        if (sent < 0 || tl < 0 || ql < 0) return null
        val mid = fromB64u(strField("mid"), 16) ?: return null
        val qmidValue = o["qmid"]
        val qmid: ByteArray? = when (qmidValue) {
            is FlatJson.Value.Null -> null
            is FlatJson.Value.Str -> fromB64u(qmidValue.value, 16) ?: return null
            else -> return null
        }
        val group: GroupRef? = if (hasGid) {
            val gid = fromB64u(strField("gid"), 16) ?: return null // group id is 16 bytes
            val gep = num("gep") ?: return null // epoch must be a numeric token...
            if (!Primitives.isSafeNonNegative(gep)) return null // ...and a safe non-negative integer (a float token's sentinel value fails here)
            GroupRef(gid, gep)
        } else null
        if (4L + ml + tl + ql != buf.size.toLong()) return null
        val maxTl = when (kind) {
            Meta.Kind.IMAGE -> MAX_IMAGE_BYTES.toLong()
            Meta.Kind.VOICE -> MAX_VOICE_BYTES.toLong()
            Meta.Kind.FILE -> MAX_FILE_BYTES.toLong() + FileWire.MAX_HEADER
            Meta.Kind.VIDEO -> MAX_VIDEO_BYTES.toLong()
            Meta.Kind.RECEIPT, Meta.Kind.SEEN -> 16L * MAX_RECEIPT_MIDS
            Meta.Kind.REACTION -> 16L + MAX_REACTION_EMOJI_BYTES
            else -> 4L * MAX_TEXT_CHARS
        }
        if (tl > maxTl || ql > 4 * MAX_TEXT_CHARS) return null
        if ((ql > 0) != (qmid != null)) return null
        if (kind == Meta.Kind.WIPE && (tl != 0L || ql != 0L || qmid != null)) return null
        if (kind == Meta.Kind.IMAGE && (ql != 0L || qmid != null)) return null // no quoting a photo
        if (kind == Meta.Kind.VOICE && (ql != 0L || qmid != null)) return null // no quoting a voice note
        // Control-ish and media kinds never carry a quote.
        if (kind in setOf(Meta.Kind.RECEIPT, Meta.Kind.SEEN, Meta.Kind.REACTION, Meta.Kind.FILE, Meta.Kind.VIDEO) && (ql != 0L || qmid != null)) return null
        if ((kind == Meta.Kind.RECEIPT || kind == Meta.Kind.SEEN) && (tl == 0L || tl % 16 != 0L)) return null
        if (kind == Meta.Kind.REACTION && tl < 16) return null

        val tlInt = tl.toInt(); val qlInt = ql.toInt()
        val text = buf.copyOfRange(4 + mlInt, 4 + mlInt + tlInt)
        val quote = if (qlInt > 0) buf.copyOfRange(4 + mlInt + tlInt, buf.size) else null
        val meta = Meta(mid = mid, kind = kind, lang = lang, sent = sent, qmid = qmid, tl = tlInt, ql = qlInt, group = group)
        return Decoded(meta, text, quote)
    }

    private fun readU32(b: ByteArray, off: Int): Long =
        ((b[off].toLong() and 0xFF) shl 24) or ((b[off + 1].toLong() and 0xFF) shl 16) or
            ((b[off + 2].toLong() and 0xFF) shl 8) or (b[off + 3].toLong() and 0xFF)

    // ---- padding: 0x80 then 0x00 up to the next multiple of 160 bytes ----

    fun pad(plain: ByteArray): ByteArray {
        val total = ((plain.size + 1 + PAD_BLOCK - 1) / PAD_BLOCK) * PAD_BLOCK
        val out = ByteArray(total)
        System.arraycopy(plain, 0, out, 0, plain.size)
        out[plain.size] = 0x80.toByte()
        return out
    }

    class BadPaddingException : Exception("bad_padding")

    /** Strips trailing zeros then exactly one 0x80. Throws BadPaddingException if the marker is missing. */
    fun unpad(padded: ByteArray): ByteArray {
        var i = padded.size - 1
        while (i >= 0 && padded[i] == 0.toByte()) i--
        if (i < 0 || padded[i] != 0x80.toByte() || padded.size % PAD_BLOCK != 0) throw BadPaddingException()
        return padded.copyOfRange(0, i)
    }
}
