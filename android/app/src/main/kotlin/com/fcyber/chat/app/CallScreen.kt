package com.fcyber.chat.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

/**
 * Full-screen overlay for the live voice call (first version, owner 2026-11-23). It only shows while
 * a call exists ([CallState] not IDLE/ENDED). It is pure UI: the actual media + signalling live in
 * [CallManager]; this just reflects [state] and calls back for the four actions. A call reveals who
 * is talking (there is no ringing while the app is closed yet), so this stays simple and honest.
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

    Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text("📞", style = MaterialTheme.typography.displaySmall)
                Text(
                    peerName,
                    style = MaterialTheme.typography.headlineSmall,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(top = 16.dp),
                )
                Text(
                    statusText,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 8.dp),
                )

                // In-call controls (mute / speaker) once the call is up or being set up.
                if (state == CallState.CONNECTED || state == CallState.CONNECTING || state == CallState.OUTGOING) {
                    Row(
                        modifier = Modifier.padding(top = 32.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Button(onClick = onToggleMute) {
                            Text(if (muted) (if (es) "Activar mic" else "Unmute") else (if (es) "Silenciar" else "Mute"))
                        }
                        Button(onClick = onToggleSpeaker) {
                            Text(if (speaker) (if (es) "Altavoz: sí" else "Speaker: on") else (if (es) "Altavoz: no" else "Speaker: off"))
                        }
                    }
                }

                Row(
                    modifier = Modifier.padding(top = 32.dp),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    if (state == CallState.INCOMING) {
                        Button(
                            onClick = onAccept,
                            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary),
                        ) { Text(if (es) "Aceptar" else "Accept") }
                    }
                    Button(
                        onClick = onHangup,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.error,
                            contentColor = MaterialTheme.colorScheme.onError,
                        ),
                    ) {
                        Text(
                            when (state) {
                                CallState.INCOMING -> if (es) "Rechazar" else "Decline"
                                else -> if (es) "Colgar" else "Hang up"
                            },
                        )
                    }
                }
            }
        }
    }
}
