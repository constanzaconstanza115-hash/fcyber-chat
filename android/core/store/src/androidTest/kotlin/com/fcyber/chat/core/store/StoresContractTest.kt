package com.fcyber.chat.core.store

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.signal.libsignal.protocol.IdentityKey
import org.signal.libsignal.protocol.IdentityKeyPair
import org.signal.libsignal.protocol.InvalidKeyIdException
import org.signal.libsignal.protocol.NoSessionException
import org.signal.libsignal.protocol.ReusedBaseKeyException
import org.signal.libsignal.protocol.SessionBuilder
import org.signal.libsignal.protocol.SignalProtocolAddress
import org.signal.libsignal.protocol.ecc.ECKeyPair
import org.signal.libsignal.protocol.kem.KEMKeyPair
import org.signal.libsignal.protocol.kem.KEMKeyType
import org.signal.libsignal.protocol.state.IdentityKeyStore
import org.signal.libsignal.protocol.state.KyberPreKeyRecord
import org.signal.libsignal.protocol.state.PreKeyBundle
import org.signal.libsignal.protocol.state.PreKeyRecord
import org.signal.libsignal.protocol.state.SignedPreKeyRecord

/**
 * Instrumented, ported from packages/protocol/test/stores.test.ts, against the SQLCipher-backed
 * stores instead of the in-memory ones `:core:crypto`'s own `stores.test.ts` port (A5) already
 * covers. Needs a real Keystore to open the database at all.
 */
@RunWith(AndroidJUnit4::class)
class StoresContractTest {
    private fun context() = InstrumentationRegistry.getInstrumentation().targetContext

    private fun freshStores(name: String): SqlStores {
        context().getDatabasePath(name).delete()
        return ChatStorage(context(), name).open().stores
    }

    @Before
    fun cleanStart() {
        java.io.File(context().filesDir, "db_key.enc").delete()
    }

    @Test
    fun `consent store records exactly what was accepted and detects a changed wording`() {
        val s = freshStores("contract_consent.db").consent
        assertNull(s.get())
        assertFalse(s.hasAccepted("v1", "I agree to the terms"))

        s.record("v1", "I agree to the terms", 1_800_000_000_000L)
        assertTrue(s.hasAccepted("v1", "I agree to the terms"))
        assertFalse("a different wording under the same version must not count as accepted", s.hasAccepted("v1", "I agree to the DIFFERENT terms"))
        assertFalse("a different version label must not count as accepted", s.hasAccepted("v2", "I agree to the terms"))

        val recorded = s.get()!!
        assertEquals("v1", recorded.termsVersion)
        assertEquals(1_800_000_000_000L, recorded.acceptedAt)

        // Accepting a new version replaces the old record (one consent row, the most recent).
        s.record("v2", "a new version of the terms", 1_800_000_001_000L)
        assertTrue(s.hasAccepted("v2", "a new version of the terms"))
        assertFalse(s.hasAccepted("v1", "I agree to the terms"))
    }

    @Test
    fun `profile store saves alias lang ttl and appearance and rejects bad values`() {
        val s = freshStores("contract_profile.db").profile
        assertNull(s.get())

        s.save("Fer", "es", 20, "light", "blue")
        val p = s.get()!!
        assertEquals("Fer", p.ownAlias)
        assertEquals("es", p.lang)
        assertEquals(20, p.ttlSeconds)
        assertEquals("light", p.themeMode)
        assertEquals("blue", p.accent)

        s.setLang("en")
        assertEquals("en", s.get()!!.lang)
        s.setTtl(30)
        assertEquals(30, s.get()!!.ttlSeconds)
        s.setThemeMode("dark")
        assertEquals("dark", s.get()!!.themeMode)
        s.setAccent("purple")
        assertEquals("purple", s.get()!!.accent)
        s.setAlias("Fernando")
        assertEquals("Fernando", s.get()!!.ownAlias)

        assertThrows(IllegalArgumentException::class.java) { s.setAlias("") }
        assertThrows(IllegalArgumentException::class.java) { s.save("x", "fr", 30) }
        assertThrows(IllegalArgumentException::class.java) { s.save("x", "en", 25) }
        assertThrows(IllegalArgumentException::class.java) { s.save("x", "en", 30, "bright") }
        assertThrows(IllegalArgumentException::class.java) { s.save("x", "en", 30, "dark", "pink") }
        assertThrows(IllegalArgumentException::class.java) { s.setLang("fr") }
        assertThrows(IllegalArgumentException::class.java) { s.setTtl(25) }
        assertThrows(IllegalArgumentException::class.java) { s.setThemeMode("bright") }
        assertThrows(IllegalArgumentException::class.java) { s.setAccent("pink") }

        // Saving again replaces the single row (one profile, the owner's own), defaults apply.
        s.save("NewAlias", "en", 30)
        val reset = s.get()!!
        assertEquals("NewAlias", reset.ownAlias)
        assertEquals("auto", reset.themeMode)
        assertEquals("teal", reset.accent)
    }

    @Test
    fun `contact nickname is local and survives a re-add that refreshes other fields`() {
        val c = freshStores("contract_contact_nickname.db").contacts
        assertNull(c.get("peer-1"))

        c.upsert(Contact(uuid = "peer-1", alias = "Fer", nickname = null, pinnedIk = null, pinnedPqik = null, lastIat = 1L, isContact = true))
        assertNull(c.get("peer-1")!!.nickname)
        assertEquals("Fer", c.get("peer-1")!!.displayName)

        c.setNickname("peer-1", "Fer del trabajo")
        assertEquals("Fer del trabajo", c.get("peer-1")!!.nickname)
        assertEquals("Fer del trabajo", c.get("peer-1")!!.displayName)

        // Re-adding (e.g. their bundle rotated) must not wipe the local nickname, even though it doesn't pass one.
        c.upsert(Contact(uuid = "peer-1", alias = "Fer", nickname = null, pinnedIk = null, pinnedPqik = null, lastIat = 2L, isContact = true))
        val after = c.get("peer-1")!!
        assertEquals("Fer del trabajo", after.nickname)
        assertEquals(2L, after.lastIat)

        c.setNickname("peer-1", null)
        assertNull(c.get("peer-1")!!.nickname)
    }

    @Test
    fun `pre-key store save get has removePreKey really deletes missing id throws`() {
        val s = freshStores("contract_pre.db").pre
        val k = ECKeyPair.generate()
        s.storePreKey(7, PreKeyRecord(7, k))
        assertTrue(s.has(7))
        assertEquals(7, s.loadPreKey(7).id)
        s.removePreKey(7)
        assertFalse(s.has(7))
        assertThrows(InvalidKeyIdException::class.java) { s.loadPreKey(7) }
        s.removePreKey(7) // idempotent
    }

    @Test
    fun `signed pre-key store round trip`() {
        val s = freshStores("contract_signed.db").signed
        val id = IdentityKeyPair.generate()
        val k = ECKeyPair.generate()
        val sig = id.privateKey.calculateSignature(k.publicKey.serialize())
        s.storeSignedPreKey(3, SignedPreKeyRecord(3, 1, k, sig))
        assertEquals(3, s.loadSignedPreKey(3).id)
        assertThrows(InvalidKeyIdException::class.java) { s.loadSignedPreKey(4) }
    }

    @Test
    fun `kyber store markKyberPreKeyUsed records the tuple and deletes the one-time key`() {
        val s = freshStores("contract_kyber.db").kyber
        val id = IdentityKeyPair.generate()
        val kp = KEMKeyPair.generate(KEMKeyType.KYBER_1024)
        s.storeKyberPreKey(5, KyberPreKeyRecord(5, 1, kp, id.privateKey.calculateSignature(kp.publicKey.serialize())))
        assertTrue(s.has(5))
        s.markKyberPreKeyUsed(5, 9, ECKeyPair.generate().publicKey)
        assertFalse(s.has(5))
        assertThrows(InvalidKeyIdException::class.java) { s.loadKyberPreKey(5) }
    }

    @Test
    fun `kyber store last-resort replay is refused and persists across a reopen`() {
        val name = "contract_kyber_replay.db"
        val stores1 = freshStores(name)
        val id = IdentityKeyPair.generate()
        val kp = KEMKeyPair.generate(KEMKeyType.KYBER_1024)
        stores1.kyber.storeKyberPreKey(11, KyberPreKeyRecord(11, 1, kp, id.privateKey.calculateSignature(kp.publicKey.serialize())))
        stores1.kyber.markLastResort(11)
        val base = ECKeyPair.generate().publicKey
        stores1.kyber.markKyberPreKeyUsed(11, 1, base) // first use: fine
        assertThrows(ReusedBaseKeyException::class.java) { stores1.kyber.markKyberPreKeyUsed(11, 1, base) }
        assertTrue("last-resort key itself is not deleted", stores1.kyber.has(11))
        stores1.db.close()

        // Reopen (simulates a process restart): the SAME triple must still be refused.
        val stores2 = ChatStorage(context(), name).open().stores
        assertThrows(ReusedBaseKeyException::class.java) { stores2.kyber.markKyberPreKeyUsed(11, 1, base) }
        // A different base key is fine.
        stores2.kyber.markKyberPreKeyUsed(11, 1, ECKeyPair.generate().publicKey)
        stores2.db.close()
    }

    @Test
    fun `identity store TOFU refuses a changed key explicit retrust pin`() {
        val stores = freshStores("contract_identity.db")
        val s = stores.identity
        val a = SignalProtocolAddress("contact", 1)
        val k1 = IdentityKey(ECKeyPair.generate().publicKey.serialize())
        val k2 = IdentityKey(ECKeyPair.generate().publicKey.serialize())
        assertTrue("unknown: trust on first use", s.isTrustedIdentity(a, k1, IdentityKeyStore.Direction.SENDING))
        assertEquals(IdentityKeyStore.IdentityChange.NEW_OR_UNCHANGED, s.saveIdentity(a, k1))
        assertEquals(IdentityKeyStore.IdentityChange.NEW_OR_UNCHANGED, s.saveIdentity(a, k1))
        assertTrue(s.isTrustedIdentity(a, k1, IdentityKeyStore.Direction.RECEIVING))
        assertFalse("changed key refused", s.isTrustedIdentity(a, k2, IdentityKeyStore.Direction.RECEIVING))
        assertFalse(s.isTrustedIdentity(a, k2, IdentityKeyStore.Direction.SENDING))
        assertEquals(k1.serialize().toList(), s.getIdentity(a)!!.serialize().toList())
        s.retrust(a, k2)
        assertTrue(s.isTrustedIdentity(a, k2, IdentityKeyStore.Direction.SENDING))
        assertEquals(IdentityKeyStore.IdentityChange.REPLACED_EXISTING, s.saveIdentity(a, k1))
        val b = SignalProtocolAddress("pinned", 1)
        s.pin(b, k1)
        assertFalse(s.isTrustedIdentity(b, k2, IdentityKeyStore.Direction.RECEIVING))
        assertNull(s.getIdentity(SignalProtocolAddress("nobody", 1)))
    }

    @Test
    fun `session store save get getExisting missing is null or throws`() {
        val aliceStores = freshStores("contract_session_alice.db")
        val bobStores = freshStores("contract_session_bob.db")
        val bobAddr = SignalProtocolAddress("bob-uuid", 1)
        val aliceAddr = SignalProtocolAddress("alice-uuid", 1)

        // A minimal real handshake so there is a real SessionRecord to exercise the store with.
        val bobPk = ECKeyPair.generate()
        bobStores.pre.storePreKey(1, PreKeyRecord(1, bobPk))
        val bobSpk = ECKeyPair.generate()
        val spkSig = bobStores.identity.identityKeyPair.privateKey.calculateSignature(bobSpk.publicKey.serialize())
        bobStores.signed.storeSignedPreKey(1, SignedPreKeyRecord(1, 1000L, bobSpk, spkSig))
        val bobKem = KEMKeyPair.generate(KEMKeyType.KYBER_1024)
        val kemSig = bobStores.identity.identityKeyPair.privateKey.calculateSignature(bobKem.publicKey.serialize())
        bobStores.kyber.storeKyberPreKey(1, KyberPreKeyRecord(1, 1000L, bobKem, kemSig))
        val bundle = PreKeyBundle(
            bobStores.identity.localRegistrationId, 1, 1, bobPk.publicKey,
            1, bobSpk.publicKey, spkSig, bobStores.identity.identityKeyPair.publicKey,
            1, bobKem.publicKey, kemSig,
        )
        SessionBuilder(aliceStores, bobAddr, aliceAddr).process(bundle)

        val s = aliceStores.session
        assertTrue(s.has(bobAddr))
        assertTrue(s.loadSession(bobAddr) != null)
        assertNull(s.loadSession(SignalProtocolAddress("none", 1)))
        assertEquals(1, s.loadExistingSessions(mutableListOf(bobAddr)).size)
        assertThrows(NoSessionException::class.java) { s.loadExistingSessions(mutableListOf(SignalProtocolAddress("none", 1))) }
        val rec = s.loadSession(bobAddr)!!
        s.storeSession(SignalProtocolAddress("copy", 1), rec)
        assertTrue(s.has(SignalProtocolAddress("copy", 1)))

        aliceStores.db.close()
        bobStores.db.close()
    }

    @Test
    fun `move store keeps the last chain and tracks pending and moved contacts`() {
        val m = freshStores("contract_moves.db").moves
        assertTrue(m.chain().isEmpty())
        m.setChain(listOf(byteArrayOf(1), byteArrayOf(2, 2)))
        assertEquals(listOf(1, 2), m.chain().map { it.size })
        m.setChain(listOf(byteArrayOf(3)))
        assertEquals(1, m.chain().size)

        m.addPending(listOf("a", "b"))
        assertTrue(m.isPending("a"))
        m.clearPending("a")
        assertFalse(m.isPending("a"))
        assertEquals(listOf("b"), m.pending())

        assertFalse(m.isMovedAway("old"))
        m.markMoved("old", "new", 5L)
        assertTrue(m.isMovedAway("old"))
        assertEquals(setOf("new"), m.unnoted())
        m.markNoted("new")
        assertTrue(m.unnoted().isEmpty())
    }

    @Test
    fun `a transferred account stays closed until the owner starts a new one`() {
        val name = "contract_moved.db"
        val st = ChatStorage(context(), name)
        st.open()
        ChatStorage.startFreshAfterMove(context(), name)
        assertFalse(ChatStorage.accountMoved(context()))
        val st2 = ChatStorage(context(), name)
        st2.open()
        st2.destroyAfterTransfer()
        assertTrue(ChatStorage.accountMoved(context()))
        assertFalse("the database is gone", context().getDatabasePath(name).exists())
        assertFalse("the wrapped key is gone", java.io.File(context().filesDir, "db_key.enc").exists())
        ChatStorage.startFreshAfterMove(context(), name)
        assertFalse(ChatStorage.accountMoved(context()))
    }

    @Test
    fun `unopened messages of a contact that moved follow it to the new uuid`() {
        val u = freshStores("contract_rename.db").unopened
        u.put(UnopenedRow("m1", "old", "TEXT", byteArrayOf(1), null, 10L))
        u.put(UnopenedRow("m2", "other", "TEXT", byteArrayOf(2), null, 11L))
        u.renamePeer("old", "new")
        assertEquals(listOf("new", "other"), u.all().map { it.peer })
    }

    @Test
    fun `the moved screen remembers the account language and forgets it on a new account`() {
        ChatStorage.startFreshAfterMove(context(), "contract_lang.db")
        ChatStorage.markMoved(context(), "es")
        assertTrue(ChatStorage.accountMoved(context()))
        assertEquals("es", ChatStorage.movedLang(context()))
        ChatStorage.startFreshAfterMove(context(), "contract_lang.db")
        assertNull(ChatStorage.movedLang(context()))
        assertFalse(ChatStorage.accountMoved(context()))
    }
}
