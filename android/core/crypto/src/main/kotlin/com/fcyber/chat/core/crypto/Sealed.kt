package com.fcyber.chat.core.crypto

import org.signal.libsignal.metadata.SealedSessionCipher
import org.signal.libsignal.metadata.certificate.CertificateValidator
import org.signal.libsignal.metadata.certificate.SenderCertificate
import org.signal.libsignal.metadata.certificate.ServerCertificate
import org.signal.libsignal.protocol.state.SignalProtocolStore
import org.signal.libsignal.protocol.ecc.ECKeyPair
import org.signal.libsignal.protocol.ecc.ECPrivateKey
import org.signal.libsignal.protocol.ecc.ECPublicKey
import java.util.Optional
import java.util.UUID

/**
 * Sealed sender with a TEST trust root (Phase 1 shortcut: in Phase 2 a certificate service
 * replaces it). Ported from packages/protocol/src/sealed.ts.
 *
 * `rootPub` is carried alongside `rootPriv` because `ECPrivateKey.publicKey()` in the Kotlin
 * libsignal bindings is `internal` (public only in the raw JVM bytecode -- verified: calling it
 * from this module fails to compile with "Unresolved reference", unlike the proper public getters
 * elsewhere such as `ECKeyPair.getPublicKey()` or `IdentityKey.getPublicKey()`); the public key is
 * derived once, right after generating the keypair, instead.
 */
class Trust(val rootPriv: ECPrivateKey, val rootPub: ECPublicKey, val serverPriv: ECPrivateKey, val serverCert: ServerCertificate)

fun createTrust(): Trust {
    val rootKeys = ECKeyPair.generate()
    val serverKeys = ECKeyPair.generate()
    val serverCert = ServerCertificate(rootKeys.privateKey, 1, serverKeys.publicKey)
    return Trust(rootKeys.privateKey, rootKeys.publicKey, serverKeys.privateKey, serverCert)
}

fun issueSenderCert(trust: Trust, uuid: String, identityKey: ECPublicKey, expiresAtMs: Long, deviceId: Int = 1): SenderCertificate =
    trust.serverCert.issue(trust.serverPriv, uuid, Optional.empty(), deviceId, identityKey, expiresAtMs)

class TrustBytes(val rootPriv: ByteArray, val rootPub: ByteArray, val serverPriv: ByteArray, val serverCert: ByteArray)

fun trustToBytes(t: Trust): TrustBytes = TrustBytes(t.rootPriv.serialize(), t.rootPub.serialize(), t.serverPriv.serialize(), t.serverCert.serialized)
fun trustFromBytes(b: TrustBytes): Trust =
    Trust(ECPrivateKey(b.rootPriv), ECPublicKey(b.rootPub), ECPrivateKey(b.serverPriv), ServerCertificate(b.serverCert))

/** Generic over `SignalProtocolStore` -- see `startSession`'s doc comment in SessionCrypto.kt. */
fun seal(store: SignalProtocolStore, ownUuid: String, toUuid: String, cert: SenderCertificate, plaintext: ByteArray): ByteArray =
    SealedSessionCipher(store, UUID.fromString(sealedSenderUuid(ownUuid)), null, 1)
        .encrypt(addressOf(toUuid), cert, plaintext)

fun seal(account: Account, toUuid: String, cert: SenderCertificate, plaintext: ByteArray): ByteArray =
    seal(account.stores, account.uuid, toUuid, cert, plaintext)

class Unsealed(val senderUuid: String, val deviceId: Int, val message: ByteArray)

/** Generic over `SignalProtocolStore` -- see `startSession`'s doc comment in SessionCrypto.kt. */
fun unseal(store: SignalProtocolStore, ownUuid: String, blob: ByteArray, trustRoot: ECPublicKey, nowMs: Long): Unsealed {
    val cipher = SealedSessionCipher(store, UUID.fromString(sealedSenderUuid(ownUuid)), null, 1)
    val r = cipher.decrypt(CertificateValidator(trustRoot), blob, nowMs)
    return Unsealed(r.senderUuid, r.deviceId, r.paddedMessage)
}

fun unseal(account: Account, blob: ByteArray, trustRoot: ECPublicKey, nowMs: Long): Unsealed =
    unseal(account.stores, account.uuid, blob, trustRoot, nowMs)

/**
 * `SealedSessionCipher`'s own "local address" constructor argument is a real `java.util.UUID`
 * (unlike the account uuid elsewhere in this protocol, which is a plain string). `createAccount`
 * always produces a parseable UUID string, so the direct parse is the normal path; the name-based
 * fallback only guards against a future caller passing a non-UUID account id, so the same account
 * still maps to the same value instead of throwing.
 */
private fun sealedSenderUuid(accountUuid: String): String = try {
    UUID.fromString(accountUuid).toString()
} catch (_: IllegalArgumentException) {
    UUID.nameUUIDFromBytes(accountUuid.toByteArray(Charsets.UTF_8)).toString()
}
