package com.fcyber.chat.core.wire

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory

class QrWireTest {

    @TestFactory
    fun validEntries(): List<DynamicTest> {
        val v = VectorLoader.load("qr.json")
        return v.getAsJsonArray("valid").map { e ->
            val o = e.asJsonObject
            val text = o.get("text").asString
            val alias = o.get("alias").asString
            val hasCs = o.get("has_cs").asBoolean
            DynamicTest.dynamicTest("valid: alias=$alias has_cs=$hasCs") {
                val parsed = QrWire.parseQr(text)
                assertNotNull(parsed, "expected parseQr to succeed")
                assertEquals(alias, parsed!!.alias)
                assertEquals(hasCs, parsed.cs != null)
            }
        }
    }

    @TestFactory
    fun invalidEntries(): List<DynamicTest> {
        val v = VectorLoader.load("qr.json")
        return v.getAsJsonArray("invalid").map { e ->
            val o = e.asJsonObject
            val name = o.get("name").asString
            val text = o.get("text").asString
            DynamicTest.dynamicTest("reject: $name") {
                assertNull(QrWire.parseQr(text))
            }
        }
    }

    @TestFactory
    fun bundleChecks(): List<DynamicTest> {
        val v = VectorLoader.load("qr.json")
        val mainText = v.get("text").asString
        val qr = QrWire.parseQr(mainText) ?: error("main QR text must parse")
        return v.getAsJsonArray("bundle_checks").map { e ->
            val o = e.asJsonObject
            val name = o.get("name").asString
            val bundleJson = o.get("bundle_json").asString
            val expected = if (o.get("expected").isJsonNull) null else o.get("expected").asString
            DynamicTest.dynamicTest(name) {
                val bundle = BundleWire.parseBundle(bundleJson.toByteArray(Charsets.UTF_8))
                assertNotNull(bundle, "the vector's bundle_json must itself parse")
                val result = QrWire.checkBundleAgainstQr(qr, bundle!!)
                assertEquals(expected, result)
            }
        }
    }

    @Test
    fun buildThenParseRoundTrip() {
        // Build a minimal bundle to round-trip through buildQr/parseQr (we don't have a signed
        // bundle here, buildQr doesn't check signatures, only shapes).
        val fields = BundleWire.BundleFields(
            reg = 1, dev = 1, uuid = "00000000-0000-0000-0000-000000000000",
            ik = ByteArray(33) { 5 }, pqik = ByteArray(1952) { 1 },
            pkId = 0, pk = ByteArray(0),
            spkId = 1, spk = ByteArray(33) { 2 }, spkSig = ByteArray(64) { 3 },
            kpkId = 1, kpk = ByteArray(1569) { 4 }, kpkSig = ByteArray(64) { 6 },
            iat = 1_000_000L, exp = 2_000_000L,
        )
        val bundle = BundleWire.HybridBundle(fields, sigC = ByteArray(64) { 7 }, sigPQ = ByteArray(3309) { 8 })
        val inbox = ByteArray(32) { 9 }
        val secret = ByteArray(32) { 10 }
        val text = QrWire.buildQr("alice", inbox, bundle, secret)
        val parsed = QrWire.parseQr(text)
        assertNotNull(parsed)
        assertEquals("alice", parsed!!.alias)
        assertNotNull(parsed.cs)

        val noSecretText = QrWire.buildQr("alice", inbox, bundle)
        val parsedNoSecret = QrWire.parseQr(noSecretText)
        assertNotNull(parsedNoSecret)
        assertEquals(null, parsedNoSecret!!.cs)
    }
}
