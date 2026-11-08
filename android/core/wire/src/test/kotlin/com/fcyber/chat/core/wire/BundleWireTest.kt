package com.fcyber.chat.core.wire

import com.fcyber.chat.core.wire.VectorLoader.hexToBytes
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory

class BundleWireTest {

    @Test
    fun mainBundleSignedBytesHashAndJson() {
        val v = VectorLoader.load("bundle_v2.json")
        val m = v.getAsJsonObject("main")
        val f = m.getAsJsonObject("fields")

        val fields = BundleWire.BundleFields(
            reg = f.get("reg").asLong, dev = f.get("dev").asLong, uuid = f.get("uuid").asString,
            ik = hexToBytes(f.get("ik").asString), pqik = hexToBytes(m.get("pqik_hex").asString),
            pkId = f.get("pk_id").asLong, pk = hexToBytes(f.get("pk").asString),
            spkId = f.get("spk_id").asLong, spk = hexToBytes(f.get("spk").asString), spkSig = hexToBytes(f.get("spk_sig").asString),
            kpkId = f.get("kpk_id").asLong, kpk = hexToBytes(f.get("kpk").asString), kpkSig = hexToBytes(f.get("kpk_sig").asString),
            iat = f.get("iat").asLong, exp = f.get("exp").asLong,
        )
        val expectedSigned = hexToBytes(m.get("signed_bytes_hex").asString)
        assertArrayEquals(expectedSigned, BundleWire.bundleSignedBytes(fields), "W2 bundleSignedBytes (M)")

        val sigC = hexToBytes(m.get("sig_c_hex").asString)
        val sigPQ = hexToBytes(m.get("sig_pq_hex").asString)
        val bundle = BundleWire.HybridBundle(fields, sigC, sigPQ)

        val expectedHash = hexToBytes(m.get("bundle_hash_hex").asString)
        assertArrayEquals(expectedHash, BundleWire.bundleHash(bundle), "W5 bundleHash")

        val expectedJson = m.get("json").asString
        assertEquals(expectedJson, BundleWire.serializeBundle(bundle).toString(Charsets.UTF_8), "W4 serializeBundle")

        // Round trip: parsing the canonical JSON must reproduce the same fields and signatures.
        val parsed = BundleWire.parseBundle(expectedJson.toByteArray(Charsets.UTF_8))
        assertNotNull(parsed, "the main bundle's own canonical JSON must parse")
        assertArrayEquals(expectedSigned, BundleWire.bundleSignedBytes(parsed!!.fields))
        assertArrayEquals(sigC, parsed.sigC)
        assertArrayEquals(sigPQ, parsed.sigPQ)
    }

    @TestFactory
    fun cases(): List<DynamicTest> {
        val v = VectorLoader.load("bundle_v2.json")
        return v.getAsJsonArray("cases").map { e ->
            val o = e.asJsonObject
            val name = o.get("name").asString
            val json = o.get("json").asString
            val expectParse = o.get("parse").asBoolean
            DynamicTest.dynamicTest("parse: $name") {
                val r = BundleWire.parseBundle(json.toByteArray(Charsets.UTF_8))
                if (expectParse) assertNotNull(r, "expected parseBundle to succeed") else assertNull(r, "expected parseBundle to reject")
            }
        }
    }

    @Test
    fun maxBundleBytesLimit() {
        assertEquals(32 * 1024, BundleWire.MAX_BUNDLE_BYTES)
        assertNull(BundleWire.parseBundle(ByteArray(0)))
        assertNull(BundleWire.parseBundle(ByteArray(BundleWire.MAX_BUNDLE_BYTES + 1)))
    }
}
