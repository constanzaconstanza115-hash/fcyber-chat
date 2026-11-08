package com.fcyber.chat.core.wire

import com.fcyber.chat.core.wire.VectorLoader.hexToBytes
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory

class RelayWireTest {

    @Test
    fun limitsMatchTheVectorFile() {
        val v = VectorLoader.load("relay_v1.json")
        val limits = v.getAsJsonObject("limits")
        assertEquals(limits.get("max_frame_chars").asInt, RelayWire.MAX_FRAME_CHARS)
        assertEquals(limits.get("max_body_bytes").asInt, RelayWire.MAX_BODY_BYTES)
        assertEquals(limits.get("max_bundle_bytes").asInt, RelayWire.MAX_BUNDLE_BYTES)
    }

    @Test
    fun clientFramesRoundTrip() {
        val v = VectorLoader.load("relay_v1.json")
        val secret = hexToBytes(v.get("secret_hex").asString)
        val inbox = hexToBytes(v.get("inbox_id_hex").asString)
        val mid = hexToBytes(v.get("mid_hex").asString)
        val bundle = "fake-bundle-bytes".toByteArray()
        val body = "fake-sealed-body".toByteArray()

        fun roundTrip(f: RelayWire.ClientFrame): RelayWire.ClientFrame {
            val encoded = RelayWire.encodeClientFrame(f)
            return RelayWire.parseClientFrame(encoded.toString(Charsets.UTF_8)) ?: error("round trip failed for $f")
        }
        // ByteArray fields break data-class equals() (reference, not content) -- compare by hand.
        (roundTrip(RelayWire.ClientFrame.Listen(secret)) as RelayWire.ClientFrame.Listen).let {
            assertArrayEquals(secret, it.secret)
        }
        (roundTrip(RelayWire.ClientFrame.PutBundle(secret, bundle)) as RelayWire.ClientFrame.PutBundle).let {
            assertArrayEquals(secret, it.secret); assertArrayEquals(bundle, it.bundle)
        }
        (roundTrip(RelayWire.ClientFrame.GetBundle(inbox)) as RelayWire.ClientFrame.GetBundle).let {
            assertArrayEquals(inbox, it.inbox)
        }
        (roundTrip(RelayWire.ClientFrame.Send(inbox, mid, body)) as RelayWire.ClientFrame.Send).let {
            assertArrayEquals(inbox, it.to); assertArrayEquals(mid, it.mid); assertArrayEquals(body, it.body)
        }
        (roundTrip(RelayWire.ClientFrame.Ack(mid)) as RelayWire.ClientFrame.Ack).let {
            assertArrayEquals(mid, it.mid)
        }
    }

    @Test
    fun serverFramesRoundTrip() {
        val v = VectorLoader.load("relay_v1.json")
        val inbox = hexToBytes(v.get("inbox_id_hex").asString)
        val mid = hexToBytes(v.get("mid_hex").asString)
        val bundle = "fake-bundle-bytes".toByteArray()
        val body = "fake-sealed-body".toByteArray()

        fun roundTrip(f: RelayWire.ServerFrame): RelayWire.ServerFrame {
            val encoded = RelayWire.encodeServerFrame(f)
            return RelayWire.parseServerFrame(encoded.toString(Charsets.UTF_8)) ?: error("round trip failed for $f")
        }
        assertEquals(RelayWire.ServerFrame.Ok("listen"), roundTrip(RelayWire.ServerFrame.Ok("listen")))
        assertEquals(RelayWire.ServerFrame.Error("bad_message"), roundTrip(RelayWire.ServerFrame.Error("bad_message")))
        (roundTrip(RelayWire.ServerFrame.Bundle(inbox, bundle)) as RelayWire.ServerFrame.Bundle).let {
            assertArrayEquals(inbox, it.inbox); assertArrayEquals(bundle, it.bundle)
        }
        (roundTrip(RelayWire.ServerFrame.Deliver(mid, body, 0)) as RelayWire.ServerFrame.Deliver).let {
            assertArrayEquals(mid, it.mid); assertArrayEquals(body, it.body); assertEquals(0L, it.ageMin)
        }
    }

    @TestFactory
    fun errorReasonsAreJustStrings(): List<DynamicTest> {
        val v = VectorLoader.load("relay_v1.json")
        val reasons = v.getAsJsonObject("server_frames").getAsJsonArray("error_reasons")
        return reasons.map { r ->
            val reason = r.asString
            DynamicTest.dynamicTest("error reason: $reason") {
                val decoded = RelayWire.parseServerFrame("""{"t":"error","reason":"$reason"}""")
                assertEquals(RelayWire.ServerFrame.Error(reason), decoded)
            }
        }
    }

    @TestFactory
    fun invalidFramesRejected(): List<DynamicTest> {
        val v = VectorLoader.load("relay_v1.json")
        return v.getAsJsonArray("invalid_frames").mapIndexed { i, e ->
            val text = e.asString
            DynamicTest.dynamicTest("invalid frame #$i: $text") {
                assertNull(RelayWire.parseClientFrame(text))
                assertNull(RelayWire.parseServerFrame(text))
            }
        }
    }

    @Test
    fun oversizeFrameRejected() {
        val huge = "{\"t\":\"ack\",\"mid\":\"" + "A".repeat(RelayWire.MAX_FRAME_CHARS) + "\"}"
        assertNull(RelayWire.parseClientFrame(huge))
    }

    @Test
    fun unknownFrameTypeRejected() {
        assertNull(RelayWire.parseClientFrame("""{"t":"nope"}"""))
        assertNotNull(RelayWire.parseClientFrame("""{"t":"ack","mid":"${Primitives.b64u(ByteArray(16))}"}"""))
    }
}
