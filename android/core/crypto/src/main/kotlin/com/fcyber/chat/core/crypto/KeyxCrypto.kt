package com.fcyber.chat.core.crypto

import com.fcyber.chat.core.wire.BundleWire.HybridBundle
import com.fcyber.chat.core.wire.KeyxWire
import org.signal.libsignal.crypto.Aes256GcmSiv
import org.signal.libsignal.protocol.IdentityKey
import java.security.SecureRandom

/**
 * The actual AES-256-GCM-SIV seal/open and the libsignal identity-key signature over a request
 * that `KeyxWire` (`:core:wire`) deliberately left out -- this is the crypto completion of W9.
 * Ported from packages/protocol/src/keyx.ts (`ctrlSeal`, `ctrlOpen`, `buildKeyRequest`,
 * `parseKeyRequest`, `buildKeyAnswer`, `parseKeyAnswer`).
 */

/** `nonce` exists only so that conformance vectors can be reproduced; production callers never pass it (AES-GCM-SIV is nonce-misuse resistant, but still). */
fun ctrlSeal(cs: ByteArray, kind: Int, body: ByteArray, nonce: ByteArray = ByteArray(12).also { SecureRandom().nextBytes(it) }): ByteArray {
    val aad = byteArrayOf(KeyxWire.CTRL_MAGIC.toByte(), kind.toByte())
    val ct = Aes256GcmSiv(KeyxWire.ctrlKey(cs)).encrypt(body, nonce, aad)
    return KeyxWire.buildEnvelope(kind, nonce, ct)
}

class Opened(val kind: Int, val body: ByteArray)

/** Returns null for anything that does not authenticate under `cs`. */
fun ctrlOpen(cs: ByteArray, blob: ByteArray): Opened? {
    val env = KeyxWire.parseEnvelope(blob) ?: return null
    return try {
        val pt = Aes256GcmSiv(KeyxWire.ctrlKey(cs)).decrypt(env.ciphertextWithTag, env.nonce, env.aad)
        Opened(env.kind, pt)
    } catch (_: Exception) {
        null
    }
}

// ---- request ------------------------------------------------------------------------------

/** The asker proves it controls the identity key it names, so one contact cannot burn another contact's allowance. */
fun buildKeyRequest(account: Account, ownerIk: ByteArray, replyInbox: ByteArray, now: Long): Pair<ByteArray, ByteArray> {
    val rid = ByteArray(16).also { SecureRandom().nextBytes(it) }
    val r = KeyxWire.KeyRequest(rid, now, account.uuid, account.identity.classical.publicKey.serialize(), replyInbox)
    val sig = account.identity.classical.privateKey.calculateSignature(KeyxWire.keyRequestSignedBytes(ownerIk, r))
    return rid to KeyxWire.buildKeyRequestBody(r, sig)
}

/** Shape (from `:core:wire`) plus the signature check this layer adds. */
fun parseKeyRequest(body: ByteArray, ownerIk: ByteArray): KeyxWire.KeyRequest? {
    val parsed = KeyxWire.parseKeyRequestShape(body) ?: return null
    val ok = try {
        IdentityKey(parsed.request.ik).publicKey.verifySignature(KeyxWire.keyRequestSignedBytes(ownerIk, parsed.request), parsed.sig)
    } catch (_: Exception) {
        false
    }
    return if (ok) parsed.request else null
}

// ---- answer -------------------------------------------------------------------------------

fun buildKeyAnswerOk(rid: ByteArray, bundle: HybridBundle): ByteArray = KeyxWire.buildKeyAnswer(rid, bundle, null)
fun buildKeyAnswerFail(rid: ByteArray, reason: String): ByteArray = KeyxWire.buildKeyAnswer(rid, null, reason)

/** Shape + bundle parsing is already in `:core:wire`'s `parseKeyAnswer`; nothing further to verify here (the bundle's own signatures are `verifyHybridBundle`'s job, by the caller). */
fun parseKeyAnswer(body: ByteArray): KeyxWire.KeyAnswer? = KeyxWire.parseKeyAnswer(body)
