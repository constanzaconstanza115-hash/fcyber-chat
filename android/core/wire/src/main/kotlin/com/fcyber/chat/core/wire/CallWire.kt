package com.fcyber.chat.core.wire

import com.fcyber.chat.core.wire.Primitives.lp
import com.fcyber.chat.core.wire.Primitives.str
import com.fcyber.chat.core.wire.Primitives.u32

/**
 * Voice-call signalling records (first version: live call with the app open on both sides). A call
 * is set up by exchanging a few tiny control messages over the SAME end-to-end encrypted 1:1 channel
 * the chat already uses -- never over a separate, unprotected path. Each record is an ordinary 1:1
 * TEXT whose plaintext body is exactly these bytes, recognised by [CALL_RECORD_MAGIC] before the body
 * is ever treated as chat text (same discipline as `GroupWire`'s roster/leave control records).
 *
 * This object is ONLY the byte layout + a strict decoder. It does NOT touch the real-time media path
 * (that is WebRTC in `:app`); it only carries WebRTC's own setup strings (SDP offer/answer and ICE
 * candidates) from one phone to the other. The media itself is encrypted separately by WebRTC; the
 * strings here are what let the two sides agree how to connect.
 */
object CallWire {
    /** A call id is 16 random bytes, picked by the caller; it ties an offer/answer/candidates/hangup together. */
    const val CALL_ID_LEN = 16

    /**
     * Leading marker of a call-signalling body. Starts with 0x00 (never a user's text) and differs
     * from `GroupWire`'s roster/leave magics, so one cheap check tells call control from chat text.
     */
    val CALL_RECORD_MAGIC: ByteArray = byteArrayOf(0, 'F'.code.toByte(), 'C'.code.toByte(), 'G'.code.toByte(), 'C'.code.toByte(), 'A'.code.toByte(), 'L'.code.toByte(), 'L'.code.toByte())

    private const val CALL_RECORD_V = 1L

    /** An audio-only SDP offer/answer is a few KB; ICE candidates are tiny. 32 KB is generous slack and caps the decoder. */
    const val MAX_CALL_RECORD_BYTES = 32 * 1024

    /**
     * What a call-signalling record is:
     *  - [OFFER]/[ANSWER]: carry an SDP string in [CallSignal.payload] -- the WebRTC session description.
     *  - [ICE]: carries one ICE candidate line in [CallSignal.payload] (trickle ICE; sent as found).
     *  - [HANGUP]: ends/declines the call; [CallSignal.payload] is empty.
     *  - [BUSY]: the callee is already in a call; [CallSignal.payload] is empty.
     */
    enum class Kind(val code: Long) {
        OFFER(1), ANSWER(2), ICE(3), HANGUP(4), BUSY(5);

        companion object {
            fun from(code: Long): Kind? = entries.firstOrNull { it.code == code }
        }
    }

    /** A decoded call-signalling record. [callId] is 16 bytes; [payload] is SDP / an ICE line / empty. */
    class CallSignal(val kind: Kind, val callId: ByteArray, val payload: String)

    /** `CALL_RECORD_MAGIC || u32(version=1) || u32(kind) || lp(callId) || str(payload)`. */
    fun encode(kind: Kind, callId: ByteArray, payload: String): ByteArray {
        require(callId.size == CALL_ID_LEN) { "bad_call_id" }
        return CALL_RECORD_MAGIC + u32(CALL_RECORD_V) + u32(kind.code) + lp(callId) + str(payload)
    }

    /** True if [body] begins with [CALL_RECORD_MAGIC] -- a cheap check before [decode]. */
    fun isCallRecord(body: ByteArray): Boolean {
        if (body.size < CALL_RECORD_MAGIC.size) return false
        for (i in CALL_RECORD_MAGIC.indices) if (body[i] != CALL_RECORD_MAGIC[i]) return false
        return true
    }

    /** Strict inverse of [encode]; null for anything not byte-exactly that layout. Never throws. */
    fun decode(bytes: ByteArray): CallSignal? {
        if (bytes.size > MAX_CALL_RECORD_BYTES || !isCallRecord(bytes)) return null
        val r = Reader(bytes, CALL_RECORD_MAGIC.size)
        val version = r.u32() ?: return null
        if (version != CALL_RECORD_V) return null
        val kindCode = r.u32() ?: return null
        val kind = Kind.from(kindCode) ?: return null
        val callId = r.lp() ?: return null
        if (callId.size != CALL_ID_LEN) return null
        val payload = r.str() ?: return null
        if (!r.atEnd()) return null
        // Canonical: re-encoding the decoded fields must reproduce the input exactly.
        val reser = try {
            encode(kind, callId, payload)
        } catch (_: Exception) {
            return null
        }
        if (!reser.contentEquals(bytes)) return null
        return CallSignal(kind, callId, payload)
    }

    // ---- media key share (audit step 5, owner 2026-12-01) ---------------------------------------
    //
    // WebRTC's own DTLS-SRTP key exchange is classical ECDHE: audio recorded today could be decrypted
    // by a future quantum computer. So each side also puts 32 random bytes (its "share") inside its
    // OFFER / ANSWER. Those records travel over the 1:1 channel, which IS post-quantum (PQXDH with
    // ML-KEM-1024 + SPQR), and `:app` derives an extra audio-frame key from both shares. The audio is
    // then encrypted twice: by DTLS-SRTP, and frame by frame with that PQ-delivered key.

    /** Length of each side's media key share. */
    const val MEDIA_SHARE_LEN = 32

    private const val MEDIA_SHARE_PREFIX = "FCK1:"

    /** `"FCK1:" + base64(share) + "\n" + sdp` -- the OFFER/ANSWER payload carrying a key share. */
    fun packSdpWithShare(share: ByteArray, sdp: String): String {
        require(share.size == MEDIA_SHARE_LEN) { "bad_media_share" }
        return MEDIA_SHARE_PREFIX + java.util.Base64.getEncoder().encodeToString(share) + "\n" + sdp
    }

    /**
     * Strict inverse of [packSdpWithShare]; null when the payload carries no valid share (e.g. it
     * came from an app version older than v69). Callers must REFUSE such a call rather than fall back
     * to unprotected audio. Never throws.
     */
    fun unpackSdpWithShare(payload: String): Pair<ByteArray, String>? {
        if (!payload.startsWith(MEDIA_SHARE_PREFIX)) return null
        val nl = payload.indexOf('\n')
        if (nl < 0) return null
        val b64 = payload.substring(MEDIA_SHARE_PREFIX.length, nl)
        val share = try {
            java.util.Base64.getDecoder().decode(b64)
        } catch (_: Exception) {
            return null
        }
        if (share.size != MEDIA_SHARE_LEN) return null
        if (java.util.Base64.getEncoder().encodeToString(share) != b64) return null // canonical only
        return share to payload.substring(nl + 1)
    }

    /** Minimal big-endian reader; every accessor is bounds-checked and returns null past the end. */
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
