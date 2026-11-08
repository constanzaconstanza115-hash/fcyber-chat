package com.fcyber.chat.feature.qr

import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.EncodeHintType
import com.google.zxing.LuminanceSource
import com.google.zxing.MultiFormatReader
import com.google.zxing.MultiFormatWriter
import com.google.zxing.NotFoundException
import com.google.zxing.common.BitMatrix
import com.google.zxing.common.HybridBinarizer

/**
 * QR encode/decode core (PRODUCTION_PLAN.md A9: "Scan QR -- CameraX + ZXing core"). Pure
 * ZXing-core logic, no Android framework dependency, so it runs as a plain JVM test; converting
 * to/from an actual camera frame or a displayable bitmap is a few lines of Android glue in the
 * Compose screens, not logic worth testing on its own.
 */
object QrCodec {
    fun encode(text: String, size: Int = 512): BitMatrix {
        val hints = mapOf(EncodeHintType.MARGIN to 1)
        return MultiFormatWriter().encode(text, BarcodeFormat.QR_CODE, size, size, hints)
    }

    /** `luminance` is row-major, one byte per pixel (0 = black, 255 = white) -- same layout CameraX's YUV Y-plane uses. */
    fun decodeLuminance(width: Int, height: Int, luminance: ByteArray): String? {
        val source = object : LuminanceSource(width, height) {
            override fun getRow(y: Int, row: ByteArray?): ByteArray {
                val r = if (row != null && row.size >= width) row else ByteArray(width)
                System.arraycopy(luminance, y * width, r, 0, width)
                return r
            }
            override fun getMatrix(): ByteArray = luminance
        }
        return try {
            MultiFormatReader().decode(BinaryBitmap(HybridBinarizer(source))).text
        } catch (_: NotFoundException) {
            null
        } catch (_: Exception) {
            null
        }
    }

    fun bitMatrixToLuminance(matrix: BitMatrix): ByteArray {
        val w = matrix.width
        val h = matrix.height
        val out = ByteArray(w * h)
        for (y in 0 until h) {
            for (x in 0 until w) {
                out[y * w + x] = if (matrix.get(x, y)) 0 else 0xFF.toByte()
            }
        }
        return out
    }
}
