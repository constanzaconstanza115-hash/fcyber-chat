package com.fcyber.chat.core.crypto

import org.signal.libsignal.protocol.IdentityKeyPair

/**
 * classical: libsignal identity key (Curve25519, XEdDSA-style signature).
 * post-quantum: ML-DSA-65 (FIPS 204). Ported from packages/protocol/src/hybrid.ts `HybridIdentity`.
 */
class HybridIdentity(val classical: IdentityKeyPair, val pq: PqIdentity)

fun newHybridIdentity(pqSeed: ByteArray? = null): HybridIdentity =
    HybridIdentity(IdentityKeyPair.generate(), newPqIdentity(pqSeed))
