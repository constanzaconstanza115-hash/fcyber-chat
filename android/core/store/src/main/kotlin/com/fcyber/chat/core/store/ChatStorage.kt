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
        // Audit 21: also the -wal / -shm / -journal files written under the old key.
        android.database.sqlite.SQLiteDatabase.deleteDatabase(dbFile)
        val ready = keyManager.reset()
        return openWith(ready.key, wasReset = true, ready.unlockedDeviceRequired)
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

    /** The 32-byte ML-DSA seed for the own identity (`:core:crypto`'s `pqIdentityFromSeed` re-derives the rest). */
    fun ownPqSeed(db: net.zetetic.database.sqlcipher.SQLiteDatabase): ByteArray =
        db.rawQuery("SELECT pq_seed FROM own_identity WHERE id = 1", null).use { c ->
            check(c.moveToFirst()) { "own_identity row missing" }
            c.getBlob(0)
        }
}
