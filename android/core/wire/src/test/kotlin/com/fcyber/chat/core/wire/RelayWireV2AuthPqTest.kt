package com.fcyber.chat.core.wire

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/** Audit step 6: the auth frame carries an optional ML-DSA-65 co-signature (4 or 6 fields, nothing else). */
class RelayWireV2AuthPqTest {
    private val ik = ByteArray(33) { 1 }
    private val sig = ByteArray(64) { 2 }
    private val uuid = "00000000-0000-4000-8000-000000000001"
    private val pqk = ByteArray(RelayWireV2.ML_DSA_65_PUB_LEN) { 3 }
    private val pqsig = ByteArray(RelayWireV2.ML_DSA_65_SIG_LEN) { 4 }

    private fun text(f: RelayWireV2.ClientFrame) = String(RelayWireV2.encodeClientFrame(f), Charsets.UTF_8)

    @Test
    fun `hybrid auth round-trips and the classical-only form is unchanged`() {
        val back = RelayWireV2.parseClientFrame(text(RelayWireV2.ClientFrame.Auth(ik, uuid, sig, pqk, pqsig))) as RelayWireV2.ClientFrame.Auth
        assertArrayEquals(pqk, back.pqk)
        assertArrayEquals(pqsig, back.pqsig)
        val classic = text(RelayWireV2.ClientFrame.Auth(ik, uuid, sig))
        assertEquals(false, classic.contains("pq"))
        val c = RelayWireV2.parseClientFrame(classic) as RelayWireV2.ClientFrame.Auth
        assertNull(c.pqk)
    }

    @Test
    fun `wrong pq lengths or a 5-field frame are rejected`() {
        val good = text(RelayWireV2.ClientFrame.Auth(ik, uuid, sig, pqk, pqsig))
        val short = text(RelayWireV2.ClientFrame.Auth(ik, uuid, sig, pqk.copyOf(100), pqsig))
        assertNull(RelayWireV2.parseClientFrame(short))
        val five = good.substringBefore(",\"pqsig\"") + "}"
        assertNull(RelayWireV2.parseClientFrame(five))
    }
}
