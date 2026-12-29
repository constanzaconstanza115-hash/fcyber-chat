package com.fcyber.chat.core.wire

/**
 * Removes hidden data (GPS location, recording time, camera details) from videos and from pictures sent
 * as files, before they leave the phone. Owner request 2026-12-29: photos were already re-compressed
 * (no hidden data), but videos and files went out as they were.
 *
 * Nothing is re-encoded, so quality and size stay the same:
 *  - MP4 / 3GP / MOV (ISO BMFF): every metadata box (udta, meta, uuid/XMP, unknown top-level boxes) is
 *    turned into a "free" box AND its bytes are zeroed (renaming alone would leave the text inside the
 *    file); creation/modification times in mvhd/tkhd/mdhd are zeroed. Sizes and offsets never change,
 *    so the sample tables still point at the right bytes.
 *  - JPEG: APP1 (Exif/XMP), APP3-APP13, APP15 and comments are dropped; only the Exif orientation is
 *    kept (in a tiny new Exif block) so the picture is not shown sideways.
 *  - PNG: text, time and Exif chunks are dropped; image and colour chunks are kept.
 * Anything malformed is refused (null), never sent half-cleaned.
 */
object MediaScrub {

    sealed class Result {
        class Clean(val bytes: ByteArray) : Result()
        /** A picture or video in a format we cannot clean (HEIC, WebP, TIFF, MKV/WebM, or malformed). */
        object Unsupported : Result()
        /** Not a picture or video (a document): sent as it is. */
        object NotMedia : Result()
    }

    /** For the video button: must be a cleanable video. */
    fun video(bytes: ByteArray): Result =
        if (isBmff(bytes) && !isBmffImage(bytes)) mp4(bytes)?.let { Result.Clean(it) } ?: Result.Unsupported
        else Result.Unsupported

    /** For the file button: cleans pictures and videos, refuses the ones it cannot clean, documents pass. */
    fun file(bytes: ByteArray): Result = when {
        isJpeg(bytes) -> jpeg(bytes)?.let { Result.Clean(it) } ?: Result.Unsupported
        isPng(bytes) -> png(bytes)?.let { Result.Clean(it) } ?: Result.Unsupported
        isBmff(bytes) -> if (isBmffImage(bytes)) Result.Unsupported else mp4(bytes)?.let { Result.Clean(it) } ?: Result.Unsupported
        isRiff(bytes, "WEBP") || isRiff(bytes, "AVI ") || isRiff(bytes, "WAVE") || isTiff(bytes) || isMatroska(bytes) -> Result.Unsupported
        else -> Result.NotMedia
    }

    // ---------------------------------------------------------------- detection

    private fun isJpeg(b: ByteArray) = b.size >= 3 && b[0] == 0xFF.toByte() && b[1] == 0xD8.toByte() && b[2] == 0xFF.toByte()
    private fun isPng(b: ByteArray) = b.size >= 8 && PNG_SIG.indices.all { b[it] == PNG_SIG[it] }
    private fun isBmff(b: ByteArray) = b.size >= 12 && type(b, 4) == "ftyp"
    private fun isRiff(b: ByteArray, form: String) = b.size >= 12 && ascii(b, 0, 4) == "RIFF" && ascii(b, 8, 4) == form
    private fun isTiff(b: ByteArray) = b.size >= 4 && (ascii(b, 0, 4) == "II*\u0000" || ascii(b, 0, 4) == "MM\u0000*")
    private fun isMatroska(b: ByteArray) = b.size >= 4 && b[0] == 0x1A.toByte() && b[1] == 0x45.toByte() && b[2] == 0xDF.toByte() && b[3] == 0xA3.toByte()

    /** HEIC/AVIF and other still-image BMFF files: their pictures live inside "meta", so they cannot be cleaned this way. */
    private fun isBmffImage(b: ByteArray): Boolean {
        val size = u32(b, 0)
        if (size < 16 || size > b.size) return true
        val brands = mutableListOf(ascii(b, 8, 4))
        var p = 16
        while (p + 4 <= size) { brands += ascii(b, p, 4); p += 4 }
        return brands.any { it in IMAGE_BRANDS }
    }

    // ---------------------------------------------------------------- MP4 / ISO BMFF

    fun mp4(input: ByteArray): ByteArray? {
        val b = input.copyOf()
        return if (walk(b, 0, b.size, Level.TOP)) b else null
    }

    private enum class Level { TOP, MOOV, TRAK, MDIA }

    private fun walk(b: ByteArray, start: Int, end: Int, level: Level): Boolean {
        var p = start
        while (p < end) {
            if (end - p < 8) return false
            var size = u32(b, p)
            val type = type(b, p + 4)
            var header = 8
            if (size == 1L) {
                if (end - p < 16) return false
                size = u64(b, p + 8)
                header = 16
            } else if (size == 0L) {
                if (level != Level.TOP) return false
                size = (end - p).toLong()
            }
            if (size < header || size > end - p) return false
            val boxEnd = p + size.toInt()
            val body = p + header
            val ok = when (level) {
                Level.TOP -> when (type) {
                    "moov" -> walk(b, body, boxEnd, Level.MOOV)
                    in KEEP_TOP -> true
                    else -> { erase(b, p, header, boxEnd); true }
                }
                Level.MOOV -> when (type) {
                    "mvhd" -> zeroTimes(b, body, boxEnd)
                    "trak" -> walk(b, body, boxEnd, Level.TRAK)
                    in METADATA -> { erase(b, p, header, boxEnd); true }
                    else -> true
                }
                Level.TRAK -> when (type) {
                    "tkhd" -> zeroTimes(b, body, boxEnd)
                    "mdia" -> walk(b, body, boxEnd, Level.MDIA)
                    in METADATA -> { erase(b, p, header, boxEnd); true }
                    else -> true
                }
                Level.MDIA -> when (type) {
                    "mdhd" -> zeroTimes(b, body, boxEnd)
                    in METADATA -> { erase(b, p, header, boxEnd); true }
                    else -> true
                }
            }
            if (!ok) return false
            p = boxEnd
        }
        return p == end
    }

    /** Turns a box into "free" space and wipes what was in it (size and position stay the same). */
    private fun erase(b: ByteArray, p: Int, header: Int, end: Int) {
        b[p + 4] = 'f'.code.toByte(); b[p + 5] = 'r'.code.toByte(); b[p + 6] = 'e'.code.toByte(); b[p + 7] = 'e'.code.toByte()
        b.fill(0, p + header, end)
    }

    /** mvhd / tkhd / mdhd: version(1) flags(3) creation modification (4+4 bytes, or 8+8 for version 1). */
    private fun zeroTimes(b: ByteArray, body: Int, end: Int): Boolean {
        if (end - body < 4) return false
        val n = if (b[body].toInt() == 1) 16 else 8
        if (end - body < 4 + n) return false
        b.fill(0, body + 4, body + 4 + n)
        return true
    }

    // ---------------------------------------------------------------- JPEG

    fun jpeg(b: ByteArray): ByteArray? {
        val out = java.io.ByteArrayOutputStream(b.size)
        out.write(0xFF); out.write(0xD8)
        var orientation = 0
        var exifWritten = false
        var p = 2
        while (true) {
            if (p + 2 > b.size || b[p] != 0xFF.toByte()) return null
            val m = b[p + 1].toInt() and 0xFF
            if (m == 0xFF) { p++; continue } // fill byte
            // End of image: anything after it (a "motion photo" video, extra pictures) is dropped.
            if (m == 0xD9) { out.write(b, p, 2); return out.toByteArray() }
            if (m == 0x01 || m in 0xD0..0xD7) { out.write(b, p, 2); p += 2; continue }
            if (p + 4 > b.size) return null
            val len = u16(b, p + 2)
            if (len < 2 || p + 2 + len > b.size) return null
            val segEnd = p + 2 + len
            val keep = when (m) {
                0xE1 -> { if (orientation == 0) orientation = exifOrientation(b, p + 4, segEnd); false }
                0xE2 -> len >= 14 && ascii(b, p + 4, 12) == "ICC_PROFILE\u0000" // colour profile only (not MPF)
                0xE0, 0xEE -> true // JFIF, Adobe (colour transform)
                in 0xE3..0xEF, 0xFE -> false // other APPn and comments
                else -> true // tables, frame header, restart interval, scan header...
            }
            if (keep) {
                // The small orientation-only Exif goes before the first non-APPn segment.
                if (!exifWritten && orientation in 2..8 && m !in 0xE0..0xEF) { out.write(miniExif(orientation)); exifWritten = true }
                out.write(b, p, segEnd - p)
            }
            p = segEnd
            if (m == 0xDA) {
                // Entropy-coded data up to the next real marker (FF00 is a stuffed byte, FFD0-D7 restarts).
                var q = p
                while (true) {
                    if (q + 1 >= b.size) return null
                    if (b[q] == 0xFF.toByte()) {
                        val n = b[q + 1].toInt() and 0xFF
                        if (n != 0x00 && n !in 0xD0..0xD7 && n != 0xFF) break
                    }
                    q++
                }
                out.write(b, p, q - p)
                p = q
            }
        }
    }

    /** Reads tag 0x0112 (orientation) from IFD0 of an APP1 Exif payload; 0 if absent or unreadable. */
    private fun exifOrientation(b: ByteArray, start: Int, end: Int): Int {
        if (end - start < 14 || ascii(b, start, 4) != "Exif") return 0
        val t = start + 6
        val le = when (ascii(b, t, 2)) { "II" -> true; "MM" -> false; else -> return 0 }
        fun r16(o: Int) = if (o + 2 > end) -1 else if (le) (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8) else u16(b, o)
        fun r32(o: Int): Long = if (o + 4 > end) -1 else if (le) (0..3).fold(0L) { a, i -> a or ((b[o + i].toLong() and 0xFF) shl (8 * i)) } else u32(b, o)
        val ifd = r32(t + 4)
        if (ifd < 8 || t + ifd + 2 > end) return 0
        val n = r16(t + ifd.toInt())
        if (n < 0) return 0
        for (i in 0 until n) {
            val e = t + ifd.toInt() + 2 + 12 * i
            if (e + 12 > end) return 0
            if (r16(e) == 0x0112) return r16(e + 8).takeIf { it in 1..8 } ?: 0
        }
        return 0
    }

    /** A minimal big-endian Exif APP1 holding only the orientation tag. */
    private fun miniExif(orientation: Int): ByteArray {
        val tiff = byteArrayOf(
            'M'.code.toByte(), 'M'.code.toByte(), 0, 42, 0, 0, 0, 8, // header, IFD0 at 8
            0, 1, // one entry
            0x01, 0x12, 0, 3, 0, 0, 0, 1, 0, orientation.toByte(), 0, 0, // orientation, SHORT, count 1
            0, 0, 0, 0, // no next IFD
        )
        val payload = "Exif".toByteArray(Charsets.US_ASCII) + byteArrayOf(0, 0) + tiff
        val len = payload.size + 2
        return byteArrayOf(0xFF.toByte(), 0xE1.toByte(), (len shr 8).toByte(), len.toByte()) + payload
    }

    // ---------------------------------------------------------------- PNG

    fun png(b: ByteArray): ByteArray? {
        val out = java.io.ByteArrayOutputStream(b.size)
        out.write(b, 0, 8)
        var p = 8
        while (true) {
            if (p + 12 > b.size) return null
            val len = u32(b, p)
            if (len > b.size - p - 12) return null
            val type = type(b, p + 4)
            val end = p + 12 + len.toInt()
            if (type in PNG_KEEP) out.write(b, p, end - p)
            p = end
            if (type == "IEND") return out.toByteArray()
        }
    }

    // ---------------------------------------------------------------- helpers

    private val PNG_SIG = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
    private val PNG_KEEP = setOf(
        "IHDR", "PLTE", "IDAT", "IEND", "tRNS", "gAMA", "cHRM", "sRGB", "iCCP", "sBIT", "bKGD", "pHYs",
        "acTL", "fcTL", "fdAT", // animated PNG frames
    )
    private val KEEP_TOP = setOf("ftyp", "mdat", "moof", "mfra", "sidx", "ssix", "styp", "free", "skip", "wide", "pdin", "prft")
    private val METADATA = setOf("udta", "meta", "uuid", "XMP_")
    private val IMAGE_BRANDS = setOf("heic", "heix", "heim", "heis", "hevc", "hevx", "mif1", "msf1", "avif", "avis", "jpgs", "avci")

    private fun u16(b: ByteArray, o: Int) = ((b[o].toInt() and 0xFF) shl 8) or (b[o + 1].toInt() and 0xFF)
    private fun u32(b: ByteArray, o: Int): Long = (0..3).fold(0L) { a, i -> (a shl 8) or (b[o + i].toLong() and 0xFF) }
    private fun u64(b: ByteArray, o: Int): Long {
        val v = (0..7).fold(0L) { a, i -> (a shl 8) or (b[o + i].toLong() and 0xFF) }
        return if (v < 0 || v > Int.MAX_VALUE) Long.MAX_VALUE else v
    }
    private fun ascii(b: ByteArray, o: Int, n: Int) = String(b, o, n, Charsets.ISO_8859_1)
    private fun type(b: ByteArray, o: Int) = ascii(b, o, 4)
}
