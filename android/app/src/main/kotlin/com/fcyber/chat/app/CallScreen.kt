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

            // In-call controls (speaker / mute) once the call is up or being set up.
            if (activeCall) {
                Row(horizontalArrangement = Arrangement.spacedBy(40.dp)) {
                    CallRoundButton(
                        emoji = if (speaker) "🔊" else "🔈",
                        label = if (es) "Altavoz" else "Speaker",
                        active = speaker,
                        onClick = onToggleSpeaker,
                    )
                    CallRoundButton(
                        emoji = if (muted) "🔇" else "🎤",
                        label = if (muted) (if (es) "Activar" else "Unmute") else (if (es) "Silenciar" else "Mute"),
                        active = muted,
                        onClick = onToggleMute,
                    )
                }
                Spacer(Modifier.height(28.dp))
            }

            // Answer / hang-up row.
            Row(horizontalArrangement = Arrangement.spacedBy(56.dp)) {
                if (state == CallState.INCOMING) {
                    CallRoundButton(
                        emoji = "📞",
                        label = if (es) "Aceptar" else "Accept",
                        circleColor = Color(0xFF2FA84F),
                        contentColor = Color.White,
                        onClick = onAccept,
                    )
                }
                CallRoundButton(
                    emoji = "📞",
                    label = when (state) {
                        CallState.INCOMING -> if (es) "Rechazar" else "Decline"
                        else -> if (es) "Colgar" else "Hang up"
                    },
                    circleColor = MaterialTheme.colorScheme.error,
                    contentColor = MaterialTheme.colorScheme.onError,
                    onClick = onHangup,
                )
            }
            Spacer(Modifier.height(48.dp))
        }
    }
}

/**
 * Video call (owner 2026-12-02): the other person full screen, yourself in a small box in the corner
 * (mirrored with the front camera), name + timer on top, and the controls over the video at the
 * bottom: camera on/off, flip camera, mute, speaker, hang up. Until their video arrives (or if their
 * camera is off) the first letter of their name shows instead.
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
    Box(modifier = Modifier.fillMaxSize().background(Color.Black)) {
        val remote = video.remote
        if (remote != null) {
            CallVideoView(remote, eglContext, modifier = Modifier.fillMaxSize())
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
        val local = video.local
        if (local != null && video.cameraOn) {
            CallVideoView(
                local, eglContext,
                modifier = Modifier.align(Alignment.TopEnd).padding(top = 48.dp, end = 16.dp).size(width = 108.dp, height = 152.dp).clip(androidx.compose.foundation.shape.RoundedCornerShape(12.dp)),
                mirror = video.front,
                overlay = true,
            )
        }
        Column(modifier = Modifier.align(Alignment.TopStart).padding(start = 20.dp, top = 48.dp)) {
            Text(peerName, style = MaterialTheme.typography.titleLarge, color = Color.White)
            Text(statusText, style = MaterialTheme.typography.bodyMedium, color = Color.White.copy(alpha = 0.85f))
        }
        Column(
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 40.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                CallRoundButton(
                    emoji = if (video.cameraOn) "🎥" else "🚫",
                    label = if (video.cameraOn) (if (es) "Cámara" else "Camera") else (if (es) "Encender" else "Turn on"),
                    active = !video.cameraOn,
                    onClick = onToggleCamera,
                    lightLabel = true,
                )
                CallRoundButton(emoji = "🔄", label = if (es) "Girar" else "Flip", onClick = onSwitchCamera, lightLabel = true)
                CallRoundButton(
                    emoji = if (muted) "🔇" else "🎤",
                    label = if (muted) (if (es) "Activar" else "Unmute") else (if (es) "Silenciar" else "Mute"),
                    active = muted, onClick = onToggleMute, lightLabel = true,
                )
                CallRoundButton(
                    emoji = if (speaker) "🔊" else "🔈", label = if (es) "Altavoz" else "Speaker",
                    active = speaker, onClick = onToggleSpeaker, lightLabel = true,
                )
            }
            Spacer(Modifier.height(24.dp))
            CallRoundButton(
                emoji = "📞", label = if (es) "Colgar" else "Hang up",
                circleColor = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError,
                onClick = onHangup, lightLabel = true,
            )
        }
    }
}

/**
 * One round control button with a label beneath it, matching the WhatsApp call layout. [active] gives
 * the toggle buttons (speaker/mute) a filled look when on; [circleColor]/[contentColor] override the
 * circle for the coloured Accept (green) and Hang-up (red) buttons. Uses emoji glyphs on purpose, so
 * the app never has to pull in material-icons-extended (~33 MB) just for a handful of call icons.
 */
@Composable
private fun CallRoundButton(
    emoji: String,
    label: String,
    onClick: () -> Unit,
    active: Boolean = false,
    circleColor: Color? = null,
    contentColor: Color? = null,
    /** White label, for buttons drawn over video. */
    lightLabel: Boolean = false,
) {
    val bg = circleColor
        ?: if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant
    val fg = contentColor
        ?: if (active) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            modifier = Modifier
                .size(68.dp)
                .clip(CircleShape)
                .background(bg)
                .clickable(onClick = onClick),
            contentAlignment = Alignment.Center,
        ) {
            Text(emoji, fontSize = 26.sp)
        }
        Text(
            label,
            style = MaterialTheme.typography.bodyMedium,
            color = if (lightLabel) Color.White else MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.padding(top = 8.dp),
        )
    }
}
