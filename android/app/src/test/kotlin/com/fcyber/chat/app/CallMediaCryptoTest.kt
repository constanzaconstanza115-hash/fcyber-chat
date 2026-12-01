package com.fcyber.chat.app

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class CallMediaCryptoTest {
    private val a = ByteArray(32) { it.toByte() }
    private val b = ByteArray(32) { (it + 32).toByte() }
    private val cid = ByteArray(16) { 0xAB.toByte() }

    private fun hex(x: ByteArray) = x.joinToString("") { "%02x".format(it) }

    @Test
    fun `matches an independently computed HKDF-SHA256 vector`() {
        // Computed with Python's hmac/hashlib (RFC 5869 extract+expand, 1 block).
        assertEquals(
            "e1d3340f647a6a825a0dcde2e14398c858fa0ee19461c94a13788a503e81926e",
            hex(CallMediaCrypto.deriveKey(a, b, cid)),
        )
    }

    @Test
    fun `order of shares and the call id both change the key, inputs are not modified`() {
        val k = CallMediaCrypto.deriveKey(a, b, cid)
        assertFalse(k.contentEquals(CallMediaCrypto.deriveKey(b, a, cid)))
        assertFalse(k.contentEquals(CallMediaCrypto.deriveKey(a, b, ByteArray(16))))
        assertEquals(0.toByte(), a[0]); assertEquals(32.toByte(), b[0])
    }

    @Test
    fun `rejects bad shares`() {
        assertThrows<IllegalArgumentException> { CallMediaCrypto.deriveKey(ByteArray(31), b, cid) }
        assertThrows<IllegalArgumentException> { CallMediaCrypto.deriveKey(a, a.copyOf(), cid) }
    }
}
