package com.fcyber.chat.core.wire

import com.fcyber.chat.core.wire.Primitives.lp
import com.fcyber.chat.core.wire.Primitives.str
import com.fcyber.chat.core.wire.Primitives.u32

/**
 * Group VOICE call signalling (owner 2026-12-02: voice only, up to [MAX_PARTICIPANTS]). Full mesh:
 * every participant has its own WebRTC connection (and its own post-quantum media key) with every
 * other one, all through the self-hosted TURN relay. Records travel over the end-to-end encrypted
 * 1:1 channel between two group members, like [CallWire], and are only accepted from members of the
 * named group's admin-signed roster.
 *
 *  - [Kind.INVITE]: "a call started in this group" (rings the others).
 *  - [Kind.JOIN]: "I'm in" -- everyone already in the call sends this joiner an [Kind.OFFER].
 *  - [Kind.OFFER]/[Kind.ANSWER]: SDP with a media key share ([CallWire.packSdpWithShare]).
 *  - [Kind.ICE]: one candidate. [Kind.LEAVE]: "I hung up".
 */
object GroupCallWire {
    const val MAX_PARTICIPANTS = 8

    val MAGIC: ByteArray = byteArrayOf(0, 'F'.code.toByte(), 'C'.code.toByte(), 'G'.code.toByte(), 'G'.code.toByte(), 'C'.code.toByte(), 'A'.code.toByte(), 'L'.code.toByte())
    private const val V = 1L
    const val MAX_BYTES = 32 * 1024

    enum class Kind(val code: Long) {
        INVITE(1), JOIN(2), OFFER(3), ANSWER(4), ICE(5), LEAVE(6);
        companion object { fun from(c: Long): Kind? = entries.firstOrNull { it.code == c } }
    }

    class Signal(val kind: Kind, val callId: ByteArray, val groupId: ByteArray, val payload: String)

    /** `MAGIC || u32(1) || u32(kind) || lp(callId 16) || lp(groupId 16) || str(payload)`. */
    fun encode(kind: Kind, callId: ByteArray, groupId: ByteArray, payload: String): ByteArray {
        require(callId.size == CallWire.CALL_ID_LEN && groupId.size == GroupWire.GROUP_ID_LEN) { "bad_ids" }
        return MAGIC + u32(V) + u32(kind.code) + lp(callId) + lp(groupId) + str(payload)
    }

    fun isRecord(body: ByteArray): Boolean {
        if (body.size < MAGIC.size) return false
        for (i in MAGIC.indices) if (body[i] != MAGIC[i]) return false
        return true
    }

    /** Strict inverse of [encode]; null otherwise. Never throws. */
    fun decode(bytes: ByteArray): Signal? {
        if (bytes.size > MAX_BYTES || !isRecord(bytes)) return null
        var off = MAGIC.size
        fun u32r(): Long? {
            if (off + 4 > bytes.size) return null
            var v = 0L
            for (i in 0 until 4) v = (v shl 8) or (bytes[off + i].toLong() and 0xFF)
            off += 4
            return v
        }
        fun lpr(): ByteArray? {
            val n = u32r() ?: return null
            if (n > bytes.size - off) return null
            return bytes.copyOfRange(off, off + n.toInt()).also { off += n.toInt() }
        }
        if (u32r() != V) return null
        val kind = Kind.from(u32r() ?: return null) ?: return null
        val callId = lpr() ?: return null
        val groupId = lpr() ?: return null
        val payload = lpr() ?: return null
        if (off != bytes.size || callId.size != CallWire.CALL_ID_LEN || groupId.size != GroupWire.GROUP_ID_LEN) return null
        val text = String(payload, Charsets.UTF_8)
        val re = try { encode(kind, callId, groupId, text) } catch (_: Exception) { return null }
        if (!re.contentEquals(bytes)) return null
        return Signal(kind, callId, groupId, text)
    }
}
