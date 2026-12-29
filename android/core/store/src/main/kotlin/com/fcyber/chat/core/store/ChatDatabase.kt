package com.fcyber.chat.core.store

import android.content.Context
import net.zetetic.database.sqlcipher.SQLiteDatabase
import net.zetetic.database.sqlcipher.SQLiteOpenHelper

/** See [ChatDatabase]'s doc comment -- never set this to `Schema.VERSION`. */
private const val MIN_SUPPORTED_VERSION = 1

/**
 * Opens (or creates) the encrypted database with the key `DbKeyManager` produced.
 *
 * The constructor's 6th argument is `minimumSupportedVersion`, NOT a second copy of the current
 * version: net.zetetic's `SQLiteOpenHelper` wipes and recreates the database outright, instead of
 * calling [onUpgrade], whenever the file's stored version is below this number. Passing
 * `Schema.VERSION` here (as an earlier version of this file did) means every real schema bump
 * wipes every existing install's data instead of migrating it -- found 2026-11-09 when adding the
 * `nickname` column broke existing installs with "no such column: nickname" (`onUpgrade` never
 * ran). This stays `MIN_SUPPORTED_VERSION` (1) permanently unless the project deliberately decides
 * to stop supporting pre-nickname databases, with full awareness that doing so wipes them.
 */
class ChatDatabase(context: Context, name: String, password: ByteArray) :
    SQLiteOpenHelper(context, name, password, null, Schema.VERSION, MIN_SUPPORTED_VERSION, null, null, false) {

    companion object {
        // net.zetetic:sqlcipher-android (4.19.1, rechecked 4.21.0 on 2026-12-28) does not auto-load its native library (verified:
        // its bytecode has no System.loadLibrary call anywhere) -- the app must do it itself,
        // once, before the first database open. Loading it more than once is harmless.
        init {
            System.loadLibrary("sqlcipher")
        }
    }

    override fun onCreate(db: SQLiteDatabase) = Schema.create(db)
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Schema.migrate(db, oldVersion)
    override fun onOpen(db: SQLiteDatabase) = Schema.enableSecureDelete(db)
}
