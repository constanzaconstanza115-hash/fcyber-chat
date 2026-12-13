package com.fcyber.chat.core.store

import net.zetetic.database.sqlcipher.SQLiteDatabase

/**
 * A scanned-in-person contact's pinned identity (classical + PQ) and the last bundle `iat` seen
 * from them (rollback check). [alias] is what THEY called themselves when added (captured once,
 * from their QR or their first message's bundle -- never updated afterward, even if they later
 * rename themselves); [nickname], if set, is a purely local override the owner of THIS phone
 * chose, same idea as renaming a contact in an address book. Display code should prefer
 * `nickname ?: alias ?: uuid`.
 */
class Contact(val uuid: String, val alias: String?, val nickname: String? = null, val pinnedIk: ByteArray?, val pinnedPqik: ByteArray?, val lastIat: Long?, val isContact: Boolean, val fullName: String? = null) {
    val displayName: String get() = nickname ?: fullName ?: alias ?: uuid
}

class ContactStore(private val db: SQLiteDatabase) {
    // NOTE: uses `query(sql, args)`, not `rawQuery(sql, args)` -- see the warning in SqlStores.kt.
    fun get(uuid: String): Contact? =
        db.query("SELECT uuid, alias, nickname, pinned_ik, pinned_pqik, last_iat, is_contact, full_name FROM contacts WHERE uuid = ?", arrayOf<Any?>(uuid)).use { c ->
            if (!c.moveToFirst()) null else rowToContact(c)
        }

    fun all(): List<Contact> =
        db.rawQuery("SELECT uuid, alias, nickname, pinned_ik, pinned_pqik, last_iat, is_contact, full_name FROM contacts", null).use { c ->
            val out = mutableListOf<Contact>()
            while (c.moveToNext()) out += rowToContact(c)
            out
        }

    /** Preserves whatever [Contact.nickname] already exists for this uuid -- only [setNickname] changes it, never a re-add/re-verify upsert. */
    fun upsert(contact: Contact) {
        val existing = get(contact.uuid)
        db.execSQL(
            "INSERT OR REPLACE INTO contacts (uuid, alias, nickname, pinned_ik, pinned_pqik, last_iat, is_contact, full_name) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
            arrayOf(contact.uuid, contact.alias, existing?.nickname, contact.pinnedIk, contact.pinnedPqik, contact.lastIat, if (contact.isContact) 1 else 0, existing?.fullName),
        )
    }

    /** A purely local rename -- never sent anywhere, never affects what this contact calls themselves on their own phone. */
    fun setNickname(uuid: String, nickname: String?) {
        db.execSQL("UPDATE contacts SET nickname = ? WHERE uuid = ?", arrayOf<Any?>(nickname, uuid))
    }

    /** Optional full name the owner types for a contact -- purely local, never sent, never changed by a re-add. */
    fun setFullName(uuid: String, fullName: String?) {
        db.execSQL("UPDATE contacts SET full_name = ? WHERE uuid = ?", arrayOf<Any?>(fullName, uuid))
    }

    /**
     * Fills in the contact's self-declared name learned after the fact -- specifically from an
     * `IntroWire` record (owner 2026-11-29): a contact auto-added from an incoming message starts
     * with `alias = null` (the bundle carries no name), so without this it showed as the raw uuid.
     * Never touches the local [Contact.nickname], so an owner's own rename always wins.
     */
    fun setAlias(uuid: String, alias: String?) {
        db.execSQL("UPDATE contacts SET alias = ? WHERE uuid = ?", arrayOf<Any?>(alias, uuid))
    }

    /** Advances the rollback watermark; never moves it backwards. */
    fun recordSeenIat(uuid: String, iat: Long) {
        db.execSQL("UPDATE contacts SET last_iat = ? WHERE uuid = ? AND (last_iat IS NULL OR last_iat < ?)", arrayOf<Any?>(iat, uuid, iat))
    }

    fun remove(uuid: String) { db.execSQL("DELETE FROM contacts WHERE uuid = ?", arrayOf(uuid)) }

    private fun rowToContact(c: android.database.Cursor): Contact = Contact(
        uuid = c.getString(0),
        alias = if (c.isNull(1)) null else c.getString(1),
        nickname = if (c.isNull(2)) null else c.getString(2),
        pinnedIk = if (c.isNull(3)) null else c.getBlob(3),
        pinnedPqik = if (c.isNull(4)) null else c.getBlob(4),
        lastIat = if (c.isNull(5)) null else c.getLong(5),
        isContact = c.getInt(6) != 0,
        fullName = if (c.isNull(7)) null else c.getString(7),
    )
}
