package com.fcyber.chat.core.crypto

import org.signal.libsignal.protocol.IdentityKey
import org.signal.libsignal.protocol.IdentityKeyPair
import org.signal.libsignal.protocol.InvalidKeyIdException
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
import java.util.concurrent.ConcurrentHashMap

/**
 * In-memory libsignal stores. Nothing is ever written to disk. Ported from
 * packages/protocol/src/stores.ts. The Java bindings are synchronous callback interfaces (unlike
 * the async TS ones), and `SignalProtocolStore` additionally requires a `SenderKeyStore` (group
 * messaging) that this phase does not use -- implemented as a plain, empty-of-real-logic map so
 * the combined interface is satisfiable; no production code path calls it yet.
 */
class MemSessionStore : SessionStore {
    val m = ConcurrentHashMap<String, ByteArray>()
    override fun loadSession(address: SignalProtocolAddress): SessionRecord? = m[address.toString()]?.let { SessionRecord(it) }
    override fun loadExistingSessions(addresses: MutableList<SignalProtocolAddress>): MutableList<SessionRecord> =
        addresses.map { a -> m[a.toString()]?.let { SessionRecord(it) } ?: throw org.signal.libsignal.protocol.NoSessionException("no_session") }.toMutableList()
    override fun getSubDeviceSessions(name: String): MutableList<Int> = mutableListOf()
    override fun storeSession(address: SignalProtocolAddress, record: SessionRecord) { m[address.toString()] = record.serialize() }
    override fun containsSession(address: SignalProtocolAddress): Boolean = m.containsKey(address.toString())
    override fun deleteSession(address: SignalProtocolAddress) { m.remove(address.toString()) }
    override fun deleteAllSessions(name: String) { m.keys.removeAll { it.startsWith("$name.") } }

    fun has(address: SignalProtocolAddress): Boolean = m.containsKey(address.toString())
    fun rawBytes(address: SignalProtocolAddress): ByteArray? = m[address.toString()]?.copyOf()
    fun setRaw(address: SignalProtocolAddress, bytes: ByteArray) { m[address.toString()] = bytes.copyOf() }
    fun wipe() { for (v in m.values) v.fill(0); m.clear() }
}

class MemIdentityStore(identityKeyPair: IdentityKeyPair, private val regId: Int) : IdentityKeyStore {
    val known = ConcurrentHashMap<String, ByteArray>()
    private var kp: IdentityKeyPair? = identityKeyPair

    override fun getIdentityKeyPair(): IdentityKeyPair = kp ?: error("wiped")
    override fun getLocalRegistrationId(): Int = regId
    override fun saveIdentity(address: SignalProtocolAddress, identityKey: IdentityKey): IdentityKeyStore.IdentityChange {
        val k = address.toString()
        val old = known[k]
        val nu = identityKey.serialize()
        known[k] = nu
        return if (old != null && !old.contentEquals(nu)) IdentityKeyStore.IdentityChange.REPLACED_EXISTING else IdentityKeyStore.IdentityChange.NEW_OR_UNCHANGED
    }
    // Trust on first use; a DIFFERENT key than the stored one is refused until the app re-trusts.
    override fun isTrustedIdentity(address: SignalProtocolAddress, identityKey: IdentityKey, direction: IdentityKeyStore.Direction): Boolean {
        val old = known[address.toString()] ?: return true
        return old.contentEquals(identityKey.serialize())
    }
    override fun getIdentity(address: SignalProtocolAddress): IdentityKey? = known[address.toString()]?.let { IdentityKey(it) }

    /** Pin a contact's classical key (used after the QR check) so a different key is refused later. */
    fun pin(address: SignalProtocolAddress, key: IdentityKey) { known[address.toString()] = key.serialize() }
    /** The explicit "user accepted the new safety number" action. */
    fun retrust(address: SignalProtocolAddress, key: IdentityKey) = pin(address, key)
    fun wipe() { known.clear(); kp = null }
}

class MemPreKeyStore : PreKeyStore {
    val m = ConcurrentHashMap<Int, ByteArray>()
    override fun loadPreKey(preKeyId: Int): PreKeyRecord = m[preKeyId]?.let { PreKeyRecord(it) } ?: throw InvalidKeyIdException("no_prekey")
    override fun storePreKey(preKeyId: Int, record: PreKeyRecord) { m[preKeyId] = record.serialize() }
    override fun containsPreKey(preKeyId: Int): Boolean = m.containsKey(preKeyId)
    override fun removePreKey(preKeyId: Int) { m.remove(preKeyId)?.fill(0) }

    fun has(id: Int): Boolean = m.containsKey(id)
    fun wipe() { for (v in m.values) v.fill(0); m.clear() }
}

class MemSignedPreKeyStore : SignedPreKeyStore {
    val m = ConcurrentHashMap<Int, ByteArray>()
    override fun loadSignedPreKey(signedPreKeyId: Int): SignedPreKeyRecord = m[signedPreKeyId]?.let { SignedPreKeyRecord(it) } ?: throw InvalidKeyIdException("no_signed_prekey")
    override fun loadSignedPreKeys(): MutableList<SignedPreKeyRecord> = m.values.map { SignedPreKeyRecord(it) }.toMutableList()
    override fun storeSignedPreKey(signedPreKeyId: Int, record: SignedPreKeyRecord) { m[signedPreKeyId] = record.serialize() }
    override fun containsSignedPreKey(signedPreKeyId: Int): Boolean = m.containsKey(signedPreKeyId)
    override fun removeSignedPreKey(signedPreKeyId: Int) { m.remove(signedPreKeyId)?.fill(0) }

    fun has(id: Int): Boolean = m.containsKey(id)
    fun remove(id: Int) { m.remove(id)?.fill(0) }
    fun wipe() { for (v in m.values) v.fill(0); m.clear() }
}

class MemKyberPreKeyStore : KyberPreKeyStore {
    val m = ConcurrentHashMap<Int, ByteArray>()
    val used = mutableListOf<Triple<Int, Int, String>>()
    /** Ids of LAST-RESORT keys: not deleted when used, but a (key id, signed prekey id, base key) triple can be used only once. */
    val lastResort = mutableSetOf<Int>()
    private val usedTriples = mutableSetOf<String>()

    override fun loadKyberPreKey(kyberPreKeyId: Int): KyberPreKeyRecord = m[kyberPreKeyId]?.let { KyberPreKeyRecord(it) } ?: throw InvalidKeyIdException("no_kyber_prekey")
    override fun loadKyberPreKeys(): MutableList<KyberPreKeyRecord> = m.values.map { KyberPreKeyRecord(it) }.toMutableList()
    override fun storeKyberPreKey(kyberPreKeyId: Int, record: KyberPreKeyRecord) { m[kyberPreKeyId] = record.serialize() }
    override fun containsKyberPreKey(kyberPreKeyId: Int): Boolean = m.containsKey(kyberPreKeyId)
    override fun markKyberPreKeyUsed(kyberPreKeyId: Int, signedPreKeyId: Int, baseKey: ECPublicKey) {
        val base = baseKey.serialize().toHexString()
        if (kyberPreKeyId in lastResort) {
            val t = "$kyberPreKeyId/$signedPreKeyId/$base"
            if (!usedTriples.add(t)) throw ReusedBaseKeyException("kyber_last_resort_replay")
            used += Triple(kyberPreKeyId, signedPreKeyId, base)
            return // the key itself stays until it is rotated out
        }
        used += Triple(kyberPreKeyId, signedPreKeyId, base)
        m.remove(kyberPreKeyId)?.fill(0) // one-time Kyber key
    }

    fun has(id: Int): Boolean = m.containsKey(id)
    /** Rotation: delete a key (one-time or last-resort) and forget its replay record. */
    fun remove(id: Int) {
        m.remove(id)?.fill(0)
        if (lastResort.remove(id)) usedTriples.removeAll { it.startsWith("$id/") }
    }
    fun wipe() { for (v in m.values) v.fill(0); m.clear(); used.clear(); lastResort.clear(); usedTriples.clear() }
}

/** No group messaging in this phase; required only to satisfy `SignalProtocolStore`. */
private class NoopSenderKeyStore : SenderKeyStore {
    override fun storeSenderKey(sender: SignalProtocolAddress, distributionId: UUID, record: SenderKeyRecord) {}
    override fun loadSenderKey(sender: SignalProtocolAddress, distributionId: UUID): SenderKeyRecord? = null
}

class Stores(identityKeyPair: IdentityKeyPair, registrationId: Int) : SignalProtocolStore {
    val session = MemSessionStore()
    val identity = MemIdentityStore(identityKeyPair, registrationId)
    val pre = MemPreKeyStore()
    val signed = MemSignedPreKeyStore()
    val kyber = MemKyberPreKeyStore()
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

    fun wipe() { session.wipe(); identity.wipe(); pre.wipe(); signed.wipe(); kyber.wipe() }
}

private fun ByteArray.toHexString(): String {
    val sb = StringBuilder(size * 2)
    for (b in this) sb.append("%02x".format(b))
    return sb.toString()
}
