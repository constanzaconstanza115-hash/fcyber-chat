package com.fcyber.chat.core.store

import net.zetetic.database.sqlcipher.SQLiteDatabase

/**
 * "Solicitudes de mensaje" (Schema VERSION 8, owner 2026-12-02). Someone who is not a contact sent
 * us their intro without a live invitation pass (old, used or expired link). Instead of dropping it
 * silently, the phone keeps ONE row per sender -- their uuid, the name they typed, when -- and the
 * owner accepts, rejects or blocks. Never message content.
 *
 * Bounded both ways so a stranger can never fill the phone: rows older than [TTL_MS] are pruned and
 * at most [MAX_ROWS] (newest) are kept.
 */
class MessageRequestStore(private val db: SQLiteDatabase) {
    companion object {
        const val TTL_MS = 7L * 24 * 60 * 60 * 1000
        const val MAX_ROWS = 20
        const val MAX_ALIAS = 64
    }

    data class Request(val uuid: String, val alias: String?, val receivedAt: Long)

    // NOTE: uses `query(sql, args)`, not `rawQuery(sql, args)` -- see the warning in SqlStores.kt.

    /** Records (or refreshes) a request from [uuid]. */
    fun put(uuid: String, alias: String?, now: Long) {
        db.execSQL(
            "INSERT OR REPLACE INTO message_requests (uuid, alias, received_at) VALUES (?, ?, ?)",
            arrayOf<Any?>(uuid, alias?.take(MAX_ALIAS)?.ifBlank { null }, now),
        )
        prune(now)
    }

    fun all(now: Long): List<Request> {
        prune(now)
        return db.query(
            "SELECT uuid, alias, received_at FROM message_requests ORDER BY received_at DESC",
            arrayOf<Any?>(),
        ).use { c ->
            buildList {
                while (c.moveToNext()) add(Request(c.getString(0), if (c.isNull(1)) null else c.getString(1), c.getLong(2)))
            }
        }
    }

    fun get(uuid: String): Request? =
        db.query("SELECT uuid, alias, received_at FROM message_requests WHERE uuid = ?", arrayOf<Any?>(uuid))
            .use { c -> if (c.moveToFirst()) Request(c.getString(0), if (c.isNull(1)) null else c.getString(1), c.getLong(2)) else null }

    fun remove(uuid: String) {
        db.execSQL("DELETE FROM message_requests WHERE uuid = ?", arrayOf<Any?>(uuid))
    }

    fun prune(now: Long) {
        db.execSQL("DELETE FROM message_requests WHERE received_at <= ?", arrayOf<Any?>(now - TTL_MS))
        db.execSQL(
            "DELETE FROM message_requests WHERE uuid NOT IN (SELECT uuid FROM message_requests ORDER BY received_at DESC LIMIT ?)",
            arrayOf<Any?>(MAX_ROWS),
        )
    }
}
