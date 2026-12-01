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
        CallState.INCOMING -> if (es) "Te está llamando" else "Incoming call"
        CallState.CONNECTING -> if (es) "Conectando..." else "Connecting..."
        CallState.CONNECTED -> "%02d:%02d".format(seconds / 60, seconds % 60)
        else -> ""
    }
    val activeCall = state == CallState.CONNECTED || state == CallState.CONNECTING || state == CallState.OUTGOING
    val avatarChar = peerName.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "📞"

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
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.padding(top = 8.dp),
        )
    }
}
