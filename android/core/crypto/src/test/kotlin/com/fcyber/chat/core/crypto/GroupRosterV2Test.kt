package com.fcyber.chat.core.crypto

import com.fcyber.chat.core.wire.GroupWire
import com.fcyber.chat.core.wire.Primitives.sha256
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Group roster v2 (owner 2026-12-02): every member's identity key, ML-DSA key hash and chosen name
 * are under the admin's signature, so members who are not each other's contacts can reach each other.
 */
class GroupRosterV2Test {
    private val gid = ByteArray(16) { (it + 1).toByte() }
    private val admin = newHybridIdentity()
    private val adminUuid = "00000000-0000-0000-0000-0000000000aa"
    private val ana = newHybridIdentity()
    private val luis = newHybridIdentity()

    private fun keyed(uuid: String, id: HybridIdentity, alias: String) =
        GroupWire.Member(uuid, 1, id.classical.publicKey.serialize(), sha256(id.pq.publicKey), alias)

    private val members = listOf(
        keyed(adminUuid, admin, "Fernando"),
        keyed("00000000-0000-0000-0000-000000000001", ana, "Ana"),
        keyed("00000000-0000-0000-0000-000000000002", luis, "Luis Pérez"),
    )

    private fun aik() = admin.classical.publicKey.serialize()

    @Test
    fun `v2 roster signs, verifies and round-trips with keys and names`() {
        val sig = signRoster(admin, gid, "Equipo", adminUuid, 3, members)
        assertTrue(verifyRoster(sig, aik(), admin.pq.publicKey, gid, "Equipo", adminUuid, 3, members.reversed()))
        val rec = GroupWire.encodeRosterRecord(gid, "Equipo", adminUuid, 3, members, sig.sigC, sig.sigPQ)
        val back = GroupWire.decodeRosterRecord(rec)
        assertNotNull(back)
        val luisBack = back!!.members.first { it.uuid.endsWith("002") }
        assertEquals("Luis Pérez", luisBack.alias)
        assertArrayEquals(luis.classical.publicKey.serialize(), luisBack.ik)
        assertArrayEquals(sha256(luis.pq.publicKey), luisBack.pqikHash)
        assertTrue(verifyRoster(RosterSignature(back.sigC, back.sigPQ), aik(), admin.pq.publicKey, gid, back.name, back.adminUuid, back.epoch, back.members))
        assertTrue(rec.size <= GroupWire.MAX_ROSTER_RECORD_BYTES)
    }

    @Test
    fun `swapping one member's key or name breaks the admin signature`() {
        val sig = signRoster(admin, gid, "Equipo", adminUuid, 3, members)
        val swappedKey = members.map { if (it.alias == "Ana") keyed(it.uuid, luis, "Ana") else it }
        assertFalse(verifyRoster(sig, aik(), admin.pq.publicKey, gid, "Equipo", adminUuid, 3, swappedKey))
        val renamed = members.map { if (it.alias == "Ana") keyed(it.uuid, ana, "Ana2") else it }
        assertFalse(verifyRoster(sig, aik(), admin.pq.publicKey, gid, "Equipo", adminUuid, 3, renamed))
        // A v1 (keyless) list with the same uuids is a different signed message too.
        val v1 = members.map { GroupWire.Member(it.uuid, it.joinedEpoch) }
        assertFalse(verifyRoster(sig, aik(), admin.pq.publicKey, gid, "Equipo", adminUuid, 3, v1))
    }

    @Test
    fun `a half-keyed roster is refused`() {
        val mixed = listOf(members[0], GroupWire.Member("00000000-0000-0000-0000-000000000001", 1))
        assertThrows(IllegalArgumentException::class.java) { GroupWire.rosterSignedBytes(gid, "x", adminUuid, 1, mixed) }
    }

    @Test
    fun `a full 50-member v2 record with long names fits the text limit`() {
        val many = (0 until GroupWire.MAX_ROSTER_MEMBERS).map { i ->
            GroupWire.Member("00000000-0000-0000-0000-%012d".format(i), 1, ana.classical.publicKey.serialize(), sha256(ana.pq.publicKey), "ñ".repeat(32))
        }
        val sig = signRoster(admin, gid, "Grupo grande", adminUuid, 1, many)
        val rec = GroupWire.encodeRosterRecord(gid, "Grupo grande", adminUuid, 1, many, sig.sigC, sig.sigPQ)
        assertTrue(rec.size <= GroupWire.MAX_ROSTER_RECORD_BYTES, "size ${rec.size}")
        assertNotNull(GroupWire.decodeRosterRecord(rec))
    }

    @Test
    fun `a tampered byte in a v2 record is rejected or fails verification`() {
        val sig = signRoster(admin, gid, "Equipo", adminUuid, 3, members)
        val rec = GroupWire.encodeRosterRecord(gid, "Equipo", adminUuid, 3, members, sig.sigC, sig.sigPQ)
        val bad = rec.copyOf().also { it[rec.size / 2] = (it[rec.size / 2].toInt() xor 1).toByte() }
        val back = GroupWire.decodeRosterRecord(bad)
        if (back != null) {
            assertFalse(verifyRoster(RosterSignature(back.sigC, back.sigPQ), aik(), admin.pq.publicKey, gid, back.name, back.adminUuid, back.epoch, back.members))
        } else {
            assertNull(back)
        }
    }
}
