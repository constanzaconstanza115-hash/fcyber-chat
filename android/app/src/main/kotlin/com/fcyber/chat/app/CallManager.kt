package com.fcyber.chat.app

import android.app.ActivityManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.Ringtone
import android.media.RingtoneManager
import android.media.ToneGenerator
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.fcyber.chat.core.wire.CallWire
import org.webrtc.AudioSource
import org.webrtc.AudioTrack
import org.webrtc.DefaultVideoDecoderFactory
import org.webrtc.DefaultVideoEncoderFactory
import org.webrtc.EglBase
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RtpReceiver
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.audio.JavaAudioDeviceModule
import java.security.SecureRandom

/** What the call UI shows. */
enum class CallState { IDLE, OUTGOING, INCOMING, CONNECTING, CONNECTED, ENDED }

/** How long a call rings unanswered before it gives up on its own (owner 2026-11-30, like WhatsApp). */
private const val RING_TIMEOUT_MS = 45_000L

/**
 * First-version 1:1 live VOICE call engine (owner 2026-11-23: works only with the app open on both
 * sides -- there is no wake/ring-while-closed yet, that needs push or an always-on service, which
 * conflicts with the app's no-Google-services design). WebRTC does the real-time media; this class
 * drives one audio-only `PeerConnection` and turns WebRTC's setup into [CallWire] signals that travel
 * over the existing E2EE 1:1 channel (via [sendSignal], wired to `ChatSession.sendCallSignal`).
 *
 * The media itself is encrypted by WebRTC (DTLS-SRTP); the relay/TURN only ever sees ciphertext.
 * [sendSignal] runs on a WebRTC thread, so the caller marshals it onto a coroutine. [onState] and
 * [onError] are always delivered on the main thread.
 *
 * [iceServers] defaults to a public STUN server (enough on the same Wi-Fi). A real mobile-to-mobile
 * call usually also needs a TURN relay -- add the owner's own TURN here once it exists.
 */
class CallManager(
    private val appContext: Context,
    private val sendSignal: (toUuid: String, kind: CallWire.Kind, callId: ByteArray, payload: String) -> Unit,
    private val onState: (CallState, peerUuid: String?) -> Unit,
    private val onError: (String) -> Unit = {},
    private val iceServers: List<PeerConnection.IceServer> = listOf(
        PeerConnection.IceServer.builder("stun:stun.l.google.com:19302").createIceServer(),
    ),
) {
    private val main = Handler(Looper.getMainLooper())
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val vibrator: Vibrator? = try {
        (appContext.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
    } catch (_: Exception) {
        null
    }
    // The incoming-call ringtone, played while the state is INCOMING; stopped on accept/decline/end.
    private var ringtone: Ringtone? = null

    // Ringback tone for the CALLER (owner 2026-11-30: "no hay tono cuando llama"). The standard phone
    // "ring ring" the caller hears while the other side is ringing; played from OUTGOING until the call
    // connects or ends. ToneGenerator on the voice-call stream = exactly what the dialer uses.
    private var ringback: ToneGenerator? = null
    private fun startRingback() {
        try {
            val tg = ToneGenerator(AudioManager.STREAM_VOICE_CALL, 75)
            tg.startTone(ToneGenerator.TONE_SUP_RINGTONE) // loops until stopped
            ringback = tg
        } catch (_: Exception) {}
    }
    private fun stopRingback() {
        try { ringback?.stopTone(); ringback?.release() } catch (_: Exception) {}
        ringback = null
    }

    // No-answer timeout (owner 2026-11-30: "si nadie contesta sigue sonando sin parar; WhatsApp corta
    // sola a ~1 min"). Armed when a call starts ringing (OUTGOING on the caller, INCOMING on the
    // callee) and cancelled the moment it connects, is accepted, or ends. If it fires while the call
    // is still just ringing, we hang up -- notifyPeer=true so the OTHER phone stops ringing too.
    private val ringTimeout = Runnable {
        if (state != CallState.IDLE && state != CallState.CONNECTED && state != CallState.CONNECTING) {
            end(notifyPeer = true)
        }
    }
    private fun armRingTimeout() {
        main.removeCallbacks(ringTimeout)
        main.postDelayed(ringTimeout, RING_TIMEOUT_MS)
    }
    private fun cancelRingTimeout() = main.removeCallbacks(ringTimeout)

    private var factory: PeerConnectionFactory? = null
    private var pc: PeerConnection? = null
    private var localAudio: AudioTrack? = null
    private var audioSource: AudioSource? = null

    // The one call in flight. callId ties offer/answer/candidates/hangup together; peer is who we talk to.
    private var callId: ByteArray? = null
    private var peer: String? = null
    private var state: CallState = CallState.IDLE
    // An incoming offer waiting for the user to Accept (we only build the PeerConnection on accept).
    private var pendingOfferSdp: String? = null
    // Remote ICE candidates that arrived before the remote description was set: applied once it is.
    private val pendingRemoteIce = ArrayList<IceCandidate>()
    private var remoteDescSet = false

    val currentState: CallState get() = state
    val currentPeer: String? get() = peer

    private fun ensureFactory(): PeerConnectionFactory {
        factory?.let { return it }
        PeerConnectionFactory.initialize(
            PeerConnectionFactory.InitializationOptions.builder(appContext).createInitializationOptions(),
        )
        val adm = JavaAudioDeviceModule.builder(appContext)
            .setUseHardwareAcousticEchoCanceler(true)
            .setUseHardwareNoiseSuppressor(true)
            .createAudioDeviceModule()
        val egl = EglBase.create()
        val f = PeerConnectionFactory.builder()
            .setOptions(PeerConnectionFactory.Options())
            .setAudioDeviceModule(adm)
            .setVideoEncoderFactory(DefaultVideoEncoderFactory(egl.eglBaseContext, true, true))
            .setVideoDecoderFactory(DefaultVideoDecoderFactory(egl.eglBaseContext))
            .createPeerConnectionFactory()
        factory = f
        return f
    }

    private fun post(s: CallState) {
        state = s
        main.post { onState(s, peer) }
    }

    private fun fail(msg: String) {
        main.post { onError(msg) }
        end(notifyPeer = true)
    }

    // ---- outgoing ----------------------------------------------------------------------------

    /** Starts calling [toUuid]: builds the PeerConnection, makes an offer and sends it. */
    fun startCall(toUuid: String) {
        if (state != CallState.IDLE) return
        peer = toUuid
        callId = ByteArray(CallWire.CALL_ID_LEN).also { SecureRandom().nextBytes(it) }
        post(CallState.OUTGOING)
        armRingTimeout()
        createPeerConnection()
        startRingback() // after createPeerConnection: audio mode is now MODE_IN_COMMUNICATION
        val pc = this.pc ?: return
        pc.createOffer(object : SdpAdapter() {
            override fun onCreateSuccess(sdp: SessionDescription) {
                pc.setLocalDescription(SdpAdapter(), sdp)
                sendSignal(peer!!, CallWire.Kind.OFFER, callId!!, sdp.description)
            }
            override fun onCreateFailure(error: String?) = fail("offer_failed")
        }, audioOnlyConstraints())
    }

    // ---- incoming ----------------------------------------------------------------------------

    /** An offer arrived. If we are busy with a different call, reply BUSY; otherwise ring (await Accept). */
    fun onRemoteOffer(fromUuid: String, id: ByteArray, sdp: String) {
        if (state != CallState.IDLE) {
            if (!id.contentEquals(callId)) sendSignal(fromUuid, CallWire.Kind.BUSY, id, "")
            return
        }
        peer = fromUuid
        callId = id
        pendingOfferSdp = sdp
        post(CallState.INCOMING)
        armRingTimeout()
        startRinging()
        postIncomingCallNotification()
    }

    /**
     * Rings for an incoming call (owner 2026-11-24: "se ve cuando entra la llamada pero no timbra").
     * Only while the app is open on both sides -- there is still no wake-while-closed. Respects the
     * phone's ringer switch: full tone only when NORMAL, vibration when NORMAL or VIBRATE, nothing on
     * SILENT. Every call is wrapped so a missing ringtone / vibrator never crashes the incoming call.
     */
    private fun startRinging() {
        val mode = audioManager.ringerMode
        if (mode == AudioManager.RINGER_MODE_NORMAL) {
            try {
                val uri = RingtoneManager.getActualDefaultRingtoneUri(appContext, RingtoneManager.TYPE_RINGTONE)
                    ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
                RingtoneManager.getRingtone(appContext, uri)?.let { r ->
                    r.audioAttributes = AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                    r.isLooping = true
                    r.play()
                    ringtone = r
                }
            } catch (_: Exception) {}
        }
        if (mode != AudioManager.RINGER_MODE_SILENT) {
            try {
                // wait 0ms, buzz 800ms, pause 1000ms, repeating from index 0.
                vibrator?.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 800, 1000), 0))
            } catch (_: Exception) {}
        }
    }

    private fun stopRinging() {
        try { ringtone?.stop() } catch (_: Exception) {}
        ringtone = null
        try { vibrator?.cancel() } catch (_: Exception) {}
        cancelIncomingCallNotification()
    }

    /**
     * Posts a real incoming-call notification (owner 2026-11-24: "si estoy fuera de la app no se sabe
     * que esta timbrando"). It is CATEGORY_CALL with a full-screen intent, so Android pops it up over
     * whatever is on screen (and over the lock screen) like a normal/WhatsApp call, and tapping it
     * opens the app on the call screen where the caller's name is shown and the call can be answered.
     *
     * Kept content-free on purpose -- it never names the caller -- matching this app's own
     * notification privacy bar (`ChatForegroundService`'s message notification does the same). The
     * name only appears inside the app, after the user opens it. The sound/vibration is handled by
     * [startRinging], not this notification's channel.
     */
    /** True only when a visible Activity of ours is in the foreground (UI open), NOT merely when the
     *  foreground service is running (that reports FOREGROUND_SERVICE, a different importance). */
    private fun isAppInForeground(): Boolean = try {
        val am = appContext.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        am.runningAppProcesses?.any {
            it.processName == appContext.packageName &&
                it.importance == ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
        } ?: false
    } catch (_: Exception) {
        false
    }

    private fun postIncomingCallNotification() {
        // When the app is already open (UI in foreground), MainActivity's own full-screen call overlay
        // shows Accept/Decline -- so skip this notification to avoid a confusing SECOND set of answer
        // buttons (owner 2026-11-30). The notification is only needed when the app is backgrounded,
        // closed, or on the lock screen, which is exactly when it is NOT in the foreground.
        if (isAppInForeground()) return
        val piFlags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        // Answer -> open the dedicated CallActivity (shows over the lock screen; accepting needs the
        // mic in the foreground, which it has). Never a background service, never MainActivity.
        val answerIntent = Intent(appContext, CallActivity::class.java).apply {
            action = CallActionReceiver.ACTION_ANSWER
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        val answerPi = PendingIntent.getActivity(appContext, 101, answerIntent, piFlags)
        // Full-screen / tap -> open the dedicated call screen (over the lock screen for an incoming call).
        val openIntent = Intent(appContext, CallActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        val openPi = PendingIntent.getActivity(appContext, 100, openIntent, piFlags)
        // Decline -> broadcast to CallActionReceiver; hangs up without opening any UI.
        val declineIntent = Intent(appContext, CallActionReceiver::class.java).apply {
            action = CallActionReceiver.ACTION_DECLINE
        }
        val declinePi = PendingIntent.getBroadcast(appContext, 102, declineIntent, piFlags)
        // Generic caller name only -- never the real sender (the project's notification privacy bar).
        val caller = androidx.core.app.Person.Builder().setName("Llamada entrante").build()
        val notif = NotificationCompat.Builder(appContext, ChatForegroundService.CALLS_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setOngoing(true)
            .setAutoCancel(false)
            // NOT setSilent: a notification flagged SILENT is non-alerting, and Android then SKIPS the
            // full-screen intent entirely -- so with the screen off/locked it only vibrated and never
            // woke the screen (confirmed by logcat on a real Samsung A33 / Android 16, 2026-11-30: the
            // notify() posted but no activity launch, no wake, while SCREEN_STATE_OFF). The double
            // sound this used to avoid is already prevented at the channel level (CALLS_CHANNEL_ID has
            // setSound(null) + enableVibration(false)); startRinging() is what plays the ringtone.
            .setFullScreenIntent(openPi, true)
            // WhatsApp-style incoming call: Answer/Decline buttons, and the system shows it as a call
            // on the lock screen (with USE_FULL_SCREEN_INTENT granted, it wakes the screen full-screen).
            .setStyle(NotificationCompat.CallStyle.forIncomingCall(caller, declinePi, answerPi))
            .build()
        try {
            NotificationManagerCompat.from(appContext).notify(ChatForegroundService.CALL_NOTIFICATION_ID, notif)
        } catch (_: SecurityException) {
            // POST_NOTIFICATIONS not granted -- the in-app ring still happens; nothing to do here.
        }
    }

    private fun cancelIncomingCallNotification() {
        try {
            NotificationManagerCompat.from(appContext).cancel(ChatForegroundService.CALL_NOTIFICATION_ID)
        } catch (_: Exception) {}
    }

    /** User accepted the incoming call: build the PeerConnection, set the offer, answer it. */
    fun accept() {
        val sdp = pendingOfferSdp ?: return
        if (state != CallState.INCOMING) return
        cancelRingTimeout()
        stopRinging()
        pendingOfferSdp = null
        post(CallState.CONNECTING)
        createPeerConnection()
        val pc = this.pc ?: return
        pc.setRemoteDescription(object : SdpAdapter() {
            override fun onSetSuccess() {
                remoteDescSet = true
                drainRemoteIce()
                pc.createAnswer(object : SdpAdapter() {
                    override fun onCreateSuccess(answer: SessionDescription) {
                        pc.setLocalDescription(SdpAdapter(), answer)
                        sendSignal(peer!!, CallWire.Kind.ANSWER, callId!!, answer.description)
                    }
                    override fun onCreateFailure(error: String?) = fail("answer_failed")
                }, audioOnlyConstraints())
            }
            override fun onSetFailure(error: String?) = fail("set_offer_failed")
        }, SessionDescription(SessionDescription.Type.OFFER, sdp))
    }

    /** An answer to our outgoing offer arrived: apply it. */
    fun onRemoteAnswer(id: ByteArray, sdp: String) {
        if (!id.contentEquals(callId)) return
        val pc = this.pc ?: return
        post(CallState.CONNECTING)
        pc.setRemoteDescription(object : SdpAdapter() {
            override fun onSetSuccess() { remoteDescSet = true; drainRemoteIce() }
            override fun onSetFailure(error: String?) = fail("set_answer_failed")
        }, SessionDescription(SessionDescription.Type.ANSWER, sdp))
    }

    /** A remote ICE candidate arrived: add it now, or buffer it until the remote description is set. */
    fun onRemoteIce(id: ByteArray, payload: String) {
        if (!id.contentEquals(callId)) return
        val c = decodeCandidate(payload) ?: return
        if (remoteDescSet) pc?.addIceCandidate(c) else pendingRemoteIce.add(c)
    }

    /** The peer hung up / declined, or is busy: end the call locally. */
    fun onRemoteHangup(id: ByteArray) {
        if (callId != null && !id.contentEquals(callId)) return
        end(notifyPeer = false)
    }

    // ---- user actions ------------------------------------------------------------------------

    /** Declines an incoming call (tells the caller) or hangs up an active/outgoing one. */
    fun hangup() {
        end(notifyPeer = true)
    }

    fun setMuted(muted: Boolean) { localAudio?.setEnabled(!muted) }

    fun setSpeaker(on: Boolean) {
        @Suppress("DEPRECATION")
        audioManager.isSpeakerphoneOn = on
    }

    // ---- internals ---------------------------------------------------------------------------

    private fun createPeerConnection() {
        val factory = ensureFactory()
        val config = PeerConnection.RTCConfiguration(iceServers).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY
        }
        val observer = object : PcObserver() {
            override fun onIceCandidate(candidate: IceCandidate) {
                val p = peer; val id = callId; if (p != null && id != null) sendSignal(p, CallWire.Kind.ICE, id, encodeCandidate(candidate))
            }
            override fun onConnectionChange(newState: PeerConnection.PeerConnectionState) {
                when (newState) {
                    PeerConnection.PeerConnectionState.CONNECTED -> { cancelRingTimeout(); stopRingback(); post(CallState.CONNECTED) }
                    PeerConnection.PeerConnectionState.DISCONNECTED,
                    PeerConnection.PeerConnectionState.FAILED,
                    PeerConnection.PeerConnectionState.CLOSED -> end(notifyPeer = false)
                    else -> {}
                }
            }
        }
        val pc = factory.createPeerConnection(config, observer) ?: run { fail("pc_failed"); return }
        this.pc = pc
        // Set up communication audio routing (earpiece by default) and add the mic track.
        @Suppress("DEPRECATION")
        audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
        val src = factory.createAudioSource(MediaConstraints())
        val track = factory.createAudioTrack("audio0", src)
        track.setEnabled(true)
        pc.addTrack(track, listOf("stream0"))
        audioSource = src
        localAudio = track
    }

    private fun drainRemoteIce() {
        if (!remoteDescSet) return
        for (c in pendingRemoteIce) pc?.addIceCandidate(c)
        pendingRemoteIce.clear()
    }

    /**
     * Tears everything down and returns to IDLE, optionally telling the peer we hung up.
     *
     * Real crash found on a 2-phone test (owner, 2026-11-24): WebRTC reports the connection closing
     * from its OWN signalling thread ([PcObserver.onConnectionChange] -> here), and disposing a native
     * `PeerConnection` from inside that callback -- or twice, because `pc.close()` below re-fires that
     * same callback -- crashes the native layer ("FCyber Chat se cerró"). So this now (1) always runs
     * on the main thread, hopping off any WebRTC thread first, and (2) is idempotent: it flips [state]
     * to IDLE and detaches the native objects BEFORE closing them, so the re-entrant call (and any
     * second hang-up) returns immediately instead of disposing a second time.
     */
    fun end(notifyPeer: Boolean) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post { end(notifyPeer) }
            return
        }
        if (state == CallState.IDLE) return
        // Flip to IDLE first: closing the PeerConnection below re-fires onConnectionChange(CLOSED),
        // which calls end() again -- this guard makes that second pass (and a double hang-up) a no-op.
        state = CallState.IDLE
        cancelRingTimeout()
        stopRingback()
        stopRinging()
        if (notifyPeer) { val p = peer; val id = callId; if (p != null && id != null) sendSignal(p, CallWire.Kind.HANGUP, id, "") }
        val oldPc = pc
        val oldAudio = localAudio
        val oldSrc = audioSource
        pc = null
        localAudio = null
        audioSource = null
        try { oldPc?.close() } catch (_: Exception) {}
        try { oldPc?.dispose() } catch (_: Exception) {}
        try { oldAudio?.dispose() } catch (_: Exception) {}
        try { oldSrc?.dispose() } catch (_: Exception) {}
        pendingRemoteIce.clear()
        remoteDescSet = false
        pendingOfferSdp = null
        @Suppress("DEPRECATION")
        audioManager.mode = AudioManager.MODE_NORMAL
        @Suppress("DEPRECATION")
        audioManager.isSpeakerphoneOn = false
        callId = null
        peer = null
        main.post { onState(CallState.ENDED, null) }
    }

    private fun audioOnlyConstraints() = MediaConstraints().apply {
        mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveAudio", "true"))
        mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveVideo", "false"))
    }

    // ICE candidate <-> payload: three newline-separated fields (sdpMid, sdpMLineIndex, candidate).
    private fun encodeCandidate(c: IceCandidate) = "${c.sdpMid}\n${c.sdpMLineIndex}\n${c.sdp}"
    private fun decodeCandidate(payload: String): IceCandidate? {
        val parts = payload.split("\n", limit = 3)
        if (parts.size != 3) return null
        val idx = parts[1].toIntOrNull() ?: return null
        return IceCandidate(parts[0], idx, parts[2])
    }
}

/** SdpObserver with no-op defaults so each call site overrides only what it needs. */
private open class SdpAdapter : SdpObserver {
    override fun onCreateSuccess(sdp: SessionDescription) {}
    override fun onSetSuccess() {}
    override fun onCreateFailure(error: String?) {}
    override fun onSetFailure(error: String?) {}
}

/** PeerConnection.Observer with no-op defaults so each call site overrides only what it needs. */
private open class PcObserver : PeerConnection.Observer {
    override fun onSignalingChange(newState: PeerConnection.SignalingState?) {}
    override fun onIceConnectionChange(newState: PeerConnection.IceConnectionState?) {}
    override fun onIceConnectionReceivingChange(receiving: Boolean) {}
    override fun onIceGatheringChange(newState: PeerConnection.IceGatheringState?) {}
    override fun onIceCandidate(candidate: IceCandidate) {}
    override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>?) {}
    override fun onConnectionChange(newState: PeerConnection.PeerConnectionState) {}
    override fun onAddStream(stream: MediaStream?) {}
    override fun onRemoveStream(stream: MediaStream?) {}
    override fun onDataChannel(dataChannel: org.webrtc.DataChannel?) {}
    override fun onRenegotiationNeeded() {}
    override fun onAddTrack(receiver: RtpReceiver?, streams: Array<out MediaStream>?) {}
}
