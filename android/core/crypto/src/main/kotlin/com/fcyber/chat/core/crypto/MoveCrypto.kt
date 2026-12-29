package com.fcyber.chat.core.crypto

import com.fcyber.chat.core.wire.MoveWire
import org.signal.libsignal.protocol.IdentityKey
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** FIPS 204 context for the MOVED link signature, separate from bundles, rosters and rotations. */
val CTX_MOVED: ByteArray = "chat-v1/moved".toByteArray(Charsets.UTF_8)

/**
 * Crypto for "Transferir a teléfono nuevo" (see [MoveWire]). Standard primitives only (the same the
 * app already uses): the old identity's libsignal key (XEdDSA) and ML-DSA-65 sign the MOVED link;
 * the package travels inside the normal sealed 1:1 channel AND under AES-256-GCM keyed from the
 * 32-byte secret that only the new phone's QR carries (HKDF-SHA256), so the relay sees nothing and
 * even a wrong session could not read it.
 */
object MoveCrypto {

    /** The old phone signs: "my account (old keys) now lives at newUuid with these new keys". */
    fun signLink(old: HybridIdentity, oldUuid: String, newUuid: String, newIk: ByteArray, newPqik: ByteArray, at: Long): MoveWire.Link {
        val oldIk = old.classical.publicKey.serialize()
        val oldPqik = old.pq.publicKey
        val m = MoveWire.linkSignedBytes(oldUuid, oldIk, oldPqik, newUuid, newIk, newPqik, at)
        val sigC = old.classical.privateKey.calculateSignature(m)
        val sigPq = MlDsa65.sign(m, old.pq.secretKey, CTX_MOVED)
        return MoveWire.Link(oldUuid, oldIk, oldPqik, newUuid, newIk, newPqik, at, sigC, sigPq)
    }

    /**
     * Both signatures over the link, with the OLD keys the link names. The CALLER must first check
     * that those old keys are the ones it already trusts for oldUuid (pinned contact keys) -- this
     * only proves the link was signed by whoever holds them. Never throws; both checks always run.
     */
    fun verifyLink(l: MoveWire.Link): Boolean = try {
        val m = MoveWire.linkSignedBytes(l.oldUuid, l.oldIk, l.oldPqik, l.newUuid, l.newIk, l.newPqik, l.at)
        val c = try { IdentityKey(l.oldIk).publicKey.verifySignature(m, l.sigC) } catch (_: Exception) { false }
        val pq = MlDsa65.verify(l.sigPq, m, l.oldPqik, CTX_MOVED)
        c && pq
    } catch (_: Exception) {
        false
    }

    /** HKDF-SHA256 (RFC 5869) with an all-zero salt, 32-byte output. */
    fun hkdf(secret: ByteArray, info: String): ByteArray {
        val ext = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(ByteArray(32), "HmacSHA256")) }.doFinal(secret)
        val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(ext, "HmacSHA256")) }
        mac.update(("FCYBER-MOVE/" + info).toByteArray(Charsets.US_ASCII))
        mac.update(1)
        return mac.doFinal().also { ext.fill(0) }
    }

    fun encryptChunk(secret: ByteArray, transferId: ByteArray, index: Int, total: Int, plain: ByteArray): ByteArray {
        val key = hkdf(secret, "payload")
        val iv = ByteArray(12).also { SecureRandom().nextBytes(it) }
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
        c.updateAAD(MoveWire.chunkAad(transferId, index, total))
        val out = iv + c.doFinal(plain)
        key.fill(0)
        return out
    }

    /** Null if the chunk does not authenticate under this transfer's secret/position (wrong QR, tampering, reordering). */
    fun decryptChunk(secret: ByteArray, transferId: ByteArray, index: Int, total: Int, ct: ByteArray): ByteArray? {
        if (ct.size < 12 + 16) return null
        val key = hkdf(secret, "payload")
        return try {
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, ct, 0, 12))
            c.updateAAD(MoveWire.chunkAad(transferId, index, total))
            c.doFinal(ct, 12, ct.size - 12)
        } catch (_: Exception) {
            null
        } finally {
            key.fill(0)
        }
    }

    /** "Package received", provable only by the phone that holds the QR secret. */
    fun ackTag(secret: ByteArray, transferId: ByteArray): ByteArray {
        val key = hkdf(secret, "ack")
        return Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, "HmacSHA256")) }
            .doFinal("FCYBER-MOVEA-v1".toByteArray(Charsets.US_ASCII) + transferId).also { key.fill(0) }
    }

    fun ackValid(secret: ByteArray, a: MoveWire.Ack): Boolean = MessageDigest.isEqual(ackTag(secret, a.transferId), a.tag)

    /**
     * The 6-digit code both phones show. The new phone derives it from its own secret and key; the old
     * phone from what it scanned. Any other QR (someone showing a fake one) gives a different code.
     */
    fun sas(secret: ByteArray, newIk: ByteArray): String {
        val h = MessageDigest.getInstance("SHA-256").apply {
            update("FCYBER-MOVE-SAS-v1".toByteArray(Charsets.US_ASCII)); update(secret); update(newIk)
        }.digest()
        val n = ((h[0].toLong() and 0xFF) shl 24) or ((h[1].toLong() and 0xFF) shl 16) or ((h[2].toLong() and 0xFF) shl 8) or (h[3].toLong() and 0xFF)
        return String.format(java.util.Locale.ROOT, "%06d", n % 1_000_000L)
    }
}
