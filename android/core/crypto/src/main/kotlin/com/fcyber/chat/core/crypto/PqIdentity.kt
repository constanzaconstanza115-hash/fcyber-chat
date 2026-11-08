package com.fcyber.chat.core.crypto

import java.security.SecureRandom

/**
 * The 32-byte seed (FIPS 204 xi) is the only value that has to be persisted: secretKey and
 * publicKey are re-derived from it deterministically. secretKey is the 4032-byte expanded key,
 * kept in memory for signing. Ported from packages/protocol/src/hybrid.ts `PqIdentity`.
 */
class PqIdentity(val seed: ByteArray, val secretKey: ByteArray, val publicKey: ByteArray)

fun pqIdentityFromSeed(seed: ByteArray): PqIdentity {
    val (secretKey, publicKey) = MlDsa65.keygen(seed)
    return PqIdentity(seed, secretKey, publicKey)
}

/** `seed` is for tests / restoring from storage; production code calls this without arguments. */
fun newPqIdentity(seed: ByteArray? = null): PqIdentity {
    val s = seed ?: ByteArray(MlDsa65.SEED_LEN).also { SecureRandom().nextBytes(it) }
    return pqIdentityFromSeed(s)
}

/** Zeroises the secret material held by an identity (best effort in a garbage-collected runtime). */
fun wipePqIdentity(p: PqIdentity) {
    p.seed.fill(0)
    p.secretKey.fill(0)
}
