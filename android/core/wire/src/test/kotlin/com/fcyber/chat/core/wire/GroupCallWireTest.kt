package com.fcyber.chat.core.wire

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class GroupCallWireTest {
    private val cid = ByteArray(16) { 1 }
    private val gid = ByteArray(16) { 2 }

    @Test
    fun `round-trips every kind and is distinct from 1-1 call records`() {
        for (k in GroupCallWire.Kind.entries) {
            val b = GroupCallWire.encode(k, cid, gid, "x\ny")
            val s = GroupCallWire.decode(b)!!
            assertEquals(k, s.kind); assertArrayEquals(gid, s.groupId); assertEquals("x\ny", s.payload)
            assertFalse(CallWire.isCallRecord(b))
        }
    }

    @Test
    fun `malformed records are rejected`() {
        val b = GroupCallWire.encode(GroupCallWire.Kind.JOIN, cid, gid, "")
        assertNull(GroupCallWire.decode(b + byteArrayOf(0)))
        assertNull(GroupCallWire.decode(b.copyOf(b.size - 1)))
        val bad = b.copyOf().also { it[it.size - 21] = 0 } // corrupt a length
        assertNull(GroupCallWire.decode(bad))
    }
}
