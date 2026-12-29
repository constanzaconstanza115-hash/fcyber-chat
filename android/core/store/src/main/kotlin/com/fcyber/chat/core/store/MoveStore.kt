package com.fcyber.chat.core.store

import net.zetetic.database.sqlcipher.SQLiteDatabase

/**
 * "Transferir a teléfono nuevo" (Schema VERSION 13, owner 2026-12-28). Holds only public data:
 *  - [chain]: this account's own signed MOVED links (oldest first, at most 5), re-sent to any contact
 *    that has not confirmed the move yet, so a contact who missed the first notice still follows.
 *  - [pending]: contacts that have not yet written to this (new) account; a notice goes out before the
 *    next message to each of them.
 *  - moved away: a contact's old uuid -> its new uuid. Anything still arriving from the old uuid is
 *    dropped; [noticeFor] drives the "X se cambió de teléfono" note until the owner closes it.
 */
class MoveStore(private val db: SQLiteDatabase) {
    // NOTE: uses `query(sql, args)`, not `rawQuery(sql, args)` -- see the warning in SqlStores.kt.
    fun chain(): List<ByteArray> =
        db.query("SELECT link FROM move_chain ORDER BY idx", arrayOf<Any?>()).use { c ->
            val out = mutableListOf<ByteArray>()
            while (c.moveToNext()) out += c.getBlob(0)
            out
        }

    fun setChain(links: List<ByteArray>) {
        db.beginTransaction()
        try {
            db.execSQL("DELETE FROM move_chain")
            links.forEachIndexed { i, l -> db.execSQL("INSERT INTO move_chain (idx, link) VALUES (?, ?)", arrayOf<Any?>(i, l)) }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun isPending(uuid: String): Boolean =
        db.query("SELECT 1 FROM move_pending WHERE uuid = ?", arrayOf<Any?>(uuid)).use { it.moveToFirst() }

    fun addPending(uuids: Collection<String>) {
        for (u in uuids) db.execSQL("INSERT OR IGNORE INTO move_pending (uuid) VALUES (?)", arrayOf<Any?>(u))
    }

    fun clearPending(uuid: String) {
        db.execSQL("DELETE FROM move_pending WHERE uuid = ?", arrayOf<Any?>(uuid))
    }

    fun pending(): List<String> =
        db.query("SELECT uuid FROM move_pending", arrayOf<Any?>()).use { c ->
            val out = mutableListOf<String>()
            while (c.moveToNext()) out += c.getString(0)
            out
        }

    fun markMoved(oldUuid: String, newUuid: String, at: Long) {
        db.execSQL("INSERT OR REPLACE INTO moved_away (old_uuid, new_uuid, at, noted) VALUES (?, ?, ?, 0)", arrayOf<Any?>(oldUuid, newUuid, at))
    }

    fun isMovedAway(uuid: String): Boolean =
        db.query("SELECT 1 FROM moved_away WHERE old_uuid = ?", arrayOf<Any?>(uuid)).use { it.moveToFirst() }

    /** New uuids whose "changed phones" note the owner has not closed yet. */
    fun unnoted(): Set<String> =
        db.query("SELECT new_uuid FROM moved_away WHERE noted = 0", arrayOf<Any?>()).use { c ->
            val out = mutableSetOf<String>()
            while (c.moveToNext()) out += c.getString(0)
            out
        }

    fun markNoted(newUuid: String) {
        db.execSQL("UPDATE moved_away SET noted = 1 WHERE new_uuid = ?", arrayOf<Any?>(newUuid))
    }
}
