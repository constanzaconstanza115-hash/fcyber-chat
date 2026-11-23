package com.fcyber.chat.core.wire

import com.fcyber.chat.core.wire.Primitives.lp
import com.fcyber.chat.core.wire.Primitives.str
import com.fcyber.chat.core.wire.Primitives.u32
import com.fcyber.chat.core.wire.Primitives.u64
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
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

    // ---- roster record (distribution) ----

    private val sigC = ByteArray(64) { (it + 1).toByte() }
    private val sigPQ = ByteArray(200) { (it + 3).toByte() }
    private fun record(
        name: String = "Team", epoch: Long = 1,
        members: List<GroupWire.Member> = listOf(GroupWire.Member(a, 1), GroupWire.Member(b, 1)),
    ) = GroupWire.encodeRosterRecord(gid, name, admin, epoch, members, sigC, sigPQ)

    @Test
    fun `roster record round-trips with every field intact`() {
        val dec = GroupWire.decodeRosterRecord(record(name = "Léa", epoch = 9))!!
        assertArrayEquals(gid, dec.groupId)
        assertEquals("Léa", dec.name)
        assertEquals(admin, dec.adminUuid)
        assertEquals(9L, dec.epoch)
        assertEquals(listOf(a, b), dec.members.map { it.uuid })
        assertArrayEquals(sigC, dec.sigC)
        assertArrayEquals(sigPQ, dec.sigPQ)
    }

    @Test
    fun `isRosterRecord tells a control body from chat text`() {
        assertTrue(GroupWire.isRosterRecord(record()))
        assertFalse(GroupWire.isRosterRecord("hola".toByteArray(Charsets.UTF_8)))
        assertFalse(GroupWire.isRosterRecord(ByteArray(0)))
    }

    @Test
    fun `decode rejects non-magic, truncation and a trailing byte`() {
        assertNull(GroupWire.decodeRosterRecord("not a record at all".toByteArray(Charsets.UTF_8)))
        val rec = record()
        assertNull(GroupWire.decodeRosterRecord(rec.copyOf(rec.size - 1)))
        assertNull(GroupWire.decodeRosterRecord(rec + byteArrayOf(0)))
    }

    @Test
    fun `decode rejects a wrong version`() {
        val rec = record()
        // version is the u32 right after the 8-byte magic; bump its low byte 1 -> 2.
        rec[GroupWire.ROSTER_RECORD_MAGIC.size + 3] = 2.toByte()
        assertNull(GroupWire.decodeRosterRecord(rec))
    }

    @Test
    fun `decode rejects more than the member limit`() {
        val many = (0..GroupWire.MAX_ROSTER_MEMBERS).map { GroupWire.Member("00000000-0000-0000-0000-%012d".format(it), 1) }
        assertNull(GroupWire.decodeRosterRecord(record(members = many)))
    }

    @Test
    fun `decode rejects unsorted members (non-canonical)`() {
        // Hand-build a record with b before a (encode would have sorted them): decode must reject it
        // because re-encoding sorts and no longer matches the bytes.
        val body = GroupWire.ROSTER_RECORD_MAGIC + u32(1) + lp(gid) + str("Team") + str(admin) + u64(1) + u32(2) +
            str(b) + u64(1) + str(a) + u64(1) + lp(sigC) + lp(sigPQ)
        assertNull(GroupWire.decodeRosterRecord(body))
    }

    @Test
    fun `leave record round-trips and its magic differs from a roster record`() {
        val enc = GroupWire.encodeLeaveRecord(gid)
        assertArrayEquals(GroupWire.LEAVE_RECORD_MAGIC + u32(1) + lp(gid), enc)
        assertArrayEquals(gid, GroupWire.decodeLeaveRecord(enc))
        assertTrue(GroupWire.isLeaveRecord(enc))
        // A leave record is not a roster record and vice versa (distinct magics, both starting 0x00).
        assertFalse(GroupWire.isRosterRecord(enc))
        assertFalse(GroupWire.isLeaveRecord(record()))
    }

    @Test
    fun `decodeLeaveRecord rejects non-magic, chat text, wrong version, a trailing byte and a bad group id`() {
        assertNull(GroupWire.decodeLeaveRecord("salir del grupo".toByteArray(Charsets.UTF_8)))
        assertNull(GroupWire.decodeLeaveRecord(ByteArray(0)))
        val enc = GroupWire.encodeLeaveRecord(gid)
        assertNull(GroupWire.decodeLeaveRecord(enc + byteArrayOf(0)))         // trailing byte
        assertNull(GroupWire.decodeLeaveRecord(enc.copyOf(enc.size - 1)))     // truncated
        assertNull(GroupWire.decodeLeaveRecord(GroupWire.LEAVE_RECORD_MAGIC + u32(2) + lp(gid)))       // wrong version
        assertNull(GroupWire.decodeLeaveRecord(GroupWire.LEAVE_RECORD_MAGIC + u32(1) + lp(ByteArray(8)))) // bad group id length
    }
}
