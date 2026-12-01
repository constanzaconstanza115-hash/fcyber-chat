package com.fcyber.chat.core.wire

import com.fcyber.chat.core.wire.Primitives.lp
import com.fcyber.chat.core.wire.Primitives.str
import com.fcyber.chat.core.wire.Primitives.u32
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CallWireTest {
    private val cid = ByteArray(16) { (it + 1).toByte() }

    @Test
    fun `exact canonical layout`() {
        val enc = CallWire.encode(CallWire.Kind.OFFER, cid, "v=0...")
        assertArrayEquals(
            CallWire.CALL_RECORD_MAGIC + u32(1) + u32(1) + lp(cid) + str("v=0..."),
            enc,
        )
    }

    @Test
    fun `every kind round-trips with payload intact`() {
        for (k in CallWire.Kind.entries) {
            val payload = if (k == CallWire.Kind.HANGUP || k == CallWire.Kind.BUSY) "" else "sdp-or-candidate-$k"
            val dec = CallWire.decode(CallWire.encode(k, cid, payload))!!
            assertEquals(k, dec.kind)
            assertArrayEquals(cid, dec.callId)
            assertEquals(payload, dec.payload)
        }
    }

    @Test
    fun `isCallRecord tells a control body from chat text and from empty`() {
        assertTrue(CallWire.isCallRecord(CallWire.encode(CallWire.Kind.HANGUP, cid, "")))
        assertFalse(CallWire.isCallRecord("llamame".toByteArray(Charsets.UTF_8)))
        assertFalse(CallWire.isCallRecord(ByteArray(0)))
    }

    @Test
    fun `decode rejects non-magic, truncation, a trailing byte, an unknown kind and a bad call id`() {
        assertNull(CallWire.decode("not a call record".toByteArray(Charsets.UTF_8)))
        val enc = CallWire.encode(CallWire.Kind.ANSWER, cid, "x")
        assertNull(CallWire.decode(enc.copyOf(enc.size - 1)))          // truncated
        assertNull(CallWire.decode(enc + byteArrayOf(0)))              // trailing byte
        assertNull(CallWire.decode(CallWire.CALL_RECORD_MAGIC + u32(1) + u32(99) + lp(cid) + str("x")))     // unknown kind
        assertNull(CallWire.decode(CallWire.CALL_RECORD_MAGIC + u32(1) + u32(1) + lp(ByteArray(8)) + str("x"))) // bad call id
        assertNull(CallWire.decode(CallWire.CALL_RECORD_MAGIC + u32(2) + u32(1) + lp(cid) + str("x")))      // wrong version
    }

    @Test
    fun `call magic is distinct from the group roster and leave magics`() {
        assertFalse(CallWire.CALL_RECORD_MAGIC.contentEquals(GroupWire.ROSTER_RECORD_MAGIC))
        assertFalse(CallWire.CALL_RECORD_MAGIC.contentEquals(GroupWire.LEAVE_RECORD_MAGIC))
        // All three start with 0x00 so none can collide with user-typed chat text.
        assertEquals(0.toByte(), CallWire.CALL_RECORD_MAGIC[0])
    }

    @Test
    fun `media share round-trips with the sdp intact, including newlines`() {
        val share = ByteArray(CallWire.MEDIA_SHARE_LEN) { (it * 7).toByte() }
        val sdp = "v=0\r\no=- 1 2 IN IP4 127.0.0.1\r\na=x:y\n"
        val (s, d) = CallWire.unpackSdpWithShare(CallWire.packSdpWithShare(share, sdp))!!
        assertArrayEquals(share, s)
        assertEquals(sdp, d)
    }

    @Test
    fun `media share rejects old-version payloads, wrong length and non-canonical base64`() {
        assertNull(CallWire.unpackSdpWithShare("v=0\r\no=- 1 2 IN IP4 127.0.0.1\r\n")) // pre-v69 bare SDP
        assertNull(CallWire.unpackSdpWithShare("FCK1:AAAA\nv=0")) // 3-byte share
        assertNull(CallWire.unpackSdpWithShare("FCK1:" + "A".repeat(44))) // no newline
        assertNull(CallWire.unpackSdpWithShare("FCK1:!!notbase64!!\nv=0"))
        val good = java.util.Base64.getEncoder().encodeToString(ByteArray(32))
        assertNull(CallWire.unpackSdpWithShare("FCK1:" + good.dropLast(1) + "\nv=0")) // unpadded
    }
}
