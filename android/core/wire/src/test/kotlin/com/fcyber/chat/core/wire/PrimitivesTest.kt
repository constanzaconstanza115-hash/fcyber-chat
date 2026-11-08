package com.fcyber.chat.core.wire

import com.fcyber.chat.core.wire.VectorLoader.hexToBytes
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory
import kotlin.random.Random

class PrimitivesTest {

    @TestFactory
    fun b64uValid(): List<DynamicTest> {
        val v = VectorLoader.load("primitives.json")
        return v.getAsJsonArray("b64u_valid").map { e ->
            val o = e.asJsonObject
            val bytes = hexToBytes(o.get("bytes_hex").asString)
            val text = o.get("text").asString
            DynamicTest.dynamicTest("b64u $text") {
                assertEquals(text, Primitives.b64u(bytes))
                assertArrayEquals(bytes, Primitives.fromB64u(text))
            }
        }
    }

    @TestFactory
    fun b64uInvalid(): List<DynamicTest> {
        val v = VectorLoader.load("primitives.json")
        return v.getAsJsonArray("b64u_invalid").map { e ->
            val o = e.asJsonObject
            val text = o.get("text").asString
            DynamicTest.dynamicTest("reject ${o.get("why").asString}: $text") {
                assertNull(Primitives.fromB64u(text))
            }
        }
    }

    @TestFactory
    fun b64uLengthChecks(): List<DynamicTest> {
        val v = VectorLoader.load("primitives.json")
        return v.getAsJsonArray("b64u_length_checks").map { e ->
            val o = e.asJsonObject
            val text = o.get("text").asString
            val len = o.get("len").asInt
            val ok = o.get("ok").asBoolean
            DynamicTest.dynamicTest("len=$len ok=$ok text=$text") {
                val r = Primitives.fromB64u(text, len)
                if (ok) assertNotNull(r) else assertNull(r)
            }
        }
    }

    @Test
    fun u32RoundTrip() {
        for (n in listOf(0L, 1L, 255L, 256L, 0xFFFFFFFFL)) {
            val b = Primitives.u32(n)
            assertEquals(4, b.size)
            val back = ((b[0].toLong() and 0xFF) shl 24) or ((b[1].toLong() and 0xFF) shl 16) or
                ((b[2].toLong() and 0xFF) shl 8) or (b[3].toLong() and 0xFF)
            assertEquals(n, back)
        }
    }

    @Test
    fun u32RejectsOutOfRange() {
        org.junit.jupiter.api.assertThrows<IllegalArgumentException> { Primitives.u32(0x100000000L) }
        org.junit.jupiter.api.assertThrows<IllegalArgumentException> { Primitives.u32(-1L) }
    }

    @Test
    fun lpAndStr() {
        val b = byteArrayOf(1, 2, 3)
        val lp = Primitives.lp(b)
        assertEquals(7, lp.size) // 4-byte length + 3 bytes
        assertArrayEquals(Primitives.u32(3), lp.copyOfRange(0, 4))
        val s = Primitives.str("hi")
        assertArrayEquals(Primitives.u32(2) + "hi".toByteArray(Charsets.UTF_8), s)
    }

    @Test
    fun encodeDecodeRoundTrip10k() {
        val rnd = Random(42)
        repeat(10_000) {
            val len = rnd.nextInt(0, 300)
            val bytes = ByteArray(len) { rnd.nextInt(0, 256).toByte() }
            val text = Primitives.b64u(bytes)
            assertArrayEquals(bytes, Primitives.fromB64u(text), "round trip failed for len=$len")
        }
    }

    @Test
    fun uuidValidation() {
        assert(Primitives.isValidUuid("8de18ee0-7e05-ad8e-fe37-56192aaabcc6"))
        assert(!Primitives.isValidUuid("8DE18EE0-7e05-ad8e-fe37-56192aaabcc6")) // upper case rejected
        assert(!Primitives.isValidUuid("not-a-uuid"))
    }

    @Test
    fun aliasValidation() {
        assert(Primitives.isValidAlias("bob"))
        assert(!Primitives.isValidAlias("")) // too short
        assert(!Primitives.isValidAlias("a".repeat(33))) // too long
        assert(!Primitives.isValidAlias(" bob ")) // trim() must not change it
        assert(!Primitives.isValidAlias("bob\u0000")) // control character
        assert(!Primitives.isValidAlias("bob ")) // line separator
    }
}
