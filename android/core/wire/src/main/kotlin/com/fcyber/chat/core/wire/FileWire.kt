package com.fcyber.chat.core.wire

import com.fcyber.chat.core.wire.Primitives.lp
import com.fcyber.chat.core.wire.Primitives.str

/**
 * Body of a FILE message (owner 2026-12-02): `str(name) || str(mimeType) || lp(bytes)`. The name and
 * type are what the sender's phone reported; the receiver treats both as untrusted display text (the
 * name is cleaned before use, never used as a path).
 */
object FileWire {
    const val MAX_NAME_BYTES = 200
    const val MAX_MIME_BYTES = 100
    /** Upper bound of the header around the bytes (3 length prefixes + name + type). */
    const val MAX_HEADER = 12 + MAX_NAME_BYTES + MAX_MIME_BYTES

    class FileBody(val name: String, val mime: String, val bytes: ByteArray)

    fun encode(name: String, mime: String, bytes: ByteArray): ByteArray {
        val n = name.toByteArray(Charsets.UTF_8)
        val m = mime.toByteArray(Charsets.UTF_8)
        require(n.size in 1..MAX_NAME_BYTES && m.size <= MAX_MIME_BYTES && bytes.size <= InnerWire.MAX_FILE_BYTES) { "bad_file" }
        return str(name) + str(mime) + lp(bytes)
    }

    /** Strict inverse of [encode]; null on anything else. Never throws. */
    fun decode(body: ByteArray): FileBody? {
        var off = 0
        fun u32(): Int? {
            if (off + 4 > body.size) return null
            val v = ((body[off].toLong() and 0xFF) shl 24) or ((body[off + 1].toLong() and 0xFF) shl 16) or
                ((body[off + 2].toLong() and 0xFF) shl 8) or (body[off + 3].toLong() and 0xFF)
            off += 4
            return if (v > Int.MAX_VALUE) null else v.toInt()
        }
        fun chunk(max: Int): ByteArray? {
            val len = u32() ?: return null
            if (len > max || off + len > body.size) return null
            return body.copyOfRange(off, off + len).also { off += len }
        }
        val name = chunk(MAX_NAME_BYTES) ?: return null
        val mime = chunk(MAX_MIME_BYTES) ?: return null
        val bytes = chunk(InnerWire.MAX_FILE_BYTES) ?: return null
        if (off != body.size || name.isEmpty()) return null
        return FileBody(String(name, Charsets.UTF_8), String(mime, Charsets.UTF_8), bytes)
    }

    /** A display-safe file name: no path separators or control characters, at most 80 chars. */
    fun safeName(name: String): String {
        val cleaned = name.map { c -> if (c == '/' || c == '\\' || c.isISOControl()) '_' else c }.joinToString("").trim().trimStart('.')
        return cleaned.take(80).ifBlank { "archivo" }
    }
}
