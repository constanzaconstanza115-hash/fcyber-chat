package com.fcyber.chat.core.wire

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class IntroWireTest {
    @Test
    fun roundTrip() {
        val body = IntroWire.encode("Fernando")
        assertTrue(IntroWire.isIntroRecord(body))
        assertEquals("Fernando", IntroWire.decode(body))
    }

    @Test
    fun unicodeAndEmptyAlias() {
        assertEquals("José 👍 Niño", IntroWire.decode(IntroWire.encode("José 👍 Niño")))
        assertEquals("", IntroWire.decode(IntroWire.encode("")))
    }

    @Test
    fun plainTextIsNotAnIntro() {
        val hi = "hola".toByteArray(Charsets.UTF_8)
        assertFalse(IntroWire.isIntroRecord(hi))
        assertNull(IntroWire.decode(hi))
    }

    @Test
    fun trailingBytesRejected() {
        val body = IntroWire.encode("x") + byteArrayOf(9)
        assertNull(IntroWire.decode(body))
    }

    @Test
    fun oversizeRejected() {
        // A record claiming a huge alias (past the decoder cap) is refused, never allocated.
        val huge = ByteArray(IntroWire.MAX_INTRO_RECORD_BYTES + 1)
        IntroWire.INTRO_RECORD_MAGIC.copyInto(huge)
        assertNull(IntroWire.decode(huge))
    }

    @Test
    fun magicStartsWithZeroByte() {
        // Must start with 0x00 so it can never collide with the first byte of real user text.
        assertEquals(0.toByte(), IntroWire.INTRO_RECORD_MAGIC[0])
    }
}
