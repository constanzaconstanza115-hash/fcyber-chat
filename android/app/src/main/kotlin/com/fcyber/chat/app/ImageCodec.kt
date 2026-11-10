package com.fcyber.chat.app

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import java.io.ByteArrayOutputStream

/**
 * Owner decision 2026-11-09: compresses a picked photo down under
 * [com.fcyber.chat.core.wire.InnerWire.MAX_IMAGE_BYTES] before it is ever encrypted and sent --
 * nothing here is Android-version-specific, just `BitmapFactory`/`Bitmap.compress`.
 */
object ImageCodec {
    // Real bug found 2026-11-09: a single fixed 1280px target plus only four quality steps
    // (85/70/55/40) gave up ("muy grande, no se pudo preparar") on real photos it should have
    // been able to fit -- a photo's JPEG size depends on its actual detail/noise, not just its
    // pixel count, so a busy or high-ISO shot can still miss 900KB at 1280px/quality 40. Instead
    // of failing, this now also shrinks the target resolution and keeps trying: by the time it
    // reaches 480px it is virtually guaranteed to fit any real camera photo, so `null` should now
    // only happen for a file that genuinely isn't a decodable image at all.
    private val SIDE_STEPS_PX = listOf(1280, 960, 720, 480)
    private val QUALITY_STEPS = listOf(85, 70, 55, 40, 25)

    /**
     * Real bug found 2026-11-10: a phone camera (Samsung included) usually saves a portrait photo
     * as landscape pixels plus an EXIF "rotate 90°" tag. `BitmapFactory` ignores that tag, and
     * re-encoding to a fresh JPEG drops it -- so the receiver saw every portrait photo lying on
     * its side. The rotation is now read once and baked into the pixels before compressing.
     */
    private fun exifRotationDegrees(resolver: ContentResolver, uri: Uri): Float = try {
        val orientation = resolver.openInputStream(uri)?.use {
            ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        } ?: ExifInterface.ORIENTATION_NORMAL
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90, ExifInterface.ORIENTATION_TRANSPOSE -> 90f
            ExifInterface.ORIENTATION_ROTATE_180, ExifInterface.ORIENTATION_FLIP_VERTICAL -> 180f
            ExifInterface.ORIENTATION_ROTATE_270, ExifInterface.ORIENTATION_TRANSVERSE -> 270f
            else -> 0f
        }
    } catch (_: Exception) {
        0f // no/unreadable EXIF: send it as-is rather than fail the whole photo over orientation
    }

    /** Returns null if the picked file can't be decoded as an image at all. */
    fun compress(resolver: ContentResolver, uri: Uri, maxBytes: Int): ByteArray? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) } ?: return null
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val rotation = exifRotationDegrees(resolver, uri)

        for (maxSide in SIDE_STEPS_PX) {
            var sample = 1
            while (bounds.outWidth / sample > maxSide || bounds.outHeight / sample > maxSide) sample *= 2
            val decoded = resolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
            } ?: return null

            val scale = maxSide.toFloat() / maxOf(decoded.width, decoded.height)
            val matrix = Matrix()
            if (scale < 1f) matrix.postScale(scale, scale)
            if (rotation != 0f) matrix.postRotate(rotation)
            val bitmap = if (matrix.isIdentity) decoded else Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true)

            try {
                for (quality in QUALITY_STEPS) {
                    val out = ByteArrayOutputStream()
                    bitmap.compress(Bitmap.CompressFormat.JPEG, quality, out)
                    val bytes = out.toByteArray()
                    if (bytes.size <= maxBytes) return bytes
                }
            } finally {
                if (bitmap !== decoded) bitmap.recycle()
                decoded.recycle()
            }
        }
        return null // not even 480px at the lowest quality fit -- the file itself is the problem, not the settings
    }
}
