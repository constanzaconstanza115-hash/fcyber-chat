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

    /**
     * v2 (owner 2026-12-02, "que todos se escriban con todos"): every member entry also carries that
     * member's classical identity key, the SHA-256 of their ML-DSA key and the name they chose, all
     * under the admin's signature. A member can then open a session with another member who is NOT
     * their contact, checking the fetched bundle against keys the admin vouched for -- the role
     * WhatsApp's/Signal's server plays, done here by the admin's phone so no server learns the group.
     */
    const val ROSTER_DOMAIN_V2 = "CHAT-GROUP-ROSTER-v2"

    /** Classical identity key (libsignal, type byte + 32) and SHA-256 sizes carried per member in v2. */
    const val IK_LEN = 33
    const val PQIK_HASH_LEN = 32

    /** A group id is 16 bytes (B.7). */
    const val GROUP_ID_LEN = 16

    /**
     * One roster entry: a member's uuid and the epoch they joined at. In a v2 roster also [ik],
     * [pqikHash] and [alias] (all three or none: a roster is entirely v1 or entirely v2).
     */
    class Member(
        val uuid: String,
        val joinedEpoch: Long,
        val ik: ByteArray? = null,
        val pqikHash: ByteArray? = null,
        val alias: String = "",
    ) {
        val keyed: Boolean get() = ik != null && pqikHash != null
    }

    /** 2 if every member carries keys, 1 if none does; throws on a mix or a malformed key entry. */
    fun rosterVersion(members: List<Member>): Long {
        val keyed = members.count { it.keyed }
        require(keyed == 0 || keyed == members.size) { "mixed_roster" }
        if (keyed == 0) {
            require(members.all { it.ik == null && it.pqikHash == null && it.alias.isEmpty() }) { "mixed_roster" }
            return 1
        }
        for (m in members) {
            require(m.ik!!.size == IK_LEN && m.pqikHash!!.size == PQIK_HASH_LEN) { "bad_member_key" }
            require(m.alias.isEmpty() || Primitives.isValidAlias(m.alias)) { "bad_member_alias" }
        }
        return 2
    }

    private fun memberBytes(m: Member, v: Long): ByteArray {
        var b = str(m.uuid) + u64(m.joinedEpoch)
        if (v == 2L) b += lp(m.ik!!) + lp(m.pqikHash!!) + str(m.alias)
        return b
    }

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
        val v = rosterVersion(sorted)
        val domain = if (v == 2L) ROSTER_DOMAIN_V2 else ROSTER_DOMAIN
        var out = str(domain) + lp(groupId) + str(name) + str(adminUuid) + u64(epoch) + u32(sorted.size.toLong())
        for (m in sorted) out += memberBytes(m, v)
        return out
    }

    // ---- roster record (B.7 step 6): the signed roster, SERIALISED for distribution ----
    //
    // [rosterSignedBytes] above is only what the admin SIGNS. To get a group onto the other members'
    // phones (so their receive-side validation stops dropping it as "unknown group"), the admin fans
    // the whole signed roster out to each member as an app-level CONTROL message -- this is its
    // serialisation. It is NOT the frozen inner message frame: a control message is an ordinary 1:1
    // message whose plaintext body is exactly these bytes, recognised by [ROSTER_RECORD_MAGIC] before
    // the body is ever treated as chat text. Same canonical discipline as BundleWire: a strict decoder
    // that re-serialises and compares, so there is exactly one byte layout per roster.

    /** 50-member group limit (PRODUCTION_PLAN.md B: "50-member limit"); bounds the decoder's work. */
    const val MAX_ROSTER_MEMBERS = 50

    /** Comfortably over a full 50-member record (ML-DSA sig ~3.3 KB + 50x~50 B + names); caps allocation. */
    const val MAX_ROSTER_RECORD_BYTES = 16_000 // = the inner frame's TEXT cap (4 x MAX_TEXT_CHARS); a full v2 record is ~11-15 KB

    /**
     * Leading marker of a roster-control body. Starts with 0x00 so it can never be the start of a
     * user's text message (chat text is non-empty UTF-8 that a user typed; a leading NUL is not
     * something the composer can produce), letting the receiver tell control from chat in one check.
     */
    val ROSTER_RECORD_MAGIC: ByteArray = byteArrayOf(0, 'F'.code.toByte(), 'C'.code.toByte(), 'G'.code.toByte(), 'R'.code.toByte(), 'O'.code.toByte(), 'S'.code.toByte(), 'T'.code.toByte())

    private const val ROSTER_RECORD_V = 1L
    private const val ROSTER_RECORD_V2 = 2L

    /** A full signed roster as it travels between phones: the signed fields plus both signatures. */
    class RosterRecord(
        val groupId: ByteArray,
        val name: String,
        val adminUuid: String,
        val epoch: Long,
        val members: List<Member>,
        val sigC: ByteArray,
        val sigPQ: ByteArray,
    )

    /**
     * ```
     * ROSTER_RECORD_MAGIC || u32(version=1) || lp(groupId) || str(name) || str(adminUuid) || u64(epoch)
     *   || u32(memberCount) || for each member sorted by uuid ascending: str(uuid) || u64(joinedEpoch)
     *   || lp(sigC) || lp(sigPQ)
     * ```
     * Members sorted and de-duplicated exactly as [rosterSignedBytes], so the signed bytes can be
     * reconstructed from a decoded record and checked (`:core:crypto` `verifyRoster`).
     */
    fun encodeRosterRecord(
        groupId: ByteArray,
        name: String,
        adminUuid: String,
        epoch: Long,
        members: List<Member>,
        sigC: ByteArray,
        sigPQ: ByteArray,
    ): ByteArray {
        require(groupId.size == GROUP_ID_LEN) { "bad_group_id" }
        val sorted = members.sortedBy { it.uuid }
        require(sorted.map { it.uuid }.toHashSet().size == sorted.size) { "duplicate_member" }
        val v = rosterVersion(sorted)
        var out = ROSTER_RECORD_MAGIC + u32(v) + lp(groupId) + str(name) + str(adminUuid) + u64(epoch) + u32(sorted.size.toLong())
        for (m in sorted) out += memberBytes(m, v)
        out += lp(sigC) + lp(sigPQ)
        return out
    }

    /** True if [body] begins with [ROSTER_RECORD_MAGIC] -- a cheap check before a full [decodeRosterRecord]. */
    fun isRosterRecord(body: ByteArray): Boolean {
        if (body.size < ROSTER_RECORD_MAGIC.size) return false
        for (i in ROSTER_RECORD_MAGIC.indices) if (body[i] != ROSTER_RECORD_MAGIC[i]) return false
        return true
    }

    /** Strict inverse of [encodeRosterRecord]; null for anything not byte-exactly that layout. Never throws. */
    fun decodeRosterRecord(bytes: ByteArray): RosterRecord? {
        if (bytes.size > MAX_ROSTER_RECORD_BYTES || !isRosterRecord(bytes)) return null
        val r = Reader(bytes, ROSTER_RECORD_MAGIC.size)
        val version = r.u32() ?: return null
        if (version != ROSTER_RECORD_V && version != ROSTER_RECORD_V2) return null
        val groupId = r.lp() ?: return null
        if (groupId.size != GROUP_ID_LEN) return null
        val name = r.str() ?: return null
        val adminUuid = r.str() ?: return null
        val epoch = r.u64() ?: return null
        val count = r.u32() ?: return null
        if (count > MAX_ROSTER_MEMBERS) return null
        val members = ArrayList<Member>(count.toInt())
        for (i in 0 until count) {
            val uuid = r.str() ?: return null
            val joined = r.u64() ?: return null
            if (version == ROSTER_RECORD_V2) {
                val ik = r.lp() ?: return null
                val h = r.lp() ?: return null
                val alias = r.str() ?: return null
                members.add(Member(uuid, joined, ik, h, alias))
            } else {
                members.add(Member(uuid, joined))
            }
        }
        val sigC = r.lp() ?: return null
        val sigPQ = r.lp() ?: return null
        if (!r.atEnd()) return null
        // Canonical: re-encoding the decoded fields must reproduce the input exactly (rejects
        // unsorted/duplicate members, a wrong length prefix, or any trailing byte). encodeRosterRecord
        // can throw on a duplicate member, so guard it.
        val reser = try {
            encodeRosterRecord(groupId, name, adminUuid, epoch, members, sigC, sigPQ)
        } catch (_: Exception) {
            return null
        }
        if (!reser.contentEquals(bytes)) return null
        return RosterRecord(groupId, name, adminUuid, epoch, members, sigC, sigPQ)
    }

    // ---- leave record (member-initiated leave): a non-admin member tells the admin it is leaving ----
    //
    // In the fan-out model the member list is signed only by the admin, so a member cannot drop itself
    // from the roster. Instead it sends the admin this tiny control message; the admin's app then runs
    // the ordinary remove (re-sign roster without them, fan out). The LEAVER'S identity is NOT carried
    // in the body -- it is the authenticated sender of the 1:1 session the admin received it over, so a
    // forged leave for someone else is impossible. The body only names WHICH group.

    /** Leading marker of a leave-control body. Starts with 0x00 (never a user's text) and differs from [ROSTER_RECORD_MAGIC]. */
    val LEAVE_RECORD_MAGIC: ByteArray = byteArrayOf(0, 'F'.code.toByte(), 'C'.code.toByte(), 'G'.code.toByte(), 'L'.code.toByte(), 'E'.code.toByte(), 'A'.code.toByte(), 'V'.code.toByte())

    private const val LEAVE_RECORD_V = 1L

    /** Bounds the decoder: magic + u32 version + lp(16-byte groupId) is ~32 bytes; 128 is slack. */
    const val MAX_LEAVE_RECORD_BYTES = 128

    /** `LEAVE_RECORD_MAGIC || u32(version=1) || lp(groupId)`. */
    fun encodeLeaveRecord(groupId: ByteArray): ByteArray {
        require(groupId.size == GROUP_ID_LEN) { "bad_group_id" }
        return LEAVE_RECORD_MAGIC + u32(LEAVE_RECORD_V) + lp(groupId)
    }

    /** True if [body] begins with [LEAVE_RECORD_MAGIC] -- a cheap check before [decodeLeaveRecord]. */
    fun isLeaveRecord(body: ByteArray): Boolean {
        if (body.size < LEAVE_RECORD_MAGIC.size) return false
        for (i in LEAVE_RECORD_MAGIC.indices) if (body[i] != LEAVE_RECORD_MAGIC[i]) return false
        return true
    }

    /** Strict inverse of [encodeLeaveRecord]; returns the 16-byte groupId, or null for anything else. Never throws. */
    fun decodeLeaveRecord(bytes: ByteArray): ByteArray? {
        if (bytes.size > MAX_LEAVE_RECORD_BYTES || !isLeaveRecord(bytes)) return null
        val r = Reader(bytes, LEAVE_RECORD_MAGIC.size)
        val version = r.u32() ?: return null
        if (version != LEAVE_RECORD_V) return null
        val groupId = r.lp() ?: return null
        if (groupId.size != GROUP_ID_LEN) return null
        if (!r.atEnd()) return null
        return groupId
    }

    /** Minimal big-endian reader over [b] from [off]; every accessor is bounds-checked and returns null past the end. */
    private class Reader(private val b: ByteArray, private var off: Int) {
        fun atEnd(): Boolean = off == b.size
        fun u32(): Long? {
            if (off + 4 > b.size) return null
            var v = 0L
            for (i in 0 until 4) v = (v shl 8) or (b[off + i].toLong() and 0xFF)
            off += 4
            return v
        }
        fun u64(): Long? {
            if (off + 8 > b.size) return null
            var v = 0L
            for (i in 0 until 8) v = (v shl 8) or (b[off + i].toLong() and 0xFF)
            off += 8
            // Every u64 in this protocol is <= 2^53 - 1 (see Primitives.u64); reject anything larger.
            if (v < 0 || v > 0x1F_FFFF_FFFF_FFFFL) return null
            return v
        }
        fun lp(): ByteArray? {
            val len = u32() ?: return null
            if (off + len > b.size) return null
            val out = b.copyOfRange(off, off + len.toInt())
            off += len.toInt()
            return out
        }
        fun str(): String? {
            val raw = lp() ?: return null
            return try {
                raw.toString(Charsets.UTF_8)
            } catch (_: Exception) {
                null
            }
        }
    }
}
