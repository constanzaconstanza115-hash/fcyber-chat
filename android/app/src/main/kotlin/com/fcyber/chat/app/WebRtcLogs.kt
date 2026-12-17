package com.fcyber.chat.app

import org.webrtc.Logging
import org.webrtc.PeerConnectionFactory

/**
 * Privacy audit 2026-12-16: WebRTC writes to logcat on its own (tag "org.webrtc.Logging": call start/stop
 * times, microphone and camera use, Wi-Fi details), even in a release build. Release builds route all of
 * it into a logger that drops everything; debug builds keep WebRTC's normal logging.
 */
fun silenceWebRtcLogs(b: PeerConnectionFactory.InitializationOptions.Builder) {
    if (BuildConfig.DEBUG) return
    b.setInjectableLogger({ _, _, _ -> }, Logging.Severity.LS_NONE)
}
