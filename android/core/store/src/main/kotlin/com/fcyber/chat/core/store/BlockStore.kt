package com.fcyber.chat.core.store

import net.zetetic.database.sqlcipher.SQLiteDatabase

/**
 * The owner's blocklist (VERSION 6, owner 2026-11-28). A blocked contact's incoming messages are
 * dropped by the receive path ([ChatSession.handleDelivery]) before they are ever shown or stored.
 * The server is deliberately kept blind to who messages whom, so it cannot reject a blocked sender
 * for us -- this is the client-side enforcement. Reversible: [unblock] removes the entry.
 */
class BlockStore(private val db: SQLiteDatabase) {
    // NOTE: uses `query(sql, args)`, not `rawQuery(sql, args)` -- see the warning in SqlStores.kt.
    fun isBlocked(uuid: String): Boolean =
        db.query("SELECT 1 FROM blocked WHERE uuid = ?", arrayOf<Any?>(uuid)).use { it.moveToFirst() }

    fun block(uuid: String) {
        db.execSQL(
            "INSERT OR REPLACE INTO blocked (uuid, blocked_at) VALUES (?, ?)",
            arrayOf<Any?>(uuid, System.currentTimeMillis()),
        )
    }

    fun unblock(uuid: String) {
        db.execSQL("DELETE FROM blocked WHERE uuid = ?", arrayOf<Any?>(uuid))
    }

    fun all(): List<String> =
        db.rawQuery("SELECT uuid FROM blocked", null).use { c ->
            val out = mutableListOf<String>()
            while (c.moveToNext()) out += c.getString(0)
            out
        }
}
