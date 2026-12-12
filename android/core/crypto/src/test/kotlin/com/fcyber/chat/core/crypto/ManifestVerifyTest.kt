package com.fcyber.chat.core.crypto

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.Base64

class ManifestVerifyTest {
    private val v = VectorLoader.loadSpec("manifest_cross.json")
    private val ed = Base64.getDecoder().decode(v.get("ed_public").asString)
    private val pq = Base64.getDecoder().decode(v.get("pq_public").asString)
    private val msg = v.get("message_utf8").asString.toByteArray(Charsets.UTF_8)
    private fun sig(name: String): String {
        val o = v.getAsJsonObject(name)
        return "{\"ed\":\"${o.get("ed").asString}\",\"pq\":\"${o.get("pq").asString}\"}"
    }

    @Test fun signedByNodeVerifiesInKotlin() = assertTrue(ManifestVerify.verify(msg, sig("sig"), ed, pq))

    @Test fun changedManifestIsRejected() {
        val m = msg.copyOf(); m[5] = (m[5] + 1).toByte()
        assertFalse(ManifestVerify.verify(m, sig("sig"), ed, pq))
    }

    @Test fun badPostQuantumHalfIsRejectedEvenIfEdIsValid() = assertFalse(ManifestVerify.verify(msg, sig("sig_bad_pq"), ed, pq))

    @Test fun wrongKeyAndGarbageAreRejected() {
        assertFalse(ManifestVerify.verify(msg, sig("sig"), ByteArray(32), pq))
        assertFalse(ManifestVerify.verify(msg, "not json", ed, pq))
        assertFalse(ManifestVerify.verify(msg, "", ed, pq))
    }
}
