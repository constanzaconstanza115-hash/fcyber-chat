package com.fcyber.chat.feature.chat

import android.graphics.BitmapFactory
import android.media.MediaPlayer
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.aspectRatio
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
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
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
    // ---- owner 2026-12-02: documents, videos, reactions, security-key warning ----
    isFile: (mid: String) -> Boolean = { false },
    isVideo: (mid: String) -> Boolean = { false },
    /** Opens a document/video once (bytes in memory); [onMediaFinished] deletes it when its viewer closes. */
    onOpenMedia: (mid: String) -> ByteArray? = { null },
    onMediaFinished: (mid: String) -> Unit = {},
    onPickFile: () -> Unit = {},
    onRecordVideo: () -> Unit = {},
    onPickVideo: () -> Unit = {},
    /** Opens a received document in another app / saves it where the user chooses (`:app` owns the Intents). */
    onOpenFileWith: (name: String, mime: String, bytes: ByteArray) -> Unit = { _, _, _ -> },
    onSaveFile: (name: String, mime: String, bytes: ByteArray) -> Unit = { _, _, _ -> },
    onReact: (mid: String, emoji: String) -> Unit = { _, _ -> },
    /** Non-null = this contact's security key changed: show the warning with these two choices. */
    keyChangedName: String? = null,
    onAcceptNewKey: () -> Unit = {},
    onBlockKeyChange: () -> Unit = {},
    /** Non-null = this contact moved to a new phone with a signed, verified transfer (owner 2026-12-28). */
    movedNoticeName: String? = null,
    onDismissMovedNotice: () -> Unit = {},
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

    // Owner 2026-12-02: an opened document / video, kept only while its viewer is open.
    var viewingFile by remember { mutableStateOf<Pair<String, ByteArray>?>(null) }
    var viewingVideo by remember { mutableStateOf<Pair<String, ByteArray>?>(null) }
    var reactingTo by remember { mutableStateOf<String?>(null) }
    viewingFile?.let { (mid, body) ->
        FileViewerDialog(
            lang = lang,
            body = body,
            onOpenWith = onOpenFileWith,
            onSave = onSaveFile,
            onDismiss = { onMediaFinished(mid); viewingFile = null },
        )
    }
    viewingVideo?.let { (mid, bytes) ->
        VideoViewerDialog(bytes = bytes, onDismiss = { onMediaFinished(mid); viewingVideo = null })
    }
    reactingTo?.let { mid ->
        ReactionPickerDialog(onPick = { emoji -> onReact(mid, emoji); reactingTo = null }, onDismiss = { reactingTo = null })
    }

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

        movedNoticeName?.let { name ->
            androidx.compose.material3.Surface(
                color = androidx.compose.material3.MaterialTheme.colorScheme.secondaryContainer,
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
            ) {
                Column(modifier = Modifier.padding(12.dp)) {
                    Text(
                        "📱 " + (if (lang == "es") "$name se cambió de teléfono" else "$name changed phones"),
                        style = androidx.compose.material3.MaterialTheme.typography.titleSmall,
                    )
                    Text(
                        if (lang == "es") "Lo confirmó su teléfono anterior con su firma de seguridad, así que puedes seguir escribiendo aquí. Los mensajes que no había abierto en el teléfono anterior no pasaron."
                        else "Their previous phone confirmed it with its security signature, so you can keep writing here. Messages they had not opened on the previous phone did not move.",
                        style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        TextButton(onClick = onDismissMovedNotice) { Text(if (lang == "es") "Entendido" else "Got it") }
                    }
                }
            }
        }
        // Owner 2026-12-02: never accept a changed security key silently -- the owner decides.
        keyChangedName?.let { name ->
            androidx.compose.material3.Surface(
                color = androidx.compose.material3.MaterialTheme.colorScheme.errorContainer,
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
            ) {
                Column(modifier = Modifier.padding(12.dp)) {
                    Text(
                        "⚠️ " + (if (lang == "es") "Cambió la llave de seguridad de $name" else "$name's security key changed"),
                        style = androidx.compose.material3.MaterialTheme.typography.titleSmall,
                        color = androidx.compose.material3.MaterialTheme.colorScheme.onErrorContainer,
                    )
                    Text(
                        if (lang == "es") "Puede ser que reinstaló la app o cambió de teléfono, o que alguien se hace pasar por esa persona. Para aceptarla, escanea su QR en persona o abre el link que te mande por otro medio. Hasta entonces sus mensajes nuevos no llegan."
                        else "They may have reinstalled the app or changed phones, or someone may be posing as them. To accept it, scan their QR in person or open the link they send you another way. Until then their new messages are not received.",
                        style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
                        color = androidx.compose.material3.MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        TextButton(onClick = onBlockKeyChange) { Text(if (lang == "es") "Bloquear" else "Block") }
                        Button(onClick = onAcceptNewKey) { Text(if (lang == "es") "Escanear su QR" else "Scan their QR") }
                    }
                }
            }
        }

        LazyColumn(modifier = Modifier.fillMaxWidth().weight(1f), contentPadding = androidx.compose.foundation.layout.PaddingValues(vertical = 6.dp)) {
            items(itemsSinContador) { item ->
                val msg = item as? ViewItem.Msg
                if (msg == null) {
                    // Placeholder (e.g. "the other person deleted the chat"): a small centred pill.
                    Box(modifier = Modifier.fillMaxWidth().padding(6.dp), contentAlignment = Alignment.Center) {
                        androidx.compose.material3.Surface(
                            color = androidx.compose.material3.MaterialTheme.colorScheme.surfaceVariant,
                            shape = RoundedCornerShape(12.dp),
                        ) {
                            Text(
                                placeholderLabel(item, lang) ?: "",
                                style = androidx.compose.material3.MaterialTheme.typography.labelMedium,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                            )
                        }
                    }
                    return@items
                }
                val out = msg.dir == Dir.OUT
                val unopened = isUnopenedIncoming(msg)
                val kindFile = isFile(msg.mid)
                val kindVideo = isVideo(msg.mid)
                // Modern bubbles (owner 2026-12-02): ours on the right in the accent tint, theirs on the left.
                Column(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 3.dp),
                    horizontalAlignment = if (out) Alignment.End else Alignment.Start,
                ) {
                    val senderUuid = msg.sender
                    if (senderUuid != null && !out && resolveSender != null) {
                        Text(
                            resolveSender(senderUuid),
                            style = androidx.compose.material3.MaterialTheme.typography.labelSmall,
                            color = androidx.compose.material3.MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(start = 12.dp, bottom = 2.dp),
                        )
                    }
                    val bubbleShape = if (out) RoundedCornerShape(18.dp, 18.dp, 4.dp, 18.dp) else RoundedCornerShape(18.dp, 18.dp, 18.dp, 4.dp)
                    val bubbleColor = if (out) androidx.compose.material3.MaterialTheme.colorScheme.primary.copy(alpha = 0.22f)
                    else androidx.compose.material3.MaterialTheme.colorScheme.surfaceVariant
                    androidx.compose.material3.Surface(
                        color = bubbleColor,
                        shape = bubbleShape,
                        modifier = Modifier
                            .widthIn(max = 300.dp)
                            .combinedClickable(
                                onClick = {
                                    when {
                                        kindFile && unopened -> onOpenMedia(msg.mid)?.let { viewingFile = msg.mid to it }
                                        kindVideo && unopened -> onOpenMedia(msg.mid)?.let { viewingVideo = msg.mid to it }
                                        isImage(msg.mid) && unopened -> onOpenImage(msg.mid)?.let { viewingImage = it }
                                        isVoice(msg.mid) && unopened -> onOpenVoice(msg.mid)?.let { viewingVoice = it; viewingVoiceMid = msg.mid }
                                        unopened -> onOpenMessage(msg.mid)
                                        !out && !kindFile && !kindVideo && !isImage(msg.mid) && !isVoice(msg.mid) -> onSetQuote(msg.mid)
                                    }
                                },
                                onLongClick = { if (!unopened) reactingTo = msg.mid },
                            ),
                    ) {
                        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                            when {
                                kindFile -> Text(
                                    "📄 " + when {
                                        unopened -> if (lang == "es") "Documento · toca para abrir" else "Document · tap to open"
                                        out -> if (lang == "es") "Documento enviado" else "Document sent"
                                        else -> if (lang == "es") "Documento abierto" else "Document opened"
                                    },
                                )
                                kindVideo -> Text(
                                    "🎬 " + when {
                                        unopened -> if (lang == "es") "Video · toca para ver" else "Video · tap to watch"
                                        out -> if (lang == "es") "Video enviado" else "Video sent"
                                        else -> if (lang == "es") "Video visto" else "Video watched"
                                    },
                                )
                                else -> when (rowKind(item, isImage(msg.mid), isVoice(msg.mid))) {
                                    RowKind.PLACEHOLDER -> Text(placeholderLabel(item, lang) ?: "")
                                    RowKind.IMAGE_UNOPENED -> Text("📷 " + tapToOpenImageLabel(lang))
                                    RowKind.IMAGE_DONE -> Text("📷 " + imageOpenedLabel(msg.status, lang))
                                    RowKind.VOICE_UNOPENED -> Text("🎤 " + tapToOpenVoiceLabel(lang))
                                    RowKind.VOICE_DONE -> Text("🎤 " + voiceOpenedLabel(msg.status, lang))
                                    RowKind.TEXT_UNOPENED -> Text("✉️ " + tapToOpenLabel(lang))
                                    RowKind.TEXT -> {
                                        msg.quote?.let { q ->
                                            androidx.compose.material3.Surface(
                                                color = androidx.compose.material3.MaterialTheme.colorScheme.surface.copy(alpha = 0.5f),
                                                shape = RoundedCornerShape(10.dp),
                                                modifier = Modifier.padding(bottom = 4.dp),
                                            ) {
                                                Text(
                                                    String(q, Charsets.UTF_8),
                                                    style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
                                                    maxLines = 3,
                                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                                )
                                            }
                                        }
                                        msg.text?.let { b -> Text(String(b, Charsets.UTF_8)) }
                                    }
                                }
                            }
                            if (out) {
                                // Owner 2026-12-03: 🕓 not arrived yet, ✓ arrived on their phone, ✓✓ (accent) they opened it.
                                Text(
                                    when { msg.seen -> "✓✓"; msg.delivered -> "✓"; else -> "🕓" },
                                    style = androidx.compose.material3.MaterialTheme.typography.labelSmall,
                                    color = if (msg.seen) androidx.compose.material3.MaterialTheme.colorScheme.primary
                                    else androidx.compose.material3.MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.align(Alignment.End),
                                )
                            }
                        }
                    }
                    if (msg.reactions.isNotEmpty()) {
                        androidx.compose.material3.Surface(
                            color = androidx.compose.material3.MaterialTheme.colorScheme.surfaceVariant,
                            shape = RoundedCornerShape(12.dp),
                            border = androidx.compose.foundation.BorderStroke(1.dp, androidx.compose.material3.MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)),
                            modifier = Modifier.padding(top = 2.dp, start = 8.dp, end = 8.dp),
                        ) {
                            Text(msg.reactions.joinToString(" "), modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp))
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
                            DropdownMenuItem(
                                text = { Text(if (lang == "es") "Documento" else "Document") },
                                leadingIcon = { Text("📄") },
                                onClick = { showAttachMenu = false; onPickFile() },
                            )
                            DropdownMenuItem(
                                text = { Text(if (lang == "es") "Grabar video" else "Record video") },
                                leadingIcon = { Text("🎬") },
                                onClick = { showAttachMenu = false; onRecordVideo() },
                            )
                            DropdownMenuItem(
                                text = { Text(if (lang == "es") "Elegir video" else "Choose video") },
                                leadingIcon = { Text("🎞️") },
                                onClick = { showAttachMenu = false; onPickVideo() },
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
            val bitmap = remember(bytes) { decodeReceivedImage(bytes) }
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

/** Longest side a received photo is decoded at (a phone screen needs no more). */
private const val MAX_RECEIVED_IMAGE_SIDE = 2048

/**
 * Audit 2026-12-26 (2nd round): a received photo is attacker-controlled. Decoded at full size, a
 * < 900 KB single-colour PNG of 30000 x 30000 px asks for ~3.6 GB and the app dies with an
 * OutOfMemoryError (or "Canvas: trying to draw too large bitmap"), so any contact or group member
 * could crash it. Read the dimensions first, subsample to at most [MAX_RECEIVED_IMAGE_SIDE], and
 * treat any decoding failure, OOM included, as "no image".
 */
internal fun decodeReceivedImage(bytes: ByteArray): android.graphics.Bitmap? = try {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    val w = bounds.outWidth
    val h = bounds.outHeight
    if (w <= 0 || h <= 0) {
        null
    } else {
        var sample = 1
        while (w / sample > MAX_RECEIVED_IMAGE_SIDE || h / sample > MAX_RECEIVED_IMAGE_SIDE) sample *= 2
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
    }
} catch (_: Throwable) {
    null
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

/** Owner 2026-12-02: long-press a message to react. One reaction per person; tapping the same again removes it (sent as ""). */
@Composable
private fun ReactionPickerDialog(onPick: (String) -> Unit, onDismiss: () -> Unit) {
    Dialog(onDismissRequest = onDismiss) {
        androidx.compose.material3.Surface(
            shape = RoundedCornerShape(28.dp),
            color = androidx.compose.material3.MaterialTheme.colorScheme.surfaceVariant,
            border = androidx.compose.foundation.BorderStroke(1.5.dp, androidx.compose.material3.MaterialTheme.colorScheme.primary.copy(alpha = 0.7f)),
        ) {
            Row(modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                for (e in listOf("👍", "❤️", "😂", "😮", "😢", "🙏")) {
                    Text(e, fontSize = androidx.compose.ui.unit.TextUnit(28f, androidx.compose.ui.unit.TextUnitType.Sp), modifier = Modifier.clickable { onPick(e) }.padding(6.dp))
                }
                Text("✖", modifier = Modifier.clickable { onPick("") }.padding(10.dp))
            }
        }
    }
}

/**
 * Owner 2026-12-02: an opened document. Its bytes exist only while this is open; "Listo" (or closing)
 * deletes it. Opening it in another app or saving it is the user's explicit choice -- from then on
 * that copy is outside this app's control.
 */
@Composable
private fun FileViewerDialog(
    lang: String,
    body: ByteArray,
    onOpenWith: (String, String, ByteArray) -> Unit,
    onSave: (String, String, ByteArray) -> Unit,
    onDismiss: () -> Unit,
) {
    val f = remember(body) { com.fcyber.chat.core.wire.FileWire.decode(body) }
    Dialog(onDismissRequest = onDismiss) {
        androidx.compose.material3.Surface(shape = RoundedCornerShape(24.dp), color = androidx.compose.material3.MaterialTheme.colorScheme.surface) {
            Column(modifier = Modifier.padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                if (f == null) {
                    Text(if (lang == "es") "No se pudo leer el documento" else "The document could not be read")
                } else {
                    val name = com.fcyber.chat.core.wire.FileWire.safeName(f.name)
                    Text("📄", fontSize = androidx.compose.ui.unit.TextUnit(40f, androidx.compose.ui.unit.TextUnitType.Sp))
                    Text(name, style = androidx.compose.material3.MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 8.dp))
                    Text("%.1f KB".format(f.bytes.size / 1024.0), style = androidx.compose.material3.MaterialTheme.typography.bodySmall)
                    Text(
                        if (lang == "es") "Se borra de FCyber cuando cierres esto. Si lo guardas o lo abres con otra app, esa copia queda en tu teléfono." else "It is deleted from FCyber when you close this. If you save it or open it with another app, that copy stays on your phone.",
                        style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(vertical = 10.dp),
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { onOpenWith(name, f.mime, f.bytes) }) { Text(if (lang == "es") "Abrir" else "Open") }
                        Button(onClick = { onSave(name, f.mime, f.bytes) }) { Text(if (lang == "es") "Guardar" else "Save") }
                    }
                }
                TextButton(onClick = onDismiss, modifier = Modifier.padding(top = 6.dp)) { Text(if (lang == "es") "Listo" else "Done") }
            }
        }
    }
}

/**
 * Owner 2026-12-02: watch-once video. Same file handling as the voice note (a private cache file,
 * deleted when the viewer closes); drawn on a TextureView so it shows inside the dialog.
 */
@Composable
private fun VideoViewerDialog(bytes: ByteArray, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val tempFile = remember { File.createTempFile("video-play-", ".mp4", context.cacheDir).also { it.writeBytes(bytes) } }
    val player = remember { MediaPlayer() }
    // The clip's own shape (portrait or landscape), known once the player reads it.
    var ratio by remember { mutableStateOf(9f / 16f) }
    DisposableEffect(Unit) {
        player.setOnVideoSizeChangedListener { _, w, h -> if (w > 0 && h > 0) ratio = w.toFloat() / h }
        onDispose {
            try { player.stop() } catch (_: Exception) {}
            player.release()
            tempFile.delete()
        }
    }
    Dialog(onDismissRequest = onDismiss, properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)) {
        Box(
            modifier = Modifier.fillMaxSize().clickable(onClick = onDismiss),
            contentAlignment = Alignment.Center,
        ) {
            androidx.compose.ui.viewinterop.AndroidView(
                modifier = Modifier.fillMaxWidth().aspectRatio(ratio, matchHeightConstraintsFirst = true),
                factory = { ctx ->
                    android.view.TextureView(ctx).apply {
                        surfaceTextureListener = object : android.view.TextureView.SurfaceTextureListener {
                            override fun onSurfaceTextureAvailable(st: android.graphics.SurfaceTexture, w: Int, h: Int) {
                                try {
                                    player.setSurface(android.view.Surface(st))
                                    player.setDataSource(tempFile.absolutePath)
                                    player.setOnCompletionListener { onDismiss() }
                                    player.setOnErrorListener { _, _, _ -> onDismiss(); true }
                                    player.setOnPreparedListener { it.start() }
                                    player.prepareAsync()
                                } catch (_: Exception) {
                                    onDismiss()
                                }
                            }
                            override fun onSurfaceTextureSizeChanged(st: android.graphics.SurfaceTexture, w: Int, h: Int) {}
                            override fun onSurfaceTextureDestroyed(st: android.graphics.SurfaceTexture): Boolean = true
                            override fun onSurfaceTextureUpdated(st: android.graphics.SurfaceTexture) {}
                        }
                    }
                },
            )
        }
    }
}

