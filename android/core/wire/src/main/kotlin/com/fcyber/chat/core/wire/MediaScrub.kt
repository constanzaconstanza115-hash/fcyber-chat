package com.fcyber.chat.core.wire

/**
 * Removes hidden data (GPS location, recording time, camera details) from videos and from pictures sent
 * as files, before they leave the phone. Owner request 2026-12-29: photos were already re-compressed
 * (no hidden data), but videos and files went out as they were.
 *
 * Nothing is re-encoded, so quality and size stay the same:
 *  - MP4 / 3GP / MOV / M4A (ISO BMFF): at every level only the boxes a player needs are kept; every other
 *    box (udta, meta, uuid/XMP, vendor boxes...) becomes a "free" box AND its bytes are zeroed (renaming
 *    alone would leave the text inside the file); creation/modification times in mvhd/tkhd/mdhd are
 *    zeroed. Sizes and offsets never change, so the sample tables still point at the right bytes.
 *  - JPEG: only the segments a decoder needs, each checked to be well formed; Exif/XMP/other APPn,
 *    comments and anything after the end of the image are dropped; only the orientation is kept (in a
 *    tiny new Exif block) so the picture is not shown sideways.
 *  - PNG: only image and colour chunks, each with a valid CRC; text, time and Exif chunks are dropped.
 * Anything malformed is refused (null), never sent half-cleaned. Fuzzed (MediaScrubTest) so that no
 * damaged file can come out "clean" with the location still inside.
 */
object MediaScrub {

    sealed class Result {
        /** [name]: a neutral file name to send instead of the original one ("IMG_20261229_103000.jpg" tells when it was taken). */
        class Clean(val bytes: ByteArray, val name: String = "") : Result()
        /** A picture or video in a format we cannot clean (HEIC, WebP, TIFF, MKV/WebM, or malformed). */
        object Unsupported : Result()
        /** Not a picture or video (a document): sent as it is. */
        object NotMedia : Result()
    }

    /** For the video button: must be a cleanable video. */
    fun video(bytes: ByteArray): Result = try {
        if (isBmff(bytes) && !isBmffImage(bytes)) mp4(bytes)?.let { Result.Clean(it, "video.mp4") } ?: Result.Unsupported
        else Result.Unsupported
    } catch (_: RuntimeException) {
        Result.Unsupported
    }

    /** For the file button: cleans pictures and videos, refuses the ones it cannot clean, documents pass. */
    fun file(bytes: ByteArray): Result = try {
        when {
            isJpeg(bytes) -> jpeg(bytes)?.let { Result.Clean(it, "foto.jpg") } ?: Result.Unsupported
            isPng(bytes) -> png(bytes)?.let { Result.Clean(it, "imagen.png") } ?: Result.Unsupported
            isBmff(bytes) -> if (isBmffImage(bytes)) Result.Unsupported
                else mp4(bytes)?.let { Result.Clean(it, if (ascii(bytes, 8, 3) == "M4A") "audio.m4a" else "video.mp4") } ?: Result.Unsupported
            isRiff(bytes, "WEBP") || isRiff(bytes, "AVI ") || isRiff(bytes, "WAVE") || isTiff(bytes) || isMatroska(bytes) -> Result.Unsupported
            else -> Result.NotMedia
        }
    } catch (_: RuntimeException) {
        Result.Unsupported // never crash on a strange file; refusing is the safe side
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
        sawMoov.set(false)
        // No "moov" = not playable, and usually a damaged size that swallowed it: refuse.
        return if (walk(b, 0, b.size, Level.TOP) && sawMoov.get()) b else null
    }

    private val sawMoov = ThreadLocal.withInitial { false }

    private enum class Level { TOP, MOOV, TRAK, MDIA, MINF, STBL, MVEX, EDTS, MOOF, TRAF, MFRA }

    /**
     * Audit 2026-12-29 (fuzzing): a list of boxes to REMOVE let any box with an unexpected name through
     * (vendors invent their own). Now each level keeps only the boxes a player needs and erases the rest.
     */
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
                    "moov" -> { sawMoov.set(true); walk(b, body, boxEnd, Level.MOOV) }
                    "ftyp" -> p == 0 && validFtyp(b, body, boxEnd)
                    "moof" -> walk(b, body, boxEnd, Level.MOOF)
                    "mfra" -> walk(b, body, boxEnd, Level.MFRA)
                    in KEEP_TOP -> true
                    else -> erase(b, p, header, boxEnd)
                }
                Level.MOOV -> when (type) {
                    "mvhd" -> zeroTimes(b, body, boxEnd, 100, 112)
                    "trak" -> walk(b, body, boxEnd, Level.TRAK)
                    "mvex" -> walk(b, body, boxEnd, Level.MVEX)
                    "iods" -> true
                    else -> erase(b, p, header, boxEnd)
                }
                Level.TRAK -> when (type) {
                    "tkhd" -> zeroTimes(b, body, boxEnd, 84, 96)
                    "mdia" -> walk(b, body, boxEnd, Level.MDIA)
                    "edts" -> walk(b, body, boxEnd, Level.EDTS)
                    "tref", "tapt", "load" -> true
                    else -> erase(b, p, header, boxEnd)
                }
                Level.MDIA -> when (type) {
                    "mdhd" -> zeroTimes(b, body, boxEnd, 24, 36)
                    "minf" -> walk(b, body, boxEnd, Level.MINF)
                    "hdlr", "elng" -> true
                    else -> erase(b, p, header, boxEnd)
                }
                Level.MINF -> when (type) {
                    "stbl" -> walk(b, body, boxEnd, Level.STBL)
                    "vmhd", "smhd", "hmhd", "nmhd", "sthd", "gmhd", "dinf", "hdlr" -> true // hdlr: QuickTime data handler
                    else -> erase(b, p, header, boxEnd)
                }
                Level.STBL -> if (type in KEEP_STBL) true else erase(b, p, header, boxEnd)
                Level.MVEX -> if (type in setOf("mehd", "trex", "trep", "leva")) true else erase(b, p, header, boxEnd)
                Level.EDTS -> if (type == "elst") true else erase(b, p, header, boxEnd)
                Level.MOOF -> when (type) {
                    "traf" -> walk(b, body, boxEnd, Level.TRAF)
                    "mfhd" -> true
                    else -> erase(b, p, header, boxEnd)
                }
                Level.TRAF -> if (type in setOf("tfhd", "tfdt", "trun", "sbgp", "sgpd", "subs", "saiz", "saio", "sdtp")) true else erase(b, p, header, boxEnd)
                Level.MFRA -> if (type == "tfra" || type == "mfro") true else erase(b, p, header, boxEnd)
            }
            if (!ok) return false
            p = boxEnd
        }
        return p == end
    }

    /** Turns a box into "free" space and wipes what was in it (size and position stay the same). */
    private fun erase(b: ByteArray, p: Int, header: Int, end: Int): Boolean {
        b[p + 4] = 'f'.code.toByte(); b[p + 5] = 'r'.code.toByte(); b[p + 6] = 'e'.code.toByte(); b[p + 7] = 'e'.code.toByte()
        b.fill(0, p + header, end)
        return true
    }

    /**
     * mvhd / tkhd / mdhd: version(1) flags(3) creation modification (4+4 bytes, or 8+8 for version 1).
     * The body must have exactly its standard size ([v0]/[v1] bytes), so a damaged size cannot make this
     * kept box swallow the boxes after it (and what they hold).
     */
    private fun zeroTimes(b: ByteArray, body: Int, end: Int, v0: Int, v1: Int): Boolean {
        if (end - body < 4) return false
        val v = b[body].toInt()
        if (v != 0 && v != 1) return false
        if (end - body != (if (v == 1) v1 else v0)) return false
        b.fill(0, body + 4, body + 4 + (if (v == 1) 16 else 8))
        return true
    }

    /** major brand, minor version, then compatible brands: brands are 4 letters/digits/spaces, nothing else. */
    private fun validFtyp(b: ByteArray, body: Int, end: Int): Boolean {
        if (end - body < 8 || (end - body) % 4 != 0) return false
        for (q in body until end) {
            if (q in body + 4 until body + 8) continue // minor version: any number
            val c = b[q].toInt() and 0xFF
            if (!(c == 0x20 || c in 0x30..0x39 || c in 0x41..0x5A || c in 0x61..0x7A)) return false
        }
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
            // Audit 2026-12-29 (fuzzing): only segments a decoder needs are kept, and each must be well formed,
            // so hidden text cannot ride along under an unknown or mislabelled marker.
            val keep = when (m) {
                0xE1 -> { if (orientation == 0) orientation = exifOrientation(b, p + 4, segEnd); false }
                // Each kept APPn must be exactly as long as its own content says, so a damaged length
                // cannot swallow the next segment (the Exif with the GPS) and carry it along.
                0xE2 -> validIcc(b, p + 4, segEnd) // a single-piece colour profile only (not MPF)
                0xE0 -> len >= 16 && ascii(b, p + 4, 5) == "JFIF\u0000" &&
                    len == 16 + 3 * (b[p + 16].toInt() and 0xFF) * (b[p + 17].toInt() and 0xFF)
                0xEE -> len == 14 && ascii(b, p + 4, 5) == "Adobe"
                0xDB -> if (validDqt(b, p + 4, segEnd)) true else return null
                0xC4 -> if (validDht(b, p + 4, segEnd)) true else return null
                0xDD, 0xDC -> if (len == 4) true else return null
                0xDA -> if (len >= 8 && (b[p + 4].toInt() and 0xFF) in 1..4 && len == 6 + 2 * (b[p + 4].toInt() and 0xFF)) true else return null
                0xCC -> return null // arithmetic-coding tables: phones never write them; refused rather than trusted
                in 0xC9..0xCB, in 0xCD..0xCF -> return null // arithmetic-coded frames, same reason
                in 0xC0..0xCF -> if (m != 0xC8 && len >= 11 && (b[p + 9].toInt() and 0xFF) in 1..4 && len == 8 + 3 * (b[p + 9].toInt() and 0xFF)) true else return null
                else -> false // other APPn, comments, unknown markers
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

    /** "ICC_PROFILE\0", piece 1 of 1, and the profile's own size (its first 4 bytes) fills the rest exactly. */
    private fun validIcc(b: ByteArray, start: Int, end: Int): Boolean =
        end - start >= 18 && ascii(b, start, 12) == "ICC_PROFILE\u0000" &&
            b[start + 12].toInt() == 1 && b[start + 13].toInt() == 1 && u32(b, start + 14) == (end - start - 14).toLong()

    private fun validDqt(b: ByteArray, start: Int, end: Int): Boolean {
        var q = start
        if (q >= end) return false
        while (q < end) {
            val pq = (b[q].toInt() and 0xFF) shr 4
            if (pq > 1) return false
            q += 1 + 64 * (pq + 1)
        }
        return q == end
    }

    private fun validDht(b: ByteArray, start: Int, end: Int): Boolean {
        var q = start
        if (q >= end) return false
        while (q < end) {
            if (end - q < 17) return false
            var n = 0
            for (i in 1..16) n += b[q + i].toInt() and 0xFF
            if (n > 256) return false
            q += 17 + n
        }
        return q == end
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
            if (type in PNG_KEEP) {
                // Audit 2026-12-29 (fuzzing): a kept chunk must be intact (its own CRC), and IHDR/IEND have fixed
                // sizes, so a damaged length cannot make it swallow the text chunk with the location after it.
                if (type == "IHDR" && len != 13L || type == "IEND" && len != 0L) return null
                val crc = java.util.zip.CRC32().apply { update(b, p + 4, 4 + len.toInt()) }.value
                if (crc != u32(b, end - 4)) return null
                out.write(b, p, end - p)
            }
            p = end
            if (type == "IEND") return out.toByteArray()
        }
    }

    // ---------------------------------------------------------------- helpers

    private val PNG_SIG = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
    private val PNG_KEEP = setOf(
        "IHDR", "PLTE", "IDAT", "IEND", "tRNS", "gAMA", "cHRM", "sRGB", "iCCP", "sBIT", "bKGD", "pHYs",
        "acTL", "fcTL", "fdAT", // animated PNG frames
        "cICP", "mDCV", "cLLI", "sPLT", "hIST", // colour / HDR information, no personal data
    )
    private val KEEP_TOP = setOf("ftyp", "mdat", "moof", "mfra", "sidx", "ssix", "styp", "free", "skip", "wide", "pdin", "prft")
    private val KEEP_STBL = setOf(
        "stsd", "stts", "ctts", "cslg", "stsc", "stsz", "stz2", "stco", "co64", "stss", "stsh", "sdtp",
        "sbgp", "sgpd", "subs", "saiz", "saio", "padb", "stdp",
    )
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
