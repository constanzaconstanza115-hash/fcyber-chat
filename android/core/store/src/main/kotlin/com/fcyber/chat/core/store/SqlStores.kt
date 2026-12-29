package com.fcyber.chat.core.store

import net.zetetic.database.sqlcipher.SQLiteDatabase
import org.signal.libsignal.protocol.IdentityKey
import org.signal.libsignal.protocol.IdentityKeyPair
import org.signal.libsignal.protocol.InvalidKeyIdException
import org.signal.libsignal.protocol.NoSessionException
import org.signal.libsignal.protocol.ReusedBaseKeyException
import org.signal.libsignal.protocol.SignalProtocolAddress
import org.signal.libsignal.protocol.ecc.ECPublicKey
import org.signal.libsignal.protocol.groups.state.SenderKeyRecord
import org.signal.libsignal.protocol.groups.state.SenderKeyStore
import org.signal.libsignal.protocol.state.IdentityKeyStore
import org.signal.libsignal.protocol.state.KyberPreKeyRecord
import org.signal.libsignal.protocol.state.KyberPreKeyStore
import org.signal.libsignal.protocol.state.PreKeyRecord
import org.signal.libsignal.protocol.state.PreKeyStore
import org.signal.libsignal.protocol.state.SessionRecord
import org.signal.libsignal.protocol.state.SessionStore
import org.signal.libsignal.protocol.state.SignalProtocolStore
import org.signal.libsignal.protocol.state.SignedPreKeyRecord
import org.signal.libsignal.protocol.state.SignedPreKeyStore
import java.util.UUID

/**
 * SQLCipher-backed implementations of the same libsignal store interfaces `:core:crypto`'s
 * `Stores.kt` (A5) implements in memory. Ported in spirit from packages/protocol/src/stores.ts,
 * now persistent: everything here survives a process restart because it lives in the encrypted
 * database, not a `Map`. No message tables (PRODUCTION_PLAN.md B.2).
 *
 * IMPORTANT (found on a real device, not reproducible in any desktop check): this SQLCipher
 * build's `rawQuery(String, Object...)` does NOT bind its arguments correctly -- an INSERT with
 * bound `?` args works, but a subsequent SELECT with bound `?` args against the exact same value
 * never matches (confirmed with both `Int` and `Long`, and confirmed the column's stored type is
 * genuinely `integer` via `typeof()`). `query(String, Object[])` -- the method
 * `androidx.sqlite.db.SupportSQLiteDatabase` itself declares, which this class also implements --
 * binds correctly. so every query with bind arguments here uses `query(...)`, never
 * `rawQuery(sql, args)`; `rawQuery` is only used for the handful of genuinely argument-less reads.
 */

private fun SQLiteDatabase.queryOneBlob(sql: String, args: Array<Any?>): ByteArray? {
    query(sql, args).use { c -> return if (c.moveToFirst()) c.getBlob(0) else null }
}

private fun SQLiteDatabase.existsWhere(sql: String, args: Array<Any?>): Boolean =
    query(sql, args).use { it.moveToFirst() }

class SqlSessionStore(private val db: SQLiteDatabase) : SessionStore {
    override fun loadSession(address: SignalProtocolAddress): SessionRecord? =
        db.queryOneBlob("SELECT record FROM sessions WHERE address = ?", arrayOf(address.toString()))?.let { SessionRecord(it) }

    override fun loadExistingSessions(addresses: MutableList<SignalProtocolAddress>): MutableList<SessionRecord> =
        addresses.map { a ->
            db.queryOneBlob("SELECT record FROM sessions WHERE address = ?", arrayOf(a.toString()))?.let { SessionRecord(it) }
                ?: throw NoSessionException("no_session")
        }.toMutableList()

    override fun getSubDeviceSessions(name: String): MutableList<Int> = mutableListOf()

    override fun storeSession(address: SignalProtocolAddress, record: SessionRecord) {
        db.execSQL("INSERT OR REPLACE INTO sessions (address, record) VALUES (?, ?)", arrayOf(address.toString(), record.serialize()))
    }

    override fun containsSession(address: SignalProtocolAddress): Boolean = has(address)
    override fun deleteSession(address: SignalProtocolAddress) { db.execSQL("DELETE FROM sessions WHERE address = ?", arrayOf(address.toString())) }
    override fun deleteAllSessions(name: String) { db.execSQL("DELETE FROM sessions WHERE address = ? OR address LIKE ?", arrayOf<Any?>(name, "$name.%")) }

    fun has(address: SignalProtocolAddress): Boolean = db.existsWhere("SELECT 1 FROM sessions WHERE address = ?", arrayOf(address.toString()))
}

class SqlIdentityStore(private val db: SQLiteDatabase, private val ownIdentity: IdentityKeyPair, private val registrationId: Int) : IdentityKeyStore {
    override fun getIdentityKeyPair(): IdentityKeyPair = ownIdentity
    override fun getLocalRegistrationId(): Int = registrationId

    override fun saveIdentity(address: SignalProtocolAddress, identityKey: IdentityKey): IdentityKeyStore.IdentityChange {
        val old = db.queryOneBlob("SELECT identity_key FROM identities WHERE address = ?", arrayOf(address.toString()))
        val nu = identityKey.serialize()
        db.execSQL("INSERT OR REPLACE INTO identities (address, identity_key) VALUES (?, ?)", arrayOf(address.toString(), nu))
        return if (old != null && !old.contentEquals(nu)) IdentityKeyStore.IdentityChange.REPLACED_EXISTING else IdentityKeyStore.IdentityChange.NEW_OR_UNCHANGED
    }

    // Trust on first use; a DIFFERENT key than the stored one is refused until the app re-trusts.
    override fun isTrustedIdentity(address: SignalProtocolAddress, identityKey: IdentityKey, direction: IdentityKeyStore.Direction): Boolean {
        val old = db.queryOneBlob("SELECT identity_key FROM identities WHERE address = ?", arrayOf(address.toString())) ?: return true
        return old.contentEquals(identityKey.serialize())
    }

    override fun getIdentity(address: SignalProtocolAddress): IdentityKey? =
        db.queryOneBlob("SELECT identity_key FROM identities WHERE address = ?", arrayOf(address.toString()))?.let { IdentityKey(it) }

    /** Pin a contact's classical key (used after the QR check) so a different key is refused later. */
    fun pin(address: SignalProtocolAddress, key: IdentityKey) {
        db.execSQL("INSERT OR REPLACE INTO identities (address, identity_key) VALUES (?, ?)", arrayOf(address.toString(), key.serialize()))
    }
    fun retrust(address: SignalProtocolAddress, key: IdentityKey) = pin(address, key)
}

class SqlPreKeyStore(private val db: SQLiteDatabase) : PreKeyStore {
    override fun loadPreKey(preKeyId: Int): PreKeyRecord =
        db.queryOneBlob("SELECT record FROM prekeys WHERE id = ?", arrayOf<Any?>(preKeyId))?.let { PreKeyRecord(it) } ?: throw InvalidKeyIdException("no_prekey")
    override fun storePreKey(preKeyId: Int, record: PreKeyRecord) { db.execSQL("INSERT OR REPLACE INTO prekeys (id, record) VALUES (?, ?)", arrayOf(preKeyId, record.serialize())) }
    override fun containsPreKey(preKeyId: Int): Boolean = has(preKeyId)
    override fun removePreKey(preKeyId: Int) { db.execSQL("DELETE FROM prekeys WHERE id = ?", arrayOf<Any?>(preKeyId)) }

    fun has(id: Int): Boolean = db.existsWhere("SELECT 1 FROM prekeys WHERE id = ?", arrayOf<Any?>(id))
}

class SqlSignedPreKeyStore(private val db: SQLiteDatabase) : SignedPreKeyStore {
    override fun loadSignedPreKey(signedPreKeyId: Int): SignedPreKeyRecord =
        db.queryOneBlob("SELECT record FROM signed_prekeys WHERE id = ?", arrayOf<Any?>(signedPreKeyId))?.let { SignedPreKeyRecord(it) } ?: throw InvalidKeyIdException("no_signed_prekey")
    override fun loadSignedPreKeys(): MutableList<SignedPreKeyRecord> =
        db.rawQuery("SELECT record FROM signed_prekeys", null).use { c ->
            val out = mutableListOf<SignedPreKeyRecord>()
            while (c.moveToNext()) out += SignedPreKeyRecord(c.getBlob(0))
            out
        }
    override fun storeSignedPreKey(signedPreKeyId: Int, record: SignedPreKeyRecord) { db.execSQL("INSERT OR REPLACE INTO signed_prekeys (id, record) VALUES (?, ?)", arrayOf(signedPreKeyId, record.serialize())) }
    override fun containsSignedPreKey(signedPreKeyId: Int): Boolean = has(signedPreKeyId)
    override fun removeSignedPreKey(signedPreKeyId: Int) { remove(signedPreKeyId) }

    fun has(id: Int): Boolean = db.existsWhere("SELECT 1 FROM signed_prekeys WHERE id = ?", arrayOf<Any?>(id))
    fun remove(id: Int) { db.execSQL("DELETE FROM signed_prekeys WHERE id = ?", arrayOf<Any?>(id)) }
}

class SqlKyberPreKeyStore(private val db: SQLiteDatabase) : KyberPreKeyStore {
    override fun loadKyberPreKey(kyberPreKeyId: Int): KyberPreKeyRecord =
        db.queryOneBlob("SELECT record FROM kyber_prekeys WHERE id = ?", arrayOf<Any?>(kyberPreKeyId))?.let { KyberPreKeyRecord(it) } ?: throw InvalidKeyIdException("no_kyber_prekey")
    override fun loadKyberPreKeys(): MutableList<KyberPreKeyRecord> =
        db.rawQuery("SELECT record FROM kyber_prekeys", null).use { c ->
            val out = mutableListOf<KyberPreKeyRecord>()
            while (c.moveToNext()) out += KyberPreKeyRecord(c.getBlob(0))
            out
        }
    override fun storeKyberPreKey(kyberPreKeyId: Int, record: KyberPreKeyRecord) {
        db.execSQL(
            "INSERT OR REPLACE INTO kyber_prekeys (id, record, is_last_resort) VALUES (?, ?, COALESCE((SELECT is_last_resort FROM kyber_prekeys WHERE id = ?), 0))",
            arrayOf(kyberPreKeyId, record.serialize(), kyberPreKeyId),
        )
    }
    override fun containsKyberPreKey(kyberPreKeyId: Int): Boolean = has(kyberPreKeyId)
    override fun markKyberPreKeyUsed(kyberPreKeyId: Int, signedPreKeyId: Int, baseKey: ECPublicKey) {
        val base = baseKey.serialize().toHex()
        if (isLastResort(kyberPreKeyId)) {
            val exists = db.existsWhere(
                "SELECT 1 FROM kyber_used_triples WHERE kyber_id = ? AND signed_prekey_id = ? AND base_key_hex = ?",
                arrayOf<Any?>(kyberPreKeyId, signedPreKeyId, base),
            )
            if (exists) throw ReusedBaseKeyException("kyber_last_resort_replay")
            db.execSQL("INSERT INTO kyber_used_triples (kyber_id, signed_prekey_id, base_key_hex) VALUES (?, ?, ?)", arrayOf<Any?>(kyberPreKeyId, signedPreKeyId, base))
            return // the key itself stays until it is rotated out
        }
        db.execSQL("DELETE FROM kyber_prekeys WHERE id = ?", arrayOf<Any?>(kyberPreKeyId)) // one-time Kyber key
    }

    fun has(id: Int): Boolean = db.existsWhere("SELECT 1 FROM kyber_prekeys WHERE id = ?", arrayOf<Any?>(id))
    fun isLastResort(id: Int): Boolean =
        db.query("SELECT is_last_resort FROM kyber_prekeys WHERE id = ?", arrayOf<Any?>(id)).use { c -> c.moveToFirst() && c.getInt(0) != 0 }
    fun markLastResort(id: Int) { db.execSQL("UPDATE kyber_prekeys SET is_last_resort = 1 WHERE id = ?", arrayOf<Any?>(id)) }
    /** Rotation: delete a key (one-time or last-resort) and forget its replay record. */
    fun remove(id: Int) {
        db.execSQL("DELETE FROM kyber_prekeys WHERE id = ?", arrayOf<Any?>(id))
        db.execSQL("DELETE FROM kyber_used_triples WHERE kyber_id = ?", arrayOf<Any?>(id))
    }

    private fun ByteArray.toHex(): String {
        val sb = StringBuilder(size * 2)
        for (b in this) sb.append("%02x".format(b))
        return sb.toString()
    }
}

/** No group messaging in this phase; required only to satisfy `SignalProtocolStore`. */
private class NoopSenderKeyStore : SenderKeyStore {
    override fun storeSenderKey(sender: SignalProtocolAddress, distributionId: UUID, record: SenderKeyRecord) {}
    override fun loadSenderKey(sender: SignalProtocolAddress, distributionId: UUID): SenderKeyRecord? = null
}

class SqlStores(val db: SQLiteDatabase, ownIdentity: IdentityKeyPair, registrationId: Int) : SignalProtocolStore {
    val session = SqlSessionStore(db)
    val identity = SqlIdentityStore(db, ownIdentity, registrationId)
    val pre = SqlPreKeyStore(db)
    val signed = SqlSignedPreKeyStore(db)
    val kyber = SqlKyberPreKeyStore(db)
    val contacts = ContactStore(db)
    val consent = ConsentStore(db)
    val profile = ProfileStore(db)
    val unopened = UnopenedStore(db)
    val outbox = OutboxStore(db)
    val groups = GroupStore(db)
    val blocked = BlockStore(db)
    val invites = InviteStore(db)
    val requests = MessageRequestStore(db)
    val chatPrefs = ChatPrefsStore(db)
    val keyChanges = KeyChangeStore(db)
    val ownCert = OwnCertStore(db)
    val moves = MoveStore(db)

    /** Runs [block] in one database transaction (all of it or nothing). */
    fun <T> transaction(block: () -> T): T {
        db.beginTransaction()
        try {
            val r = block()
            db.setTransactionSuccessful()
            return r
        } finally {
            db.endTransaction()
        }
    }
    private val senderKey = NoopSenderKeyStore()

    override fun getIdentityKeyPair(): IdentityKeyPair = identity.identityKeyPair
    override fun getLocalRegistrationId(): Int = identity.localRegistrationId
    override fun saveIdentity(address: SignalProtocolAddress, identityKey: IdentityKey) = identity.saveIdentity(address, identityKey)
    override fun isTrustedIdentity(address: SignalProtocolAddress, identityKey: IdentityKey, direction: IdentityKeyStore.Direction) =
        identity.isTrustedIdentity(address, identityKey, direction)
    override fun getIdentity(address: SignalProtocolAddress): IdentityKey? = identity.getIdentity(address)

    override fun loadPreKey(preKeyId: Int): PreKeyRecord = pre.loadPreKey(preKeyId)
    override fun storePreKey(preKeyId: Int, record: PreKeyRecord) = pre.storePreKey(preKeyId, record)
    override fun containsPreKey(preKeyId: Int): Boolean = pre.containsPreKey(preKeyId)
    override fun removePreKey(preKeyId: Int) = pre.removePreKey(preKeyId)

    override fun loadSession(address: SignalProtocolAddress): SessionRecord? = session.loadSession(address)
    override fun loadExistingSessions(addresses: MutableList<SignalProtocolAddress>) = session.loadExistingSessions(addresses)
    override fun getSubDeviceSessions(name: String) = session.getSubDeviceSessions(name)
    override fun storeSession(address: SignalProtocolAddress, record: SessionRecord) = session.storeSession(address, record)
    override fun containsSession(address: SignalProtocolAddress): Boolean = session.containsSession(address)
    override fun deleteSession(address: SignalProtocolAddress) = session.deleteSession(address)
    override fun deleteAllSessions(name: String) = session.deleteAllSessions(name)

    override fun loadSignedPreKey(signedPreKeyId: Int): SignedPreKeyRecord = signed.loadSignedPreKey(signedPreKeyId)
    override fun loadSignedPreKeys() = signed.loadSignedPreKeys()
    override fun storeSignedPreKey(signedPreKeyId: Int, record: SignedPreKeyRecord) = signed.storeSignedPreKey(signedPreKeyId, record)
    override fun containsSignedPreKey(signedPreKeyId: Int): Boolean = signed.containsSignedPreKey(signedPreKeyId)
    override fun removeSignedPreKey(signedPreKeyId: Int) = signed.removeSignedPreKey(signedPreKeyId)

    override fun loadKyberPreKey(kyberPreKeyId: Int): KyberPreKeyRecord = kyber.loadKyberPreKey(kyberPreKeyId)
    override fun loadKyberPreKeys() = kyber.loadKyberPreKeys()
    override fun storeKyberPreKey(kyberPreKeyId: Int, record: KyberPreKeyRecord) = kyber.storeKyberPreKey(kyberPreKeyId, record)
    override fun containsKyberPreKey(kyberPreKeyId: Int): Boolean = kyber.containsKyberPreKey(kyberPreKeyId)
    override fun markKyberPreKeyUsed(kyberPreKeyId: Int, signedPreKeyId: Int, baseKey: ECPublicKey) = kyber.markKyberPreKeyUsed(kyberPreKeyId, signedPreKeyId, baseKey)

    override fun storeSenderKey(sender: SignalProtocolAddress, distributionId: UUID, record: SenderKeyRecord) = senderKey.storeSenderKey(sender, distributionId, record)
    override fun loadSenderKey(sender: SignalProtocolAddress, distributionId: UUID): SenderKeyRecord? = senderKey.loadSenderKey(sender, distributionId)
}
