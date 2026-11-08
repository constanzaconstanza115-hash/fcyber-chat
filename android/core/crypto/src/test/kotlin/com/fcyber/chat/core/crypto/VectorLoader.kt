package com.fcyber.chat.core.crypto

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.File

/** Loads the shared conformance vectors (spec/vectors) and the NIST ACVP files (spike/vectors). */
object VectorLoader {
    private val specDir: File by lazy {
        File(System.getProperty("chat.vectorsDir") ?: error("chat.vectorsDir system property not set"))
    }
    private val spikeDir: File by lazy {
        File(System.getProperty("chat.spikeVectorsDir") ?: error("chat.spikeVectorsDir system property not set"))
    }

    fun loadSpec(name: String): JsonObject {
        val f = File(specDir, name)
        check(f.exists()) { "vector file not found: ${f.absolutePath}" }
        return JsonParser.parseString(f.readText(Charsets.UTF_8)).asJsonObject
    }

    fun loadSpike(name: String): JsonObject {
        val f = File(spikeDir, name)
        check(f.exists()) { "ACVP vector file not found: ${f.absolutePath}" }
        return JsonParser.parseString(f.readText(Charsets.UTF_8)).asJsonObject
    }

    fun hexToBytes(hex: String): ByteArray {
        val clean = hex.trim()
        require(clean.length % 2 == 0)
        val out = ByteArray(clean.length / 2)
        for (i in out.indices) {
            out[i] = ((Character.digit(clean[i * 2], 16) shl 4) + Character.digit(clean[i * 2 + 1], 16)).toByte()
        }
        return out
    }
}
