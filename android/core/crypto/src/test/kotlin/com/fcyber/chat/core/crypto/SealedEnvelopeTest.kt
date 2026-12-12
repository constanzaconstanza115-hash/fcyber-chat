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

    // ---- version 2: proof of origin with ML-DSA-65 (option C: signs the envelope, never the message) ----

    private val alice = newHybridIdentity()
    private val aliceUuid = "11111111-1111-4111-8111-111111111111"
    private val bobUuid = "22222222-2222-4222-8222-222222222222"

    private fun authed(blob: ByteArray) = SealedEnvelope.wrap(blob, pub, 9, SealedEnvelope.Auth(aliceUuid, bobUuid, alice.pq.secretKey))!!

    @Test fun originProofVerifiesForTheRealSenderAndCarriesTheBlob() {
        val blob = ByteArray(700) { (it * 3).toByte() }
        val o = SealedEnvelope.open(authed(blob), sec, bobUuid)!!
        assertEquals(aliceUuid, o.fromUuid)
        assertArrayEquals(blob, o.sealed)
        assertTrue(SealedEnvelope.verifyOrigin(o, alice.pq.publicKey))
    }

    @Test fun originProofFailsForAnotherKeyOrAnotherRecipient() {
        val env = authed(ByteArray(50) { 5 })
        val o = SealedEnvelope.open(env, sec, bobUuid)!!
        assertFalse(SealedEnvelope.verifyOrigin(o, newHybridIdentity().pq.publicKey))      // someone else's key
        assertFalse(SealedEnvelope.verifyOrigin(SealedEnvelope.open(env, sec, "33333333-3333-4333-8333-333333333333")!!, alice.pq.publicKey)) // opened as a different recipient
    }

    @Test fun theSignatureDoesNotCoverTheMessage() {
        // deniability: the signed bytes are header + KEM ciphertext + two uuids -- the sealed blob is not in them,
        // so the signature cannot tie any text to the signer
        val small = SealedEnvelope.open(authed(ByteArray(10) { 1 }), sec, bobUuid)!!
        val big = SealedEnvelope.open(authed(ByteArray(50_000) { 2 }), sec, bobUuid)!!
        assertEquals(small.signedBytes!!.size, big.signedBytes!!.size)
        assertTrue(small.signedBytes!!.size < 1568 + 6 + 100)
    }

    @Test fun version2TamperingIsRejectedAndVersion1HasNoProof() {
        val env = authed(ByteArray(80) { 4 })
        for (pos in listOf(1, 3, 100, 1580, env.size - 1)) {
            val t = env.copyOf(); t[pos] = (t[pos] + 1).toByte()
            assertNull(SealedEnvelope.open(t, sec, bobUuid), "flip at $pos")
        }
        val v1 = SealedEnvelope.open(SealedEnvelope.wrap(ByteArray(20), pub, 1)!!, sec, bobUuid)!!
        assertNull(v1.fromUuid)
        assertFalse(SealedEnvelope.verifyOrigin(v1, alice.pq.publicKey))
    }
}
