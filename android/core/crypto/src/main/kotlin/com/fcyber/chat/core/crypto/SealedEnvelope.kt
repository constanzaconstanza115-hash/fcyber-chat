package com.fcyber.chat.core.crypto

import org.bouncycastle.crypto.digests.SHA256Digest
import org.bouncycastle.crypto.generators.HKDFBytesGenerator
import org.bouncycastle.crypto.kems.MLKEMExtractor
import org.bouncycastle.crypto.kems.MLKEMGenerator
import org.bouncycastle.crypto.params.HKDFParameters
import org.bouncycastle.crypto.params.MLKEMParameters
import org.bouncycastle.crypto.params.MLKEMPrivateKeyParameters
import org.bouncycastle.crypto.params.MLKEMPublicKeyParameters
import java.nio.ByteBuffer
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Post-quantum outer envelope around a sealed-sender blob (owner 2026-12-11).
 *
 * Sealed sender hides WHO sent a message from the relay, but libsignal's sealed-sender layer is
 * classical (X25519). Someone recording traffic today could, with a future quantum computer, unmask
 * senders. This wraps the finished sealed blob in ML-KEM-1024 (FIPS 203) + AES-256-GCM, addressed to
 * the recipient's published last-resort ML-KEM key (the one already in their signed bundle), so the
 * sender certificate and the sealed layer travel inside a post-quantum encryption.
 *
 *   envelope = 0xCE | 0x01 | kpkId(u32 BE) | kemCiphertext(1568) | nonce(12) | AES-256-GCM(blob) | tag(16)
 *   key      = HKDF-SHA256(ikm = kem shared secret, salt = "fcyber/sealed-envelope/v1", info = header, 32 bytes)
 *   AAD      = the 6 header bytes
 *
 * Standard algorithms only (FIPS 203, HKDF, AES-GCM); only the way they are combined is ours.
 * Keys are libsignal's own KYBER_1024 keys: serialize() = 1 type byte (0x08) + the plain FIPS 203
 * encapsulation/decapsulation key (checked against Bouncy Castle; see SealedEnvelopeTest).
 *
 * Version 2 adds ORIGIN authentication that survives a quantum computer without costing deniability
 * or anonymity (owner 2026-12-11, "option C"): inside the AEAD the sender puts its uuid and an
 * ML-DSA-65 signature over  header || kemCiphertext || toUuid || fromUuid  and NOTHING about the
 * message: the signature does not cover the sealed blob, so it proves "this key made an envelope to
 * that key", never what was said (a recipient who reveals everything still cannot tie the text to the
 * signer). A forger cannot reuse it: it is bound to this envelope's fresh KEM ciphertext, which only the
 * recipient can open. The relay and any recorder see none of it (it is inside the envelope).
 *   plaintext(v2) = u8 uuidLen | fromUuid | u16 sigLen | signature | sealedBlob
 * The first byte 0xCE cannot be confused with libsignal sealed sender (0x11/0x22) or the key-request
 * control blobs (0xCC), so a receiver accepts enveloped AND plain blobs.
 */
object SealedEnvelope {
    const val MAGIC: Byte = 0xCE.toByte()
    const val VERSION: Byte = 1
    const val VERSION_AUTH: Byte = 2
    private const val KEM_TYPE_BYTE: Byte = 0x08 // libsignal KEMKeyType.KYBER_1024
    private const val EK_LEN = 1568
    private const val DK_LEN = 3168
    private const val CT_LEN = 1568
    private const val NONCE_LEN = 12
    private const val TAG_LEN = 16
    private const val HEADER_LEN = 6
    private val SALT = "fcyber/sealed-envelope/v1".toByteArray(Charsets.UTF_8)
    private val rng = SecureRandom()

    fun isEnveloped(blob: ByteArray): Boolean =
        blob.size > HEADER_LEN + CT_LEN + NONCE_LEN + TAG_LEN && blob[0] == MAGIC && (blob[1] == VERSION || blob[1] == VERSION_AUTH)

    /** The recipient key id the sender used (so the receiver loads the right ML-KEM secret), or null if not an envelope. */
    fun keyId(envelope: ByteArray): Long? =
        if (isEnveloped(envelope)) ByteBuffer.wrap(envelope, 2, 4).int.toLong() and 0xFFFFFFFFL else null

    /** The sender's proof of origin for a version-2 envelope. [pqSecretKey] is the sender's ML-DSA-65 identity secret key (4032 bytes). */
    class Auth(val fromUuid: String, val toUuid: String, val pqSecretKey: ByteArray)

    /** What [unwrap] found. [fromUuid]/[signature]/[signedBytes] are set only for version 2; check them with [verifyOrigin]. */
    class Opened(val sealed: ByteArray, val fromUuid: String?, val signature: ByteArray?, val signedBytes: ByteArray?)

    private val AUTH_CTX = "chat-v1/envelope-origin".toByteArray(Charsets.UTF_8)

    private fun signedBytes(header: ByteArray, kemCt: ByteArray, toUuid: String, fromUuid: String): ByteArray =
        header + kemCt + toUuid.toByteArray(Charsets.UTF_8) + byteArrayOf(0) + fromUuid.toByteArray(Charsets.UTF_8)

    /** True if [opened] carries a valid ML-DSA-65 signature by [senderPqPublic]. False for version 1 (no proof). */
    fun verifyOrigin(opened: Opened, senderPqPublic: ByteArray): Boolean {
        val sig = opened.signature ?: return false
        val m = opened.signedBytes ?: return false
        return MlDsa65.verify(sig, m, senderPqPublic, AUTH_CTX)
    }

    /** [recipientKemPublic] is libsignal's serialize() of the recipient's KYBER_1024 public key (1569 bytes). Null if the key is malformed. With [auth], makes a version-2 envelope that proves who sent it. */
    fun wrap(sealedBlob: ByteArray, recipientKemPublic: ByteArray, kpkId: Long, auth: Auth? = null): ByteArray? {
        if (recipientKemPublic.size != EK_LEN + 1 || recipientKemPublic[0] != KEM_TYPE_BYTE) return null
        return try {
            val ek = MLKEMPublicKeyParameters(MLKEMParameters.ml_kem_1024, recipientKemPublic.copyOfRange(1, recipientKemPublic.size))
            val enc = MLKEMGenerator(rng).generateEncapsulated(ek)
            val header = ByteBuffer.allocate(HEADER_LEN).put(MAGIC).put(if (auth != null) VERSION_AUTH else VERSION).putInt(kpkId.toInt()).array()
            val key = hkdf(enc.secret, header)
            val nonce = ByteArray(NONCE_LEN).also { rng.nextBytes(it) }
            val inner = if (auth == null) sealedBlob else {
                val from = auth.fromUuid.toByteArray(Charsets.UTF_8)
                val sig = MlDsa65.sign(signedBytes(header, enc.encapsulation, auth.toUuid, auth.fromUuid), auth.pqSecretKey, AUTH_CTX)
                ByteBuffer.allocate(1 + from.size + 2 + sig.size + sealedBlob.size)
                    .put(from.size.toByte()).put(from).putShort(sig.size.toShort()).put(sig).put(sealedBlob).array()
            }
            val ct = aes(true, key, nonce, header, inner)
            key.fill(0)
            val out = ByteBuffer.allocate(HEADER_LEN + CT_LEN + NONCE_LEN + ct.size)
            out.put(header).put(enc.encapsulation).put(nonce).put(ct)
            out.array()
        } catch (_: Exception) {
            null
        }
    }

    /** Opens an envelope with our ML-KEM secret ([kemSecret] = libsignal's serialize(), 3169 bytes). Null on any failure (wrong key, tampering, bad shape). For version 2 the origin proof still has to be checked with [verifyOrigin]. */
    fun open(envelope: ByteArray, kemSecret: ByteArray, ownUuid: String): Opened? {
        if (!isEnveloped(envelope) || kemSecret.size != DK_LEN + 1 || kemSecret[0] != KEM_TYPE_BYTE) return null
        return try {
            val header = envelope.copyOfRange(0, HEADER_LEN)
            val kemCt = envelope.copyOfRange(HEADER_LEN, HEADER_LEN + CT_LEN)
            val nonce = envelope.copyOfRange(HEADER_LEN + CT_LEN, HEADER_LEN + CT_LEN + NONCE_LEN)
            val body = envelope.copyOfRange(HEADER_LEN + CT_LEN + NONCE_LEN, envelope.size)
            val dk = MLKEMPrivateKeyParameters(MLKEMParameters.ml_kem_1024, kemSecret.copyOfRange(1, kemSecret.size))
            val ss = MLKEMExtractor(dk).extractSecret(kemCt)
            val key = hkdf(ss, header)
            val plain = aes(false, key, nonce, header, body)
            key.fill(0); ss.fill(0)
            if (header[1] == VERSION) return Opened(plain, null, null, null)
            val bb = ByteBuffer.wrap(plain)
            val n = bb.get().toInt() and 0xFF
            if (n == 0 || bb.remaining() < n + 2) return null
            val from = ByteArray(n).also { bb.get(it) }
            val sigLen = bb.short.toInt() and 0xFFFF
            if (sigLen != MlDsa65.SIGNATURE_LEN || bb.remaining() < sigLen) return null
            val sig = ByteArray(sigLen).also { bb.get(it) }
            val sealed = ByteArray(bb.remaining()).also { bb.get(it) }
            val fromUuid = String(from, Charsets.UTF_8)
            Opened(sealed, fromUuid, sig, signedBytes(header, kemCt, ownUuid, fromUuid))
        } catch (_: Exception) {
            null
        }
    }

    /** Plain open for version-1 style use (and tests): just the sealed blob, no origin check. */
    fun unwrap(envelope: ByteArray, kemSecret: ByteArray): ByteArray? = open(envelope, kemSecret, "")?.sealed

    private fun hkdf(ikm: ByteArray, header: ByteArray): ByteArray {
        val g = HKDFBytesGenerator(SHA256Digest())
        g.init(HKDFParameters(ikm, SALT, header))
        return ByteArray(32).also { g.generateBytes(it, 0, 32) }
    }

    private fun aes(encrypt: Boolean, key: ByteArray, nonce: ByteArray, aad: ByteArray, data: ByteArray): ByteArray {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(if (encrypt) Cipher.ENCRYPT_MODE else Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_LEN * 8, nonce))
        c.updateAAD(aad)
        return c.doFinal(data)
    }
}
