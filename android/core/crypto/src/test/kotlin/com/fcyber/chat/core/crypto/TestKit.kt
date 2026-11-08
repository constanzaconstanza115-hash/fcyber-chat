package com.fcyber.chat.core.crypto

/** Shared helpers for the ported session/sealed/prekey tests. Not a test file itself. */
internal object TestKit {
    fun bobWithBundle(now: Long? = null): Pair<Account, com.fcyber.chat.core.wire.BundleWire.HybridBundle> {
        val bob = createAccount()
        val w = if (now != null) makeBundle(bob, now = now) else makeBundle(bob)
        return bob to w
    }

    fun send(from: Account, to: Account, text: String): Cipher = encrypt(from, to.uuid, text.toByteArray(Charsets.UTF_8))
    fun recv(to: Account, from: Account, m: Cipher): ByteArray = decrypt(to, from.uuid, m.type, m.bytes)

    class Setup(val alice: Account, val bob: Account, val bundle: com.fcyber.chat.core.wire.BundleWire.HybridBundle)

    /** Alice processes Bob's (hybrid-verified) bundle; no message yet. */
    fun setup(): Setup {
        val alice = createAccount()
        val bob = createAccount()
        val bundle = makeBundle(bob)
        startSession(alice, bundle)
        return Setup(alice, bob, bundle)
    }

    class Handshake(val alice: Account, val bob: Account, val bundle: com.fcyber.chat.core.wire.BundleWire.HybridBundle, val m1: Cipher, val r1: Cipher)

    /** Full handshake: Alice -> Bob (prekey), Bob -> Alice (whisper). */
    fun handshake(): Handshake {
        val s = setup()
        val m1 = send(s.alice, s.bob, "hello bob")
        recv(s.bob, s.alice, m1)
        val r1 = send(s.bob, s.alice, "hello alice")
        recv(s.alice, s.bob, r1)
        return Handshake(s.alice, s.bob, s.bundle, m1, r1)
    }

    class Owner(val bob: Account, val mgr: PrekeyManager)

    fun owner(cfg: PoolConfig = PoolConfig(), now: Long = 1_800_000_000_000L): Owner {
        val bob = createAccount()
        val mgr = PrekeyManager(bob, cfg)
        mgr.init(now)
        return Owner(bob, mgr)
    }

    class FirstMessage(val alice: Account, val c: Cipher) {
        fun plain(bob: Account): ByteArray = decrypt(bob, alice.uuid, c.type, c.bytes)
    }

    /** Alice (a fresh account) opens a session from `bundle` and sends the first message; Bob decrypts it. */
    fun firstMessage(bob: Account, bundle: com.fcyber.chat.core.wire.BundleWire.HybridBundle, now: Long = 1_800_000_000_000L, text: String = "hi"): FirstMessage {
        val alice = createAccount()
        startSession(alice, bundle, now = now)
        val c = encrypt(alice, bob.uuid, text.toByteArray(Charsets.UTF_8))
        return FirstMessage(alice, c)
    }
}
