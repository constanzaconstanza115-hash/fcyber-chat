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
    private const val MAX_SIDE_PX = 1280

    /** Returns null if the picked file can't be decoded as an image at all. */
    fun compress(resolver: ContentResolver, uri: Uri, maxBytes: Int): ByteArray? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) } ?: return null
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        var sample = 1
        while (bounds.outWidth / sample > MAX_SIDE_PX || bounds.outHeight / sample > MAX_SIDE_PX) sample *= 2
        val decoded = resolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
        } ?: return null

        val scale = MAX_SIDE_PX.toFloat() / maxOf(decoded.width, decoded.height)
        val bitmap = if (scale < 1f) {
            Bitmap.createScaledBitmap(decoded, (decoded.width * scale).toInt().coerceAtLeast(1), (decoded.height * scale).toInt().coerceAtLeast(1), true)
        } else {
            decoded
        }

        var quality = 85
        while (quality >= 30) {
            val out = ByteArrayOutputStream()
            bitmap.compress(Bitmap.CompressFormat.JPEG, quality, out)
            val bytes = out.toByteArray()
            if (bytes.size <= maxBytes) return bytes
            quality -= 15
        }
        return null // even at the lowest quality it's still too big -- reject rather than send a mangled image
    }
}
