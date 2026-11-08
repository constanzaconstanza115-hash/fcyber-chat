package com.fcyber.chat.app

import android.content.Context
import com.fcyber.chat.core.crypto.BUNDLE_DEFAULT_TTL_MS
import com.fcyber.chat.core.crypto.HybridIdentity
import com.fcyber.chat.core.crypto.Pinned
import com.fcyber.chat.core.crypto.PrekeyParts
import com.fcyber.chat.core.crypto.VerifyResult
import com.fcyber.chat.core.crypto.pqIdentityFromSeed
import com.fcyber.chat.core.crypto.signHybridBundle
import com.fcyber.chat.core.crypto.verifyHybridBundle
import com.fcyber.chat.core.net.RelayClient
import com.fcyber.chat.core.store.ChatStorage
import com.fcyber.chat.core.store.Contact
import com.fcyber.chat.core.store.Opened
import com.fcyber.chat.core.wire.BundleWire
import com.fcyber.chat.core.wire.BundleWire.HybridBundle
import com.fcyber.chat.core.wire.Primitives.sha256
import com.fcyber.chat.core.wire.QrWire
import com.fcyber.chat.core.wire.RelayWireV2.ServerFrame
import org.signal.libsignal.protocol.ecc.ECKeyPair
import org.signal.libsignal.protocol.kem.KEMKeyPair
import org.signal.libsignal.protocol.kem.KEMKeyType
import org.signal.libsignal.protocol.state.KyberPreKeyRecord
import org.signal.libsignal.protocol.state.PreKeyRecord
import org.signal.libsignal.protocol.state.SignedPreKeyRecord

/** Result of [ChatSession.addContactFromQr]. */
sealed class AddContactResult {
    data class Ok(val uuid: String, val alias: String) : AddContactResult()
    data class Error(val reason: String) : AddContactResult()
}

/** The Railway staging deployment from A10 (docs/PHASE_A_RESULTS.md). */
const val STAGING_RELAY_URL = "wss://chat-server-production-6dc5.up.railway.app"

/**
 * Ties the real, Keystore-backed `ChatStorage` (A6) to a real `RelayClient` (A8) and the hybrid
 * identity it needs (A4/A5) -- the wiring PRODUCTION_PLAN.md's A9 notes deliberately deferred to
 * A10. Not routed through `:core:crypto`'s `Account`/`makeBundle`/`SessionCrypto` helpers: those
 * are hard-typed to the in-memory `Stores` (A4/A5's own test/bootstrap type), and retyping them
 * to work with the real, SQLCipher-backed `SqlStores` would mean editing already-well-tested
 * crypto code for this first connectivity milestone. This builds the one bootstrap bundle the
 * same way `makeBundle` does (prekey id 1, same `PrekeyParts`/`signHybridBundle` calls -- those
 * ARE already generic, not `Account`-typed), directly against `SqlStores`, which implements the
 * same `PreKeyStore`/`SignedPreKeyStore`/`KyberPreKeyStore` interfaces `makeBundle` writes
 * through. Full prekey-pool rotation (`PrekeyManager`) is NOT wired here -- out of scope for
 * "can the app reach the real server with a real identity", worth doing before any real launch.
 */
class ChatSession(context: Context) {
    val opened: Opened = ChatStorage(context).open()
    val stores = opened.stores
    val uuid: String = opened.uuid
    val registrationId: Int = opened.registrationId

    val identity: HybridIdentity = run {
        val pqSeed = ChatStorage(context).ownPqSeed(stores.db)
        HybridIdentity(stores.identity.identityKeyPair, pqIdentityFromSeed(pqSeed))
    }

    val inboxId: ByteArray = sha256(identity.classical.publicKey.serialize())

    val relay: RelayClient = RelayClient(url = STAGING_RELAY_URL, identity = identity, uuid = uuid)

    /** Builds (and persists the private halves of) a fresh bootstrap bundle -- one prekey, id 1, same shape `makeBundle` produces. */
    fun buildOwnBundle(now: Long = System.currentTimeMillis()): HybridBundle {
        val idPriv = identity.classical.privateKey
        val pk = ECKeyPair.generate()
        stores.storePreKey(1, PreKeyRecord(1, pk))
        val spk = ECKeyPair.generate()
        val spkSig = idPriv.calculateSignature(spk.publicKey.serialize())
        stores.storeSignedPreKey(1, SignedPreKeyRecord(1, now, spk, spkSig))
        val kp = KEMKeyPair.generate(KEMKeyType.KYBER_1024)
        val kpkSig = idPriv.calculateSignature(kp.publicKey.serialize())
        stores.storeKyberPreKey(1, KyberPreKeyRecord(1, now, kp, kpkSig))
        val parts = PrekeyParts(
            pkId = 1L, pk = pk.publicKey.serialize(),
            spkId = 1L, spk = spk.publicKey.serialize(), spkSig = spkSig,
            kpkId = 1L, kpk = kp.publicKey.serialize(), kpkSig = kpkSig,
        )
        return signHybridBundle(identity, parts, reg = registrationId.toLong(), uuid = uuid, now = now, ttlMs = BUNDLE_DEFAULT_TTL_MS)
    }

    /**
     * Scanning a QR only gives us the other person's `inbox` id and the hashes to check against
     * (docs/WIRE_SPEC.md W8) -- the actual bundle (their real public keys) is fetched fresh from
     * the real server, then checked against those hashes, then cryptographically verified
     * (`verifyHybridBundle`, :core:crypto A4) before anything is trusted or saved. TOFU: the
     * first bundle we see for a `uuid` pins that identity; a later bundle for the same `uuid`
     * must match the pin (or this returns `identity_mismatch`/`rollback`), so a QR for an already
     * known contact can't quietly swap their key.
     */
    suspend fun addContactFromQr(qrText: String): AddContactResult {
        val payload = QrWire.parseQr(qrText) ?: return AddContactResult.Error("bad_qr")
        val frame = try {
            relay.getBundle(payload.inbox)
        } catch (e: Exception) {
            return AddContactResult.Error(e.message ?: "network_error")
        }
        val bundleBytes = (frame as? ServerFrame.Bundle)?.bundle
            ?: return AddContactResult.Error((frame as? ServerFrame.Error)?.reason ?: "not_found")
        val bundle: HybridBundle = BundleWire.parseBundle(bundleBytes) ?: return AddContactResult.Error("bad_bundle")
        QrWire.checkBundleAgainstQr(payload, bundle)?.let { return AddContactResult.Error(it) }

        val existing = stores.contacts.get(bundle.fields.uuid)
        val pinned = existing?.pinnedIk?.let { Pinned(it, existing.pinnedPqik!!, existing.lastIat) }
        val verify = verifyHybridBundle(bundle, pinned)
        if (verify !is VerifyResult.Ok) return AddContactResult.Error((verify as VerifyResult.Fail).reason)

        stores.contacts.upsert(
            Contact(
                uuid = bundle.fields.uuid,
                alias = payload.alias,
                pinnedIk = bundle.fields.ik,
                pinnedPqik = bundle.fields.pqik,
                lastIat = bundle.fields.iat,
                isContact = true,
            ),
        )
        return AddContactResult.Ok(bundle.fields.uuid, payload.alias)
    }
}
