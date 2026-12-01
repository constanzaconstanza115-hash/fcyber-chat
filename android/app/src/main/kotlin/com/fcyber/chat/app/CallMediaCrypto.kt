package com.fcyber.chat.app

import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Derives the per-call audio-frame key (audit step 5, owner 2026-12-01).
 *
 * Each side picks 32 random bytes and sends them inside its OFFER / ANSWER, which travel over the
 * post-quantum 1:1 channel (PQXDH with ML-KEM-1024 + SPQR). Mixing BOTH shares means neither phone
 * alone decides the key, and binding the call id makes every call's key different.
 *
 *   key = HKDF-SHA256(ikm = callerShare || calleeShare, salt = callId, info = "fcyber-call-media-v1", 32)
 *
 * The result feeds WebRTC's FrameCryptor (AES-GCM per audio frame), ON TOP of the normal DTLS-SRTP
 * encryption -- so recording the audio today and breaking the classical DTLS handshake with a quantum
 * computer later still leaves frames encrypted under a key that never crossed a classical channel.
 */
internal object CallMediaCrypto {
    private val INFO = "fcyber-call-media-v1".toByteArray(Charsets.US_ASCII)
    const val KEY_LEN = 32

    fun deriveKey(callerShare: ByteArray, calleeShare: ByteArray, callId: ByteArray): ByteArray {
        require(callerShare.size == 32 && calleeShare.size == 32) { "bad_share" }
        require(!callerShare.contentEquals(calleeShare)) { "same_share" }
        val ikm = callerShare + calleeShare
        try {
            // HKDF-Extract
            val prk = hmac(callId, ikm)
            // HKDF-Expand, one block is enough for 32 bytes
            val okm = hmac(prk, INFO + byteArrayOf(1))
            prk.fill(0)
            return okm.copyOf(KEY_LEN)
        } finally {
            ikm.fill(0)
        }
    }

    private fun hmac(key: ByteArray, data: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(data)
    }
}
