package com.fcyber.chat.core.crypto

import org.bouncycastle.crypto.params.Ed25519PublicKeyParameters
import org.bouncycastle.crypto.signers.Ed25519Signer
import java.util.Base64

/**
 * Verifies the hybrid signature on the update manifest (`version.json`): Ed25519 AND ML-DSA-65
 * (FIPS 204, context `chat-v1/update-manifest`) over the exact bytes of the file. BOTH must verify,
 * so an attacker who breaks one (for example Ed25519 with a quantum computer) still cannot push a
 * fake update. Standard algorithms only; made by `scripts/manifest-sign.mjs`.
 */
object ManifestVerify {
    val CTX: ByteArray = "chat-v1/update-manifest".toByteArray(Charsets.UTF_8)
    private val edRe = Regex("\"ed\"\\s*:\\s*\"([A-Za-z0-9+/=]+)\"")
    private val pqRe = Regex("\"pq\"\\s*:\\s*\"([A-Za-z0-9+/=]+)\"")

    /** Never throws: anything malformed is just "not verified". */
    fun verify(manifest: ByteArray, sigJson: String, edPublic: ByteArray, pqPublic: ByteArray): Boolean {
        return try {
            val ed = Base64.getDecoder().decode(edRe.find(sigJson)?.groupValues?.get(1) ?: return false)
            val pq = Base64.getDecoder().decode(pqRe.find(sigJson)?.groupValues?.get(1) ?: return false)
            if (edPublic.size != 32) return false
            val v = Ed25519Signer()
            v.init(false, Ed25519PublicKeyParameters(edPublic, 0))
            v.update(manifest, 0, manifest.size)
            val edOk = v.verifySignature(ed)
            val pqOk = MlDsa65.verify(pq, manifest, pqPublic, CTX)
            edOk && pqOk
        } catch (_: Exception) {
            false
        }
    }
}
