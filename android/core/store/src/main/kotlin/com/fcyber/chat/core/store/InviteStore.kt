package com.fcyber.chat.core.store

import net.zetetic.database.sqlcipher.SQLiteDatabase

/**
 * Invitation passes (Schema VERSION 7, owner 2026-12-01 "Cambiar mi link"). See Schema.V7_STATEMENTS
 * for why the phone, not the relay, decides who may start a conversation.
 *
 * Policy (owner + Claude 2026-12-01): a pass is SINGLE-USE and EXPIRES after [DEFAULT_TTL_MS] if
 * nobody uses it. Single-use means a link that ends up published lets in at most one stranger, and
 * if a stranger got there first the real friend's attempt fails visibly; the expiry cleans up links
 * that were forgotten in some other app's chat history.
 */
class InviteStore(private val db: SQLiteDatabase) {
    companion object {
        const val SECRET_LEN = 32
        const val DEFAULT_TTL_MS = 7L * 24 * 60 * 60 * 1000
        /** Bound on rows kept, so a buggy loop can never grow the table without limit. */
        const val MAX_ROWS = 200
    }

    // NOTE: uses `query(sql, args)`, not `rawQuery(sql, args)` -- see the warning in SqlStores.kt.

    /** The newest pass that can still be used, or null. */
    fun current(now: Long): ByteArray? =
        db.query(
            "SELECT secret FROM invites WHERE revoked = 0 AND used_at IS NULL AND expires_at > ? ORDER BY created_at DESC LIMIT 1",
            arrayOf<Any?>(now),
        ).use { c -> if (c.moveToFirst()) c.getBlob(0) else null }

    fun create(secret: ByteArray, now: Long, ttlMs: Long = DEFAULT_TTL_MS, singleUse: Boolean = true) {
        require(secret.size == SECRET_LEN) { "bad_secret" }
        prune(now)
        db.execSQL(
            "INSERT INTO invites (secret, created_at, expires_at, single_use, used_at, revoked) VALUES (?, ?, ?, ?, NULL, 0)",
            arrayOf<Any?>(secret, now, now + ttlMs, if (singleUse) 1 else 0),
        )
    }

    /** True if [secret] is a pass that would be accepted right now (does not spend it). */
    fun isLive(secret: ByteArray, now: Long): Boolean =
        secret.size == SECRET_LEN && db.query(
            "SELECT 1 FROM invites WHERE secret = ? AND revoked = 0 AND used_at IS NULL AND expires_at > ?",
            arrayOf<Any?>(secret, now),
        ).use { it.moveToFirst() }

    /**
     * Accepts [secret] if it is a live pass, marking a single-use pass as used. True = let this
     * stranger in. Exactly one caller can win a single-use pass (the UPDATE is conditional).
     */
    fun consume(secret: ByteArray, now: Long): Boolean {
        if (secret.size != SECRET_LEN) return false
        val row = db.query(
            "SELECT single_use FROM invites WHERE secret = ? AND revoked = 0 AND used_at IS NULL AND expires_at > ?",
            arrayOf<Any?>(secret, now),
        ).use { c -> if (c.moveToFirst()) c.getInt(0) else null } ?: return false
        if (row == 0) return true
        db.execSQL(
            "UPDATE invites SET used_at = ? WHERE secret = ? AND used_at IS NULL",
            arrayOf<Any?>(now, secret),
        )
        return db.query("SELECT used_at FROM invites WHERE secret = ?", arrayOf<Any?>(secret))
            .use { c -> c.moveToFirst() && c.getLong(0) == now }
    }

    /** "Cambiar mi link": every pass handed out so far stops working. */
    fun revokeAll() {
        db.execSQL("UPDATE invites SET revoked = 1", arrayOf<Any?>())
    }

    /** Drops passes that can never be used again, then caps the table. */
    fun prune(now: Long) {
        db.execSQL("DELETE FROM invites WHERE revoked = 1 OR used_at IS NOT NULL OR expires_at <= ?", arrayOf<Any?>(now))
        db.execSQL(
            "DELETE FROM invites WHERE secret NOT IN (SELECT secret FROM invites ORDER BY created_at DESC LIMIT ?)",
            arrayOf<Any?>(MAX_ROWS),
        )
    }

    // ---- the scanner's side: a pass we still owe to someone we scanned ------------------------

    fun putPendingIntro(uuid: String, secret: ByteArray) {
        db.execSQL("INSERT OR REPLACE INTO pending_intros (uuid, secret) VALUES (?, ?)", arrayOf<Any?>(uuid, secret))
    }

    fun pendingIntro(uuid: String): ByteArray? =
        db.query("SELECT secret FROM pending_intros WHERE uuid = ?", arrayOf<Any?>(uuid))
            .use { c -> if (c.moveToFirst()) c.getBlob(0) else null }

    fun clearPendingIntro(uuid: String) {
        db.execSQL("DELETE FROM pending_intros WHERE uuid = ?", arrayOf<Any?>(uuid))
    }
}
