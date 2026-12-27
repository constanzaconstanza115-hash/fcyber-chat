package com.fcyber.chat.app

import org.webrtc.Logging
import org.webrtc.PeerConnectionFactory

/**
 * Privacy audit 2026-12-16: WebRTC writes to logcat on its own (call start/stop times, microphone and
 * camera use, codecs, SSRCs, Wi-Fi details), even in a release build.
 *
 * 2026-12-26 (webrtc-sdk M150): the old approach -- an injected Loggable that drops everything -- no
 * longer silences the NATIVE side: M150 keeps its own logcat sink at INFO ("webrtc_voice_engine.cc:
 * (line ...)" lines were seen on a real phone). And WebRTC refuses to change that sink while a Loggable
 * is injected. So release builds no longer inject one; right after `PeerConnectionFactory.initialize`
 * they set the native debug output to LS_NONE ([silenceWebRtcAfterInit]), which also routes WebRTC's Java
 * log calls into that silenced native sink instead of the java.util.logging fallback (logcat).
 * Debug builds keep WebRTC's normal logging.
 */
@Suppress("UNUSED_PARAMETER")
fun silenceWebRtcLogs(b: PeerConnectionFactory.InitializationOptions.Builder) {
    // Intentionally nothing: see the class comment (an injected Loggable would block silenceWebRtcAfterInit).
}

/** Call right after every `PeerConnectionFactory.initialize(...)`. Idempotent. */
fun silenceWebRtcAfterInit() {
    if (BuildConfig.DEBUG) return
    try {
        Logging.enableLogToDebugOutput(Logging.Severity.LS_NONE)
    } catch (_: Throwable) {
        // never let logging setup break a call
    }
}
