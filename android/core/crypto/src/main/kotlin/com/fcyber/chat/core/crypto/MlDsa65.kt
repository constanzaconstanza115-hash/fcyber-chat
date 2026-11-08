package com.fcyber.chat.core.crypto

import org.bouncycastle.crypto.params.MLDSAParameters
import org.bouncycastle.crypto.params.MLDSAPrivateKeyParameters
import org.bouncycastle.crypto.params.MLDSAPublicKeyParameters
import org.bouncycastle.crypto.params.ParametersWithContext
import org.bouncycastle.crypto.signers.MLDSASigner

/**
 * ML-DSA-65 (FIPS 204) via Bouncy Castle's lightweight API. Ported from
 * packages/protocol/src/hybrid.ts (`PQ = @noble/post-quantum ml_dsa65`).
 *
 * Verified against real vectors before writing this (not just "it compiles"):
 * - `MLDSAPrivateKeyParameters(ml_dsa_65, seed)` with a 32-byte seed reproduces the exact public
 *   key AND the exact 4032-byte expanded secret key from NIST ACVP's ML-DSA-keyGen-FIPS204
 *   vectors, and from spec/vectors/mldsa_cross.json's keygen vector (noble's own seed->pk).
 * - BC's `MLDSASigner` with no explicit randomness source signs deterministically (two calls
 *   with the same key/message/context produce byte-identical signatures), matching FIPS 204's
 *   deterministic variant and the ACVP sigGen "deterministic" vectors.
 * - `ParametersWithContext` round-trips the FIPS 204 context string; wrong-context and
 *   wrong-key/flipped-byte/truncated signatures are all correctly rejected (cross-checked against
 *   both mldsa_cross.json's `verify` cases, signed once by noble, and ACVP's sigVer vectors).
 */
object MlDsa65 {
    const val SEED_LEN = 32
    const val PUBLIC_KEY_LEN = 1952
    const val SECRET_KEY_LEN = 4032
    const val SIGNATURE_LEN = 3309

    private val PARAMS = MLDSAParameters.ml_dsa_65

    /** Returns (secretKey = 4032-byte expanded key, publicKey = 1952 bytes), both deterministic in `seed`. */
    fun keygen(seed: ByteArray): Pair<ByteArray, ByteArray> {
        require(seed.size == SEED_LEN) { "bad_pq_seed" }
        val priv = MLDSAPrivateKeyParameters(PARAMS, seed)
        return priv.encoded to priv.publicKeyParameters.encoded
    }

    fun sign(message: ByteArray, secretKey: ByteArray, context: ByteArray): ByteArray {
        require(secretKey.size == SECRET_KEY_LEN) { "bad_pq_secret_key" }
        val priv = MLDSAPrivateKeyParameters(PARAMS, secretKey)
        val signer = MLDSASigner()
        signer.init(true, ParametersWithContext(priv, context))
        signer.update(message, 0, message.size)
        return signer.generateSignature()
    }

    /** Never throws: any shape problem (wrong lengths, corrupt key bytes) is just a verification failure. */
    fun verify(signature: ByteArray, message: ByteArray, publicKey: ByteArray, context: ByteArray): Boolean {
        if (signature.size != SIGNATURE_LEN || publicKey.size != PUBLIC_KEY_LEN) return false
        return try {
            val pub = MLDSAPublicKeyParameters(PARAMS, publicKey)
            val verifier = MLDSASigner()
            verifier.init(false, ParametersWithContext(pub, context))
            verifier.update(message, 0, message.size)
            verifier.verifySignature(signature)
        } catch (_: Exception) {
            false
        }
    }
}
