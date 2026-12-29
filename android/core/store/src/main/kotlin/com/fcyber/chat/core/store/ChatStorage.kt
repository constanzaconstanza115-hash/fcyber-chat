package com.fcyber.chat.core.store

import android.content.Context
import org.signal.libsignal.protocol.IdentityKeyPair
import java.util.UUID

/**
 * Ties `DbKeyManager` (Keystore-wrapped DB key) and `ChatDatabase` (the SQLCipher file) together,
 * and owns the one `own_identity` row (classical keypair + ML-DSA seed; "ML-DSA stored as seed",
 * PRODUCTION_PLAN.md A6 -- the 4032-byte expanded secret key is re-derived in memory via
 * `:core:crypto`'s `pqIdentityFromSeed`, never stored itself).
 *
 * `open()` never crashes on a broken or missing wrapping key: if the key cannot be recovered, or
 * the recovered key does not actually open the existing database file (SQLCipher reports this as
 * a generic "file is not a database" error, since a wrong key just produces garbage plaintext),
 * everything -- the DB file, the wrapped-key file, and the Keystore entry -- is wiped and a fresh,
 * empty database is created. The caller is told this happened (`Opened.wasReset`) so the UI layer
 * can explain it, instead of the app crashing or silently losing a session nobody can explain.
 *
 * `unlockedDeviceRequired` (owner decision, 2026-11-08): a device with no secure lock screen
 * cannot get the stronger Keystore tier at all (see `DbKeyManager`'s own doc comment), and the
 * owner chose not to require a lock screen to use the app -- messages already vanish 30 seconds
 * after being opened, which is what is actually at risk. So this is `false` on such a device, not
 * a failure; the UI layer can use it to suggest (never require) setting a lock screen.
 */
class Opened(val stores: SqlStores, val uuid: String, val registrationId: Int, val wasReset: Boolean, val unlockedDeviceRequired: Boolean)

class ChatStorage(private val context: Context, private val dbName: String = "chat.db") {
    private val dbFile = context.getDatabasePath(dbName)
    private val keyManager = DbKeyManager(context)

    fun open(): Opened {
        val keyResult = keyManager.loadOrCreate()
        val ready = when (keyResult) {
            is DbKeyResult.Ready -> keyResult
            is DbKeyResult.ResetRequired -> return resetAndOpen()
        }
        return try {
            openWith(ready.key, wasReset = false, ready.unlockedDeviceRequired)
        } catch (_: net.zetetic.database.sqlcipher.SQLiteNotADatabaseException) {
            // The key didn't actually open the (pre-existing) file -- same recovery as above.
            resetAndOpen()
        } catch (_: android.database.sqlite.SQLiteDatabaseCorruptException) {
            resetAndOpen()
        }
        // Audit 21 (2026-12-28): this used to catch EVERY SQLiteException and reset, wiping the
        // identity, contacts and groups on a full disk, a locked file, an I/O error or a failed
        // schema migration. Now only "wrong key" and "corrupt file" reset; anything else is thrown
        // so the caller retries later with the data intact.
    }

    private fun resetAndOpen(): Opened {
        // Owner 2026-12-28: tell the user when an account that HAD data was wiped. Only when a database
        // file existed (a first install whose key creation failed has nothing to lose: no notice). The
        // flag is written BEFORE deleting, with commit(), so a crash half-way still shows the notice;
        // it lives outside the database (which is being wiped) and holds nothing but a yes/no.
        val hadData = dbFile.exists()
        if (hadData) notices(context).edit().putBoolean(resetKey(dbName), true).commit()
        // Audit 21: also the -wal / -shm / -journal files written under the old key.
        android.database.sqlite.SQLiteDatabase.deleteDatabase(dbFile)
        val ready = keyManager.reset()
        return openWith(ready.key, wasReset = hadData, ready.unlockedDeviceRequired)
    }

    private fun openWith(key: ByteArray, wasReset: Boolean, unlockedDeviceRequired: Boolean): Opened {
        val helper = ChatDatabase(context, dbFile.absolutePath, key)
        val db = helper.writableDatabase
        // Literal "id = 1" (no `?`), so this is unaffected by the rawQuery bind-args bug noted in SqlStores.kt.
        val existing = db.rawQuery("SELECT uuid, registration_id, classical_keypair, pq_seed FROM own_identity WHERE id = 1", null).use { c ->
            if (c.moveToFirst()) Triple(c.getString(0), c.getInt(1), c.getBlob(2) to c.getBlob(3)) else null
        }
        val (uuid, registrationId, classical) = if (existing != null) {
            existing
        } else {
            val newUuid = UUID.randomUUID().toString()
            val newRegId = 1 + java.security.SecureRandom().nextInt(16380)
            val identity = IdentityKeyPair.generate()
            val pqSeed = ByteArray(32).also { java.security.SecureRandom().nextBytes(it) }
            db.execSQL(
                "INSERT INTO own_identity (id, uuid, registration_id, classical_keypair, pq_seed) VALUES (1, ?, ?, ?, ?)",
                arrayOf(newUuid, newRegId, identity.serialize(), pqSeed),
            )
            Triple(newUuid, newRegId, identity.serialize() to pqSeed)
        }
        val classicalKeyPair = IdentityKeyPair(classical.first)
        val stores = SqlStores(db, classicalKeyPair, registrationId)
        return Opened(stores, uuid, registrationId, wasReset, unlockedDeviceRequired)
    }

    /**
     * "Transferir a teléfono nuevo" (owner 2026-12-28), last step on the OLD phone: the account is
     * gone from here. The "moved" flag is written FIRST (commit) so that, whatever happens next, the
     * app never silently creates a new account in its place; then the database (+ -wal/-shm), the
     * wrapped key and the Keystore entry are deleted. No reset notice: the owner did this on purpose.
     */
    fun destroyAfterTransfer() {
        notices(context).edit().putBoolean(MOVED_KEY, true).commit()
        android.database.sqlite.SQLiteDatabase.deleteDatabase(dbFile)
        keyManager.destroy()
    }

    companion object {
        private const val MOVED_KEY = "account_moved"
        private const val MOVED_LANG_KEY = "account_moved_lang"

        /** The new phone confirmed it has the account: from now on this phone never opens it again. */
        fun markMoved(context: Context, lang: String? = null) {
            // The account's language goes with it; kept (just "es"/"en") so the "transferred" screen speaks it.
            notices(context).edit().putBoolean(MOVED_KEY, true).apply { if (lang == "es" || lang == "en") putString(MOVED_LANG_KEY, lang) }.commit()
        }

        /** The language the moved account used ("es"/"en"), or null if unknown. */
        fun movedLang(context: Context): String? = notices(context).getString(MOVED_LANG_KEY, null)

        /** Deletes whatever is left of a moved account (a phone that died between the confirmation and the wipe). */
        fun wipeAfterMove(context: Context, dbName: String = "chat.db") {
            val f = context.getDatabasePath(dbName)
            if (f.exists()) android.database.sqlite.SQLiteDatabase.deleteDatabase(f)
            DbKeyManager(context).destroy()
        }

        /** True after this phone handed its account to a new phone, until the owner starts a new account here. */
        fun accountMoved(context: Context): Boolean = notices(context).getBoolean(MOVED_KEY, false)

        /** The owner chose to start a brand-new account on this (old) phone. Wipes any leftover first. */
        fun startFreshAfterMove(context: Context, dbName: String = "chat.db") {
            android.database.sqlite.SQLiteDatabase.deleteDatabase(context.getDatabasePath(dbName))
            DbKeyManager(context).destroy()
            notices(context).edit().remove(MOVED_KEY).remove(MOVED_LANG_KEY).commit()
        }

        private fun notices(context: Context) = context.getSharedPreferences("fcyber_notices", Context.MODE_PRIVATE)
        private fun resetKey(dbName: String) = "reset_pending_$dbName"

        /** True from the moment an account with data was wiped until the user has seen the notice. */
        fun resetNoticePending(context: Context, dbName: String = "chat.db"): Boolean =
            notices(context).getBoolean(resetKey(dbName), false)

        /** The user saw (and closed) the "your account was reset" notice. */
        fun clearResetNotice(context: Context, dbName: String = "chat.db") {
            notices(context).edit().remove(resetKey(dbName)).commit()
        }
    }

    /** The 32-byte ML-DSA seed for the own identity (`:core:crypto`'s `pqIdentityFromSeed` re-derives the rest). */
    fun ownPqSeed(db: net.zetetic.database.sqlcipher.SQLiteDatabase): ByteArray =
        db.rawQuery("SELECT pq_seed FROM own_identity WHERE id = 1", null).use { c ->
            check(c.moveToFirst()) { "own_identity row missing" }
            c.getBlob(0)
        }
}
