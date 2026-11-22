package com.fcyber.chat.core.crypto

import com.fcyber.chat.core.wire.GroupWire
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Group-admin roster signature (PRODUCTION_PLAN.md B.7). Mirrors HybridSignTest's rigor:
 * verifies, is order-independent, and rejects every changed field / wrong key / flipped byte. */
class GroupRosterTest {
    private val gid = ByteArray(16) { (it + 1).toByte() }
    private val admin = newHybridIdentity()
    private val adminUuid = "00000000-0000-0000-0000-0000000000aa"
    private val members = listOf(
        GroupWire.Member("00000000-0000-0000-0000-000000000001", 1),
        GroupWire.Member("00000000-0000-0000-0000-000000000002", 1),
    )

    private fun ik() = admin.classical.publicKey.serialize()
    private fun pqik() = admin.pq.publicKey

    @Test
    fun `admin signature verifies, and is order-independent`() {
        val sig = signRoster(admin, gid, "Team", adminUuid, 1, members)
        assertTrue(verifyRoster(sig, ik(), pqik(), gid, "Team", adminUuid, 1, members))
        assertTrue(verifyRoster(sig, ik(), pqik(), gid, "Team", adminUuid, 1, members.reversed()))
    }

    @Test
    fun `any changed field fails`() {
        val sig = signRoster(admin, gid, "Team", adminUuid, 1, members)
        assertFalse(verifyRoster(sig, ik(), pqik(), gid, "TeaM", adminUuid, 1, members))
        assertFalse(verifyRoster(sig, ik(), pqik(), gid, "Team", adminUuid, 2, members))
        assertFalse(verifyRoster(sig, ik(), pqik(), gid, "Team", adminUuid, 1, members.dropLast(1)))
        val extra = members + GroupWire.Member("00000000-0000-0000-0000-000000000003", 1)
        assertFalse(verifyRoster(sig, ik(), pqik(), gid, "Team", adminUuid, 1, extra))
    }

    @Test
    fun `a different admin key fails`() {
        val sig = signRoster(admin, gid, "Team", adminUuid, 1, members)
        val other = newHybridIdentity()
        assertFalse(verifyRoster(sig, other.classical.publicKey.serialize(), other.pq.publicKey, gid, "Team", adminUuid, 1, members))
    }

    @Test
    fun `flipping a byte of either signature fails`() {
        val sig = signRoster(admin, gid, "Team", adminUuid, 1, members)
        val badC = RosterSignature(sig.sigC.copyOf().also { it[0] = (it[0].toInt() xor 1).toByte() }, sig.sigPQ)
        val badPq = RosterSignature(sig.sigC, sig.sigPQ.copyOf().also { it[0] = (it[0].toInt() xor 1).toByte() })
        assertFalse(verifyRoster(badC, ik(), pqik(), gid, "Team", adminUuid, 1, members))
        assertFalse(verifyRoster(badPq, ik(), pqik(), gid, "Team", adminUuid, 1, members))
    }
}
