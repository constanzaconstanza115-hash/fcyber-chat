package com.fcyber.chat.app

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class FileSafetyTest {
    @Test
    fun `installers are never opened`() {
        for (n in listOf("x.apk", "FACTURA.APK", "a.xapk", "b.apks", "c.apkm", "d.aab", "e.dex")) assertNull(openableMime(n), n)
    }

    @Test
    fun `type comes from the extension not from the sender`() {
        assertEquals("application/pdf", openableMime("factura.pdf"))
        assertEquals("image/jpeg", openableMime("foto.JPG"))
        assertEquals("application/octet-stream", openableMime("sin_extension"))
        assertEquals("application/octet-stream", openableMime("raro.xyz"))
    }

    @Test
    fun `an apk renamed to pdf is still detected by its content`() {
        val fakePdf = "PK\u0003\u0004....AndroidManifest.xml....".toByteArray(Charsets.ISO_8859_1)
        assertTrue(looksLikeAndroidPackage(fakePdf))
        assertTrue(looksLikeAndroidPackage("PK\u0003\u0004xxclasses.dexyy".toByteArray(Charsets.ISO_8859_1)))
        assertFalse(looksLikeAndroidPackage("PK\u0003\u0004word/document.xml".toByteArray(Charsets.ISO_8859_1))) // a real .docx
        assertFalse(looksLikeAndroidPackage("%PDF-1.7 AndroidManifest.xml".toByteArray(Charsets.ISO_8859_1))) // not a zip
        assertFalse(looksLikeAndroidPackage(ByteArray(0)))
    }
}
