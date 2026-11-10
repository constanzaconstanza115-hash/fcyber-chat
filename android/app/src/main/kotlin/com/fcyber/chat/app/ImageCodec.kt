package com.fcyber.chat.app

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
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

    /** Returns null if the picked file can't be decoded as an image at all. */
    fun compress(resolver: ContentResolver, uri: Uri, maxBytes: Int): ByteArray? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) } ?: return null
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        for (maxSide in SIDE_STEPS_PX) {
            var sample = 1
            while (bounds.outWidth / sample > maxSide || bounds.outHeight / sample > maxSide) sample *= 2
            val decoded = resolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
            } ?: return null

            val scale = maxSide.toFloat() / maxOf(decoded.width, decoded.height)
            val bitmap = if (scale < 1f) {
                Bitmap.createScaledBitmap(decoded, (decoded.width * scale).toInt().coerceAtLeast(1), (decoded.height * scale).toInt().coerceAtLeast(1), true)
            } else {
                decoded
            }

            for (quality in QUALITY_STEPS) {
                val out = ByteArrayOutputStream()
                bitmap.compress(Bitmap.CompressFormat.JPEG, quality, out)
                val bytes = out.toByteArray()
                if (bytes.size <= maxBytes) return bytes
            }
        }
        return null // not even 480px at the lowest quality fit -- the file itself is the problem, not the settings
    }
}
