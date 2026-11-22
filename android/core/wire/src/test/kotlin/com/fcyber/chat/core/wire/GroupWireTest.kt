package com.fcyber.chat.core.wire

import com.fcyber.chat.core.wire.Primitives.lp
import com.fcyber.chat.core.wire.Primitives.str
import com.fcyber.chat.core.wire.Primitives.u32
import com.fcyber.chat.core.wire.Primitives.u64
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class GroupWireTest {
    private val gid = ByteArray(16) { it.toByte() }
    private val a = "00000000-0000-0000-0000-000000000001"
    private val b = "00000000-0000-0000-0000-000000000002"
    private val admin = "00000000-0000-0000-0000-0000000000aa"

    @Test
    fun `member order does not change the signed bytes`() {
        val one = GroupWire.rosterSignedBytes(gid, "Team", admin, 1, listOf(GroupWire.Member(a, 1), GroupWire.Member(b, 1)))
        val two = GroupWire.rosterSignedBytes(gid, "Team", admin, 1, listOf(GroupWire.Member(b, 1), GroupWire.Member(a, 1)))
        assertArrayEquals(one, two)
    }

    @Test
    fun `exact canonical layout, members sorted by uuid`() {
        val bytes = GroupWire.rosterSignedBytes(gid, "Team", admin, 7, listOf(GroupWire.Member(b, 5), GroupWire.Member(a, 3)))
        val expected = str(GroupWire.ROSTER_DOMAIN) + lp(gid) + str("Team") + str(admin) + u64(7) + u32(2) +
            str(a) + u64(3) + str(b) + u64(5)
        assertArrayEquals(expected, bytes)
    }

    @Test
    fun `duplicate member is rejected`() {
        assertThrows(IllegalArgumentException::class.java) {
            GroupWire.rosterSignedBytes(gid, "Team", admin, 1, listOf(GroupWire.Member(a, 1), GroupWire.Member(a, 2)))
        }
    }

    @Test
    fun `bad group id length is rejected`() {
        assertThrows(IllegalArgumentException::class.java) {
            GroupWire.rosterSignedBytes(ByteArray(15), "Team", admin, 1, emptyList())
        }
    }

    @Test
    fun `any field change changes the bytes`() {
        val base = GroupWire.rosterSignedBytes(gid, "Team", admin, 1, listOf(GroupWire.Member(a, 1)))
        assertFalse(base.contentEquals(GroupWire.rosterSignedBytes(gid, "TeaM", admin, 1, listOf(GroupWire.Member(a, 1)))))
        assertFalse(base.contentEquals(GroupWire.rosterSignedBytes(gid, "Team", admin, 2, listOf(GroupWire.Member(a, 1)))))
        assertFalse(base.contentEquals(GroupWire.rosterSignedBytes(gid, "Team", admin, 1, listOf(GroupWire.Member(a, 2)))))
        assertFalse(base.contentEquals(GroupWire.rosterSignedBytes(gid, "Team", admin, 1, listOf(GroupWire.Member(a, 1), GroupWire.Member(b, 1)))))
    }
}
