package com.fcyber.chat.core.wire

import com.fcyber.chat.core.wire.Primitives.str
import com.fcyber.chat.core.wire.Primitives.u32

/**
 * Contact-intro record (owner 2026-11-29, 2-phone test): when B adds A from A's invite link/QR, A
 * learns nothing about B -- so when B first reached A, A auto-added B with NO name (the uuid showed
 * instead). This tiny record carries the sender's self-chosen alias so the other side can show a
 * name. It rides the SAME end-to-end encrypted 1:1 channel as chat, as an ordinary TEXT whose body
 * is exactly these bytes, recognised by [INTRO_RECORD_MAGIC] before the body is ever shown as a chat
 * bubble (same discipline as `CallWire`/`GroupWire` control records). The alias is self-declared, not
 * verified -- exactly like the alias already carried in the QR -- so the receiver can always rename.
 */
object IntroWire {
    /** Leading marker. Starts with 0x00 (never a user's text) and differs from the call/roster/leave magics. */
    val INTRO_RECORD_MAGIC: ByteArray = byteArrayOf(0, 'F'.code.toByte(), 'C'.code.toByte(), 'G'.code.toByte(), 'N'.code.toByte(), 'A'.code.toByte(), 'M'.code.toByte(), 'E'.code.toByte())

    private const val INTRO_RECORD_V = 1L

    /**
     * Version 2 (owner 2026-12-01, "Cambiar mi link"): also carries the invitation pass (`cs`) read
     * from the scanned link/QR, which the link owner's phone checks before accepting a stranger. The
     * alias may be empty in v2 (the pass must reach the owner even if the scanner set no name).
     * Version 1 is still produced when there is no pass (contacts that already know each other), so
     * an older receiver keeps learning names.
     */
    private const val INTRO_RECORD_V2 = 2L
    const val INVITE_LEN = 32

    /** A decoded intro: [alias] may be blank (v2 only); [invite] is null for v1. */
    class Intro(val alias: String, val invite: ByteArray?)

    /** An alias is short; 1 KB is generous slack and caps the decoder. */
    const val MAX_INTRO_RECORD_BYTES = 1024

    /** v1: `INTRO_RECORD_MAGIC || u32(1) || str(alias)`; v2 (with [invite]): `... || u32(2) || str(alias) || lp(invite)`. */
    fun encode(alias: String, invite: ByteArray? = null): ByteArray {
        if (invite == null) return INTRO_RECORD_MAGIC + u32(INTRO_RECORD_V) + str(alias)
        require(invite.size == INVITE_LEN) { "bad_invite" }
        return INTRO_RECORD_MAGIC + u32(INTRO_RECORD_V2) + str(alias) + u32(invite.size.toLong()) + invite
    }

    /** True if [body] begins with [INTRO_RECORD_MAGIC] -- a cheap check before [decode]. */
    fun isIntroRecord(body: ByteArray): Boolean {
        if (body.size < INTRO_RECORD_MAGIC.size) return false
        for (i in INTRO_RECORD_MAGIC.indices) if (body[i] != INTRO_RECORD_MAGIC[i]) return false
        return true
    }

    /** Strict inverse of [encode]; null for anything not byte-exactly one of the two layouts. Never throws. */
    fun decodeIntro(bytes: ByteArray): Intro? {
        if (bytes.size > MAX_INTRO_RECORD_BYTES || !isIntroRecord(bytes)) return null
        val r = Reader(bytes, INTRO_RECORD_MAGIC.size)
        val version = r.u32() ?: return null
        if (version != INTRO_RECORD_V && version != INTRO_RECORD_V2) return null
        val alias = r.str() ?: return null
        val invite = if (version == INTRO_RECORD_V2) (r.lp() ?: return null).also { if (it.size != INVITE_LEN) return null } else null
        if (!r.atEnd()) return null
        // Canonical: re-encoding must reproduce the input exactly.
        val reser = try {
            encode(alias, invite)
        } catch (_: Exception) {
            return null
        }
        if (!reser.contentEquals(bytes)) return null
        return Intro(alias, invite)
    }

    /** v1-compatible helper: the alias only (null if not a valid intro). */
    fun decode(bytes: ByteArray): String? = decodeIntro(bytes)?.alias

    private class Reader(private val b: ByteArray, private var off: Int) {
        fun atEnd(): Boolean = off == b.size
        fun u32(): Long? {
            if (off + 4 > b.size) return null
            var v = 0L
            for (i in 0 until 4) v = (v shl 8) or (b[off + i].toLong() and 0xFF)
            off += 4
            return v
        }
        fun lp(): ByteArray? {
            val len = u32() ?: return null
            if (len < 0 || off + len > b.size) return null
            val out = b.copyOfRange(off, off + len.toInt())
            off += len.toInt()
            return out
        }
        fun str(): String? {
            val raw = lp() ?: return null
            return try {
                raw.toString(Charsets.UTF_8)
            } catch (_: Exception) {
                null
            }
        }
    }
}
