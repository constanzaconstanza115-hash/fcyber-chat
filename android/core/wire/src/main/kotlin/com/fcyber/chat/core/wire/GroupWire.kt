package com.fcyber.chat.core.wire

import com.fcyber.chat.core.wire.Primitives.lp
import com.fcyber.chat.core.wire.Primitives.str
import com.fcyber.chat.core.wire.Primitives.u32
import com.fcyber.chat.core.wire.Primitives.u64

/**
 * Group roster signed bytes (PRODUCTION_PLAN.md B.7). The group admin signs the exact member list
 * at an epoch (hybrid classical + ML-DSA, see `:core:crypto` `GroupRoster.kt`) so a receiver can
 * drop any group message whose sender or epoch is not in a roster the admin actually signed.
 *
 * This object is ONLY the deterministic signed-byte layout -- the same roster must always produce
 * the same bytes regardless of how the members were ordered in memory. It does NOT touch the frozen
 * wire v2 message format: a roster never rides on the inner message frame. The message itself will
 * carry only `g:{id, epoch}` (a later wire v3 step); the receiver looks up the matching signed
 * roster it already has. Mirrors the `CHAT-HYBRID-...-vN` domain-string convention of `BundleWire`.
 */
object GroupWire {
    /** Domain string for the roster signature. A new byte layout needs a new `-vN` string (as wire v2). */
    const val ROSTER_DOMAIN = "CHAT-GROUP-ROSTER-v1"

    /** A group id is 16 bytes (B.7). */
    const val GROUP_ID_LEN = 16

    /** One roster entry: a member's uuid and the epoch they joined at. */
    class Member(val uuid: String, val joinedEpoch: Long)

    /**
     * Canonical bytes:
     * ```
     * str(ROSTER_DOMAIN) || lp(groupId) || str(name) || str(adminUuid) || u64(epoch)
     *   || u32(memberCount) || for each member sorted by uuid ascending: str(uuid) || u64(joinedEpoch)
     * ```
     * Members are sorted by uuid so insertion order never changes the signed bytes. A duplicate
     * uuid is rejected (a roster is a set). `uuid` values must be W1 canonical lower-case; the
     * caller checks that (this layer only orders and serialises).
     */
    fun rosterSignedBytes(
        groupId: ByteArray,
        name: String,
        adminUuid: String,
        epoch: Long,
        members: List<Member>,
    ): ByteArray {
        require(groupId.size == GROUP_ID_LEN) { "bad_group_id" }
        val sorted = members.sortedBy { it.uuid }
        require(sorted.map { it.uuid }.toHashSet().size == sorted.size) { "duplicate_member" }
        var out = str(ROSTER_DOMAIN) + lp(groupId) + str(name) + str(adminUuid) + u64(epoch) + u32(sorted.size.toLong())
        for (m in sorted) out += str(m.uuid) + u64(m.joinedEpoch)
        return out
    }
}
