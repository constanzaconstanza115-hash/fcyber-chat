package com.fcyber.chat.core.wire

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/** Owner 2026-12-01: the relay's turn frame (self-hosted TURN for calls). */
class RelayWireV2TurnTest {
    @Test
    fun `turn request encodes and parses`() {
        val raw = String(RelayWireV2.encodeClientFrame(RelayWireV2.ClientFrame.Turn), Charsets.UTF_8)
        assertEquals("{\"t\":\"turn\"}", raw)
        assertEquals(RelayWireV2.ClientFrame.Turn, RelayWireV2.parseClientFrame(raw))
    }

    @Test
    fun `turn reply parses exactly what the server sends`() {
        val server = "{\"t\":\"turn\",\"urls\":\"turn:203.0.113.7:3478?transport=udp,turns:203.0.113.7:443?transport=tcp\",\"user\":\"1700021600:0011223344556677\",\"pass\":\"abc+/=\",\"ttl\":21600}"
        val f = RelayWireV2.parseServerFrame(server) as RelayWireV2.ServerFrame.Turn
        assertEquals("1700021600:0011223344556677", f.user)
        assertEquals("abc+/=", f.pass)
        assertEquals(21600L, f.ttl)
        assertEquals(2, f.urls.split(',').size)
    }

    @Test
    fun `turn reply missing a field or with zero ttl is refused`() {
        assertNull(RelayWireV2.parseServerFrame("{\"t\":\"turn\",\"urls\":\"turn:x\",\"user\":\"u\",\"ttl\":10}"))
        assertNull(RelayWireV2.parseServerFrame("{\"t\":\"turn\",\"urls\":\"turn:x\",\"user\":\"u\",\"pass\":\"p\",\"ttl\":0}"))
    }
}
