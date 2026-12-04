package com.fcyber.chat.core.store

import net.zetetic.database.sqlcipher.SQLiteDatabase

/** Per-chat pinned / muted / archived flags (Schema VERSION 10, owner 2026-12-02). */
class ChatPrefsStore(private val db: SQLiteDatabase) {
    data class Prefs(val pinned: Boolean = false, val muted: Boolean = false, val archived: Boolean = false)

    // NOTE: uses `query(sql, args)`, not `rawQuery(sql, args)` -- see the warning in SqlStores.kt.

    fun get(threadKey: String): Prefs =
        db.query("SELECT pinned, muted, archived FROM chat_prefs WHERE thread_key = ?", arrayOf<Any?>(threadKey))
            .use { c -> if (c.moveToFirst()) Prefs(c.getInt(0) != 0, c.getInt(1) != 0, c.getInt(2) != 0) else Prefs() }

    fun all(): Map<String, Prefs> =
        db.query("SELECT thread_key, pinned, muted, archived FROM chat_prefs", arrayOf<Any?>()).use { c ->
            buildMap { while (c.moveToNext()) put(c.getString(0), Prefs(c.getInt(1) != 0, c.getInt(2) != 0, c.getInt(3) != 0)) }
        }

    fun set(threadKey: String, p: Prefs) {
        if (p == Prefs()) {
            db.execSQL("DELETE FROM chat_prefs WHERE thread_key = ?", arrayOf<Any?>(threadKey))
        } else {
            db.execSQL(
                "INSERT OR REPLACE INTO chat_prefs (thread_key, pinned, muted, archived) VALUES (?, ?, ?, ?)",
                arrayOf<Any?>(threadKey, if (p.pinned) 1 else 0, if (p.muted) 1 else 0, if (p.archived) 1 else 0),
            )
        }
    }

    fun remove(threadKey: String) {
        db.execSQL("DELETE FROM chat_prefs WHERE thread_key = ?", arrayOf<Any?>(threadKey))
    }
}

/** "This contact's security key changed" notices (Schema VERSION 10, owner 2026-12-02). */
class KeyChangeStore(private val db: SQLiteDatabase) {
    fun put(uuid: String, newIk: ByteArray, now: Long) {
        db.execSQL("INSERT OR REPLACE INTO key_changes (uuid, new_ik, seen_at) VALUES (?, ?, ?)", arrayOf<Any?>(uuid, newIk, now))
    }

    fun get(uuid: String): ByteArray? =
        db.query("SELECT new_ik FROM key_changes WHERE uuid = ?", arrayOf<Any?>(uuid))
            .use { c -> if (c.moveToFirst()) c.getBlob(0) else null }

    fun all(): Set<String> =
        db.query("SELECT uuid FROM key_changes", arrayOf<Any?>()).use { c -> buildSet { while (c.moveToNext()) add(c.getString(0)) } }

    fun remove(uuid: String) {
        db.execSQL("DELETE FROM key_changes WHERE uuid = ?", arrayOf<Any?>(uuid))
    }
}
