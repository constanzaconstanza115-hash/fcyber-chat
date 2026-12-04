package com.fcyber.chat.core.wire

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/** Owner 2026-12-02: receipts, reactions, files and videos on the inner frame. */
class NewKindsTest {
    private fun meta(kind: InnerWire.Meta.Kind, tl: Int) = InnerWire.Meta(
        mid = ByteArray(16) { 7 }, kind = kind, lang = InnerWire.Lang.ES, sent = 1, qmid = null, tl = tl, ql = 0,
    )

    private fun roundTrip(kind: InnerWire.Meta.Kind, body: ByteArray): InnerWire.Decoded? =
        InnerWire.decodeInner(InnerWire.encodeInner(meta(kind, body.size), body, null))

    @Test
    fun `receipt, reaction, file and video round-trip`() {
        val rcpt = ByteArray(32) { it.toByte() }
        assertEquals(InnerWire.Meta.Kind.RECEIPT, roundTrip(InnerWire.Meta.Kind.RECEIPT, rcpt)!!.meta.kind)
        assertEquals(InnerWire.Meta.Kind.SEEN, roundTrip(InnerWire.Meta.Kind.SEEN, rcpt)!!.meta.kind)
        assertNull(roundTrip(InnerWire.Meta.Kind.SEEN, ByteArray(17)))
        val react = ByteArray(16) { 1 } + "👍".toByteArray()
        assertArrayEquals(react, roundTrip(InnerWire.Meta.Kind.REACTION, react)!!.text)
        val file = FileWire.encode("informe.pdf", "application/pdf", ByteArray(1000) { 3 })
        val back = FileWire.decode(roundTrip(InnerWire.Meta.Kind.FILE, file)!!.text)!!
        assertEquals("informe.pdf", back.name); assertEquals("application/pdf", back.mime); assertEquals(1000, back.bytes.size)
        assertNotNull(roundTrip(InnerWire.Meta.Kind.VIDEO, ByteArray(5000)))
    }

    @Test
    fun `malformed receipts and reactions are rejected`() {
        assertNull(roundTrip(InnerWire.Meta.Kind.RECEIPT, ByteArray(15)))
        assertNull(roundTrip(InnerWire.Meta.Kind.RECEIPT, ByteArray(0)))
        assertNull(roundTrip(InnerWire.Meta.Kind.RECEIPT, ByteArray(16 * 33)))
        assertNull(roundTrip(InnerWire.Meta.Kind.REACTION, ByteArray(10)))
        assertNull(roundTrip(InnerWire.Meta.Kind.VIDEO, ByteArray(InnerWire.MAX_VIDEO_BYTES + 1)))
    }

    @Test
    fun `file body is strict and names are made safe`() {
        val good = FileWire.encode("a.txt", "text/plain", byteArrayOf(1, 2))
        assertNull(FileWire.decode(good + byteArrayOf(0)))
        assertNull(FileWire.decode(good.copyOf(good.size - 1)))
        assertEquals("_etc_passwd", FileWire.safeName("../etc/passwd").let { FileWire.safeName("/etc/passwd") })
        assertEquals("archivo", FileWire.safeName("..."))
    }
}
