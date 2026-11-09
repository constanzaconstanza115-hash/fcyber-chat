package com.fcyber.chat.core.crypto

import com.fcyber.chat.core.wire.BundleWire.HybridBundle
import org.signal.libsignal.protocol.IdentityKey
import org.signal.libsignal.protocol.SessionBuilder
import org.signal.libsignal.protocol.SessionCipher
import org.signal.libsignal.protocol.SignalProtocolAddress
import org.signal.libsignal.protocol.state.SignalProtocolStore
import org.signal.libsignal.protocol.ecc.ECKeyPair
import org.signal.libsignal.protocol.ecc.ECPublicKey
import org.signal.libsignal.protocol.kem.KEMKeyPair
import org.signal.libsignal.protocol.kem.KEMKeyType
import org.signal.libsignal.protocol.kem.KEMPublicKey
import org.signal.libsignal.protocol.message.CiphertextMessage
import org.signal.libsignal.protocol.message.PreKeySignalMessage
import org.signal.libsignal.protocol.message.SignalMessage
import org.signal.libsignal.protocol.state.KyberPreKeyRecord
import org.signal.libsignal.protocol.state.PreKeyBundle
import org.signal.libsignal.protocol.state.PreKeyRecord
import org.signal.libsignal.protocol.state.SignedPreKeyRecord

/** Errors carry a code, never data. Ported from packages/protocol/src/session.ts `ChatError`. */
class ChatError(val code: String) : Exception(code)

/**
 * One-time EC prekey, signed prekey and ML-KEM-1024 prekey (private halves go into the stores),
 * then the hybrid-signed bundle. Ported from packages/protocol/src/session.ts `makeBundle`
 * (test/bootstrap helper -- production issuing goes through `PrekeyManager`).
 */
fun makeBundle(
    account: Account,
    pkId: Long = 1L,
    spkId: Long = 1L,
    kpkId: Long = 1L,
    now: Long = System.currentTimeMillis(),
    ttlMs: Long = BUNDLE_DEFAULT_TTL_MS,
): HybridBundle {
    val idPriv = account.identity.classical.privateKey
    val pk = ECKeyPair.generate()
    account.stores.pre.storePreKey(pkId.toInt(), PreKeyRecord(pkId.toInt(), pk))
    val spk = ECKeyPair.generate()
    val spkSig = idPriv.calculateSignature(spk.publicKey.serialize())
    account.stores.signed.storeSignedPreKey(spkId.toInt(), SignedPreKeyRecord(spkId.toInt(), now, spk, spkSig))
    val kp = KEMKeyPair.generate(KEMKeyType.KYBER_1024)
    val kpkSig = idPriv.calculateSignature(kp.publicKey.serialize())
    account.stores.kyber.storeKyberPreKey(kpkId.toInt(), KyberPreKeyRecord(kpkId.toInt(), now, kp, kpkSig))

    val parts = PrekeyParts(
        pkId = pkId, pk = pk.publicKey.serialize(),
        spkId = spkId, spk = spk.publicKey.serialize(), spkSig = spkSig,
        kpkId = kpkId, kpk = kp.publicKey.serialize(), kpkSig = kpkSig,
    )
    return signHybridBundle(account.identity, parts, reg = account.registrationId.toLong(), uuid = account.uuid, now = now, ttlMs = ttlMs)
}

/**
 * The hybrid gate: a bundle that fails either signature, the pinned identity or the validity
 * window never reaches libsignal. Generic over `SignalProtocolStore` (not the test/bootstrap
 * `Account`/`Stores` type) so the real, SQLCipher-backed `SqlStores` (:core:store A6) can call
 * this directly -- `Account`'s own `startSession` below just delegates to this.
 */
fun startSession(store: SignalProtocolStore, localAddress: SignalProtocolAddress, bundle: HybridBundle, pinned: Pinned? = null, now: Long = System.currentTimeMillis()) {
    val v = verifyHybridBundle(bundle, pinned = pinned, now = now)
    if (v !is VerifyResult.Ok) throw ChatError("hybrid_verify_failed:" + (v as VerifyResult.Fail).reason)
    val f = bundle.fields
    val preKeyId = if (f.pk.isNotEmpty()) f.pkId.toInt() else PreKeyBundle.NULL_PRE_KEY_ID
    val preKeyPublic: ECPublicKey? = if (f.pk.isNotEmpty()) ECPublicKey(f.pk) else null
    val lsBundle = PreKeyBundle(
        f.reg.toInt(), 1, preKeyId, preKeyPublic,
        f.spkId.toInt(), ECPublicKey(f.spk), f.spkSig,
        IdentityKey(f.ik),
        f.kpkId.toInt(), KEMPublicKey(f.kpk), f.kpkSig,
    )
    val remote = addressOf(f.uuid)
    SessionBuilder(store, remote, localAddress).process(lsBundle)
}

fun startSession(account: Account, bundle: HybridBundle, pinned: Pinned? = null, now: Long = System.currentTimeMillis()) =
    startSession(account.stores, account.address, bundle, pinned, now)

enum class CipherType { PREKEY, WHISPER }
class Cipher(val type: CipherType, val bytes: ByteArray)

/** Generic over `SignalProtocolStore` -- see [startSession]'s doc comment. */
fun encrypt(store: SignalProtocolStore, localAddress: SignalProtocolAddress, toUuid: String, plaintext: ByteArray): Cipher {
    val remote = addressOf(toUuid)
    val ct = SessionCipher(store, localAddress, remote).encrypt(plaintext)
    val type = if (ct.type == CiphertextMessage.PREKEY_TYPE) CipherType.PREKEY else CipherType.WHISPER
    return Cipher(type, ct.serialize())
}

fun encrypt(account: Account, toUuid: String, plaintext: ByteArray): Cipher =
    encrypt(account.stores, account.address, toUuid, plaintext)

/** Generic over `SignalProtocolStore` -- see [startSession]'s doc comment. */
fun decrypt(store: SignalProtocolStore, localAddress: SignalProtocolAddress, fromUuid: String, type: CipherType, bytes: ByteArray): ByteArray {
    val remote = addressOf(fromUuid)
    val cipher = SessionCipher(store, localAddress, remote)
    return if (type == CipherType.PREKEY) {
        cipher.decrypt(PreKeySignalMessage(bytes))
    } else {
        cipher.decrypt(SignalMessage(bytes))
    }
}

fun decrypt(account: Account, fromUuid: String, type: CipherType, bytes: ByteArray): ByteArray =
    decrypt(account.stores, account.address, fromUuid, type, bytes)
