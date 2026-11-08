package com.fcyber.chat.core.crypto

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Ported from packages/protocol/test/prekeys.test.ts (K1-K11, `PrekeyManager`). */
class PrekeyManagerTest {
    private val now = 1_800_000_000_000L
    private val hour = 3_600_000L
    private val day = 24 * hour

    @Test
    fun `K1 default pool, 20 one-time EC plus 20 one-time ML-KEM, a signed prekey and a last-resort key, memory only`() {
        val o = TestKit.owner()
        val s = o.mgr.stats()
        assertEquals(20, s.ecAvailable)
        assertEquals(20, s.kemAvailable)
        assertEquals(20, o.bob.stores.pre.m.size)
        assertEquals(21, o.bob.stores.kyber.m.size, "20 one-time + 1 last-resort")
        assertTrue(o.bob.stores.kyber.lastResort.contains(o.mgr.lastResortId()))
        val st = o.mgr.staticBundle()
        assertEquals(0, st.fields.pk.size, "the static bundle has no one-time EC key")
        assertEquals(0L, st.fields.pkId)
        assertEquals(o.mgr.lastResortId().toLong(), st.fields.kpkId)
        assertEquals(VerifyResult.Ok, verifyHybridBundle(st, now = now))
        assertThrows(IllegalArgumentException::class.java) { PoolConfig(poolSize = 0) }
        assertThrows(IllegalArgumentException::class.java) { PoolConfig(poolSize = 5, threshold = 6) }
    }

    @Test
    fun `K2 every issued bundle takes distinct one-time keys, nothing issued twice, 21st falls back to last-resort`() {
        val o = TestKit.owner()
        val seenEc = mutableSetOf<String>()
        val seenKem = mutableSetOf<String>()
        val idsEc = mutableSetOf<Long>()
        val idsKem = mutableSetOf<Long>()
        repeat(20) {
            val (bundle, oneTimeEc, oneTimeKem) = o.mgr.issue(now)
            assertTrue(oneTimeEc && oneTimeKem)
            assertEquals(VerifyResult.Ok, verifyHybridBundle(bundle, now = now))
            val ecHex = bundle.fields.pk.toHex()
            val kemHex = bundle.fields.kpk.toHex()
            assertTrue(!seenEc.contains(ecHex) && !seenKem.contains(kemHex) && !idsEc.contains(bundle.fields.pkId) && !idsKem.contains(bundle.fields.kpkId))
            seenEc += ecHex; seenKem += kemHex; idsEc += bundle.fields.pkId; idsKem += bundle.fields.kpkId
            assertNotEquals(o.mgr.lastResortId().toLong(), bundle.fields.kpkId)
        }
        assertEquals(0, o.mgr.stats().ecAvailable)
        repeat(3) {
            val (bundle, oneTimeEc, oneTimeKem) = o.mgr.issue(now)
            assertTrue(!oneTimeEc && !oneTimeKem)
            assertEquals(0, bundle.fields.pk.size)
            assertEquals(o.mgr.lastResortId().toLong(), bundle.fields.kpkId)
            assertEquals(VerifyResult.Ok, verifyHybridBundle(bundle, now = now))
        }
    }

    @Test
    fun `K3 one-time keys are single use, removed from the stores after the first message, bookkeeping notices`() {
        val o = TestKit.owner(PoolConfig(poolSize = 6, threshold = 2))
        val i1 = o.mgr.issue(now)
        val i2 = o.mgr.issue(now)
        assertTrue(o.bob.stores.pre.has(i1.bundle.fields.pkId.toInt()) && o.bob.stores.kyber.has(i1.bundle.fields.kpkId.toInt()))
        val m1 = TestKit.firstMessage(o.bob, i1.bundle, now)
        assertEquals("hi", String(m1.plain(o.bob), Charsets.UTF_8))
        assertFalse(o.bob.stores.pre.has(i1.bundle.fields.pkId.toInt()), "EC one-time key gone")
        assertFalse(o.bob.stores.kyber.has(i1.bundle.fields.kpkId.toInt()), "ML-KEM one-time key gone")
        assertTrue(o.bob.stores.pre.has(i2.bundle.fields.pkId.toInt()), "the other issued key is untouched")
        val r = o.mgr.maintain(now + 1000)
        assertEquals(2, o.mgr.stats().consumed, "one EC + one ML-KEM consumed")
        assertEquals(1, o.mgr.stats().ecIssued)
        assertEquals(0, r.expired)
        // a second initiator that holds the SAME bundle (the old one-bundle-for-everyone situation) cannot use it any more
        val alice2 = createAccount()
        startSession(alice2, i1.bundle, now = now)
        val c2 = encrypt(alice2, o.bob.uuid, "second".toByteArray(Charsets.UTF_8))
        org.junit.jupiter.api.Assertions.assertThrows(Exception::class.java) { decrypt(o.bob, alice2.uuid, c2.type, c2.bytes) }
    }

    @Test
    fun `K4 empty pool, the last-resort key keeps sessions working both ways, is not deleted, every first message accepted once`() {
        val o = TestKit.owner(PoolConfig(poolSize = 2, threshold = 0))
        o.mgr.issue(now); o.mgr.issue(now) // pool now empty
        val lrId = o.mgr.lastResortId()
        val firsts = mutableListOf<TestKit.FirstMessage>()
        for (i in 0 until 3) {
            val (bundle, _, oneTimeKem) = o.mgr.issue(now)
            assertFalse(oneTimeKem)
            val m = TestKit.firstMessage(o.bob, bundle, now, "lr$i")
            assertEquals("lr$i", String(m.plain(o.bob), Charsets.UTF_8))
            // the session works in the other direction too
            val back = encrypt(o.bob, m.alice.uuid, "reply".toByteArray(Charsets.UTF_8))
            assertEquals("reply", String(decrypt(m.alice, o.bob.uuid, back.type, back.bytes), Charsets.UTF_8))
            firsts += m
        }
        assertTrue(o.bob.stores.kyber.has(lrId), "last-resort key stays")
        // replay of an already accepted first message, even after the session record is gone
        for (m in firsts) {
            o.bob.stores.session.m.clear()
            assertThrows(Exception::class.java) { m.plain(o.bob) }
        }
    }

    @Test
    fun `K5 replayed first message that used a consumed one-time prekey is rejected`() {
        val o = TestKit.owner()
        val (bundle, _, _) = o.mgr.issue(now)
        val m = TestKit.firstMessage(o.bob, bundle)
        assertEquals(CipherType.PREKEY, m.c.type)
        assertEquals("hi", String(m.plain(o.bob), Charsets.UTF_8))
        assertThrows(Exception::class.java) { m.plain(o.bob) }
        o.bob.stores.session.m.clear() // an attacker who also made Bob forget the session still gets nothing
        assertThrows(Exception::class.java) { m.plain(o.bob) }
        assertFalse(o.bob.stores.session.has(addressOf(m.alice.uuid)))
    }

    @Test
    fun `K6 last-resort replay record, same key-spk-baseKey refused, a different base key fine`() {
        val o = TestKit.owner(PoolConfig(poolSize = 1, threshold = 0))
        val st = o.mgr.staticBundle()
        val a1 = TestKit.firstMessage(o.bob, st, now, "one")
        assertEquals("one", String(a1.plain(o.bob), Charsets.UTF_8))
        o.bob.stores.session.m.clear()
        assertThrows(Exception::class.java) { a1.plain(o.bob) }
        val a2 = TestKit.firstMessage(o.bob, st, now, "two") // same static bundle, new initiator = new base key
        assertEquals("two", String(a2.plain(o.bob), Charsets.UTF_8))
    }

    @Test
    fun `K7 replenishment, below threshold the pool is refilled to its size, new keys have new ids`() {
        val o = TestKit.owner(PoolConfig(poolSize = 10, threshold = 4))
        val first = mutableSetOf<Long>()
        repeat(6) { first += o.mgr.issue(now).bundle.fields.pkId }
        assertEquals(0, o.mgr.maintain(now).replenished, "4 left, not below 4")
        first += o.mgr.issue(now).bundle.fields.pkId
        val r = o.mgr.maintain(now)
        assertEquals(14, r.replenished, "3 + 3 left, refilled to 10 + 10")
        val s = o.mgr.stats()
        assertEquals(10, s.ecAvailable); assertEquals(10, s.kemAvailable)
        repeat(10) { assertFalse(first.contains(o.mgr.issue(now).bundle.fields.pkId), "no id is ever reused") }
        assertTrue(o.bob.stores.pre.m.size >= 10)
    }

    @Test
    fun `K8 issued keys never used are deleted when their bundle has expired`() {
        val o = TestKit.owner(PoolConfig(poolSize = 5, threshold = 1, issuedTtlMs = hour))
        val (bundle, _, _) = o.mgr.issue(now)
        assertTrue(o.bob.stores.pre.has(bundle.fields.pkId.toInt()))
        o.mgr.maintain(now + hour - 1)
        assertTrue(o.bob.stores.pre.has(bundle.fields.pkId.toInt()))
        val r = o.mgr.maintain(now + hour)
        assertEquals(2, r.expired)
        assertFalse(o.bob.stores.pre.has(bundle.fields.pkId.toInt()) || o.bob.stores.kyber.has(bundle.fields.kpkId.toInt()))
        assertEquals(0, o.mgr.stats().ecIssued)
    }

    @Test
    fun `K9 rotation, new signed prekey plus last-resort key, re-signed with new iat exp, old kept for grace then deleted`() {
        val o = TestKit.owner(PoolConfig(rotateMs = 7 * day, graceMs = 2 * day, issuedTtlMs = 2 * day))
        val old = o.mgr.staticBundle()
        var r = o.mgr.maintain(now + 6 * day)
        assertFalse(r.rotated)
        assertTrue(r.resigned, "half of the 24h validity is gone: re-signed with the same keys")
        val mid = o.mgr.staticBundle()
        val oldIssued = o.mgr.issue(now + 6 * day).bundle // issued just before the rotation, built on the old signed prekey
        assertEquals(old.fields.spkId, mid.fields.spkId)
        assertTrue(mid.fields.iat > old.fields.iat && mid.fields.exp > old.fields.exp)
        val t = now + 7 * day
        r = o.mgr.maintain(t)
        assertTrue(r.rotated)
        val nu = o.mgr.staticBundle()
        assertNotEquals(old.fields.spkId, nu.fields.spkId); assertNotEquals(old.fields.kpkId, nu.fields.kpkId)
        assertFalse(old.fields.spk.contentEquals(nu.fields.spk)); assertFalse(old.fields.kpk.contentEquals(nu.fields.kpk))
        assertEquals(t, nu.fields.iat); assertEquals(t + 24 * hour, nu.fields.exp)
        assertEquals(VerifyResult.Ok, verifyHybridBundle(nu, now = t, pinned = Pinned(old.fields.ik, old.fields.pqik, lastIat = mid.fields.iat)))
        assertEquals(1, o.mgr.stats().rotations)
        // grace: the old signed prekey still decrypts a first message that was prepared against the old bundle
        assertTrue(o.bob.stores.signed.has(old.fields.spkId.toInt()) && o.bob.stores.kyber.has(old.fields.kpkId.toInt()))
        val m = TestKit.firstMessage(o.bob, oldIssued, now + 6 * day)
        assertEquals("hi", String(m.plain(o.bob), Charsets.UTF_8))
        // after the grace period the old keys are gone
        o.mgr.maintain(t + 2 * day)
        assertFalse(o.bob.stores.signed.has(old.fields.spkId.toInt()) || o.bob.stores.kyber.has(old.fields.kpkId.toInt()))
        assertTrue(o.bob.stores.signed.has(nu.fields.spkId.toInt()) && o.bob.stores.kyber.has(nu.fields.kpkId.toInt()))
        // the new last-resort key works
        val m2 = TestKit.firstMessage(o.bob, o.mgr.staticBundle(), t + 2 * day, "after rotation")
        assertEquals("after rotation", String(m2.plain(o.bob), Charsets.UTF_8))
    }

    @Test
    fun `K10 hybrid signature layer after rotation, stale and rolled-back bundles rejected, tampering rejected`() {
        val o = TestKit.owner(PoolConfig(rotateMs = 7 * day))
        val old = o.mgr.staticBundle()
        o.mgr.maintain(now + 7 * day)
        val nu = o.mgr.staticBundle()
        val pinned = Pinned(nu.fields.ik, nu.fields.pqik, lastIat = nu.fields.iat)
        assertEquals(VerifyResult.Ok, verifyHybridBundle(nu, now = now + 7 * day, pinned = pinned))
        assertEquals(VerifyResult.Fail("expired"), verifyHybridBundle(old, now = now + 7 * day, pinned = pinned), "old bundle is stale")
        assertEquals(VerifyResult.Fail("rollback"), verifyHybridBundle(old, now = now + hour, pinned = pinned), "not yet expired but older than the newest seen")
        assertEquals(VerifyResult.Fail("expired"), verifyHybridBundle(nu, now = now + 7 * day + 24 * hour))
        for (flipSigC in listOf(true, false)) {
            val sigC = if (flipSigC) nu.sigC.copyOf().also { it[5] = (it[5].toInt() xor 1).toByte() } else nu.sigC
            val sigPQ = if (!flipSigC) nu.sigPQ.copyOf().also { it[5] = (it[5].toInt() xor 1).toByte() } else nu.sigPQ
            val bad = com.fcyber.chat.core.wire.BundleWire.HybridBundle(nu.fields, sigC, sigPQ)
            assertFalse(verifyHybridBundle(bad, now = now + 7 * day).ok)
        }
        // swapping in the old signed prekey under the new signatures is detected
        val swapped = com.fcyber.chat.core.wire.BundleWire.HybridBundle(
            nu.fields.copy(spk = old.fields.spk, spkSig = old.fields.spkSig, spkId = old.fields.spkId), nu.sigC, nu.sigPQ,
        )
        assertFalse(verifyHybridBundle(swapped, now = now + 7 * day).ok)
        // the hash that the QR carries changes with the re-signing
        assertFalse(com.fcyber.chat.core.wire.BundleWire.bundleHash(old).contentEquals(com.fcyber.chat.core.wire.BundleWire.bundleHash(nu)))
    }

    @Test
    fun `K11 bundle wire format, a bundle without a one-time EC key round-trips, id and key must agree`() {
        val o = TestKit.owner()
        val st = o.mgr.staticBundle()
        val back = com.fcyber.chat.core.wire.BundleWire.parseBundle(com.fcyber.chat.core.wire.BundleWire.serializeBundle(st))!!
        assertTrue(back.fields.pk.isEmpty() && back.fields.pkId == 0L)
        assertEquals(VerifyResult.Ok, verifyHybridBundle(back, now = now))

        // empty key with a non-zero id must be rejected
        val tamperedEmpty = com.fcyber.chat.core.wire.BundleWire.HybridBundle(st.fields.copy(pkId = 7L), st.sigC, st.sigPQ)
        assertEquals(null, com.fcyber.chat.core.wire.BundleWire.parseBundle(com.fcyber.chat.core.wire.BundleWire.serializeBundle(tamperedEmpty)))

        // key present with id 0 must be rejected
        val full = o.mgr.issue(now).bundle
        val tamperedFull = com.fcyber.chat.core.wire.BundleWire.HybridBundle(full.fields.copy(pkId = 0L), full.sigC, full.sigPQ)
        assertEquals(null, com.fcyber.chat.core.wire.BundleWire.parseBundle(com.fcyber.chat.core.wire.BundleWire.serializeBundle(tamperedFull)))
    }

    private fun ByteArray.toHex(): String {
        val sb = StringBuilder(size * 2)
        for (b in this) sb.append("%02x".format(b))
        return sb.toString()
    }
}
