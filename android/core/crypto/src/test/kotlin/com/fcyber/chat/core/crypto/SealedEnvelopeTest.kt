package com.fcyber.chat.core.crypto

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.signal.libsignal.protocol.kem.KEMKeyPair
import org.signal.libsignal.protocol.kem.KEMKeyType

class SealedEnvelopeTest {
    private val kp = KEMKeyPair.generate(KEMKeyType.KYBER_1024)
    private val pub = kp.publicKey.serialize()
    private val sec = kp.secretKey.serialize()

    @Test fun roundTripWithLibsignalKyberKeys() {
        val blob = ByteArray(5000) { (it * 7).toByte() }.also { it[0] = 0x22 }
        val env = SealedEnvelope.wrap(blob, pub, 4242)!!
        assertTrue(SealedEnvelope.isEnveloped(env))
        assertEquals(4242L, SealedEnvelope.keyId(env))
        assertArrayEquals(blob, SealedEnvelope.unwrap(env, sec))
    }

    @Test fun eachWrapIsDifferentAndPlainBlobsAreNotEnvelopes() {
        val blob = ByteArray(100) { 1 }
        assertFalse(SealedEnvelope.wrap(blob, pub, 1)!!.contentEquals(SealedEnvelope.wrap(blob, pub, 1)!!))
        assertFalse(SealedEnvelope.isEnveloped(ByteArray(3000) { 0x22 }))
        assertFalse(SealedEnvelope.isEnveloped(ByteArray(3000) { 0x11 }))
        assertNull(SealedEnvelope.keyId(ByteArray(10)))
    }

    @Test fun wrongKeyAndTamperingAreRejected() {
        val env = SealedEnvelope.wrap(ByteArray(200) { 9 }, pub, 7)!!
        val other = KEMKeyPair.generate(KEMKeyType.KYBER_1024).secretKey.serialize()
        assertNull(SealedEnvelope.unwrap(env, other))
        for (pos in listOf(1, 3, 6, 100, 1580, env.size - 1)) { // version, key id (AAD), kem ct, nonce, ciphertext, tag
            val t = env.copyOf(); t[pos] = (t[pos] + 1).toByte()
            assertNull(SealedEnvelope.unwrap(t, sec), "flip at $pos")
        }
        assertNull(SealedEnvelope.unwrap(env.copyOf(env.size - 3), sec))
    }

    @Test fun malformedKeysGiveNullNotCrash() {
        assertNull(SealedEnvelope.wrap(ByteArray(10), ByteArray(1569), 1))
        assertNull(SealedEnvelope.wrap(ByteArray(10), ByteArray(5), 1))
        val env = SealedEnvelope.wrap(ByteArray(10), pub, 1)!!
        assertNull(SealedEnvelope.unwrap(env, ByteArray(3169)))
        assertNull(SealedEnvelope.unwrap(env, ByteArray(0)))
    }

    @Test fun realSealedSenderMessageSurvivesTheEnvelope() {
        val s = TestKit.setup()
        val trust = createTrust()
        val cert = issueSenderCert(trust, s.alice.uuid, s.alice.identity.classical.publicKey.publicKey, System.currentTimeMillis() + 86_400_000)
        val sealed = seal(s.alice, s.bob.uuid, cert, "through the PQ envelope".toByteArray(Charsets.UTF_8))
        val bobKyber = s.bob.stores.kyber.loadKyberPreKeys().first()
        val env = SealedEnvelope.wrap(sealed, bobKyber.keyPair.publicKey.serialize(), bobKyber.id.toLong())!!
        val back = SealedEnvelope.unwrap(env, bobKyber.keyPair.secretKey.serialize())
        assertNotNull(back)
        val r = unseal(s.bob, back!!, trust.rootPub, System.currentTimeMillis())
        assertEquals(s.alice.uuid, r.senderUuid)
        assertEquals("through the PQ envelope", String(r.message, Charsets.UTF_8))
    }
}
