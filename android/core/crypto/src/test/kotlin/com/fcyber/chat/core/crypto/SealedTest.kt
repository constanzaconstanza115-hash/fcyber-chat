package com.fcyber.chat.core.crypto

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.signal.libsignal.metadata.certificate.CertificateValidator
import org.signal.libsignal.metadata.certificate.SenderCertificate
import org.signal.libsignal.protocol.ecc.ECKeyPair

/** Ported from packages/protocol/test/sealed.test.ts (S1-S4, S2b, trust round trip). */
class SealedTest {

    private fun certFor(alice: Account, exp: Long): Pair<Trust, SenderCertificate> {
        val trust = createTrust()
        return trust to issueSenderCert(trust, alice.uuid, alice.identity.classical.publicKey.publicKey, exp)
    }

    private fun validates(cert: SenderCertificate, root: org.signal.libsignal.protocol.ecc.ECPublicKey, now: Long): Boolean =
        try {
            CertificateValidator(root).validate(cert, now)
            true
        } catch (_: Exception) {
            false
        }

    @Test
    fun `S1 trust root, server cert and sender cert validate, wrong root fails`() {
        val h = TestKit.handshake()
        val (trust, cert) = certFor(h.alice, System.currentTimeMillis() + 86_400_000)
        assertEquals(true, validates(cert, trust.rootPub, System.currentTimeMillis()))
        assertEquals(false, validates(cert, ECKeyPair.generate().publicKey, System.currentTimeMillis()))
        assertEquals(h.alice.uuid, cert.senderUuid)
    }

    @Test
    fun `S2 sealed sender round trip returns the sender uuid, wrong trust root rejected`() {
        val h = TestKit.handshake()
        val (trust, cert) = certFor(h.alice, System.currentTimeMillis() + 86_400_000)
        val r = unseal(h.bob, seal(h.alice, h.bob.uuid, cert, "sealed hello".toByteArray(Charsets.UTF_8)), trust.rootPub, System.currentTimeMillis())
        assertEquals(h.alice.uuid, r.senderUuid)
        assertEquals("sealed hello", String(r.message, Charsets.UTF_8))
        val blob2 = seal(h.alice, h.bob.uuid, cert, "again".toByteArray(Charsets.UTF_8))
        assertThrows(Exception::class.java) { unseal(h.bob, blob2, ECKeyPair.generate().publicKey, System.currentTimeMillis()) }
    }

    @Test
    fun `S2b sealed sender works as the very first prekey message`() {
        val s = TestKit.setup()
        val (trust, cert) = certFor(s.alice, System.currentTimeMillis() + 86_400_000)
        val r = unseal(s.bob, seal(s.alice, s.bob.uuid, cert, "first sealed".toByteArray(Charsets.UTF_8)), trust.rootPub, System.currentTimeMillis())
        assertEquals("first sealed", String(r.message, Charsets.UTF_8))
        assertEquals(s.alice.uuid, r.senderUuid)
    }

    @Test
    fun `S3 sealed blob does not contain the sender uuid, plaintext or sender identity key`() {
        val h = TestKit.handshake()
        val (_, cert) = certFor(h.alice, System.currentTimeMillis() + 86_400_000)
        val blob = seal(h.alice, h.bob.uuid, cert, "who am i".toByteArray(Charsets.UTF_8))
        assertFalse(containsSubsequence(blob, h.alice.uuid.toByteArray(Charsets.UTF_8)))
        assertFalse(containsSubsequence(blob, "who am i".toByteArray(Charsets.UTF_8)))
        assertFalse(containsSubsequence(blob, h.alice.identity.classical.publicKey.serialize()))
    }

    @Test
    fun `S4 expired sender certificate rejected, control accepted before expiry`() {
        val h = TestKit.handshake()
        val (trust, cert) = certFor(h.alice, System.currentTimeMillis() - 1000)
        assertEquals(false, validates(cert, trust.rootPub, System.currentTimeMillis()))
        val blob = seal(h.alice, h.bob.uuid, cert, "expired".toByteArray(Charsets.UTF_8))
        assertThrows(Exception::class.java) { unseal(h.bob, blob, trust.rootPub, System.currentTimeMillis()) }
        val r = unseal(h.bob, seal(h.alice, h.bob.uuid, cert, "expired2".toByteArray(Charsets.UTF_8)), trust.rootPub, System.currentTimeMillis() - 60_000)
        assertEquals("expired2", String(r.message, Charsets.UTF_8))
    }

    @Test
    fun `trust material serialises and reloads, a cert issued after reload validates under the original root`() {
        val h = TestKit.handshake()
        val t = createTrust()
        val t2 = trustFromBytes(trustToBytes(t))
        val cert = issueSenderCert(t2, h.alice.uuid, h.alice.identity.classical.publicKey.publicKey, System.currentTimeMillis() + 1000)
        assertEquals(true, validates(cert, t.rootPub, System.currentTimeMillis()))
    }

    private fun containsSubsequence(haystack: ByteArray, needle: ByteArray): Boolean {
        if (needle.isEmpty() || needle.size > haystack.size) return false
        outer@ for (i in 0..haystack.size - needle.size) {
            for (j in needle.indices) if (haystack[i + j] != needle[j]) continue@outer
            return true
        }
        return false
    }
}
