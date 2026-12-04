package com.fcyber.chat.core.wire

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/** Owner 2026-12-02: the app's version code rides the auth frame (relay MIN_CLIENT_VERSION). */
class AuthVersionTest {
    private val ik = ByteArray(33) { 5 }
    private val sig = ByteArray(64) { 6 }
    private val uuid = "00000000-0000-0000-0000-000000000001"
    private fun text(f: RelayWireV2.ClientFrame) = String(RelayWireV2.encodeClientFrame(f), Charsets.UTF_8)

    @Test
    fun `cv round-trips and is optional`() {
        val withCv = RelayWireV2.parseClientFrame(text(RelayWireV2.ClientFrame.Auth(ik, uuid, sig, cv = 86))) as RelayWireV2.ClientFrame.Auth
        assertEquals(86L, withCv.cv)
        val without = RelayWireV2.parseClientFrame(text(RelayWireV2.ClientFrame.Auth(ik, uuid, sig))) as RelayWireV2.ClientFrame.Auth
        assertNull(without.cv)
    }

    @Test
    fun `a negative or non-numeric cv is rejected`() {
        val base = text(RelayWireV2.ClientFrame.Auth(ik, uuid, sig)).dropLast(1)
        assertNull(RelayWireV2.parseClientFrame("$base,\"cv\":-1}"))
        assertNull(RelayWireV2.parseClientFrame("$base,\"cv\":\"86\"}"))
    }
}
