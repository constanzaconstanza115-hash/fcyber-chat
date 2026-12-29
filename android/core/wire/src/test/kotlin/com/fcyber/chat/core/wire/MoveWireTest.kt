package com.fcyber.chat.core.wire

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class MoveWireTest {
    private val a = "11111111-1111-4111-8111-111111111111"
    private val b = "22222222-2222-4222-8222-222222222222"
    private val c = "cccccccc-cccc-4ccc-8ccc-cccccccccccc"
    private fun bytes(n: Int, v: Int) = ByteArray(n) { v.toByte() }

    private fun link() = MoveWire.Link(a, bytes(33, 1), bytes(1952, 2), b, bytes(33, 3), bytes(1952, 4), 1_700_000_000_000L, bytes(64, 5), bytes(3309, 6))

    private fun payload() = MoveWire.Payload(
        oldUuid = a, oldIk = bytes(33, 1), oldPqik = bytes(1952, 2),
        alias = "Ana", lang = "es", ttlSeconds = 30, themeMode = "auto", accent = "teal",
        chain = listOf(MoveWire.encodeMoved(link())),
        contacts = listOf(MoveWire.PContact(c, "Carlos", null, "Carlos P", bytes(33, 7), bytes(1952, 8), 42L)),
        groups = listOf(
            MoveWire.PGroup(bytes(16, 9), "Familia", a, a, 3, bytes(64, 1), bytes(3309, 2), 99L,
                listOf(MoveWire.PMember(a, 1, bytes(33, 1), bytes(32, 3), "Ana"), MoveWire.PMember(c, 2, null, null, null))),
        ),
        blocked = listOf(b),
        prefs = listOf(MoveWire.PPref(c, pinned = true, muted = false, archived = true)),
    )

    @Test fun movedLinkRoundTripsAndIsUnderTheTextCap() {
        val e = MoveWire.encodeMoved(link())
        assertTrue(MoveWire.isMoved(e))
        assertTrue(e.size < 16_000, "fits a TEXT body")
        val d = MoveWire.decodeMoved(e)!!
        assertEquals(a, d.oldUuid); assertEquals(b, d.newUuid); assertEquals(1_700_000_000_000L, d.at)
        assertArrayEquals(bytes(3309, 6), d.sigPq)
    }

    @Test fun movedLinkRejectsTrailingBytesTruncationAndSameUuid() {
        val e = MoveWire.encodeMoved(link())
        assertNull(MoveWire.decodeMoved(e + byteArrayOf(0)))
        for (n in listOf(8, 20, 100, e.size - 1)) assertNull(MoveWire.decodeMoved(e.copyOf(n)))
        val same = link().let { MoveWire.Link(a, it.oldIk, it.oldPqik, a, it.newIk, it.newPqik, it.at, it.sigC, it.sigPq) }
        assertTrue(runCatching { MoveWire.encodeMoved(same) }.isFailure)
    }

    @Test fun qrRoundTripsAndRejectsJunk() {
        val q = MoveWire.Qr(b, bytes(32, 1), bytes(32, 2), bytes(16, 3), bytes(32, 4))
        val t = MoveWire.encodeQr(q)
        assertTrue(t.startsWith(MoveWire.QR_PREFIX))
        val p = MoveWire.parseQr(" $t\n")!!
        assertEquals(b, p.uuid); assertArrayEquals(bytes(32, 4), p.secret)
        assertNull(MoveWire.parseQr("https://chat.example/i/abc"))
        assertNull(MoveWire.parseQr(MoveWire.QR_PREFIX + "AAAA"))
        assertNull(MoveWire.parseQr(t + "AA"))
    }

    @Test fun chunkAndAckRoundTrip() {
        val ch = MoveWire.Chunk(bytes(16, 1), 2, 5, bytes(10_028, 7))
        val e = MoveWire.encodeChunk(ch)
        assertTrue(e.size < 16_000)
        val d = MoveWire.decodeChunk(e)!!
        assertEquals(2, d.index); assertEquals(5, d.total)
        assertNull(MoveWire.decodeChunk(e + byteArrayOf(1)))
        assertTrue(runCatching { MoveWire.encodeChunk(MoveWire.Chunk(bytes(16, 1), 5, 5, bytes(40, 0))) }.isFailure)
        val ack = MoveWire.encodeAck(MoveWire.Ack(bytes(16, 1), bytes(32, 2)))
        assertArrayEquals(bytes(32, 2), MoveWire.decodeAck(ack)!!.tag)
        assertNull(MoveWire.decodeAck(ack.copyOf(ack.size - 1)))
        // the three record types never confuse each other
        assertNull(MoveWire.decodeAck(e)); assertNull(MoveWire.decodeChunk(ack)); assertNull(MoveWire.decodeMoved(ack))
    }

    @Test fun payloadRoundTrips() {
        val d = MoveWire.decodePayload(MoveWire.encodePayload(payload()))
        assertNotNull(d); d!!
        assertEquals("Ana", d.alias); assertEquals(1, d.chain.size)
        assertEquals("Carlos", d.contacts[0].alias); assertEquals(42L, d.contacts[0].lastIat)
        assertEquals(2, d.groups[0].members.size); assertNull(d.groups[0].members[1].ik)
        assertEquals(listOf(b), d.blocked)
        assertTrue(d.prefs[0].pinned && d.prefs[0].archived && !d.prefs[0].muted)
    }

    @Test fun payloadRejectsEveryTruncationAndTrailingByte() {
        val e = MoveWire.encodePayload(payload())
        assertNull(MoveWire.decodePayload(e + byteArrayOf(0)))
        var n = 0
        while (n < e.size) { assertNull(MoveWire.decodePayload(e.copyOf(n)), "cut at $n"); n += 97 }
    }

    @Test fun payloadRejectsABadUuidInside() {
        val bad = MoveWire.encodePayload(payload()).let { String(it, Charsets.ISO_8859_1) }
            .replace(c, c.uppercase()).toByteArray(Charsets.ISO_8859_1)
        assertNull(MoveWire.decodePayload(bad))
    }
}
