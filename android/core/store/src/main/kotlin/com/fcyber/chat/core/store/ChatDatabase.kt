package com.fcyber.chat.core.store

import android.content.Context
import net.zetetic.database.sqlcipher.SQLiteDatabase
import net.zetetic.database.sqlcipher.SQLiteOpenHelper

/** Opens (or creates) the encrypted database with the key `DbKeyManager` produced. */
class ChatDatabase(context: Context, name: String, password: ByteArray) :
    SQLiteOpenHelper(context, name, password, null, Schema.VERSION, Schema.VERSION, null, null, false) {

    companion object {
        // net.zetetic:sqlcipher-android 4.19.1 does not auto-load its native library (verified:
        // its bytecode has no System.loadLibrary call anywhere) -- the app must do it itself,
        // once, before the first database open. Loading it more than once is harmless.
        init {
            System.loadLibrary("sqlcipher")
        }
    }

    override fun onCreate(db: SQLiteDatabase) = Schema.create(db)
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // No prior version exists yet; nothing to migrate.
    }
}
