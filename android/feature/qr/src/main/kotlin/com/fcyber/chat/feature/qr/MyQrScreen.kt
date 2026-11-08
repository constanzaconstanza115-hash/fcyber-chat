package com.fcyber.chat.feature.qr

import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.dp
import com.google.zxing.common.BitMatrix

/** `qrText` is the already-built `QrWire.buildQr(...)` payload (`:core:wire`) -- this module only renders it. */
@Composable
fun MyQrScreen(qrText: String, lang: String) {
    fun t(key: QrKey) = QrStrings.t(lang, key)
    val bitmap = remember(qrText) { QrCodec.encode(qrText).toBitmap().asImageBitmap() }

    Column(modifier = Modifier.fillMaxWidth().padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Text(t(QrKey.MY_QR_TITLE))
        Image(bitmap = bitmap, contentDescription = t(QrKey.MY_QR_TITLE))
        Text(t(QrKey.MY_QR_HINT))
    }
}

fun BitMatrix.toBitmap(): Bitmap {
    val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.RGB_565)
    for (y in 0 until height) {
        for (x in 0 until width) {
            bmp.setPixel(x, y, if (get(x, y)) Color.BLACK else Color.WHITE)
        }
    }
    return bmp
}
