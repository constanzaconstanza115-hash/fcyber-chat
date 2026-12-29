package com.fcyber.chat.feature.qr

import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.google.zxing.common.BitMatrix

/**
 * `qrText` is the already-built `QrWire.buildLink(...)` invite link (`:core:wire`). The QR image
 * encodes the link, so a generic phone camera opens it (install page / app) and FCyber Chat's own
 * scanner reads the CHAT1: token out of it. Below the QR the same link is shown (selectable) with a
 * Copy button, so a far-away contact can be sent the link instead of scanning. This module renders.
 *
 * Owner-reported 2026-11-28 (S25): the column did not scroll, so the long link and the Copy button
 * fell off the bottom and could not be reached -- now it scrolls, the QR is width-bounded so it
 * never pushes everything off, and the old "near/far" hint line was removed.
 */
@Composable
fun MyQrScreen(qrText: String, lang: String, onChangeLink: (() -> Unit)? = null) {
    fun t(key: QrKey) = QrStrings.t(lang, key)
    val bitmap = remember(qrText) { QrCodec.encode(qrText).toBitmap().asImageBitmap() }
    val context = LocalContext.current
    // Reset when the link itself changes (used by someone, or "Cambiar mi link").
    var copied by remember(qrText) { mutableStateOf(false) }
    var changed by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(t(QrKey.MY_QR_TITLE), style = MaterialTheme.typography.titleLarge)
        Image(
            bitmap = bitmap,
            contentDescription = t(QrKey.MY_QR_TITLE),
            contentScale = ContentScale.Fit,
            modifier = Modifier.fillMaxWidth(0.78f).aspectRatio(1f),
        )

        Text(t(QrKey.MY_QR_LINK_LABEL), style = MaterialTheme.typography.labelLarge)
        SelectionContainer {
            Text(qrText, style = MaterialTheme.typography.bodySmall)
        }
        OutlinedButton(
            onClick = {
                copySensitive(context, qrText)
                copied = true
            },
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(if (copied) t(QrKey.LINK_COPIED) else t(QrKey.COPY_LINK_BUTTON))
        }
        // Owner 2026-12-01: each link/QR is a single-use pass that expires; "Cambiar mi link" kills
        // every pass handed out so far (contacts already added are not affected).
        Text(t(QrKey.LINK_RULE), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (onChangeLink != null) {
            OutlinedButton(
                onClick = { onChangeLink(); changed = true },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(t(QrKey.CHANGE_LINK_BUTTON))
            }
            if (changed) Text(t(QrKey.LINK_CHANGED), style = MaterialTheme.typography.bodySmall)
        }
    }
}

/**
 * Audit 2026-12-27 (8th round): the invite link is a pass that adds you as a contact. Copied as a
 * plain clip, Android 13+ showed it in the copy preview bubble and keyboards with a clipboard
 * history (Gboard and others) kept it -- some sync that history to the cloud. Marked sensitive, the
 * preview shows dots and keyboards that honor the flag do not store or suggest it.
 * The string form of ClipDescription.EXTRA_IS_SENSITIVE works on API 31-32 too (keyboards read it).
 */
internal fun copySensitive(context: android.content.Context, text: String) {
    val cm = context.getSystemService(android.content.ClipboardManager::class.java) ?: return
    val clip = android.content.ClipData.newPlainText("FCyber Chat", text)
    clip.description.extras = android.os.PersistableBundle().apply {
        putBoolean("android.content.extra.IS_SENSITIVE", true)
    }
    cm.setPrimaryClip(clip)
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

/** QR image for [text] (callers outside this module don't see ZXing's types). */
fun qrBitmap(text: String): Bitmap = QrCodec.encode(text).toBitmap()
