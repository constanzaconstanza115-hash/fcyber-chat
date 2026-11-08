package com.fcyber.chat.core.crypto

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test

/** Ported from packages/protocol/test/hybrid.test.ts (F7, H6). */
class RotationTest {
    private val hour = 3_600_000L

    @Test
    fun `F7 rotation statement carries a timestamp, stale and future ones refused`() {
        val t0 = 1_800_000_000_000L
        val oldId = newHybridIdentity()
        val newId = newHybridIdentity()
        val r = signRotation(oldId, newId, t0)
        assertEquals(VerifyResult.Ok, verifyRotation(r, now = t0))
        assertEquals(VerifyResult.Fail("expired"), verifyRotation(r, now = t0 + 31 * 24 * hour))
        assertEquals(VerifyResult.Fail("not_yet_valid"), verifyRotation(r, now = t0 - hour))
        val moved = Rotation(r.oldK, r.newK, r.iat + 1000, r.oldSig, r.newSig)
        assertEquals(VerifyResult.Fail("bad_signature"), verifyRotation(moved, now = t0 + 2000))
    }

    @Test
    fun `H6 identity-key change statement needs all four signatures`() {
        val oldId = newHybridIdentity()
        val newId = newHybridIdentity()
        val r = signRotation(oldId, newId)
        val pinnedOld = KeyPair2(r.oldK.ik, r.oldK.pqik)
        assertEquals(VerifyResult.Ok, verifyRotation(r, pinnedOld = pinnedOld))

        fun flip(sig: RotationSig, part: String): RotationSig = when (part) {
            "c" -> RotationSig(sig.c.copyOf().also { it[5] = (it[5].toInt() xor 1).toByte() }, sig.pq)
            else -> RotationSig(sig.c, sig.pq.copyOf().also { it[5] = (it[5].toInt() xor 1).toByte() })
        }
        for ((who, part) in listOf("oldSig" to "c", "oldSig" to "pq", "newSig" to "c", "newSig" to "pq")) {
            val x = if (who == "oldSig") {
                Rotation(r.oldK, r.newK, r.iat, flip(r.oldSig, part), r.newSig)
            } else {
                Rotation(r.oldK, r.newK, r.iat, r.oldSig, flip(r.newSig, part))
            }
            assertFalse(verifyRotation(x, pinnedOld = pinnedOld).ok, "$who.$part")
        }

        val anotherOld = newHybridIdentity()
        assertFalse(verifyRotation(signRotation(anotherOld, newId), pinnedOld = pinnedOld).ok)

        val forged = signRotation(anotherOld, newId)
        val claimingVictimsOldKey = Rotation(r.oldK, forged.newK, forged.iat, forged.oldSig, forged.newSig)
        assertFalse(verifyRotation(claimingVictimsOldKey, pinnedOld = pinnedOld).ok)
    }
}
