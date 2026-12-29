package com.fcyber.chat.core.store

import net.zetetic.database.sqlcipher.SQLiteDatabase

/**
 * Audit 2026-11-12. Both tables live inside the SQLCipher file (secure_delete on), never in plain
 * files. NOTE: uses `query(sql, args)`, not `rawQuery(sql, args)` -- see the warning in SqlStores.kt.
 */

/** One received, not-yet-opened message (owner decision E2: kept at most 1 hour, deleted on open). */
class UnopenedRow(val mid: String, val peer: String, val kind: String, val payload: ByteArray, val quote: ByteArray?, val queuedAt: Long)

class UnopenedStore(private val db: SQLiteDatabase) {
    fun put(r: UnopenedRow) {
        db.execSQL(
            "INSERT OR REPLACE INTO unopened (mid, peer, kind, payload, quote_payload, queued_at) VALUES (?, ?, ?, ?, ?, ?)",
            arrayOf<Any?>(r.mid, r.peer, r.kind, r.payload, r.quote, r.queuedAt),
        )
    }

    fun all(): List<UnopenedRow> =
        db.rawQuery("SELECT mid, peer, kind, payload, quote_payload, queued_at FROM unopened ORDER BY queued_at", null).use { c ->
            val out = mutableListOf<UnopenedRow>()
            while (c.moveToNext()) {
                out += UnopenedRow(c.getString(0), c.getString(1), c.getString(2), c.getBlob(3), if (c.isNull(4)) null else c.getBlob(4), c.getLong(5))
            }
            out
        }

    fun delete(mid: String) { db.execSQL("DELETE FROM unopened WHERE mid = ?", arrayOf<Any?>(mid)) }
    fun deletePeer(peer: String) { db.execSQL("DELETE FROM unopened WHERE peer = ?", arrayOf<Any?>(peer)) }
    fun deleteAll() { db.execSQL("DELETE FROM unopened") }
    /** A contact moved to a new uuid ("Transferir a teléfono nuevo"): their unopened messages follow them. */
    fun renamePeer(oldPeer: String, newPeer: String) { db.execSQL("UPDATE unopened SET peer = ? WHERE peer = ?", arrayOf<Any?>(newPeer, oldPeer)) }
    /** Audit 18 (2026-12-28): (rows, bytes) waiting unopened in [peer]'s thread. */
    fun usage(peer: String): Pair<Int, Long> =
        db.query("SELECT COUNT(*), IFNULL(SUM(LENGTH(payload) + IFNULL(LENGTH(quote_payload), 0)), 0) FROM unopened WHERE peer = ?", arrayOf<Any?>(peer))
            .use { c -> if (c.moveToFirst()) c.getInt(0) to c.getLong(1) else 0 to 0L }
    /** Audit 18: bytes waiting unopened across every thread. */
    fun totalBytes(): Long =
        db.query("SELECT IFNULL(SUM(LENGTH(payload) + IFNULL(LENGTH(quote_payload), 0)), 0) FROM unopened", arrayOf<Any?>())
            .use { c -> if (c.moveToFirst()) c.getLong(0) else 0L }
    /** Deletes everything first queued at or before [cutoff] (epoch ms). */
    fun deleteQueuedBefore(cutoff: Long) { db.execSQL("DELETE FROM unopened WHERE queued_at <= ?", arrayOf<Any?>(cutoff)) }
}

/** Sealed ciphertext waiting to reach the relay -- never plaintext. */
class OutboxRow(val wireMid: ByteArray, val toInbox: ByteArray, val sealed: ByteArray, val createdAt: Long)

class OutboxStore(private val db: SQLiteDatabase) {
    fun put(r: OutboxRow) {
        db.execSQL(
            "INSERT OR REPLACE INTO outbox (wire_mid, to_inbox, sealed, created_at) VALUES (?, ?, ?, ?)",
            arrayOf<Any?>(r.wireMid, r.toInbox, r.sealed, r.createdAt),
        )
    }

    fun all(): List<OutboxRow> =
        db.rawQuery("SELECT wire_mid, to_inbox, sealed, created_at FROM outbox ORDER BY created_at", null).use { c ->
            val out = mutableListOf<OutboxRow>()
            while (c.moveToNext()) out += OutboxRow(c.getBlob(0), c.getBlob(1), c.getBlob(2), c.getLong(3))
            out
        }

    /**
     * Audit 24 (2026-12-28): the send loop used to call [all] -- every queued sealed blob, up to
     * ~1.3 MB each -- once per recipient and once per housekeeping round just to ask "anything left?".
     * A video to a 50-person group while offline is ~65 MB queued, loaded again and again: enough to
     * run the app out of memory. These read only what is needed.
     */
    fun forInbox(toInbox: ByteArray): List<OutboxRow> =
        db.query("SELECT wire_mid, to_inbox, sealed, created_at FROM outbox WHERE to_inbox = ? ORDER BY created_at", arrayOf<Any?>(toInbox)).use { c ->
            val out = mutableListOf<OutboxRow>()
            while (c.moveToNext()) out += OutboxRow(c.getBlob(0), c.getBlob(1), c.getBlob(2), c.getLong(3))
            out
        }
    fun inboxes(): List<ByteArray> =
        db.rawQuery("SELECT DISTINCT to_inbox FROM outbox", null).use { c ->
            val out = mutableListOf<ByteArray>()
            while (c.moveToNext()) out += c.getBlob(0)
            out
        }
    fun isEmpty(): Boolean = db.rawQuery("SELECT 1 FROM outbox LIMIT 1", null).use { c -> !c.moveToFirst() }

    fun delete(wireMid: ByteArray) { db.execSQL("DELETE FROM outbox WHERE wire_mid = ?", arrayOf<Any?>(wireMid)) }
    fun deleteCreatedBefore(cutoff: Long) { db.execSQL("DELETE FROM outbox WHERE created_at <= ?", arrayOf<Any?>(cutoff)) }
}
