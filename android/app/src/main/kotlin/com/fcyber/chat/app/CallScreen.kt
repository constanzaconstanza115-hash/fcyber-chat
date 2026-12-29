package com.fcyber.chat.app

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.foundation.border
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

/**
 * Full-screen voice-call UI (owner 2026-11-23, re-laid-out WhatsApp-style 2026-11-30 from a real
 * WhatsApp call screenshot the owner approved). Structure, top to bottom: peer name + call status,
 * a big round avatar in the middle, then the controls near the bottom -- round icon buttons with a
 * label under each (Altavoz / Silenciar), and a round red Colgar button (green Aceptar + red Rechazar
 * while the call is still INCOMING). It is pure UI: media + signalling live in [CallManager]; this
 * reflects [state] and fires the four callbacks.
 */
@Composable
fun CallScreen(
    state: CallState,
    peerName: String,
    lang: String,
    muted: Boolean,
    speaker: Boolean,
    onAccept: () -> Unit,
    onHangup: () -> Unit,
    onToggleMute: () -> Unit,
    onToggleSpeaker: () -> Unit,
    /** Video side of the call (owner 2026-12-02); default = voice call, unchanged layout. */
    video: CallVideoUi = CallVideoUi(),
    eglContext: org.webrtc.EglBase.Context? = null,
    onToggleCamera: () -> Unit = {},
    onSwitchCamera: () -> Unit = {},
) {
    val es = lang == "es"
    // A seconds counter once connected, so the call shows it is live.
    var seconds by remember(state) { mutableStateOf(0) }
    LaunchedEffect(state) {
        if (state == CallState.CONNECTED) {
            while (true) { delay(1000); seconds++ }
        }
    }

    val statusText = when (state) {
        CallState.OUTGOING -> if (es) "Llamando..." else "Calling..."
        CallState.INCOMING -> if (video.video) (if (es) "Videollamada entrante" else "Incoming video call") else (if (es) "Te está llamando" else "Incoming call")
        CallState.CONNECTING -> if (es) "Conectando..." else "Connecting..."
        CallState.CONNECTED -> "%02d:%02d".format(seconds / 60, seconds % 60)
        else -> ""
    }
    val activeCall = state == CallState.CONNECTED || state == CallState.CONNECTING || state == CallState.OUTGOING
    val avatarChar = peerName.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "📞"

    if (video.video && eglContext != null && state != CallState.INCOMING) {
        VideoCallLayout(
            state = state, peerName = peerName, statusText = statusText, es = es, muted = muted, speaker = speaker,
            video = video, eglContext = eglContext, onHangup = onHangup, onToggleMute = onToggleMute,
            onToggleSpeaker = onToggleSpeaker, onToggleCamera = onToggleCamera, onSwitchCamera = onSwitchCamera,
        )
        return
    }

    Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
        Column(
            modifier = Modifier.fillMaxSize().padding(horizontal = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(Modifier.height(56.dp))
            Text(
                peerName,
                style = MaterialTheme.typography.headlineSmall,
                textAlign = TextAlign.Center,
            )
            Text(
                statusText,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 8.dp),
            )

            Spacer(Modifier.weight(1f))
            // Big round avatar in the middle, like WhatsApp (first letter of the name; no photos here).
            Box(
                modifier = Modifier
                    .size(132.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primaryContainer),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    avatarChar,
                    style = MaterialTheme.typography.displayMedium,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                )
            }
            Spacer(Modifier.weight(1f))

            // Owner 2026-12-02: the neon "dock" buttons (same as the video call), one capsule at the bottom.
            NeonDock {
                if (state == CallState.INCOMING) {
                    NeonCallButton(NeonIcons.Call, "📞", if (es) "Aceptar" else "Accept", accent = NEON_GREEN, onClick = onAccept)
                    NeonCallButton(NeonIcons.CallEnd, "📞", if (es) "Rechazar" else "Decline", accent = NEON_RED, hangup = true, onClick = onHangup)
                } else {
                    if (activeCall) {
                        NeonCallButton(
                            if (muted) NeonIcons.MicOff else NeonIcons.Mic, if (muted) "🔇" else "🎤",
                            if (muted) (if (es) "Activar" else "Unmute") else (if (es) "Silenciar" else "Mute"),
                            active = !muted, onClick = onToggleMute,
                        )
                        NeonCallButton(
                            if (speaker) NeonIcons.VolumeUp else NeonIcons.VolumeOff, if (speaker) "🔊" else "🔈",
                            if (es) "Altavoz" else "Speaker", active = speaker, onClick = onToggleSpeaker,
                        )
                    }
                    NeonCallButton(NeonIcons.CallEnd, "📞", if (es) "Colgar" else "Hang up", accent = NEON_RED, hangup = true, onClick = onHangup)
                }
            }
            Spacer(Modifier.height(48.dp))
        }
    }
}

/**
 * Video call (owner 2026-12-02): the other person full screen, yourself in a small box in the corner
 * (mirrored with the front camera). Owner asked the same day: ALL buttons in one row at the very
 * bottom (hang-up included, like WhatsApp), and once the call is connected they hide after 5 seconds;
 * a tap anywhere shows them again for another 5 seconds. Until their video arrives the first letter of
 * their name shows instead.
 */
@Composable
private fun VideoCallLayout(
    state: CallState,
    peerName: String,
    statusText: String,
    es: Boolean,
    muted: Boolean,
    speaker: Boolean,
    video: CallVideoUi,
    eglContext: org.webrtc.EglBase.Context,
    onHangup: () -> Unit,
    onToggleMute: () -> Unit,
    onToggleSpeaker: () -> Unit,
    onToggleCamera: () -> Unit,
    onSwitchCamera: () -> Unit,
) {
    var showControls by remember { mutableStateOf(true) }
    var touches by remember { mutableStateOf(0) }
    // Hide 5 s after the last touch, only once the call is connected (while ringing they stay).
    LaunchedEffect(showControls, touches, state) {
        if (showControls && state == CallState.CONNECTED) {
            delay(5_000)
            showControls = false
        }
    }
    fun touched(action: () -> Unit): () -> Unit = { touches++; action() }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .clickable(
                interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
                indication = null,
            ) { showControls = !showControls; touches++ },
    ) {
        val remote = video.remote
        val local = video.local?.takeIf { video.cameraOn }
        // Owner 2026-12-02: double-tap the small box to swap who is full screen (again to swap back),
        // and drag it anywhere. Without our own picture there is nothing to swap.
        var swapped by remember { mutableStateOf(false) }
        if (local == null) swapped = false
        val big = if (swapped) local else remote
        val small = if (swapped) remote else local
        androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxSize()) {
            val density = androidx.compose.ui.platform.LocalDensity.current
            val boxW = 104.dp; val boxH = 148.dp; val margin = 12.dp
            val maxX = with(density) { (maxWidth - boxW - margin).toPx() }
            val maxY = with(density) { (maxHeight - boxH - margin).toPx() }
            val minPx = with(density) { margin.toPx() }
            // Starts top-right, under the status bar area.
            var pos by remember { mutableStateOf(androidx.compose.ui.geometry.Offset(maxX, with(density) { 56.dp.toPx() })) }

            if (big != null) {
                CallVideoView(big, eglContext, modifier = Modifier.fillMaxSize(), mirror = swapped && video.front)
            } else {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Box(
                        modifier = Modifier.size(132.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primaryContainer),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(peerName.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "🎥", style = MaterialTheme.typography.displayMedium, color = MaterialTheme.colorScheme.onPrimaryContainer)
                    }
                }
            }
            if (small != null) {
                Box(
                    modifier = Modifier
                        .offset { androidx.compose.ui.unit.IntOffset(pos.x.toInt(), pos.y.toInt()) }
                        .size(width = boxW, height = boxH)
                        .clip(androidx.compose.foundation.shape.RoundedCornerShape(12.dp))
                        .pointerInput(Unit) {
                            detectDragGestures { change, drag ->
                                change.consume()
                                pos = androidx.compose.ui.geometry.Offset(
                                    (pos.x + drag.x).coerceIn(minPx, maxOf(minPx, maxX)),
                                    (pos.y + drag.y).coerceIn(minPx, maxOf(minPx, maxY)),
                                )
                            }
                        }
                        .pointerInput(Unit) {
                            detectTapGestures(onDoubleTap = { swapped = !swapped })
                        },
                ) {
                    CallVideoView(small, eglContext, modifier = Modifier.fillMaxSize(), mirror = !swapped && video.front)
                }
            }
        }
        androidx.compose.animation.AnimatedVisibility(
            visible = showControls,
            enter = androidx.compose.animation.fadeIn(),
            exit = androidx.compose.animation.fadeOut(),
            modifier = Modifier.align(Alignment.TopStart),
        ) {
            Column(modifier = Modifier.statusBarsPadding().padding(start = 16.dp, top = 12.dp)) {
                Text(peerName, style = MaterialTheme.typography.titleLarge, color = Color.White)
                Text(statusText, style = MaterialTheme.typography.bodyMedium, color = Color.White.copy(alpha = 0.85f))
            }
        }
        androidx.compose.animation.AnimatedVisibility(
            visible = showControls,
            enter = androidx.compose.animation.fadeIn(),
            exit = androidx.compose.animation.fadeOut(),
            modifier = Modifier.align(Alignment.BottomCenter),
        ) {
            NeonDock {
                NeonCallButton(
                    if (video.cameraOn) NeonIcons.Videocam else NeonIcons.VideocamOff, if (video.cameraOn) "🎥" else "🚫",
                    if (es) "Cámara" else "Camera", active = video.cameraOn, onClick = touched(onToggleCamera),
                )
                NeonCallButton(NeonIcons.Flip, "🔄", if (es) "Girar" else "Flip", onClick = touched(onSwitchCamera))
                NeonCallButton(
                    if (muted) NeonIcons.MicOff else NeonIcons.Mic, if (muted) "🔇" else "🎤",
                    if (muted) (if (es) "Activar" else "Unmute") else (if (es) "Silenciar" else "Mute"),
                    active = !muted, onClick = touched(onToggleMute),
                )
                NeonCallButton(
                    if (speaker) NeonIcons.VolumeUp else NeonIcons.VolumeOff, if (speaker) "🔊" else "🔈",
                    if (es) "Altavoz" else "Speaker", active = speaker, onClick = touched(onToggleSpeaker),
                )
                NeonCallButton(NeonIcons.CallEnd, "📞", if (es) "Colgar" else "Hang up", accent = NEON_RED, hangup = true, onClick = onHangup)
            }
        }
    }
}

private val NEON_CYAN = Color(0xFF00F0FF)
private val NEON_RED = Color(0xFFFF2A55)
private val NEON_GREEN = Color(0xFF2BFF88)

/**
 * Owner's design 2026-12-02: a dark glass capsule with a cyan neon edge and glow, holding the call
 * buttons in one row at the bottom (voice and video calls alike).
 */
@Composable
private fun NeonDock(content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit) {
    val shape = androidx.compose.foundation.shape.RoundedCornerShape(32.dp)
    Box(
        modifier = Modifier
            .navigationBarsPadding()
            .padding(horizontal = 14.dp, vertical = 20.dp)
            .fillMaxWidth()
            .shadow(20.dp, shape, ambientColor = NEON_CYAN, spotColor = NEON_CYAN)
            .clip(shape)
            .background(
                androidx.compose.ui.graphics.Brush.verticalGradient(
                    listOf(Color(0xFF132030).copy(alpha = 0.92f), Color(0xFF09101A).copy(alpha = 0.96f)),
                ),
            )
            .border(1.5.dp, NEON_CYAN.copy(alpha = 0.7f), shape)
            .padding(vertical = 14.dp, horizontal = 10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
            content = content,
        )
    }
}

/** One neon round button: icon in a ringed circle, label under it. [active] = lit; [hangup] = red. */
@Composable
private fun NeonCallButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector?,
    fallback: String,
    label: String,
    active: Boolean = true,
    hangup: Boolean = false,
    accent: Color = NEON_CYAN,
    onClick: () -> Unit,
) {
    val bg = when {
        hangup -> accent.copy(alpha = 0.25f)
        active -> accent.copy(alpha = 0.15f)
        else -> Color.White.copy(alpha = 0.08f)
    }
    val stroke = if (active || hangup) accent else Color.Gray.copy(alpha = 0.5f)
    val tint = if (hangup || accent != NEON_CYAN) accent else Color.White
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .clip(androidx.compose.foundation.shape.RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(4.dp),
    ) {
        Box(
            modifier = Modifier.size(48.dp).clip(CircleShape).background(bg).border(1.5.dp, stroke, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            if (icon != null) {
                androidx.compose.material3.Icon(icon, contentDescription = label, tint = tint, modifier = Modifier.size(22.dp))
            } else {
                Text(fallback, fontSize = 20.sp)
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(label, color = Color.White.copy(alpha = 0.9f), fontSize = 11.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Medium)
    }
}

/**
 * Group VOICE call screen (owner 2026-12-02), same modern neon dock as the 1:1 call: group name and
 * how many are in, then everyone connected or connecting (✓ once their audio flows), then the
 * capsule with Silenciar / Altavoz / Colgar -- or Aceptar / Rechazar while it is ringing.
 */
@Composable
fun GroupCallScreen(
    ui: GroupCallUi,
    groupName: String,
    nameOf: (String) -> String,
    muted: Boolean,
    speaker: Boolean,
    onAccept: () -> Unit,
    onDecline: () -> Unit,
    onHangup: () -> Unit,
    onToggleMute: () -> Unit,
    onToggleSpeaker: () -> Unit,
    es: Boolean = true,
) {
    var seconds by remember(ui.state) { mutableStateOf(0) }
    LaunchedEffect(ui.state) {
        if (ui.state == GroupCallUi.State.ACTIVE) while (true) { delay(1000); seconds++ }
    }
    Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
        Column(modifier = Modifier.fillMaxSize().padding(horizontal = 20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Spacer(Modifier.height(48.dp))
            Box(
                modifier = Modifier.size(96.dp).clip(androidx.compose.foundation.shape.RoundedCornerShape(28.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant)
                    .border(1.5.dp, NEON_CYAN.copy(alpha = 0.7f), androidx.compose.foundation.shape.RoundedCornerShape(28.dp)),
                contentAlignment = Alignment.Center,
            ) {
                Text(groupName.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "👥", style = MaterialTheme.typography.displaySmall, color = NEON_CYAN)
            }
            Text(groupName, style = MaterialTheme.typography.headlineSmall, modifier = Modifier.padding(top = 14.dp))
            Text(
                when (ui.state) {
                    GroupCallUi.State.RINGING -> (if (es) "Llamada grupal entrante" else "Incoming group call") + (ui.inviter?.let { " · " + nameOf(it) } ?: "")
                    else -> if (ui.participants.isEmpty()) (if (es) "Llamando al grupo..." else "Calling the group...") else (if (es) "%02d:%02d · %d en la llamada" else "%02d:%02d · %d on the call").format(seconds / 60, seconds % 60, ui.participants.size + 1)
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp),
            )
            Spacer(Modifier.height(20.dp))
            Column(modifier = Modifier.fillMaxWidth().weight(1f)) {
                for ((uuid, connected) in ui.participants) {
                    Row(modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier.size(40.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceVariant),
                            contentAlignment = Alignment.Center,
                        ) { Text(nameOf(uuid).trim().firstOrNull()?.uppercaseChar()?.toString() ?: "?", color = NEON_CYAN) }
                        Text(nameOf(uuid), style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(start = 12.dp).weight(1f))
                        Text(
                            if (connected) "✓" else if (es) "conectando…" else "connecting…",
                            color = if (connected) NEON_CYAN else MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.labelMedium,
                        )
                    }
                }
            }
            NeonDock {
                if (ui.state == GroupCallUi.State.RINGING) {
                    NeonCallButton(NeonIcons.Call, "📞", if (es) "Aceptar" else "Accept", accent = NEON_GREEN, onClick = onAccept)
                    NeonCallButton(NeonIcons.CallEnd, "📞", if (es) "Rechazar" else "Decline", accent = NEON_RED, hangup = true, onClick = onDecline)
                } else {
                    NeonCallButton(if (muted) NeonIcons.MicOff else NeonIcons.Mic, if (muted) "🔇" else "🎤", if (muted) (if (es) "Activar" else "Unmute") else (if (es) "Silenciar" else "Mute"), active = !muted, onClick = onToggleMute)
                    NeonCallButton(if (speaker) NeonIcons.VolumeUp else NeonIcons.VolumeOff, if (speaker) "🔊" else "🔈", if (es) "Altavoz" else "Speaker", active = speaker, onClick = onToggleSpeaker)
                    NeonCallButton(NeonIcons.CallEnd, "📞", if (es) "Colgar" else "Hang up", accent = NEON_RED, hangup = true, onClick = onHangup)
                }
            }
        }
    }
}
