package com.fcyber.chat.core.store

import net.zetetic.database.sqlcipher.SQLiteDatabase
import java.security.MessageDigest

/**
 * Records that the user accepted the app's terms of service / liability waiver, and exactly
 * which wording they saw (as a hash, not the text itself -- the text lives in the app/UI).
 * Owner decision (2026-11-08, see docs: chat-legal-bis-y-consentimiento memory): protects the
 * company if a user misuses the app, given its zero-knowledge design means the company can
 * never see what was actually said. No UI calls this yet (built in phase A9); this is the
 * storage the onboarding screen will write to once it exists.
 */
class Consent(val termsVersion: String, val termsHash: ByteArray, val acceptedAt: Long)

class ConsentStore(private val db: SQLiteDatabase) {
    fun record(termsVersion: String, termsText: String, acceptedAt: Long) {
        val hash = MessageDigest.getInstance("SHA-256").digest(termsText.toByteArray(Charsets.UTF_8))
        db.execSQL(
            "INSERT OR REPLACE INTO consent (id, terms_version, terms_hash, accepted_at) VALUES (1, ?, ?, ?)",
            arrayOf(termsVersion, hash, acceptedAt),
        )
    }

    fun get(): Consent? =
        db.rawQuery("SELECT terms_version, terms_hash, accepted_at FROM consent WHERE id = 1", null).use { c ->
            if (!c.moveToFirst()) null else Consent(c.getString(0), c.getBlob(1), c.getLong(2))
        }

    /** True only if the user accepted exactly this wording (a changed terms text needs a fresh acceptance). */
    fun hasAccepted(termsVersion: String, termsText: String): Boolean {
        val current = get() ?: return false
        if (current.termsVersion != termsVersion) return false
        val hash = MessageDigest.getInstance("SHA-256").digest(termsText.toByteArray(Charsets.UTF_8))
        return current.termsHash.contentEquals(hash)
    }
}
