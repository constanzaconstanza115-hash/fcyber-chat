package com.fcyber.chat.core.store

import net.zetetic.database.sqlcipher.SQLiteDatabase

/**
 * A group as stored locally (PRODUCTION_PLAN.md B.7). `adminSigC`/`adminSigPq` are the admin's
 * hybrid signature (`:core:crypto` `GroupRoster`) over the roster at `epoch`; they are kept so a
 * group message can later be checked against a member list the admin actually signed. Member
 * identity KEYS are not duplicated here -- they are looked up by uuid in `identities`/`contacts`.
 */
class Group(
    val groupId: ByteArray,
    val name: String,
    val createdBy: String,
    val adminUuid: String,
    val epoch: Long,
    val adminSigC: ByteArray,
    val adminSigPq: ByteArray,
    val createdAt: Long,
)

/** One roster entry. [ik]/[pqikHash]/[alias] are set for a v2 (keyed) roster, null for an old v1 one. */
class GroupMember(
    val uuid: String,
    val joinedEpoch: Long,
    val ik: ByteArray? = null,
    val pqikHash: ByteArray? = null,
    val alias: String? = null,
)

/**
 * SQLCipher-backed storage for groups and their rosters (Schema VERSION 4). Additive -- it does
 * not touch any existing store. A group is written atomically together with its full member list
 * ([save]), because the admin signs the whole roster at an epoch: a member is never added or
 * removed in isolation here (that produces a new epoch and a new signature, a later Phase-1 step).
 * The 16-byte group id is bound as lower-case hex TEXT, which binds reliably on this SQLCipher
 * build (unlike a bound BLOB argument -- see the note in `SqlStores.kt`).
 */
class GroupStore(private val db: SQLiteDatabase) {

    /** Insert or replace the group and set its roster to exactly [members] (whatever was there before). */
    fun save(group: Group, members: List<GroupMember>) {
        val gid = hex(group.groupId)
        db.beginTransaction()
        try {
            db.execSQL(
                "INSERT OR REPLACE INTO chat_groups (group_id, name, created_by, admin_uuid, epoch, admin_sig_c, admin_sig_pq, created_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                arrayOf<Any?>(gid, group.name, group.createdBy, group.adminUuid, group.epoch, group.adminSigC, group.adminSigPq, group.createdAt),
            )
            db.execSQL("DELETE FROM group_members WHERE group_id = ?", arrayOf<Any?>(gid))
            for (m in members) {
                db.execSQL(
                    "INSERT OR REPLACE INTO group_members (group_id, uuid, joined_epoch, ik, pqik_hash, alias) VALUES (?, ?, ?, ?, ?, ?)",
                    arrayOf<Any?>(gid, m.uuid, m.joinedEpoch, m.ik, m.pqikHash, m.alias?.ifBlank { null }),
                )
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun get(groupId: ByteArray): Group? =
        db.query(
            "SELECT group_id, name, created_by, admin_uuid, epoch, admin_sig_c, admin_sig_pq, created_at FROM chat_groups WHERE group_id = ?",
            arrayOf<Any?>(hex(groupId)),
        ).use { c ->
            if (!c.moveToFirst()) return null
            rowToGroup(c)
        }

    fun members(groupId: ByteArray): List<GroupMember> =
        db.query(
            "SELECT uuid, joined_epoch, ik, pqik_hash, alias FROM group_members WHERE group_id = ? ORDER BY uuid",
            arrayOf<Any?>(hex(groupId)),
        ).use { c ->
            val out = ArrayList<GroupMember>()
            while (c.moveToNext()) out.add(
                GroupMember(
                    c.getString(0), c.getLong(1),
                    if (c.isNull(2)) null else c.getBlob(2),
                    if (c.isNull(3)) null else c.getBlob(3),
                    if (c.isNull(4)) null else c.getString(4),
                ),
            )
            out
        }

    /** The name a group member chose (as signed by an admin), from any group we share; null if none. */
    fun memberAlias(uuid: String): String? =
        db.query(
            "SELECT alias FROM group_members WHERE uuid = ? AND alias IS NOT NULL LIMIT 1",
            arrayOf<Any?>(uuid),
        ).use { c -> if (c.moveToFirst()) c.getString(0) else null }

    fun list(): List<Group> =
        db.rawQuery(
            "SELECT group_id, name, created_by, admin_uuid, epoch, admin_sig_c, admin_sig_pq, created_at FROM chat_groups ORDER BY created_at",
            null,
        ).use { c ->
            val out = ArrayList<Group>()
            while (c.moveToNext()) out.add(rowToGroup(c))
            out
        }

    /** Audit 18 (2026-12-28): how many groups we hold, in total and with [adminUuid] as admin. */
    fun countAll(): Int = db.query("SELECT COUNT(*) FROM chat_groups", arrayOf<Any?>()).use { c -> if (c.moveToFirst()) c.getInt(0) else 0 }
    fun countByAdmin(adminUuid: String): Int =
        db.query("SELECT COUNT(*) FROM chat_groups WHERE admin_uuid = ?", arrayOf<Any?>(adminUuid)).use { c -> if (c.moveToFirst()) c.getInt(0) else 0 }

    fun delete(groupId: ByteArray) {
        val gid = hex(groupId)
        db.beginTransaction()
        try {
            db.execSQL("DELETE FROM group_members WHERE group_id = ?", arrayOf<Any?>(gid))
            db.execSQL("DELETE FROM chat_groups WHERE group_id = ?", arrayOf<Any?>(gid))
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    /**
     * Tombstone a group the user voluntarily left at [epoch] (VERSION 5). Separate from [delete]:
     * the caller deletes the group row too, but this row outlives it so a stale/in-flight roster that
     * still lists the user cannot resurrect the group. Idempotent (INSERT OR REPLACE).
     */
    fun markLeft(groupId: ByteArray, epoch: Long, at: Long = System.currentTimeMillis()) {
        db.execSQL(
            "INSERT OR REPLACE INTO left_groups (group_id, left_epoch, left_at) VALUES (?, ?, ?)",
            arrayOf<Any?>(hex(groupId), epoch, at),
        )
    }

    /** The epoch the user left [groupId] at, or null if there is no leave tombstone for it. */
    fun leftEpoch(groupId: ByteArray): Long? =
        db.query("SELECT left_epoch FROM left_groups WHERE group_id = ?", arrayOf<Any?>(hex(groupId))).use { c ->
            if (!c.moveToFirst()) null else c.getLong(0)
        }

    /** Clears the leave tombstone for [groupId] (the admin's newer roster has acknowledged the leave). */
    fun clearLeft(groupId: ByteArray) {
        db.execSQL("DELETE FROM left_groups WHERE group_id = ?", arrayOf<Any?>(hex(groupId)))
    }

    private fun rowToGroup(c: android.database.Cursor) = Group(
        groupId = unhex(c.getString(0)),
        name = c.getString(1),
        createdBy = c.getString(2),
        adminUuid = c.getString(3),
        epoch = c.getLong(4),
        adminSigC = c.getBlob(5),
        adminSigPq = c.getBlob(6),
        createdAt = c.getLong(7),
    )

    private companion object {
        private val HEX = "0123456789abcdef".toCharArray()

        fun hex(b: ByteArray): String {
            val sb = StringBuilder(b.size * 2)
            for (x in b) {
                val v = x.toInt() and 0xFF
                sb.append(HEX[v ushr 4]); sb.append(HEX[v and 0x0F])
            }
            return sb.toString()
        }

        fun unhex(s: String): ByteArray {
            require(s.length % 2 == 0) { "bad_hex" }
            val out = ByteArray(s.length / 2)
            var i = 0
            while (i < s.length) {
                out[i / 2] = ((Character.digit(s[i], 16) shl 4) or Character.digit(s[i + 1], 16)).toByte()
                i += 2
            }
            return out
        }
    }
}
