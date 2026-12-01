package com.fcyber.chat.feature.chat

import android.graphics.BitmapFactory
import android.media.MediaPlayer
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.fcyber.chat.feature.messaging.Dir
import com.fcyber.chat.feature.messaging.ViewItem
import kotlinx.coroutines.delay
import java.io.File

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
    /** Owner 2026-11-28: 1:1 only. Delete the contact (and chat), or block them (also silences future
     * messages). Hidden in a group thread, where membership is managed on the group screen instead. */
    onRemoveContact: () -> Unit = {},
    onBlock: () -> Unit = {},
    showContactActions: Boolean = false,
    isImage: (mid: String) -> Boolean = { false },
    /** Owner decision 2026-11-09: view-once photos only -- opens and hands back the bytes in the
     * SAME call (synchronous, mirrors `Disappear.open()`), so there is no separate "now load it"
     * step that could be called twice. Returns null if already opened/expired/unknown. */
    onOpenImage: (mid: String) -> ByteArray? = { null },
    onPickImage: () -> Unit = {},
    /** Owner-reported bug 2026-11-09: the photo picker only offered "choose from files/gallery",
     * never "take a new photo" -- this is that second path, kept as its own callback rather than
     * folding into [onPickImage] so this screen can offer both as separate buttons. */
    onTakePhoto: () -> Unit = {},
    isVoice: (mid: String) -> Boolean = { false },
    /** Same one-shot contract as [onOpenImage], for a listen-once voice note. */
    onOpenVoice: (mid: String) -> ByteArray? = { null },
    /** A voice note finished playing (or its viewer was closed): the owner's model deletes it then,
     * not on the read-TTL (owner 2026-11-23). Only voice uses this; photos delete on the TTL. */
    onVoiceFinished: (mid: String) -> Unit = {},
    /** Longest a voice note can be (seconds); the voice viewer uses it only as a backstop auto-close. */
    maxVoiceSeconds: Int = 60,
    /** `:app` owns the actual `MediaRecorder` (needs a real `Context`) -- this screen only knows
     * "recording in progress" / "stopped, here are the bytes to send" / "cancelled, discard". */
    isRecordingVoice: Boolean = false,
    recordingSecondsLeft: Int = 0,
    onStartRecordingVoice: () -> Unit = {},
    onStopRecordingVoice: () -> Unit = {},
    onCancelRecordingVoice: () -> Unit = {},
    ttlSeconds: Int = 30,
    /** Group only (B.7 step 5): maps a message's sender uuid to a display name, shown above each
     * incoming message so a group thread tells who said what. Null in a 1:1 chat (no label). */
    resolveSender: ((uuid: String) -> String)? = null,
    /** Group photos/voice notes are a later step; a group conversation passes false to hide the
     * attach menu and the mic, so those never misroute through the 1:1 sendImage/sendVoice path. */
    allowMedia: Boolean = true,
) {
    fun t(key: ChatKey) = ChatStrings.t(lang, key)
    var confirmingDelete by remember { mutableStateOf(false) }
    var confirmingRemove by remember { mutableStateOf(false) }
    var confirmingBlock by remember { mutableStateOf(false) }
    var menuOpen by remember { mutableStateOf(false) }
    // Holds the one-time bytes of a photo currently on screen -- never re-derivable once this is
    // cleared (dismissed or the ttl countdown below runs out); the real deletion already happened
    // in `Disappear` the moment `onOpenImage` returned these bytes, this is just the visible timer.
    var viewingImage by remember { mutableStateOf<ByteArray?>(null) }
    // Same, for a voice note already handed over by `onOpenVoice` -- played once, from memory. We
    // keep its mid too so we can tell `onVoiceFinished` which note to delete when playback ends.
    var viewingVoice by remember { mutableStateOf<ByteArray?>(null) }
    var viewingVoiceMid by remember { mutableStateOf<String?>(null) }

    viewingImage?.let { bytes ->
        ImageViewerDialog(bytes = bytes, ttlSeconds = ttlSeconds, onDismiss = { viewingImage = null })
    }
    viewingVoice?.let { bytes ->
        VoiceViewerDialog(
            bytes = bytes,
            maxSeconds = maxVoiceSeconds,
            onDismiss = {
                viewingVoiceMid?.let { onVoiceFinished(it) } // deletion starts now: playback ended (or closed)
                viewingVoice = null
                viewingVoiceMid = null
            },
        )
    }

    // Owner decision 2026-11-10: the fixed "los mensajes se borran..." notice repeated on every
    // single conversation screen, permanently, was clutter -- it now only shows once, briefly, on
    // the home screen when the app opens (see MainActivity). The "N mensajes abiertos y borrados"
    // counter placeholders were judged useless noise too, so Gone/Expired items are filtered out
    // of the list entirely below; PeerWiped (an actual event, not a running count) still shows.
    val itemsSinContador = items.filter { it !is ViewItem.Gone && it !is ViewItem.Expired }

    val anyConfirm = confirmingDelete || confirmingRemove || confirmingBlock
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(modifier = Modifier.fillMaxWidth().padding(8.dp), horizontalArrangement = Arrangement.End) {
            if (!anyConfirm) {
                androidx.compose.foundation.layout.Box {
                    TextButton(onClick = { menuOpen = true }) { Text(t(ChatKey.CHAT_MENU)) }
                    androidx.compose.material3.DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                        androidx.compose.material3.DropdownMenuItem(
                            text = { Text(t(ChatKey.DELETE_CHAT_BUTTON)) },
                            onClick = { menuOpen = false; confirmingDelete = true },
                        )
                        if (showContactActions) {
                            androidx.compose.material3.DropdownMenuItem(
                                text = { Text(t(ChatKey.REMOVE_CONTACT_BUTTON)) },
                                onClick = { menuOpen = false; confirmingRemove = true },
                            )
                            androidx.compose.material3.DropdownMenuItem(
                                text = { Text(t(ChatKey.BLOCK_BUTTON)) },
                                onClick = { menuOpen = false; confirmingBlock = true },
                            )
                        }
                    }
                }
            }
        }
        // Owner-reported 2026-11-29 (2-phone test): with the prompt and both buttons on ONE row, the
        // long prompt got a sliver of width and wrapped one syllable per line. Now the prompt has its
        // own full-width line and the buttons sit on a row below it, like a normal confirm dialog.
        if (confirmingDelete) {
            Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                Text(t(ChatKey.DELETE_CHAT_CONFIRM_PROMPT), modifier = Modifier.fillMaxWidth())
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = { confirmingDelete = false }) { Text(t(ChatKey.DELETE_CHAT_CONFIRM_NO)) }
                    TextButton(onClick = { confirmingDelete = false; onDeleteChat() }) { Text(t(ChatKey.DELETE_CHAT_CONFIRM_YES)) }
                }
            }
        }
        if (confirmingRemove) {
            Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                Text(t(ChatKey.REMOVE_CONTACT_CONFIRM_PROMPT), modifier = Modifier.fillMaxWidth())
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = { confirmingRemove = false }) { Text(t(ChatKey.DELETE_CHAT_CONFIRM_NO)) }
                    TextButton(onClick = { confirmingRemove = false; onRemoveContact() }) { Text(t(ChatKey.REMOVE_CONTACT_CONFIRM_YES)) }
                }
            }
        }
        if (confirmingBlock) {
            Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                Text(t(ChatKey.BLOCK_CONFIRM_PROMPT), modifier = Modifier.fillMaxWidth())
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = { confirmingBlock = false }) { Text(t(ChatKey.DELETE_CHAT_CONFIRM_NO)) }
                    TextButton(onClick = { confirmingBlock = false; onBlock() }) { Text(t(ChatKey.BLOCK_CONFIRM_YES)) }
                }
            }
        }

        LazyColumn(modifier = Modifier.fillMaxWidth().weight(1f)) {
            items(itemsSinContador) { item ->
                Row(modifier = Modifier.fillMaxWidth().padding(8.dp)) {
                    // See rowKind's doc comment (Labels.kt): the photo/voice checks must come
                    // before the generic "unopened message" one, or a voice note gets opened as
                    // text and never plays.
                    val msg = item as? ViewItem.Msg
                    Column {
                    val senderUuid = msg?.sender
                    if (senderUuid != null && msg.dir == Dir.IN && resolveSender != null) {
                        Text(
                            resolveSender(senderUuid),
                            style = androidx.compose.material3.MaterialTheme.typography.labelSmall,
                            color = androidx.compose.material3.MaterialTheme.colorScheme.primary,
                        )
                    }
                    when (rowKind(item, msg != null && isImage(msg.mid), msg != null && isVoice(msg.mid))) {
                        RowKind.PLACEHOLDER -> Text(placeholderLabel(item, lang) ?: "")
                        RowKind.IMAGE_UNOPENED ->
                            Text(
                                tapToOpenImageLabel(lang),
                                modifier = Modifier.clickable { onOpenImage(msg!!.mid)?.let { viewingImage = it } },
                            )
                        // Owner decision 2026-11-09: an already-opened/sent photo is NEVER shown
                        // again here, even though `item.text` holds the real bytes at this point
                        // (same as text) -- that label-not-bytes rule is what `imageOpenedLabel`
                        // exists to enforce (see Labels.kt), so re-viewing is structurally
                        // impossible from this screen, not just something the UI happens not to do.
                        RowKind.IMAGE_DONE -> Text(imageOpenedLabel(msg!!.status, lang))
                        RowKind.VOICE_UNOPENED ->
                            Text(
                                tapToOpenVoiceLabel(lang),
                                modifier = Modifier.clickable {
                                    onOpenVoice(msg!!.mid)?.let { viewingVoice = it; viewingVoiceMid = msg.mid }
                                },
                            )
                        // Same "label, never the bytes" rule as IMAGE_DONE above.
                        RowKind.VOICE_DONE -> Text(voiceOpenedLabel(msg!!.status, lang))
                        RowKind.TEXT_UNOPENED ->
                            Text(tapToOpenLabel(lang), modifier = Modifier.clickable { onOpenMessage(msg!!.mid) })
                        RowKind.TEXT -> {
                            val m = msg!!
                            Column(modifier = Modifier.clickable(enabled = m.dir == Dir.IN) { onSetQuote(m.mid) }) {
                                m.quote?.let { q -> Text(String(q, Charsets.UTF_8)) }
                                m.text?.let { b -> Text(String(b, Charsets.UTF_8)) }
                            }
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

        if (isRecordingVoice) {
            Row(modifier = Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("🎙️ " + t(ChatKey.RECORDING_LABEL) + " ${recordingSecondsLeft}s", modifier = Modifier.weight(1f))
                TextButton(onClick = onCancelRecordingVoice) { Text(t(ChatKey.CANCEL_RECORD_BUTTON)) }
                Button(onClick = onStopRecordingVoice) { Text(t(ChatKey.STOP_RECORD_BUTTON)) }
            }
        } else {
            // Real bug found 2026-11-10 (reported: three icon buttons crammed in front of the
            // text field left "no hay como escribir" on a real phone -- the row simply didn't
            // fit). WhatsApp's own layout is the fix, not just smaller icons: ONE attach button
            // (a small menu, not two separate buttons) + the text field + ONE button that morphs
            // between mic and send depending on whether there's a draft, instead of three
            // always-visible icons competing with the field for width.
            var showAttachMenu by remember { mutableStateOf(false) }
            Row(modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp), verticalAlignment = Alignment.Bottom) {
                if (allowMedia) {
                    Box {
                        IconButton(onClick = { showAttachMenu = true }) { Icon(Icons.Filled.Add, contentDescription = null) }
                        DropdownMenu(expanded = showAttachMenu, onDismissRequest = { showAttachMenu = false }) {
                            DropdownMenuItem(
                                text = { Text(t(ChatKey.TAKE_PHOTO_BUTTON)) },
                                leadingIcon = { Icon(painterResource(R.drawable.ic_camera), contentDescription = null) },
                                onClick = { showAttachMenu = false; onTakePhoto() },
                            )
                            DropdownMenuItem(
                                text = { Text(t(ChatKey.PICK_PHOTO_BUTTON)) },
                                leadingIcon = { Icon(painterResource(R.drawable.ic_photo), contentDescription = null) },
                                onClick = { showAttachMenu = false; onPickImage() },
                            )
                        }
                    }
                }
                OutlinedTextField(
                    value = draft,
                    onValueChange = onDraftChange,
                    placeholder = { Text(t(ChatKey.MESSAGE_HINT)) },
                    shape = RoundedCornerShape(24.dp),
                    maxLines = 4,
                    modifier = Modifier.weight(1f).padding(horizontal = 4.dp),
                )
                // Without media (a group, for now), the trailing button is always Send; onSend
                // itself ignores a blank draft, so there is no mic path to misroute.
                if (allowMedia && draft.isBlank()) {
                    IconButton(onClick = onStartRecordingVoice) { Icon(painterResource(R.drawable.ic_mic), contentDescription = null) }
                } else {
                    IconButton(onClick = onSend) { Icon(Icons.AutoMirrored.Filled.Send, contentDescription = null) }
                }
            }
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

/**
 * Listen-once voice note (owner decision 2026-11-09; deletion model changed 2026-11-23). [bytes]
 * were handed over by `Disappear.openVoice()`, which -- unlike text/photos -- does NOT start the
 * read-TTL countdown. The note is deleted when it finishes playing: this dialog plays it once and,
 * the moment playback ends (or an error, or the user dismisses it), calls [onDismiss], and the
 * caller deletes the note then. So a note can be as long as [maxSeconds] without being cut off.
 * [maxSeconds] is only a backstop: if playback never reports completion, the dialog still closes a
 * few seconds past the longest possible note, so a note can never get stuck on screen forever.
 *
 * Real bug found 2026-11-09: the first version played straight from a `MediaDataSource` wrapping
 * the in-memory bytes -- reported on a real device as "arrives but never plays", confirmed to be
 * `MediaPlayer` failing silently on that path (no `OnErrorListener` was even attached, so nothing
 * surfaced). `MediaPlayer.setDataSource(String)` from a real file is the well-supported path, so
 * this writes the plaintext to one temp file in the app's private cache dir and deletes it the
 * moment playback ends (or this dialog is dismissed/disposed) -- same lifetime as `VoiceRecorder`
 * already gives the file it records, just mirrored for playback.
 */
@Composable
private fun VoiceViewerDialog(bytes: ByteArray, maxSeconds: Int, onDismiss: () -> Unit) {
    var elapsed by remember { mutableStateOf(0) }
    val context = LocalContext.current
    val player = remember { MediaPlayer() }
    val tempFile = remember { File.createTempFile("voice-play-", ".m4a", context.cacheDir) }

    DisposableEffect(bytes) {
        tempFile.writeBytes(bytes)
        player.setDataSource(tempFile.absolutePath)
        player.setOnCompletionListener { onDismiss() }
        player.setOnPreparedListener { it.start() }
        player.setOnErrorListener { _, _, _ -> onDismiss(); true }
        player.prepareAsync()
        onDispose {
            try {
                player.stop()
            } catch (_: Exception) {
            }
            player.release()
            tempFile.delete()
        }
    }
    // Count elapsed seconds for the on-screen "playing" indicator, and act as a backstop: a few
    // seconds past the longest possible note, close anyway in case onCompletion never fired.
    LaunchedEffect(Unit) {
        while (elapsed < maxSeconds + 5) {
            delay(1000)
            elapsed++
        }
        onDismiss()
    }
    Dialog(onDismissRequest = onDismiss) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text("🔊")
                Text("$elapsed s", modifier = Modifier.padding(16.dp))
            }
        }
    }
}
