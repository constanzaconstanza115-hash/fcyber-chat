package com.fcyber.chat.core.crypto

import com.fcyber.chat.core.wire.RelayWireV2

/**
 * Signs the relay protocol v2 inbox-auth challenge (PRODUCTION_PLAN.md B.3 point 1,
 * `packages/server/src/auth.ts`'s `authSignedBytes`) with the classical identity key. The inbox
 * id the server derives is `SHA-256(ik)`, so no separate secret is needed; `:core:wire`'s
 * `RelayWireV2.authSignedBytes` builds the exact bytes this signs.
 */
fun signInboxAuth(identity: HybridIdentity, serverName: String, uuid: String, challenge: ByteArray): ByteArray {
    val ik = identity.classical.publicKey.serialize()
    val m = RelayWireV2.authSignedBytes(serverName, uuid, ik, challenge)
    return identity.classical.privateKey.calculateSignature(m)
}
