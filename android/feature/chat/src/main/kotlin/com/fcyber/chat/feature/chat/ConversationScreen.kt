package com.fcyber.chat.feature.chat

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.fcyber.chat.feature.messaging.Dir
import com.fcyber.chat.feature.messaging.ViewItem
import kotlinx.coroutines.delay

/**
 * Conversation screen (PRODUCTION_PLAN.md A9). [items] comes from `Disappear.view(peer)` in
 * `:app`; this module never touches storage or the network. The fixed notice and the "tap to
 * open"/placeholder labels are the ONLY text shown for anything this screen did not itself just
 * reveal via [onOpenMessage] or an outgoing [onSend] -- see `Labels.kt` for why that is
 * structural, not just careful wiring.
 */
@Composable
fun ConversationScreen(
    items: List<ViewItem>,
    lang: String,
    draft: String,
    onDraftChange: (String) -> Unit,
    quotingText: String?,
    onSetQuote: (mid: String) -> Unit,
    onCancelQuote: () -> Unit,
    onOpenMessage: (mid: String) -> Unit,
    onSend: () -> Unit,
    onDeleteChat: () -> Unit,
    isImage: (mid: String) -> Boolean = { false },
    /** Owner decision 2026-11-09: view-once photos only -- opens and hands back the bytes in the
     * SAME call (synchronous, mirrors `Disappear.open()`), so there is no separate "now load it"
     * step that could be called twice. Returns null if already opened/expired/unknown. */
    onOpenImage: (mid: String) -> ByteArray? = { null },
    onPickImage: () -> Unit = {},
    ttlSeconds: Int = 30,
) {
    fun t(key: ChatKey) = ChatStrings.t(lang, key)
    var confirmingDelete by remember { mutableStateOf(false) }
    // Holds the one-time bytes of a photo currently on screen -- never re-derivable once this is
    // cleared (dismissed or the ttl countdown below runs out); the real deletion already happened
    // in `Disappear` the moment `onOpenImage` returned these bytes, this is just the visible timer.
    var viewingImage by remember { mutableStateOf<ByteArray?>(null) }

    viewingImage?.let { bytes ->
        ImageViewerDialog(bytes = bytes, ttlSeconds = ttlSeconds, onDismiss = { viewingImage = null })
    }

    Column(modifier = Modifier.fillMaxWidth()) {
        Row(modifier = Modifier.fillMaxWidth().padding(8.dp)) {
            Text(t(ChatKey.FIXED_NOTICE), modifier = Modifier.weight(1f))
            if (!confirmingDelete) {
                TextButton(onClick = { confirmingDelete = true }) { Text(t(ChatKey.DELETE_CHAT_BUTTON)) }
            }
        }
        if (confirmingDelete) {
            Row(modifier = Modifier.fillMaxWidth().padding(8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(t(ChatKey.DELETE_CHAT_CONFIRM_PROMPT), modifier = Modifier.weight(1f))
                TextButton(onClick = { confirmingDelete = false; onDeleteChat() }) { Text(t(ChatKey.DELETE_CHAT_CONFIRM_YES)) }
                TextButton(onClick = { confirmingDelete = false }) { Text(t(ChatKey.DELETE_CHAT_CONFIRM_NO)) }
            }
        }

        LazyColumn(modifier = Modifier.fillMaxWidth().weight(1f)) {
            items(items) { item ->
                Row(modifier = Modifier.fillMaxWidth().padding(8.dp)) {
                    val placeholder = placeholderLabel(item, lang)
                    when {
                        placeholder != null -> Text(placeholder)
                        item is ViewItem.Msg && isUnopenedIncoming(item) && isImage(item.mid) ->
                            Text(
                                tapToOpenImageLabel(lang),
                                modifier = Modifier.clickable { onOpenImage(item.mid)?.let { viewingImage = it } },
                            )
                        item is ViewItem.Msg && isUnopenedIncoming(item) ->
                            Text(tapToOpenLabel(lang), modifier = Modifier.clickable { onOpenMessage(item.mid) })
                        // Owner decision 2026-11-09: an already-opened/sent photo is NEVER shown
                        // again here, even though `item.text` holds the real bytes at this point
                        // (same as text) -- that label-not-bytes rule is what `imageOpenedLabel`
                        // exists to enforce (see Labels.kt), so re-viewing is structurally
                        // impossible from this screen, not just something the UI happens not to do.
                        item is ViewItem.Msg && isImage(item.mid) -> Text(imageOpenedLabel(item.status, lang))
                        item is ViewItem.Msg -> {
                            Column(modifier = Modifier.clickable(enabled = item.dir == Dir.IN) { onSetQuote(item.mid) }) {
                                item.quote?.let { q -> Text(String(q, Charsets.UTF_8)) }
                                item.text?.let { b -> Text(String(b, Charsets.UTF_8)) }
                            }
                        }
                    }
                }
            }
        }

        if (quotingText != null) {
            Row(modifier = Modifier.fillMaxWidth().padding(8.dp)) {
                Text(t(ChatKey.REPLYING_TO) + ": " + quotingText, modifier = Modifier.weight(1f))
                TextButton(onClick = onCancelQuote) { Text(t(ChatKey.CANCEL_REPLY)) }
            }
        }

        Row(modifier = Modifier.fillMaxWidth().padding(8.dp)) {
            TextButton(onClick = onPickImage) { Text("📷") }
            OutlinedTextField(
                value = draft,
                onValueChange = onDraftChange,
                label = { Text(t(ChatKey.MESSAGE_HINT)) },
                modifier = Modifier.weight(1f),
            )
            Button(enabled = draft.isNotBlank(), onClick = onSend) { Text(t(ChatKey.SEND_BUTTON)) }
        }
    }
}

/**
 * Full-screen view-once photo (owner decision 2026-11-09, modeled on WhatsApp's view-once
 * photos). [bytes] were already handed over by `Disappear.open()` by the time this shows -- the
 * real deletion timer in `:app`'s `ChatSession`/`Disappear` is already running; the countdown
 * here is only the visible half of that same clock, closing this dialog when it reaches zero so
 * leaving it open doesn't let anyone see the photo past the real deletion.
 */
@Composable
private fun ImageViewerDialog(bytes: ByteArray, ttlSeconds: Int, onDismiss: () -> Unit) {
    var remaining by remember { mutableStateOf(ttlSeconds) }
    LaunchedEffect(Unit) {
        while (remaining > 0) {
            delay(1000)
            remaining--
        }
        onDismiss()
    }
    Dialog(onDismissRequest = onDismiss) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            val bitmap = remember(bytes) { BitmapFactory.decodeByteArray(bytes, 0, bytes.size) }
            if (bitmap != null) {
                Image(
                    bitmap = bitmap.asImageBitmap(),
                    contentDescription = null,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize().clickable(onClick = onDismiss),
                )
            }
            Text("$remaining s", modifier = Modifier.padding(16.dp))
        }
    }
}
