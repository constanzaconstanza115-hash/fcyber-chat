package com.fcyber.chat.app

import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier

/**
 * Dedicated full-screen call screen (owner 2026-11-30). Answering a call with the phone LOCKED still
 * demanded an unlock when the call UI lived inside MainActivity, because MainActivity must stay
 * hidden behind the keyguard the rest of the time (it holds the chats) -- so it can't also be allowed
 * to show over the lock screen. This Activity ALWAYS shows over the lock screen (manifest
 * showWhenLocked/turnScreenOn + the window flags below) and shows ONLY the call, so the chat is never
 * exposed on the lock screen and the call can be answered without unlocking -- the same split
 * WhatsApp uses. It drives the one CallManager owned by [ChatForegroundService] and observes its
 * [ChatForegroundService.callUi] state flow; it closes itself when the call ends.
 */
class CallActivity : ComponentActivity() {
    // 2026-12-17: answering from the call screen / notification never asked for the microphone, so on a
    // fresh install the call connected with no audio from our side. Mic is required; camera optional.
    private val answerPerms = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions(),
    ) { _ ->
        if (has(android.Manifest.permission.RECORD_AUDIO)) ChatForegroundService.currentCallManager?.accept()
        else android.widget.Toast.makeText(this, AppLang.t(this, "Se necesita permiso del micrófono para contestar", "Answering needs microphone permission"), android.widget.Toast.LENGTH_LONG).show()
    }

    private fun has(p: String) = androidx.core.content.ContextCompat.checkSelfPermission(this, p) ==
        android.content.pm.PackageManager.PERMISSION_GRANTED

    private fun acceptWithPermission() {
        val cm = ChatForegroundService.currentCallManager ?: return
        val need = buildList {
            if (!has(android.Manifest.permission.RECORD_AUDIO)) add(android.Manifest.permission.RECORD_AUDIO)
            if (cm.incomingIsVideo && !has(android.Manifest.permission.CAMERA)) add(android.Manifest.permission.CAMERA)
        }
        if (need.isEmpty()) cm.accept() else answerPerms.launch(need.toTypedArray())
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        }
        @Suppress("DEPRECATION")
        window.addFlags(
            WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON or
                WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or
                // Audit 2026-12-17: like MainActivity, no screenshots / screen recording of the call
                // screen (a video call showed the other person's face to any capture).
                WindowManager.LayoutParams.FLAG_SECURE,
        )
        // Audit 14 (2026-12-28): no other app's overlay over the call screen (answer/decline can't be steered).
        window.setHideOverlayWindows(true)
        val answerOnOpen = intent?.action == CallActionReceiver.ACTION_ANSWER

        setContent {
            val ui by ChatForegroundService.callUi.collectAsState()
            var muted by remember { mutableStateOf(false) }
            var speaker by remember { mutableStateOf(ChatForegroundService.currentCallManager?.video?.value?.video == true) }
            var peerName by remember { mutableStateOf("") }
            // Don't close on the very first IDLE (the state flow may still read IDLE for a moment right
            // as this launches); only close once we've actually seen the call active and then end.
            var seenActive by remember { mutableStateOf(false) }

            LaunchedEffect(answerOnOpen, ui.state) {
                if (answerOnOpen && ui.state == CallState.INCOMING) {
                    acceptWithPermission()
                }
            }
            LaunchedEffect(ui.peer) {
                val p = ui.peer
                if (p != null) {
                    runCatching {
                        val s = ChatForegroundService.awaitSession()
                        peerName = s.stores.contacts.get(p)?.displayName ?: ""
                    }
                }
            }
            // Owner 2026-12-28: over the lock screen the call shows NO name (nor its initial), so anyone
            // looking at a locked phone can't see who is calling. Rechecked every 0.5 s: once the owner
            // unlocks (even mid-call), the name appears.
            val keyguard = remember { getSystemService(android.app.KeyguardManager::class.java) }
            var locked by remember { mutableStateOf(keyguard?.isKeyguardLocked ?: true) }
            LaunchedEffect(Unit) {
                while (true) {
                    locked = keyguard?.isKeyguardLocked ?: true
                    kotlinx.coroutines.delay(500)
                }
            }
            LaunchedEffect(ui.state) {
                if (ui.state != CallState.IDLE) seenActive = true
                else if (seenActive) finish()
            }

            FCyberChatTheme(themeModeFromString("auto"), AccentColor.fromId("teal")) {
                Surface(modifier = Modifier.fillMaxSize()) {
                    CallScreen(
                        state = ui.state,
                        peerName = if (locked) "" else peerName,
                        lang = "es",
                        muted = muted,
                        speaker = speaker,
                        onAccept = { acceptWithPermission() },
                        onHangup = { ChatForegroundService.currentCallManager?.hangup(); finish() },
                        onToggleMute = { muted = !muted; ChatForegroundService.currentCallManager?.setMuted(muted) },
                        onToggleSpeaker = { speaker = !speaker; ChatForegroundService.currentCallManager?.setSpeaker(speaker) },
                        video = ChatForegroundService.currentCallManager?.video?.collectAsState()?.value ?: CallVideoUi(),
                        eglContext = ChatForegroundService.currentCallManager?.eglContext,
                        onToggleCamera = { ChatForegroundService.currentCallManager?.let { cm -> cm.setCameraEnabled(!cm.video.value.cameraOn) } },
                        onSwitchCamera = { ChatForegroundService.currentCallManager?.switchCamera() },
                    )
                }
            }
        }
    }

    override fun onStart() { super.onStart(); CallManager.uiShown() }
    override fun onStop() { CallManager.uiHidden(); super.onStop() }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.action == CallActionReceiver.ACTION_ANSWER) {
            acceptWithPermission()
        }
    }
}
