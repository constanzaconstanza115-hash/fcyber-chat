package com.fcyber.chat.feature.qr

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class QrCodecTest {
    @Test
    fun `encode then decode round-trips the exact text`() {
        val text = "CHAT1:eyJ2IjoxfQ"
        val matrix = QrCodec.encode(text)
        val luminance = QrCodec.bitMatrixToLuminance(matrix)
        val decoded = QrCodec.decodeLuminance(matrix.width, matrix.height, luminance)
        assertEquals(text, decoded)
    }

    @Test
    fun `a longer realistic payload still round-trips`() {
        val text = "CHAT1:" + "A".repeat(400)
        val matrix = QrCodec.encode(text)
        val luminance = QrCodec.bitMatrixToLuminance(matrix)
        assertEquals(text, QrCodec.decodeLuminance(matrix.width, matrix.height, luminance))
    }

    @Test
    fun `blank noise does not decode to anything`() {
        val w = 64
        val h = 64
        val noise = ByteArray(w * h) { 128.toByte() } // uniform grey, no QR pattern at all
        assertNull(QrCodec.decodeLuminance(w, h, noise))
    }
}
