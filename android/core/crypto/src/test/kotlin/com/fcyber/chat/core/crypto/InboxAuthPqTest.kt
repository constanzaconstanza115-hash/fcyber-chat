package com.fcyber.chat.core.crypto

import com.fcyber.chat.core.wire.RelayWireV2
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/** Audit step 6: the phone's ML-DSA co-signature matches the layout the server verifies (shared vector). */
class InboxAuthPqTest {
    private fun hex(s: String) = s.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    private fun field(json: String, k: String) = Regex(""""$k"\s*:\s*"([^"]*)"""").find(json)!!.groupValues[1]

    @Test
    fun `shared vector - same key from seed, same signed bytes, signature verifies`() {
        val dir = System.getProperty("chat.vectorsDir") ?: File("../../../spec/vectors").absolutePath
        val j = File(dir, "inbox_auth_pq.json").readText()
        val (sk, pk) = MlDsa65.keygen(hex(field(j, "seed_hex")))
        assertArrayEquals(hex(field(j, "pqk_hex")), pk)
        val m = RelayWireV2.authSignedBytesPq(field(j, "server_name"), field(j, "uuid"), hex(field(j, "ik_hex")), pk, hex(field(j, "challenge_hex")))
        assertTrue(MlDsa65.verify(hex(field(j, "pqsig_hex")), m, pk, ByteArray(0)))
        // and a fresh phone signature over the same bytes verifies too
        assertTrue(MlDsa65.verify(MlDsa65.sign(m, sk, ByteArray(0)), m, pk, ByteArray(0)))
        val other = RelayWireV2.authSignedBytesPq("other-server", field(j, "uuid"), hex(field(j, "ik_hex")), pk, hex(field(j, "challenge_hex")))
        assertFalse(MlDsa65.verify(hex(field(j, "pqsig_hex")), other, pk, ByteArray(0)))
    }
}
