package com.fcyber.chat.core.crypto

import org.signal.libsignal.protocol.IdentityKeyPair
import org.signal.libsignal.protocol.SignalProtocolAddress
import java.security.SecureRandom
import java.util.UUID

/** Ported from packages/protocol/src/session.ts `Account`/`createAccount`/`addressOf`. */
class Account(
    val uuid: String,
    val registrationId: Int,
    val address: SignalProtocolAddress,
    val identity: HybridIdentity,
    val stores: Stores,
)

fun addressOf(uuid: String): SignalProtocolAddress = SignalProtocolAddress(uuid, 1)

fun createAccount(uuid: String? = null, identity: IdentityKeyPair? = null): Account {
    val classical = identity ?: IdentityKeyPair.generate()
    val realUuid = uuid ?: UUID.randomUUID().toString()
    val registrationId = 1 + SecureRandom().nextInt(16380)
    val hybrid = HybridIdentity(classical, newPqIdentity())
    return Account(
        uuid = realUuid,
        registrationId = registrationId,
        address = addressOf(realUuid),
        identity = hybrid,
        stores = Stores(classical, registrationId),
    )
}
