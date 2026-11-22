package com.fcyber.chat.core.wire

import com.fcyber.chat.core.wire.VectorLoader.hexToBytes
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.TestFactory

class InnerWireTest {

    @TestFactory
    fun validEncodeAndDecode(): List<DynamicTest> {
        val v = VectorLoader.load("inner.json")
        return v.getAsJsonArray("valid").map { e ->
            val o = e.asJsonObject
            val name = o.get("name").asString
            val m = o.getAsJsonObject("meta")
            DynamicTest.dynamicTest(name) {
                val meta = InnerWire.Meta(
                    mid = Primitives.fromB64u(m.get("mid").asString, 16)!!,
                    kind = when (m.get("kind").asString) {
                        "text" -> InnerWire.Meta.Kind.TEXT
                        "image" -> InnerWire.Meta.Kind.IMAGE
                        "voice" -> InnerWire.Meta.Kind.VOICE
                        else -> InnerWire.Meta.Kind.WIPE
                    },
                    lang = if (m.get("lang").asString == "en") InnerWire.Lang.EN else InnerWire.Lang.ES,
                    sent = m.get("sent").asLong,
                    qmid = if (m.get("qmid").isJsonNull) null else Primitives.fromB64u(m.get("qmid").asString, 16),
                    tl = m.get("tl").asInt, ql = m.get("ql").asInt,
                    group = if (m.has("gid")) InnerWire.GroupRef(Primitives.fromB64u(m.get("gid").asString, 16)!!, m.get("gep").asLong) else null,
                )
                val text = if (o.get("text_hex").isJsonNull) ByteArray(0) else hexToBytes(o.get("text_hex").asString)
                val quote = if (o.get("quote_hex").isJsonNull) null else hexToBytes(o.get("quote_hex").asString)
                val expectedInner = hexToBytes(o.get("inner_hex").asString)

                val encoded = InnerWire.encodeInner(meta, text, quote)
                assertArrayEquals(expectedInner, encoded, "encodeInner")

                val decoded = InnerWire.decodeInner(expectedInner)
                assertNotNull(decoded, "decodeInner of a valid vector must succeed")
                assertArrayEquals(text, decoded!!.text)
                assertArrayEquals(quote, decoded.quote)
                assertArrayEquals(meta.mid, decoded.meta.mid)
                assertEquals(meta.kind, decoded.meta.kind)
                assertEquals(meta.lang, decoded.meta.lang)
                assertEquals(meta.group?.epoch, decoded.meta.group?.epoch)
                assertArrayEquals(meta.group?.id, decoded.meta.group?.id)
            }
        }
    }

    @TestFactory
    fun invalid(): List<DynamicTest> {
        val v = VectorLoader.load("inner.json")
        return v.getAsJsonArray("invalid").map { e ->
            val o = e.asJsonObject
            val name = o.get("name").asString
            val innerHex = o.get("inner_hex").asString
            DynamicTest.dynamicTest("reject: $name") {
                assertNull(InnerWire.decodeInner(hexToBytes(innerHex)))
            }
        }
    }

    @TestFactory
    fun padding(): List<DynamicTest> {
        val v = VectorLoader.load("inner.json")
        return v.getAsJsonArray("padding").map { e ->
            val o = e.asJsonObject
            val plain = hexToBytes(o.get("plain_hex").asString)
            val expectedPadded = hexToBytes(o.get("padded_hex").asString)
            DynamicTest.dynamicTest("pad len=${o.get("plain_len").asInt}") {
                val padded = InnerWire.pad(plain)
                assertArrayEquals(expectedPadded, padded)
                assertEquals(o.get("padded_len").asInt, padded.size)
                assertArrayEquals(plain, InnerWire.unpad(padded))
            }
        }
    }

    @TestFactory
    fun unpadInvalid(): List<DynamicTest> {
        val v = VectorLoader.load("inner.json")
        return v.getAsJsonArray("unpad_invalid").map { e ->
            val o = e.asJsonObject
            val name = o.get("name").asString
            val padded = hexToBytes(o.get("padded_hex").asString)
            DynamicTest.dynamicTest("unpad reject: $name") {
                assertThrows(InnerWire.BadPaddingException::class.java) { InnerWire.unpad(padded) }
            }
        }
    }

    // Plan A3 acceptance: padding edge cases at lengths 0, 159, 160, 161 (spec W10: a plain length
    // of 159 still fits in one block; 160 gains a whole extra block).
    @TestFactory
    fun paddingEdgeCases(): List<DynamicTest> = listOf(0, 159, 160, 161).map { len ->
        DynamicTest.dynamicTest("plain length $len") {
            val plain = ByteArray(len) { (it % 251).toByte() }
            val padded = InnerWire.pad(plain)
            val expectedBlocks = ((len + 1 + InnerWire.PAD_BLOCK - 1) / InnerWire.PAD_BLOCK)
            assertEquals(expectedBlocks * InnerWire.PAD_BLOCK, padded.size)
            assertArrayEquals(plain, InnerWire.unpad(padded))
        }
    }
}
