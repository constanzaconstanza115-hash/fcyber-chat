package com.fcyber.chat.core.crypto

import com.fcyber.chat.core.wire.BundleWire
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Ported from packages/protocol/test/hybrid.test.ts (H1-H5b, F1-F5). Not ported: F6 (startSession
 * / ChatError -- that is the session layer, task A5/A7, not built yet) and the dynamic-typing
 * "malformed" cases from H5 that Kotlin's type system already rules out at compile time (e.g.
 * `x.iat = 'now'`: `BundleFields.iat` is a `Long`, that assignment cannot exist here).
 */
class HybridSignTest {
    private val hour = 3_600_000L

    @Test
    fun `H1 hybrid bundle verifies, pinned identity accepted`() {
        val w = TestBundles.bundle()
        assertEquals(VerifyResult.Ok, verifyHybridBundle(w))
        assertEquals(VerifyResult.Ok, verifyHybridBundle(w, pinned = Pinned(w.fields.ik, w.fields.pqik)))
    }

    @Test
    fun `H2 flip one bit in the classical signature rejects every byte`() {
        val w = TestBundles.bundle()
        var accepted = 0
        for (i in w.sigC.indices) {
            val x = TestBundles.clone(w)
            x.sigC[i] = (x.sigC[i].toInt() xor 1).toByte()
            if (verifyHybridBundle(x).ok) accepted++
        }
        assertEquals(0, accepted)
    }

    @Test
    fun `H2b flip one bit in the ML-DSA signature rejects every byte`() {
        val w = TestBundles.bundle()
        var accepted = 0
        for (i in w.sigPQ.indices) {
            val x = TestBundles.clone(w)
            x.sigPQ[i] = (x.sigPQ[i].toInt() xor (1 shl (i % 8))).toByte()
            if (verifyHybridBundle(x).ok) accepted++
        }
        assertEquals(0, accepted)
    }

    @Test
    fun `H3 tampering with any bundle field including iat exp rejects`() {
        val w = TestBundles.bundle()
        val f = w.fields

        fun flippedByteOf(b: ByteArray): ByteArray = b.copyOf().also { it[it.size / 2] = (it[it.size / 2].toInt() xor 1).toByte() }
        for (mutated in listOf(
            f.copy(ik = flippedByteOf(f.ik)),
            f.copy(pqik = flippedByteOf(f.pqik)),
            f.copy(pk = flippedByteOf(f.pk)),
            f.copy(spk = flippedByteOf(f.spk)),
            f.copy(spkSig = flippedByteOf(f.spkSig)),
            f.copy(kpk = flippedByteOf(f.kpk)),
            f.copy(kpkSig = flippedByteOf(f.kpkSig)),
            f.copy(reg = f.reg + 1),
            f.copy(dev = f.dev + 1),
            f.copy(uuid = "0f3c6e9a-7b1a-4c2d-9e3a-1a2b3c4d5e60"),
            f.copy(pkId = 99), f.copy(spkId = 99), f.copy(kpkId = 99),
            f.copy(iat = f.iat + 1), f.copy(exp = f.exp + 1), f.copy(exp = f.exp - 1),
        )) {
            val x = BundleWire.HybridBundle(mutated, w.sigC.copyOf(), w.sigPQ.copyOf())
            assertFalse(verifyHybridBundle(x).ok, "field mutation should be rejected: $mutated")
        }
    }

    @Test
    fun `H4 swap-key attacks rejected`() {
        val victim = TestBundles.bundle()
        val attacker = TestBundles.bundle()

        var x = TestBundles.clone(victim)
        x = BundleWire.HybridBundle(x.fields.copy(pqik = attacker.fields.pqik.copyOf()), x.sigC, x.sigPQ)
        assertFalse(verifyHybridBundle(x).ok)

        x = TestBundles.clone(victim)
        x = BundleWire.HybridBundle(x.fields.copy(ik = attacker.fields.ik.copyOf()), x.sigC, x.sigPQ)
        assertFalse(verifyHybridBundle(x).ok)

        x = TestBundles.clone(victim)
        x = BundleWire.HybridBundle(x.fields, x.sigC, attacker.sigPQ.copyOf())
        assertFalse(verifyHybridBundle(x).ok)

        x = TestBundles.clone(victim)
        x = BundleWire.HybridBundle(x.fields, attacker.sigC.copyOf(), x.sigPQ)
        assertFalse(verifyHybridBundle(x).ok)

        // attacker re-signs everything with its own keys: a valid bundle, but refused against the pinned victim
        assertEquals(VerifyResult.Ok, verifyHybridBundle(attacker))
        assertEquals(
            VerifyResult.Fail("identity_mismatch"),
            verifyHybridBundle(attacker, pinned = Pinned(victim.fields.ik, victim.fields.pqik)),
        )
        assertFalse(verifyHybridBundle(victim, pinned = Pinned(victim.fields.ik, attacker.fields.pqik)).ok)
        assertFalse(verifyHybridBundle(victim, pinned = Pinned(attacker.fields.ik, victim.fields.pqik)).ok)
    }

    @Test
    fun `H5 downgrade or malformed signatures rejected, never throws`() {
        val w = TestBundles.bundle()
        val f = w.fields

        val badBundles = listOf(
            BundleWire.HybridBundle(f, w.sigC, ByteArray(0)),
            BundleWire.HybridBundle(f, w.sigC, w.sigPQ.copyOf(w.sigPQ.size - 1)),
            BundleWire.HybridBundle(f, w.sigC, ByteArray(MlDsa65.SIGNATURE_LEN)),
            BundleWire.HybridBundle(f, ByteArray(0), w.sigPQ),
            BundleWire.HybridBundle(f.copy(pqik = f.pqik.copyOf(100)), w.sigC, w.sigPQ),
            BundleWire.HybridBundle(f.copy(ik = ByteArray(33)), w.sigC, w.sigPQ),
        )
        for (bad in badBundles) assertFalse(verifyHybridBundle(bad).ok)
        assertFalse(verifyHybridBundle(null).ok)
    }

    @Test
    fun `H5b wrong-context ML-DSA signature over the right bytes is refused`() {
        val bob = newHybridIdentity()
        val w2 = TestBundles.bundle(bob)
        val m = BundleWire.bundleSignedBytes(w2.fields)
        var x = BundleWire.HybridBundle(w2.fields, w2.sigC, MlDsa65.sign(m, bob.pq.secretKey, "other-context".toByteArray(Charsets.UTF_8)))
        assertFalse(verifyHybridBundle(x).ok)
        x = BundleWire.HybridBundle(w2.fields, w2.sigC, MlDsa65.sign(m, bob.pq.secretKey, CTX_BUNDLE))
        assertTrue(verifyHybridBundle(x).ok)
    }

    @Test
    fun `F1 default window, iat=now exp=now+24h, accepted inside, rejected after expiry`() {
        val t0 = 1_800_000_000_000L
        val w = TestBundles.bundle(now = t0)
        assertEquals(t0, w.fields.iat)
        assertEquals(t0 + BUNDLE_DEFAULT_TTL_MS, w.fields.exp)
        assertEquals(VerifyResult.Ok, verifyHybridBundle(w, now = t0))
        assertEquals(VerifyResult.Ok, verifyHybridBundle(w, now = t0 + 12 * hour))
        assertEquals(VerifyResult.Ok, verifyHybridBundle(w, now = w.fields.exp - 1))
        assertEquals(VerifyResult.Fail("expired"), verifyHybridBundle(w, now = w.fields.exp))
        assertEquals(VerifyResult.Fail("expired"), verifyHybridBundle(w, now = w.fields.exp + 7 * 24 * hour))
    }

    @Test
    fun `F2 bundle from the future refused beyond the 5 minute clock-skew allowance`() {
        val t0 = 1_800_000_000_000L
        val w = TestBundles.bundle(now = t0)
        assertEquals(VerifyResult.Ok, verifyHybridBundle(w, now = t0 - CLOCK_SKEW_MS))
        assertEquals(VerifyResult.Fail("not_yet_valid"), verifyHybridBundle(w, now = t0 - CLOCK_SKEW_MS - 1))
        assertEquals(VerifyResult.Fail("not_yet_valid"), verifyHybridBundle(w, now = t0 - 3 * hour))
    }

    @Test
    fun `F3 absurdly long validity and inverted windows refused even with valid signatures`() {
        val t0 = 1_800_000_000_000L
        val long = TestBundles.bundle(now = t0, ttlMs = BUNDLE_MAX_LIFETIME_MS + 1)
        assertEquals(VerifyResult.Fail("bad_validity_window"), verifyHybridBundle(long, now = t0 + 1))
        val edge = TestBundles.bundle(now = t0, ttlMs = BUNDLE_MAX_LIFETIME_MS)
        assertEquals(VerifyResult.Ok, verifyHybridBundle(edge, now = t0 + 1))
        val zero = TestBundles.bundle(now = t0, ttlMs = 0)
        assertEquals(VerifyResult.Fail("bad_validity_window"), verifyHybridBundle(zero, now = t0))
        val neg = TestBundles.bundle(now = t0, ttlMs = -hour)
        assertEquals(VerifyResult.Fail("bad_validity_window"), verifyHybridBundle(neg, now = t0))
    }

    @Test
    fun `F4 an attacker cannot extend or move the window without breaking both signatures`() {
        val t0 = 1_800_000_000_000L
        val w = TestBundles.bundle(now = t0)
        val later = t0 + 3 * 24 * hour
        val x = BundleWire.HybridBundle(w.fields.copy(exp = later + hour, iat = later), w.sigC, w.sigPQ)
        assertEquals(VerifyResult.Fail("bad_signature"), verifyHybridBundle(x, now = later))
        val y = BundleWire.HybridBundle(w.fields.copy(exp = w.fields.exp + hour), w.sigC, w.sigPQ)
        assertFalse(verifyHybridBundle(y, now = t0).ok)
    }

    @Test
    fun `F5 rollback, a pinned contact refuses an older bundle than the newest it has seen`() {
        val t0 = 1_800_000_000_000L
        val bob = newHybridIdentity()
        val old = TestBundles.bundle(bob, now = t0, parts = TestBundles.prekeyParts(1, 1, 1))
        val fresh = TestBundles.bundle(bob, now = t0 + hour, parts = TestBundles.prekeyParts(2, 2, 2))
        val pinned = Pinned(fresh.fields.ik, fresh.fields.pqik, lastIat = fresh.fields.iat)
        assertEquals(VerifyResult.Ok, verifyHybridBundle(fresh, pinned = pinned, now = t0 + hour))
        assertEquals(VerifyResult.Fail("rollback"), verifyHybridBundle(old, pinned = pinned, now = t0 + hour))
        assertEquals(
            VerifyResult.Ok,
            verifyHybridBundle(old, pinned = Pinned(old.fields.ik, old.fields.pqik), now = t0 + hour),
            "without lastIat the older one is fine",
        )
    }

    @Test
    fun `H7b wire format round trip, hash covers signatures`() {
        val w = TestBundles.bundle()
        val bytes = BundleWire.serializeBundle(w)
        val back = BundleWire.parseBundle(bytes)
        assertTrue(back != null)
        assertEquals(VerifyResult.Ok, verifyHybridBundle(back))
        assertTrue(BundleWire.bundleHash(back!!).contentEquals(BundleWire.bundleHash(w)))
        val x = BundleWire.HybridBundle(w.fields, w.sigC.copyOf().also { it[0] = (it[0].toInt() xor 1).toByte() }, w.sigPQ)
        assertFalse(BundleWire.bundleHash(x).contentEquals(BundleWire.bundleHash(w)))
    }
}
