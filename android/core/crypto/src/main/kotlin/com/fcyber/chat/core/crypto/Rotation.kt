package com.fcyber.chat.core.crypto

import com.fcyber.chat.core.wire.Primitives.lp
import com.fcyber.chat.core.wire.Primitives.str
import com.fcyber.chat.core.wire.Primitives.u64
import org.signal.libsignal.protocol.IdentityKey

/**
 * Identity-key change statement: old AND new keys (classical + PQ) all sign it, with a
 * timestamp. Ported from packages/protocol/src/hybrid.ts (`rotationSignedBytes`, `signRotation`,
 * `verifyRotation`), W6.
 */
class KeyPair2(val ik: ByteArray, val pqik: ByteArray)
class RotationSig(val c: ByteArray, val pq: ByteArray)
class Rotation(val oldK: KeyPair2, val newK: KeyPair2, val iat: Long, val oldSig: RotationSig, val newSig: RotationSig)

private const val ROTATE_LABEL = "CHAT-HYBRID-ROTATE-v2"

fun rotationSignedBytes(oldK: KeyPair2, newK: KeyPair2, iat: Long): ByteArray =
    str(ROTATE_LABEL) + lp(oldK.ik) + lp(oldK.pqik) + lp(newK.ik) + lp(newK.pqik) + u64(iat)

fun signRotation(oldId: HybridIdentity, newId: HybridIdentity, now: Long = System.currentTimeMillis()): Rotation {
    val oldK = KeyPair2(oldId.classical.publicKey.serialize(), oldId.pq.publicKey)
    val newK = KeyPair2(newId.classical.publicKey.serialize(), newId.pq.publicKey)
    val m = rotationSignedBytes(oldK, newK, now)
    fun sign(id: HybridIdentity) = RotationSig(
        c = id.classical.privateKey.calculateSignature(m),
        pq = MlDsa65.sign(m, id.pq.secretKey, CTX_ROTATE),
    )
    return Rotation(oldK, newK, now, sign(oldId), sign(newId))
}

fun verifyRotation(
    r: Rotation,
    pinnedOld: KeyPair2? = null,
    now: Long = System.currentTimeMillis(),
    skewMs: Long = CLOCK_SKEW_MS,
    maxAgeMs: Long = ROTATION_MAX_AGE_MS,
): VerifyResult {
    return try {
        if (r.iat < 0) return VerifyResult.Fail("bad_validity_window")
        if (r.iat > now + skewMs) return VerifyResult.Fail("not_yet_valid")
        if (now - r.iat > maxAgeMs) return VerifyResult.Fail("expired")
        if (pinnedOld != null && (!r.oldK.ik.contentEquals(pinnedOld.ik) || !r.oldK.pqik.contentEquals(pinnedOld.pqik))) {
            return VerifyResult.Fail("old_identity_mismatch")
        }
        val m = rotationSignedBytes(r.oldK, r.newK, r.iat)
        fun verifyPair(k: KeyPair2, sig: RotationSig): Boolean {
            val c = try {
                IdentityKey(k.ik).publicKey.verifySignature(m, sig.c)
            } catch (_: Exception) {
                false
            }
            val q = MlDsa65.verify(sig.pq, m, k.pqik, CTX_ROTATE)
            return c && q
        }
        val oldOk = verifyPair(r.oldK, r.oldSig)
        val newOk = verifyPair(r.newK, r.newSig)
        if (oldOk && newOk) VerifyResult.Ok else VerifyResult.Fail("bad_signature")
    } catch (_: Exception) {
        VerifyResult.Fail("malformed")
    }
}
