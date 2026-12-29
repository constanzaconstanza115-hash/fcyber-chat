package com.fcyber.chat.core.store

import net.zetetic.database.sqlcipher.SQLiteDatabase

/** Audit 16 (2026-12-28): our latest sender certificate (Schema VERSION 12). See Schema.V12_STATEMENTS. */
class OwnCertStore(private val db: SQLiteDatabase) {
    // NOTE: uses `query(sql, args)`, not `rawQuery(sql, args)` -- see the warning in SqlStores.kt.
    fun get(): ByteArray? =
        db.query("SELECT cert FROM own_cert WHERE id = 0", arrayOf<Any?>()).use { c -> if (c.moveToFirst()) c.getBlob(0) else null }

    fun put(cert: ByteArray) {
        db.execSQL("INSERT OR REPLACE INTO own_cert (id, cert) VALUES (0, ?)", arrayOf<Any?>(cert))
    }
}
