package com.fcyber.chat.core.crypto

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.signal.libsignal.protocol.IdentityKey
import org.signal.libsignal.protocol.fingerprint.NumericFingerprintGenerator

/** Ported from packages/protocol/test/hybrid.test.ts (H8, H9). */
class SafetyNumberTest {

    private class Party(val id: String, val classical: HybridIdentity = newHybridIdentity())

    private fun view(l: Party, r: Party, rpqOverride: ByteArray? = null): SafetyNumber =
        hybridSafetyNumber(
            PartyKeys(l.id.toByteArray(Charsets.UTF_8), l.classical.classical.publicKey, l.classical.pq.publicKey),
            PartyKeys(r.id.toByteArray(Charsets.UTF_8), r.classical.classical.publicKey, rpqOverride ?: r.classical.pq.publicKey),
        )

    @Test
    fun `H8 safety number covers the ML-DSA public key`() {
        val a = Party("alice-id")
        val b = Party("bob-id")
        val c = Party("carol-id")

        val ab = view(a, b)
        val ba = view(b, a)
        assertEquals(ab.hybrid, ba.hybrid)
        assertEquals(ab.classical, ba.classical)
        assertNotEquals(view(a, c).hybrid, ab.hybrid)

        val swappedPq = newPqIdentity().publicKey
        val swapped = view(a, b, swappedPq)
        assertEquals(swapped.classical, ab.classical)
        assertNotEquals(swapped.hybrid, ab.hybrid, "PQ key change is visible in the hybrid safety number")
        assertTrue(Regex("^\\d{5}( \\d{5}){5}$").matches(ab.hybrid))
    }

    @Test
    fun `H9 libsignal Fingerprint parameters 5200 iterations reproduce the published upstream test vector`() {
        val a = IdentityKey(hex("0506863bc66d02b40d27b8d49ca7c09e9239236f9d7d25d6fcca5ce13c7064d868"))
        val b = IdentityKey(hex("05f781b6fb32fed9ba1cf2de978d4d5da28dc34046ae814402b5c0dbd96fda907b"))
        val expected = "300354477692869396892869876765458257569162576843440918079131"
        for (version in listOf(1, 2)) {
            val gen = NumericFingerprintGenerator(5200)
            val f = gen.createFor(version, "+14152222222".toByteArray(Charsets.UTF_8), a, "+14153333333".toByteArray(Charsets.UTF_8), b)
            assertEquals(expected, f.displayableFingerprint.displayText, "version $version")
            val g = gen.createFor(version, "+14153333333".toByteArray(Charsets.UTF_8), b, "+14152222222".toByteArray(Charsets.UTF_8), a)
            assertEquals(expected, g.displayableFingerprint.displayText, "symmetric")
        }
        val other = NumericFingerprintGenerator(1024)
            .createFor(2, "+14152222222".toByteArray(Charsets.UTF_8), a, "+14153333333".toByteArray(Charsets.UTF_8), b)
            .displayableFingerprint.displayText
        assertNotEquals(expected, other, "a different iteration count gives different digits")
    }

    private fun hex(s: String): ByteArray {
        val n = s.length / 2
        val out = ByteArray(n)
        for (i in 0 until n) out[i] = ((Character.digit(s[i * 2], 16) shl 4) + Character.digit(s[i * 2 + 1], 16)).toByte()
        return out
    }
}
