package com.fcyber.chat.core.wire

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.File

/** Loads the shared conformance vectors (spec/vectors, *.json files) used by the TS reference too. */
object VectorLoader {
    private val dir: File by lazy {
        File(System.getProperty("chat.vectorsDir") ?: error("chat.vectorsDir system property not set"))
    }

    fun load(name: String): JsonObject {
        val f = File(dir, name)
        check(f.exists()) { "vector file not found: ${f.absolutePath}" }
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
