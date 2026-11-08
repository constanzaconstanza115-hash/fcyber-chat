package com.fcyber.chat.core.store

import net.zetetic.database.sqlcipher.SQLiteDatabase

/** A scanned-in-person contact's pinned identity (classical + PQ) and the last bundle `iat` seen from them (rollback check). */
class Contact(val uuid: String, val alias: String?, val pinnedIk: ByteArray?, val pinnedPqik: ByteArray?, val lastIat: Long?, val isContact: Boolean)

class ContactStore(private val db: SQLiteDatabase) {
    // NOTE: uses `query(sql, args)`, not `rawQuery(sql, args)` -- see the warning in SqlStores.kt.
    fun get(uuid: String): Contact? =
        db.query("SELECT uuid, alias, pinned_ik, pinned_pqik, last_iat, is_contact FROM contacts WHERE uuid = ?", arrayOf<Any?>(uuid)).use { c ->
            if (!c.moveToFirst()) null else rowToContact(c)
        }

    fun all(): List<Contact> =
        db.rawQuery("SELECT uuid, alias, pinned_ik, pinned_pqik, last_iat, is_contact FROM contacts", null).use { c ->
            val out = mutableListOf<Contact>()
            while (c.moveToNext()) out += rowToContact(c)
            out
        }

    fun upsert(contact: Contact) {
        db.execSQL(
            "INSERT OR REPLACE INTO contacts (uuid, alias, pinned_ik, pinned_pqik, last_iat, is_contact) VALUES (?, ?, ?, ?, ?, ?)",
            arrayOf(contact.uuid, contact.alias, contact.pinnedIk, contact.pinnedPqik, contact.lastIat, if (contact.isContact) 1 else 0),
        )
    }

    /** Advances the rollback watermark; never moves it backwards. */
    fun recordSeenIat(uuid: String, iat: Long) {
        db.execSQL("UPDATE contacts SET last_iat = ? WHERE uuid = ? AND (last_iat IS NULL OR last_iat < ?)", arrayOf<Any?>(iat, uuid, iat))
    }

    fun remove(uuid: String) { db.execSQL("DELETE FROM contacts WHERE uuid = ?", arrayOf(uuid)) }

    private fun rowToContact(c: android.database.Cursor): Contact = Contact(
        uuid = c.getString(0),
        alias = if (c.isNull(1)) null else c.getString(1),
        pinnedIk = if (c.isNull(2)) null else c.getBlob(2),
        pinnedPqik = if (c.isNull(3)) null else c.getBlob(3),
        lastIat = if (c.isNull(4)) null else c.getLong(4),
        isContact = c.getInt(5) != 0,
    )
}
