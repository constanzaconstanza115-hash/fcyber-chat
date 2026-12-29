package com.fcyber.chat.app

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class TurnPinTest {
    // 192.0.2.1 is a documentation-only address (RFC 5737); the real host is pinned by hash only.
    private val testPin = setOf(sha256Hex("192.0.2.1"))

    @Test
    fun `accepts turn and turns URLs on the pinned host`() {
        assertTrue(turnUrlAllowed("turn:192.0.2.1:3478?transport=udp", testPin))
        assertTrue(turnUrlAllowed("turn:192.0.2.1:3478?transport=tcp", testPin))
        assertTrue(turnUrlAllowed("turns:192.0.2.1:443?transport=tcp", testPin))
        assertTrue(turnUrlAllowed("turn:192.0.2.1", testPin))
    }

    @Test
    fun `refuses any other host or scheme`() {
        assertFalse(turnUrlAllowed("turn:203.0.113.9:3478?transport=udp", testPin))
        assertFalse(turnUrlAllowed("turns:evil.example:443?transport=tcp", testPin))
        assertFalse(turnUrlAllowed("turn:192.0.2.1.evil.example:3478", testPin))
        assertFalse(turnUrlAllowed("turn:1192.0.2.1:3478", testPin))
        assertFalse(turnUrlAllowed("stun:192.0.2.1:3478", testPin))
        assertFalse(turnUrlAllowed("https://192.0.2.1", testPin))
        assertFalse(turnUrlAllowed("turn:", testPin))
        assertFalse(turnUrlAllowed("turn:@192.0.2.1", testPin))
        assertFalse(turnUrlAllowed("", testPin))
    }

    @Test
    fun `the real pin is one well-formed SHA-256`() {
        assertEquals(1, ALLOWED_TURN_HOST_SHA256.size)
        assertTrue(ALLOWED_TURN_HOST_SHA256.all { it.matches(Regex("[0-9a-f]{64}")) })
        assertFalse(turnUrlAllowed("turn:192.0.2.1:3478"))
    }
}
