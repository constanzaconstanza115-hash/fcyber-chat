package com.fcyber.chat.core.wire

import org.junit.jupiter.api.Assertions.assertArrayEquals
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

    @Test
    fun v2CarriesTheInvitePass() {
        val pass = ByteArray(32) { it.toByte() }
        val body = IntroWire.encode("Ana", pass)
        val d = IntroWire.decodeIntro(body)!!
        assertEquals("Ana", d.alias)
        assertArrayEquals(pass, d.invite)
        assertEquals("Ana", IntroWire.decode(body))
    }

    @Test
    fun v2AllowsEmptyAliasSoThePassStillArrives() {
        val d = IntroWire.decodeIntro(IntroWire.encode("", ByteArray(32)))!!
        assertEquals("", d.alias)
        assertEquals(32, d.invite!!.size)
    }

    @Test
    fun v1HasNoPass() {
        assertNull(IntroWire.decodeIntro(IntroWire.encode("Ana"))!!.invite)
    }

    @Test
    fun v2WrongPassLengthRejected() {
        val good = IntroWire.encode("x", ByteArray(32))
        // rewrite the pass length prefix (last 32 bytes are the pass, the 4 before are its length) to 31
        val bad = good.copyOf()
        bad[bad.size - 33] = 31
        assertNull(IntroWire.decodeIntro(bad))
        assertNull(IntroWire.decodeIntro(good + byteArrayOf(1)))
    }
}
