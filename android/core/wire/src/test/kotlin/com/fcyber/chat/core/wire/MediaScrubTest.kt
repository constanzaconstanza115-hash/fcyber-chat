package com.fcyber.chat.core.wire

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.ByteArrayOutputStream
import java.io.File

class MediaScrubTest {

    private val gps = "+40.7128-074.0060/"

    private fun box(type: String, vararg body: ByteArray): ByteArray {
        val content = body.fold(ByteArray(0)) { a, b -> a + b }
        val size = 8 + content.size
        return byteArrayOf((size ushr 24).toByte(), (size ushr 16).toByte(), (size ushr 8).toByte(), size.toByte()) +
            type.toByteArray(Charsets.ISO_8859_1) + content
    }
    /** A header box body of its real standard size, with recognisable creation (0x11) / modification (0x22) times. */
    private fun times(v1: Boolean, size0: Int, size1: Int): ByteArray =
        if (v1) byteArrayOf(1, 0, 0, 0) + ByteArray(8) { 0x11 } + ByteArray(8) { 0x22 } + ByteArray(size1 - 20) { 7 }
        else byteArrayOf(0, 0, 0, 0) + ByteArray(4) { 0x11 } + ByteArray(4) { 0x22 } + ByteArray(size0 - 12) { 7 }
    private fun has(hay: ByteArray, needle: ByteArray) = (0..hay.size - needle.size).any { i -> needle.indices.all { hay[i + it] == needle[it] } }

    private fun sampleMp4(): ByteArray {
        val udta = box("udta", box("©xyz", byteArrayOf(0, 18, 0x15, 0xC7.toByte()) + gps.toByteArray()))
        val trak = box("trak", box("tkhd", times(false, 84, 96)), box("mdia", box("mdhd", times(true, 24, 36)), box("hdlr", ByteArray(20))), box("udta", box("name", "Pixel".toByteArray())))
        return box("ftyp", "mp42".toByteArray(), ByteArray(4), "isommp42".toByteArray()) +
            box("moov", box("mvhd", times(false, 100, 112)), trak, udta, box("meta", "com.android.version".toByteArray())) +
            box("uuid", ByteArray(16) { 0x5A } + "<x:xmpmeta GPS>".toByteArray()) +
            box("mdat", ByteArray(64) { it.toByte() })
    }

    @Test
    fun `a video loses its location and recording time but keeps its size and picture data`() {
        val v = sampleMp4()
        val r = MediaScrub.video(v)
        assertTrue(r is MediaScrub.Result.Clean, "cleanable")
        val out = (r as MediaScrub.Result.Clean).bytes
        assertEquals(v.size, out.size, "same size, so every offset still points at the right bytes")
        assertFalse(has(out, gps.toByteArray()), "no GPS left")
        assertFalse(has(out, "xmpmeta".toByteArray()), "no XMP left")
        assertFalse(has(out, "Pixel".toByteArray()), "no camera name left")
        assertFalse(has(out, "com.android.version".toByteArray()), "no meta left")
        assertFalse(has(out, ByteArray(4) { 0x11 }), "no creation time left")
        assertFalse(has(out, ByteArray(4) { 0x22 }), "no modification time left")
        assertArrayEquals(v.copyOfRange(v.size - 64, v.size), out.copyOfRange(out.size - 64, out.size), "picture data untouched")
        assertTrue(has(out, "ftypmp42".toByteArray()))
        assertTrue(has(out, "hdlr".toByteArray()), "needed boxes are kept")
        assertTrue(MediaScrub.mp4(out) != null, "the result is still a valid MP4")
    }

    @Test
    fun `a broken or foreign video is refused instead of sent half cleaned`() {
        val v = sampleMp4()
        val broken = v.copyOf(); broken[3] = 0x7F // ftyp claims to be bigger than the file
        assertTrue(MediaScrub.video(broken) is MediaScrub.Result.Unsupported)
        assertTrue(MediaScrub.video(v.copyOf(v.size - 10)) is MediaScrub.Result.Unsupported, "truncated")
        val mkv = byteArrayOf(0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte()) + ByteArray(40)
        assertTrue(MediaScrub.video(mkv) is MediaScrub.Result.Unsupported)
        assertTrue(MediaScrub.file(mkv) is MediaScrub.Result.Unsupported)
        val heic = box("ftyp", "heic".toByteArray(), ByteArray(4), "mif1heic".toByteArray()) + box("meta", ByteArray(10))
        assertTrue(MediaScrub.file(heic) is MediaScrub.Result.Unsupported, "HEIC cannot be cleaned this way")
        val webp = "RIFF".toByteArray() + ByteArray(4) + "WEBPVP8X".toByteArray() + ByteArray(20)
        assertTrue(MediaScrub.file(webp) is MediaScrub.Result.Unsupported)
    }

    @Test
    fun `documents pass untouched`() {
        assertTrue(MediaScrub.file("%PDF-1.7 hello".toByteArray()) is MediaScrub.Result.NotMedia)
        assertTrue(MediaScrub.file(byteArrayOf(0x50, 0x4B, 3, 4, 1, 2)) is MediaScrub.Result.NotMedia)
        assertTrue(MediaScrub.file(ByteArray(0)) is MediaScrub.Result.NotMedia)
    }

    private fun seg(marker: Int, payload: ByteArray): ByteArray {
        val len = payload.size + 2
        return byteArrayOf(0xFF.toByte(), marker.toByte(), (len shr 8).toByte(), len.toByte()) + payload
    }
    private fun exifWithOrientationAndGps(o: Int): ByteArray {
        // little-endian TIFF: IFD0 with orientation + a GPS text in a second entry's data
        val t = ByteArrayOutputStream()
        t.write(byteArrayOf('I'.code.toByte(), 'I'.code.toByte(), 42, 0, 8, 0, 0, 0))
        t.write(byteArrayOf(2, 0)) // 2 entries
        t.write(byteArrayOf(0x12, 0x01, 3, 0, 1, 0, 0, 0, o.toByte(), 0, 0, 0)) // orientation
        t.write(byteArrayOf(0x25, 0x88.toByte(), 4, 0, 1, 0, 0, 0, 38, 0, 0, 0)) // GPS IFD pointer
        t.write(byteArrayOf(0, 0, 0, 0))
        t.write(gps.toByteArray())
        return "Exif".toByteArray() + byteArrayOf(0, 0) + t.toByteArray()
    }
    private fun sampleJpeg(o: Int, trailer: Boolean = true): ByteArray =
        byteArrayOf(0xFF.toByte(), 0xD8.toByte()) +
            seg(0xE0, "JFIF\u0000".toByteArray() + ByteArray(9)) /* no thumbnail */ +
            seg(0xE1, exifWithOrientationAndGps(o)) +
            seg(0xE1, "http://ns.adobe.com/xap/1.0/\u0000<x:xmpmeta GPS>".toByteArray()) +
            seg(0xE2, "MPF\u0000".toByteArray() + ByteArray(20)) +
            seg(0xE2, "ICC_PROFILE\u0000".toByteArray() + byteArrayOf(1, 1, 0, 0, 0, 20) + ByteArray(16) { 3 }) +
            seg(0xFE, "taken at home".toByteArray()) +
            seg(0xDB, ByteArray(65) { 1 }) +
            seg(0xC0, ByteArray(15) { 2 }.also { it[5] = 3 }) /* 3 components */ +
            seg(0xDA, ByteArray(10) { 4 }.also { it[0] = 3 }) /* 3 components */ +
            byteArrayOf(0x55, 0xFF.toByte(), 0x00, 0x66, 0xFF.toByte(), 0xD0.toByte(), 0x77) + // data, stuffed FF, restart
            byteArrayOf(0xFF.toByte(), 0xD9.toByte()) +
            (if (trailer) box("ftyp", "mp42".toByteArray()) + "MotionPhoto $gps".toByteArray() else ByteArray(0))

    @Test
    fun `a jpeg sent as a file loses Exif GPS XMP comments and a trailing motion video but keeps orientation and colour`() {
        val j = sampleJpeg(6)
        val out = (MediaScrub.file(j) as MediaScrub.Result.Clean).bytes
        assertFalse(has(out, gps.toByteArray()), "no GPS left")
        assertFalse(has(out, "xmpmeta".toByteArray()))
        assertFalse(has(out, "taken at home".toByteArray()))
        assertFalse(has(out, "MPF".toByteArray()))
        assertFalse(has(out, "MotionPhoto".toByteArray()), "nothing after the end of the image")
        assertTrue(has(out, "ICC_PROFILE".toByteArray()), "colour profile kept")
        assertTrue(has(out, byteArrayOf(0x01, 0x12, 0, 3, 0, 0, 0, 1, 0, 6)), "orientation 6 kept")
        assertTrue(has(out, byteArrayOf(0x55, 0xFF.toByte(), 0x00, 0x66, 0xFF.toByte(), 0xD0.toByte(), 0x77)), "image data untouched")
        assertEquals(0xD9, out.last().toInt() and 0xFF)
        assertTrue(MediaScrub.jpeg(out) != null, "still a valid JPEG")
    }

    @Test
    fun `an upright jpeg gets no Exif at all and a truncated one is refused`() {
        val out = (MediaScrub.file(sampleJpeg(1, trailer = false)) as MediaScrub.Result.Clean).bytes
        assertFalse(has(out, "Exif".toByteArray()))
        val j = sampleJpeg(1, trailer = false)
        assertNull(MediaScrub.jpeg(j.copyOf(j.size - 5)))
    }

    private fun chunk(type: String, data: ByteArray): ByteArray {
        val n = data.size
        val crc = java.util.zip.CRC32().apply { update(type.toByteArray()); update(data) }.value
        return byteArrayOf((n ushr 24).toByte(), (n ushr 16).toByte(), (n ushr 8).toByte(), n.toByte()) + type.toByteArray() + data +
            byteArrayOf((crc ushr 24).toByte(), (crc ushr 16).toByte(), (crc ushr 8).toByte(), crc.toByte())
    }

    private fun samplePng(): ByteArray {
        val sig = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        return sig + chunk("IHDR", ByteArray(13) { 1 }) + chunk("tEXt", "Location\u0000$gps".toByteArray()) +
            chunk("eXIf", gps.toByteArray()) + chunk("tIME", ByteArray(7)) + chunk("iCCP", "icc\u0000\u0000x".toByteArray()) +
            chunk("IDAT", ByteArray(30) { 9 }) + chunk("IEND", ByteArray(0)) + "trailing $gps".toByteArray()
    }

    @Test
    fun `a png loses text time and Exif chunks but keeps the image`() {
        val p = samplePng()
        val out = (MediaScrub.file(p) as MediaScrub.Result.Clean).bytes
        assertFalse(has(out, gps.toByteArray()))
        assertFalse(has(out, "tIME".toByteArray()))
        assertTrue(has(out, "iCCP".toByteArray()))
        assertTrue(has(out, chunk("IDAT", ByteArray(30) { 9 })))
        assertNull(MediaScrub.png(p.copyOf(40)), "truncated is refused")
    }

    /** Manual check with real files: MEDIA_SCRUB_DIR=<folder> cleans every file in it into <folder>/clean. */
    @Test
    fun `clean real sample files when asked`() {
        val dir = System.getenv("MEDIA_SCRUB_DIR") ?: return
        val outDir = File(dir, "clean").apply { mkdirs() }
        File(dir).listFiles { f -> f.isFile }!!.forEach { f ->
            when (val r = MediaScrub.file(f.readBytes())) {
                is MediaScrub.Result.Clean -> File(outDir, f.name).writeBytes(r.bytes)
                else -> File(outDir, f.name + ".result.txt").writeText(r.javaClass.simpleName)
            }
        }
    }

    private fun diff(a: ByteArray, b: ByteArray): String =
        (0 until minOf(a.size, b.size)).filter { a[it] != b[it] }.joinToString(",") { "@$it:${(a[it].toInt() and 0xFF).toString(16)}->${(b[it].toInt() and 0xFF).toString(16)}" } + " len ${a.size}->${b.size}"

    @Test
    fun `thousands of damaged files never crash and never come out with the location`() {
        val rnd = java.util.Random((System.getenv("FUZZ_SEED") ?: "29122026").toLong())
        val seeds = listOf(sampleMp4(), sampleJpeg(6), sampleJpeg(1, trailer = false), samplePng())
        val fails = mutableListOf<String>()
        repeat(100_000) { i ->
            val f = seeds[i % seeds.size].copyOf()
            repeat(1 + rnd.nextInt(4)) { f[rnd.nextInt(f.size)] = rnd.nextInt(256).toByte() }
            val cut = if (rnd.nextInt(4) == 0) f.copyOf(rnd.nextInt(f.size + 1)) else f
            for (r in listOf(MediaScrub.file(cut), MediaScrub.video(cut))) {
                if (r is MediaScrub.Result.Clean && has(r.bytes, gps.toByteArray())) fails += "seed ${i % seeds.size}: " + diff(seeds[i % seeds.size], cut)
            }
        }
        assertTrue(fails.isEmpty(), fails.size.toString() + " leaks, e.g. " + fails.take(8).joinToString(" | "))
        // a box the cleaner does not know (a vendor's own) is erased too, with what it holds
        val vendor = sampleMp4().let { v -> val i = String(v, Charsets.ISO_8859_1).indexOf("udta"); v.copyOf().also { it[i + 3] = 'X'.code.toByte() } }
        assertFalse(has((MediaScrub.video(vendor) as MediaScrub.Result.Clean).bytes, gps.toByteArray()), "unknown box erased")
        repeat(2_000) { val junk = ByteArray(rnd.nextInt(200)).also(rnd::nextBytes); MediaScrub.file(junk); MediaScrub.video(junk) }
    }

    @Test
    fun `a cleaned picture or video gets a neutral name instead of its dated one`() {
        assertEquals("foto.jpg", (MediaScrub.file(sampleJpeg(1)) as MediaScrub.Result.Clean).name)
        assertEquals("video.mp4", (MediaScrub.file(sampleMp4()) as MediaScrub.Result.Clean).name)
    }
}
