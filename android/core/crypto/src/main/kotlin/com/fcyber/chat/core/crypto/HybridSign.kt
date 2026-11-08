package com.fcyber.chat.core.crypto

import com.fcyber.chat.core.wire.BundleWire
import com.fcyber.chat.core.wire.BundleWire.BundleFields
import com.fcyber.chat.core.wire.BundleWire.HybridBundle
import com.fcyber.chat.core.wire.Primitives.isSafeNonNegative
import com.fcyber.chat.core.wire.Primitives.isU32Range
import org.signal.libsignal.protocol.IdentityKey

/** Domain-separation context strings (FIPS 204 context argument). */
val CTX_BUNDLE: ByteArray = "chat-v1/bundle".toByteArray(Charsets.UTF_8)
val CTX_ROTATE: ByteArray = "chat-v1/identity-rotation".toByteArray(Charsets.UTF_8)

/** Freshness policy. All values in milliseconds. Ported from packages/protocol/src/hybrid.ts. */
const val BUNDLE_DEFAULT_TTL_MS = 24L * 3_600_000L // what we sign by default
const val BUNDLE_MAX_LIFETIME_MS = 7L * 24 * 3_600_000L // longest exp - iat we accept
const val CLOCK_SKEW_MS = 5L * 60_000L // iat may be at most this far in the future
const val ROTATION_MAX_AGE_MS = 30L * 24 * 3_600_000L

/** The classical-signed-prekey material this module does not generate (that is session/prekey management, A5). */
class PrekeyParts(
    val pkId: Long, val pk: ByteArray,
    val spkId: Long, val spk: ByteArray, val spkSig: ByteArray,
    val kpkId: Long, val kpk: ByteArray, val kpkSig: ByteArray,
)

/**
 * Builds and signs a hybrid prekey bundle (W2/W4/W5): both `identity.classical` and
 * `identity.pq` sign over the same bytes (`BundleWire.bundleSignedBytes`). Ported from
 * packages/protocol/src/hybrid.ts `signHybridBundle`.
 */
fun signHybridBundle(
    identity: HybridIdentity,
    parts: PrekeyParts,
    reg: Long,
    uuid: String,
    dev: Long = 1,
    now: Long = System.currentTimeMillis(),
    ttlMs: Long = BUNDLE_DEFAULT_TTL_MS,
): HybridBundle {
    val fields = BundleFields(
        reg = reg, dev = dev, uuid = uuid,
        ik = identity.classical.publicKey.serialize(), pqik = identity.pq.publicKey,
        pkId = parts.pkId, pk = parts.pk,
        spkId = parts.spkId, spk = parts.spk, spkSig = parts.spkSig,
        kpkId = parts.kpkId, kpk = parts.kpk, kpkSig = parts.kpkSig,
        iat = now, exp = now + ttlMs,
    )
    val m = BundleWire.bundleSignedBytes(fields)
    val sigC = identity.classical.privateKey.calculateSignature(m)
    val sigPQ = MlDsa65.sign(m, identity.pq.secretKey, CTX_BUNDLE)
    return HybridBundle(fields, sigC, sigPQ)
}

/** A previously-seen identity to pin against (TOFU / safety-number-confirmed contact). */
class Pinned(val ik: ByteArray, val pqik: ByteArray, val lastIat: Long? = null)

sealed class VerifyResult {
    data object Ok : VerifyResult()
    data class Fail(val reason: String) : VerifyResult()

    val ok: Boolean get() = this is Ok
}

/**
 * Never throws on malformed input. Checks, in this order: shape, pinned identity, validity
 * window, both signatures (both are evaluated before deciding -- no early exit that would leak
 * which one failed). Ported from packages/protocol/src/hybrid.ts `verifyHybridBundle`.
 *
 * Kotlin's type system already rules out most of the TS reference's dynamic-typing "malformed"
 * cases (a `BundleFields.iat` can never be the string `"now"`), so this focuses on the checks
 * that are still runtime decisions here: byte lengths, numeric ranges, the validity window, the
 * pin, and the two signatures.
 */
fun verifyHybridBundle(
    bundle: HybridBundle?,
    pinned: Pinned? = null,
    now: Long = System.currentTimeMillis(),
    skewMs: Long = CLOCK_SKEW_MS,
    maxLifetimeMs: Long = BUNDLE_MAX_LIFETIME_MS,
): VerifyResult {
    return try {
        if (bundle == null) return VerifyResult.Fail("missing_or_bad_signature")
        val f = bundle.fields
        if (bundle.sigPQ.size != MlDsa65.SIGNATURE_LEN) return VerifyResult.Fail("missing_or_bad_signature")
        if (f.pqik.size != MlDsa65.PUBLIC_KEY_LEN) return VerifyResult.Fail("bad_pq_key")
        if (f.ik.size != 33) return VerifyResult.Fail("bad_classical_key")
        if (!isSafeNonNegative(f.iat) || !isSafeNonNegative(f.exp)) return VerifyResult.Fail("bad_validity_window")
        if (!isU32Range(f.reg) || !isU32Range(f.dev) || !isU32Range(f.pkId) || !isU32Range(f.spkId) || !isU32Range(f.kpkId)) {
            return VerifyResult.Fail("malformed")
        }
        if (pinned != null && (!f.ik.contentEquals(pinned.ik) || !f.pqik.contentEquals(pinned.pqik))) {
            return VerifyResult.Fail("identity_mismatch")
        }
        if (f.exp <= f.iat || f.exp - f.iat > maxLifetimeMs) return VerifyResult.Fail("bad_validity_window")
        if (f.iat > now + skewMs) return VerifyResult.Fail("not_yet_valid")
        if (f.exp <= now) return VerifyResult.Fail("expired")
        if (pinned?.lastIat != null && f.iat < pinned.lastIat) return VerifyResult.Fail("rollback")

        val m = BundleWire.bundleSignedBytes(f)
        val classicalOk = try {
            IdentityKey(f.ik).publicKey.verifySignature(m, bundle.sigC)
        } catch (_: Exception) {
            false
        }
        val pqOk = MlDsa65.verify(bundle.sigPQ, m, f.pqik, CTX_BUNDLE)
        if (!(classicalOk && pqOk)) return VerifyResult.Fail("bad_signature")
        VerifyResult.Ok
    } catch (_: Exception) {
        VerifyResult.Fail("malformed")
    }
}
