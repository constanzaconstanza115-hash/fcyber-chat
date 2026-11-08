package com.fcyber.chat.core.crypto

import com.fcyber.chat.core.wire.BundleWire.HybridBundle
import java.security.SecureRandom

/** Test-only helper to build realistic-shaped (but not wire-validated) signed bundles. */
internal object TestBundles {
    private val rnd = SecureRandom()
    private fun randomBytes(n: Int): ByteArray = ByteArray(n).also { rnd.nextBytes(it) }

    fun prekeyParts(pkId: Long = 7L, spkId: Long = 3L, kpkId: Long = 5L): PrekeyParts = PrekeyParts(
        pkId = pkId, pk = randomBytes(33),
        spkId = spkId, spk = randomBytes(33), spkSig = randomBytes(64),
        kpkId = kpkId, kpk = randomBytes(1569), kpkSig = randomBytes(64),
    )

    fun bundle(
        identity: HybridIdentity = newHybridIdentity(),
        now: Long = System.currentTimeMillis(),
        ttlMs: Long = BUNDLE_DEFAULT_TTL_MS,
        parts: PrekeyParts = prekeyParts(),
        uuid: String = "0f3c6e9a-7b1a-4c2d-9e3a-1a2b3c4d5e6f",
        reg: Long = 123L,
    ): HybridBundle = signHybridBundle(identity, parts, reg = reg, uuid = uuid, now = now, ttlMs = ttlMs)

    fun clone(b: HybridBundle): HybridBundle {
        val f = b.fields
        return HybridBundle(
            f.copy(ik = f.ik.copyOf(), pqik = f.pqik.copyOf(), pk = f.pk.copyOf(), spk = f.spk.copyOf(), spkSig = f.spkSig.copyOf(), kpk = f.kpk.copyOf(), kpkSig = f.kpkSig.copyOf()),
            b.sigC.copyOf(),
            b.sigPQ.copyOf(),
        )
    }
}
