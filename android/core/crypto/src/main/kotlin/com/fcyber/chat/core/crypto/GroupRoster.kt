package com.fcyber.chat.core.crypto

import com.fcyber.chat.core.wire.GroupWire
import org.signal.libsignal.protocol.IdentityKey

/** FIPS 204 context string for the group-roster PQ signature, domain-separated from bundles/rotations. */
val CTX_GROUP_ROSTER: ByteArray = "chat-v1/group-roster".toByteArray(Charsets.UTF_8)

/** A hybrid signature over a group roster: the classical (Curve25519) and the ML-DSA-65 part must BOTH verify. */
class RosterSignature(val sigC: ByteArray, val sigPQ: ByteArray)

/**
 * The group admin signs the exact member list at an epoch so a receiver drops any group message
 * whose sender or epoch is not in a roster the admin actually signed (PRODUCTION_PLAN.md B.7).
 * Mirrors `signHybridBundle`/`verifyHybridBundle`: both `admin.classical` and `admin.pq` sign over
 * the same `GroupWire.rosterSignedBytes`, the PQ part with its own context string.
 */
fun signRoster(
    admin: HybridIdentity,
    groupId: ByteArray,
    name: String,
    adminUuid: String,
    epoch: Long,
    members: List<GroupWire.Member>,
): RosterSignature {
    val m = GroupWire.rosterSignedBytes(groupId, name, adminUuid, epoch, members)
    val sigC = admin.classical.privateKey.calculateSignature(m)
    val sigPQ = MlDsa65.sign(m, admin.pq.secretKey, CTX_GROUP_ROSTER)
    return RosterSignature(sigC, sigPQ)
}

/**
 * Never throws: any shape or key problem is just `false`. Both signatures are evaluated (no early
 * exit that would leak which one failed), as in `verifyHybridBundle`.
 *
 * @param adminIk   the admin's 33-byte classical identity key
 * @param adminPqik the admin's 1952-byte ML-DSA-65 public key
 */
fun verifyRoster(
    sig: RosterSignature,
    adminIk: ByteArray,
    adminPqik: ByteArray,
    groupId: ByteArray,
    name: String,
    adminUuid: String,
    epoch: Long,
    members: List<GroupWire.Member>,
): Boolean {
    return try {
        val m = GroupWire.rosterSignedBytes(groupId, name, adminUuid, epoch, members)
        val classicalOk = try {
            IdentityKey(adminIk).publicKey.verifySignature(m, sig.sigC)
        } catch (_: Exception) {
            false
        }
        val pqOk = MlDsa65.verify(sig.sigPQ, m, adminPqik, CTX_GROUP_ROSTER)
        classicalOk && pqOk
    } catch (_: Exception) {
        false
    }
}
