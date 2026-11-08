package com.fcyber.chat.core.crypto

import com.fcyber.chat.core.crypto.VectorLoader.hexToBytes
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory

class MlDsa65Test {

    @Test
    fun lengthsMatchFips204() {
        assertEquals(32, MlDsa65.SEED_LEN)
        assertEquals(1952, MlDsa65.PUBLIC_KEY_LEN)
        assertEquals(4032, MlDsa65.SECRET_KEY_LEN)
        assertEquals(3309, MlDsa65.SIGNATURE_LEN)
    }

    @TestFactory
    fun keygenMatchesNoble(): List<DynamicTest> {
        val v = VectorLoader.loadSpec("mldsa_cross.json")
        return v.getAsJsonArray("keygen").mapIndexed { i, e ->
            val o = e.asJsonObject
            val seed = hexToBytes(o.get("seed_hex").asString)
            val wantPub = hexToBytes(o.get("public_key_hex").asString)
            DynamicTest.dynamicTest("keygen #$i") {
                val (_, pub) = MlDsa65.keygen(seed)
                assertArrayEquals(wantPub, pub)
            }
        }
    }

    @TestFactory
    fun verifiesSignaturesMadeByNoble(): List<DynamicTest> {
        val v = VectorLoader.loadSpec("mldsa_cross.json")
        val msg = hexToBytes(v.get("message_hex").asString)
        return v.getAsJsonArray("verify").map { e ->
            val o = e.asJsonObject
            val name = o.get("name").asString
            val pub = hexToBytes(o.get("public_key_hex").asString)
            val sig = hexToBytes(o.get("signature_hex").asString)
            val ctx = o.get("context_utf8").asString.toByteArray(Charsets.UTF_8)
            val expect = o.get("expect").asBoolean
            DynamicTest.dynamicTest(name) {
                assertEquals(expect, MlDsa65.verify(sig, msg, pub, ctx))
            }
        }
    }

    @Test
    fun deterministicSignatureMatchesNoble() {
        // "it is not a gate" per the vector file's own description -- but BC's MLDSASigner is in
        // fact deterministic by default (no randomness source passed to init), so this does match.
        val v = VectorLoader.loadSpec("mldsa_cross.json")
        val keygen0 = v.getAsJsonArray("keygen")[0].asJsonObject
        val seed = hexToBytes(keygen0.get("seed_hex").asString)
        val msg = hexToBytes(v.get("message_hex").asString)
        val d = v.getAsJsonObject("deterministic_signature")
        val ctx = d.get("context_utf8").asString.toByteArray(Charsets.UTF_8)
        val wantSig = hexToBytes(d.get("signature_hex").asString)

        val (secretKey, pub) = MlDsa65.keygen(seed)
        assertArrayEquals(hexToBytes(d.get("public_key_hex").asString), pub)
        val gotSig = MlDsa65.sign(msg, secretKey, ctx)
        assertArrayEquals(wantSig, gotSig)
        assertTrue(MlDsa65.verify(gotSig, msg, pub, ctx))
    }

    @Test
    fun signTwiceProducesTheSameSignature() {
        val id = newPqIdentity()
        val msg = "same message".toByteArray(Charsets.UTF_8)
        val s1 = MlDsa65.sign(msg, id.secretKey, CTX_BUNDLE)
        val s2 = MlDsa65.sign(msg, id.secretKey, CTX_BUNDLE)
        assertArrayEquals(s1, s2)
    }

    @Test
    fun everyFlippedSignatureByteIsRejected() {
        val id = newPqIdentity()
        val msg = "flip me".toByteArray(Charsets.UTF_8)
        val sig = MlDsa65.sign(msg, id.secretKey, CTX_BUNDLE)
        var accepted = 0
        for (i in sig.indices) {
            val bad = sig.copyOf()
            bad[i] = (bad[i].toInt() xor (1 shl (i % 8))).toByte()
            if (MlDsa65.verify(bad, msg, id.publicKey, CTX_BUNDLE)) accepted++
        }
        assertEquals(0, accepted)
    }

    @Test
    fun wrongOrEmptyContextRejected() {
        val id = newPqIdentity()
        val msg = "m".toByteArray(Charsets.UTF_8)
        val sig = MlDsa65.sign(msg, id.secretKey, CTX_BUNDLE)
        assertFalse(MlDsa65.verify(sig, msg, id.publicKey, CTX_ROTATE))
        assertFalse(MlDsa65.verify(sig, msg, id.publicKey, ByteArray(0)))
    }

    @Test
    fun malformedInputsNeverThrow() {
        val id = newPqIdentity()
        val msg = "m".toByteArray(Charsets.UTF_8)
        val sig = MlDsa65.sign(msg, id.secretKey, CTX_BUNDLE)
        assertFalse(MlDsa65.verify(ByteArray(0), msg, id.publicKey, CTX_BUNDLE))
        assertFalse(MlDsa65.verify(sig.copyOf(sig.size - 1), msg, id.publicKey, CTX_BUNDLE))
        assertFalse(MlDsa65.verify(sig, msg, ByteArray(10), CTX_BUNDLE))
        assertFalse(MlDsa65.verify(sig, msg, ByteArray(MlDsa65.PUBLIC_KEY_LEN), CTX_BUNDLE))
    }

    // ---------------- NIST ACVP (independent reference implementation) ----------------

    private fun ml65Groups(doc: JsonObject, extra: (JsonObject) -> Boolean = { true }): List<JsonObject> =
        doc.getAsJsonArray("testGroups").mapNotNull { g ->
            val o = g.asJsonObject
            if (o.get("parameterSet").asString == "ML-DSA-65" && extra(o)) o else null
        }

    private fun tests(group: JsonObject): JsonArray = group.getAsJsonArray("tests")

    @TestFactory
    fun acvpKeyGen(): List<DynamicTest> {
        val doc = VectorLoader.loadSpike("ML-DSA-keyGen-FIPS204.internalProjection.json")
        val out = mutableListOf<DynamicTest>()
        for (g in ml65Groups(doc)) {
            for (t in tests(g)) {
                val o = t.asJsonObject
                val tcId = o.get("tcId").asInt
                val seed = hexToBytes(o.get("seed").asString)
                val wantPk = hexToBytes(o.get("pk").asString)
                val wantSk = hexToBytes(o.get("sk").asString)
                out += DynamicTest.dynamicTest("ACVP keyGen tcId=$tcId") {
                    val (sk, pk) = MlDsa65.keygen(seed)
                    assertArrayEquals(wantPk, pk, "public key")
                    assertArrayEquals(wantSk, sk, "secret key")
                }
            }
        }
        return out
    }

    @TestFactory
    fun acvpSigVer(): List<DynamicTest> {
        val doc = VectorLoader.loadSpike("ML-DSA-sigVer-FIPS204.internalProjection.json")
        val out = mutableListOf<DynamicTest>()
        for (g in ml65Groups(doc) { it.get("signatureInterface").asString == "external" && it.get("preHash").asString == "pure" }) {
            for (t in tests(g)) {
                val o = t.asJsonObject
                val tcId = o.get("tcId").asInt
                val pub = hexToBytes(o.get("pk").asString)
                val msg = hexToBytes(o.get("message").asString)
                val ctx = hexToBytes(o.get("context").asString)
                val sig = hexToBytes(o.get("signature").asString)
                val expect = o.get("testPassed").asBoolean
                out += DynamicTest.dynamicTest("ACVP sigVer tcId=$tcId" + (if (o.has("reason")) " (${o.get("reason").asString})" else "")) {
                    assertEquals(expect, MlDsa65.verify(sig, msg, pub, ctx))
                }
            }
        }
        return out
    }

    @TestFactory
    fun acvpSigGenDeterministic(): List<DynamicTest> {
        val doc = VectorLoader.loadSpike("ML-DSA-sigGen-FIPS204.internalProjection.json")
        val out = mutableListOf<DynamicTest>()
        for (g in ml65Groups(doc) {
            it.get("deterministic").asBoolean && it.get("signatureInterface").asString == "external" && it.get("preHash").asString == "pure"
        }) {
            for (t in tests(g)) {
                val o = t.asJsonObject
                val tcId = o.get("tcId").asInt
                val sk = hexToBytes(o.get("sk").asString)
                val msg = hexToBytes(o.get("message").asString)
                val ctx = hexToBytes(o.get("context").asString)
                val wantSig = hexToBytes(o.get("signature").asString)
                out += DynamicTest.dynamicTest("ACVP sigGen (deterministic) tcId=$tcId") {
                    assertArrayEquals(wantSig, MlDsa65.sign(msg, sk, ctx))
                }
            }
        }
        return out
    }
}
