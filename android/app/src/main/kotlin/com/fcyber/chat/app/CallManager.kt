package com.fcyber.chat.app

import android.app.ActivityManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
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
import org.webrtc.Camera2Enumerator
import org.webrtc.CameraVideoCapturer
import org.webrtc.SurfaceTextureHelper
import org.webrtc.VideoSource
import org.webrtc.VideoTrack
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.webrtc.DefaultVideoDecoderFactory
import org.webrtc.DefaultVideoEncoderFactory
import org.webrtc.EglBase
import org.webrtc.FrameCryptor
import org.webrtc.FrameCryptorAlgorithm
import org.webrtc.FrameCryptorFactory
import org.webrtc.FrameCryptorKeyProvider
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RtpReceiver
import org.webrtc.RtpSender
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.audio.JavaAudioDeviceModule
import java.security.SecureRandom

/** What the call UI shows. */
enum class CallState { IDLE, OUTGOING, INCOMING, CONNECTING, CONNECTED, ENDED }

/**
 * Video side of the current call (owner 2026-12-02: 1:1 video calls). [video] = this call carries
 * video; [local]/[remote] are the tracks to render (null until they exist); [cameraOn]/[front] mirror
 * the camera controls. Group video is a later step.
 */
data class CallVideoUi(
    val video: Boolean = false,
    val local: VideoTrack? = null,
    val remote: VideoTrack? = null,
    val cameraOn: Boolean = true,
    val front: Boolean = true,
)

/** How long a call rings unanswered before it gives up on its own (owner 2026-11-30, like WhatsApp). */
private const val RING_TIMEOUT_MS = 45_000L

/** A brief network blip (WebRTC DISCONNECTED) is given this long to recover before the call is dropped. */
private const val DISCONNECT_GRACE_MS = 8_000L

/** Longest the offer/answer waits for ICE candidates to be gathered before it is sent anyway. */
private const val LOCAL_SDP_MAX_WAIT_MS = 1_500L

/** After the last new candidate, wait this long (more may be coming) before sending the SDP. */
private const val LOCAL_SDP_QUIET_MS = 250L
private const val TAG = "FCyberCall"
/** Salt for FrameCryptor's internal key derivation; fixed and public by design (the secret is the key). */
private val MEDIA_RATCHET_SALT = "fcyber-call-media-salt-v1".toByteArray(Charsets.US_ASCII)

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
 * Owner 2026-12-01: EVERY call goes through the owner's own TURN relay ([relayIce], fetched from
 * the relay over Tor) with iceTransportsType = RELAY, so neither phone ever learns the other's IP and
 * no third party (the old Google STUN server) sees anyone's IP either. No relay credentials = no call
 * (fail closed, never a direct connection).
 */
class CallManager(
    private val appContext: Context,
    private val sendSignal: (toUuid: String, kind: CallWire.Kind, callId: ByteArray, payload: String) -> Unit,
    private val onState: (CallState, peerUuid: String?) -> Unit,
    private val onError: (String) -> Unit = {},
    private val relayIce: () -> List<PeerConnection.IceServer>? = { null },
    /** Owner 2026-12-02: a group call is running -- a 1:1 call can't start and an incoming one gets BUSY. */
    private val isBusyElsewhere: () -> Boolean = { false },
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
    private var egl: EglBase? = null
    private var pc: PeerConnection? = null

    // ---- video (owner 2026-12-02) ----
    private var isVideo = false
    private var capturer: CameraVideoCapturer? = null
    private var captureHelper: SurfaceTextureHelper? = null
    private var videoSource: VideoSource? = null
    private var localVideo: VideoTrack? = null
    private var capturing = false
    private var uiVisible = true
    private val _video = MutableStateFlow(CallVideoUi())
    /** Observed by the call screen to draw the video. */
    val video: StateFlow<CallVideoUi> = _video
    /** The GL context the video views must share with the encoder/decoder; null until the first call. */
    // Owner-reported 2026-12-02 (logcat): EglBase.eglBaseContext returns a NEW wrapper object on every
    // call, so the video views (keyed on it) were recreated on every recomposition -- the visible view
    // got released and the frames went to a view that was never on screen ("No surface"). Cached once.
    @Volatile private var eglCtxCached: EglBase.Context? = null
    val eglContext: EglBase.Context? get() = eglCtxCached
    /** True while an INCOMING call's offer carries video (so the ring screen can say "Videollamada"). */
    val incomingIsVideo: Boolean get() = isVideo
    private var localAudio: AudioTrack? = null
    private var audioSource: AudioSource? = null

    // The one call in flight. callId ties offer/answer/candidates/hangup together; peer is who we talk to.
    private var callId: ByteArray? = null
    private var peer: String? = null

    /**
     * Audit 12 (2026-12-28): answer/ICE/hangup are accepted only from the person this call is with.
     * They were matched on the call id alone; the id is random and only ever sent to that person, so
     * this is defence in depth, not a reachable hole.
     */
    fun isCurrentPeer(uuid: String): Boolean = peer == uuid
    private var state: CallState = CallState.IDLE
    // An incoming offer waiting for the user to Accept (we only build the PeerConnection on accept).
    private var pendingOfferSdp: String? = null
    // Remote ICE candidates that arrived before the remote description was set: applied once it is.
    private val pendingRemoteIce = ArrayList<IceCandidate>()
    private var remoteDescSet = false

    // Post-quantum audio layer (audit step 5): our 32-byte share and the peer's, sent inside OFFER /
    // ANSWER over the PQ chat channel; CallMediaCrypto mixes them into the frame key. Every audio frame
    // is AES-GCM encrypted with it by FrameCryptor, on top of DTLS-SRTP. Fail-closed: frames are
    // DROPPED (never sent/played in clear) until the key is set, and a peer that sends no share
    // (older app) is refused.
    private var myShare: ByteArray? = null
    private var remoteShare: ByteArray? = null
    private var keyProvider: FrameCryptorKeyProvider? = null
    private val cryptors = ArrayList<FrameCryptor>()
    private val cryptedReceiverIds = HashSet<String>()

    val currentState: CallState get() = state
    val currentPeer: String? get() = peer

    private fun ensureFactory(): PeerConnectionFactory {
        factory?.let { return it }
        PeerConnectionFactory.initialize(
            PeerConnectionFactory.InitializationOptions.builder(appContext).also(::silenceWebRtcLogs).createInitializationOptions(),
        )
        silenceWebRtcAfterInit()
        val adm = JavaAudioDeviceModule.builder(appContext)
            .setUseHardwareAcousticEchoCanceler(true)
            .setUseHardwareNoiseSuppressor(true)
            .createAudioDeviceModule()
        val egl = EglBase.create().also { this.egl = it; eglCtxCached = it.eglBaseContext }
        val f = PeerConnectionFactory.builder()
            .setOptions(PeerConnectionFactory.Options())
            .setAudioDeviceModule(adm)
            .setVideoEncoderFactory(DefaultVideoEncoderFactory(egl.eglBaseContext, true, true))
            .setVideoDecoderFactory(DefaultVideoDecoderFactory(egl.eglBaseContext))
            .createPeerConnectionFactory()
        factory = f
        return f
    }

    // Diagnostics (owner 2026-12-13: calls sometimes never ring / drop on answer / connect slowly): states and
    // timings only, never ids, uuids or content.
    private var tCall = 0L
    /** Privacy audit 2026-12-16: debug builds only -- a release build writes nothing to logcat. */
    private fun dlog(msg: String) { if (BuildConfig.DEBUG) android.util.Log.d(TAG, msg) }

    private fun lg(what: String) {
        if (!BuildConfig.DEBUG) return
        dlog( "+" + (if (tCall == 0L) 0L else android.os.SystemClock.elapsedRealtime() - tCall) + "ms " + what)
    }

    private val disconnectEnd = Runnable {
        lg("still disconnected after grace -> end")
        end(notifyPeer = true)
    }

    // Non-trickle signalling (owner 2026-12-13: calls were slow because every signal takes ~4 s through the relay
    // and the ICE candidates went one by one). The offer/answer now waits a moment (quiet period, hard cap or
    // gathering COMPLETE) and carries the candidates INSIDE the SDP; candidates found later are still trickled.
    private val sdpLock = Any()
    @Volatile private var sdpSent = false
    private var sendLocalSdp: (() -> Unit)? = null
    private val sdpQuiet = Runnable { flushLocalSdp() }
    private val sdpCap = Runnable { flushLocalSdp() }

    private fun armLocalSdpSend(action: () -> Unit) {
        sendLocalSdp = action
        main.removeCallbacks(sdpCap)
        main.postDelayed(sdpCap, LOCAL_SDP_MAX_WAIT_MS)
    }

    private fun flushLocalSdp() {
        main.removeCallbacks(sdpQuiet)
        main.removeCallbacks(sdpCap)
        val a = sendLocalSdp ?: return
        sendLocalSdp = null
        a()
    }

    /** The SDP to send now, WITH every candidate gathered so far; marks "sent" so later candidates trickle. */
    private fun takeLocalSdp(pc: PeerConnection, fallback: String): String =
        synchronized(sdpLock) { sdpSent = true; pc.localDescription?.description } ?: fallback

    private fun post(s: CallState) {
        lg("state " + s)
        state = s
        main.post { onState(s, peer) }
    }

    private fun fail(msg: String) {
        main.post { onError(msg) }
        end(notifyPeer = true)
    }

    // ---- outgoing ----------------------------------------------------------------------------

    /** Starts calling [toUuid]: builds the PeerConnection, makes an offer and sends it. [video] = videollamada. */
    fun startCall(toUuid: String, video: Boolean = false) {
        if (state != CallState.IDLE || isBusyElsewhere()) return
        peer = toUuid
        isVideo = video
        _video.value = CallVideoUi(video = video)
        callId = ByteArray(CallWire.CALL_ID_LEN).also { SecureRandom().nextBytes(it) }
        myShare = ByteArray(CallWire.MEDIA_SHARE_LEN).also { SecureRandom().nextBytes(it) }
        tCall = android.os.SystemClock.elapsedRealtime()
        lg("startCall")
        post(CallState.OUTGOING)
        armRingTimeout()
        createPeerConnection()
        startRingback() // after createPeerConnection: audio mode is now MODE_IN_COMMUNICATION
        val pc = this.pc ?: return
        pc.createOffer(object : SdpAdapter() {
            override fun onCreateSuccess(sdp: SessionDescription) {
                val share = myShare ?: return
                main.post {
                    armLocalSdpSend {
                        if (state == CallState.IDLE || this@CallManager.pc !== pc) return@armLocalSdpSend
                        val p = peer ?: return@armLocalSdpSend
                        val id = callId ?: return@armLocalSdpSend
                        lg("offer ready (candidates inside), sending")
                        sendSignal(p, CallWire.Kind.OFFER, id, CallWire.packSdpWithShare(share, takeLocalSdp(pc, sdp.description)))
                    }
                }
                pc.setLocalDescription(SdpAdapter(), sdp)
            }
            override fun onCreateFailure(error: String?) = fail("offer_failed")
        }, mediaConstraints())
    }

    // ---- incoming ----------------------------------------------------------------------------

    /** An offer arrived. If we are busy with a different call, reply BUSY; otherwise ring (await Accept). */
    fun onRemoteOffer(fromUuid: String, id: ByteArray, payload: String) {
        if (state != CallState.IDLE || isBusyElsewhere()) {
            if (!id.contentEquals(callId)) sendSignal(fromUuid, CallWire.Kind.BUSY, id, "")
            return
        }
        // No PQ key share = an app older than v69: refuse instead of taking a call with classical-only audio.
        val (share, sdp) = CallWire.unpackSdpWithShare(payload) ?: run {
            sendSignal(fromUuid, CallWire.Kind.HANGUP, id, "")
            return
        }
        tCall = android.os.SystemClock.elapsedRealtime()
        lg("offer received")
        peer = fromUuid
        callId = id
        remoteShare = share
        pendingOfferSdp = sdp
        // A video call's offer carries a video media section; the callee answers with video too.
        isVideo = sdp.contains("\nm=video") || sdp.startsWith("m=video")
        _video.value = CallVideoUi(video = isVideo)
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
        val caller = androidx.core.app.Person.Builder().setName(if (isVideo) AppLang.t(appContext, "Videollamada entrante", "Incoming video call") else AppLang.t(appContext, "Llamada entrante", "Incoming call")).build()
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
        val theirs = remoteShare ?: return fail("no_media_key")
        val mine = ByteArray(CallWire.MEDIA_SHARE_LEN).also { SecureRandom().nextBytes(it) }
        myShare = mine
        createPeerConnection()
        val pc = this.pc ?: return
        if (!installMediaKey(CallMediaCrypto.deriveKey(theirs, mine, callId!!))) return fail("media_key_failed")
        pc.setRemoteDescription(object : SdpAdapter() {
            override fun onSetSuccess() {
                remoteDescSet = true
                drainRemoteIce()
                attachReceiverCryptors()
                if (isVideo) factory?.let { preferVp8(it, pc) }
                // The callee's remote video track exists as soon as the offer is applied.
                if (isVideo) pc.receivers.firstOrNull { (it.track() as? VideoTrack) != null }?.let { r ->
                    val t = r.track() as VideoTrack
                    main.post { if (this@CallManager.pc != null) _video.value = _video.value.copy(remote = t) }
                }
                pc.createAnswer(object : SdpAdapter() {
                    override fun onCreateSuccess(answer: SessionDescription) {
                        main.post {
                            armLocalSdpSend {
                                if (state == CallState.IDLE || this@CallManager.pc !== pc) return@armLocalSdpSend
                                val p = peer ?: return@armLocalSdpSend
                                val id = callId ?: return@armLocalSdpSend
                                lg("answer ready (candidates inside), sending")
                                sendSignal(p, CallWire.Kind.ANSWER, id, CallWire.packSdpWithShare(mine, takeLocalSdp(pc, answer.description)))
                            }
                        }
                        pc.setLocalDescription(SdpAdapter(), answer)
                    }
                    override fun onCreateFailure(error: String?) = fail("answer_failed")
                }, mediaConstraints())
            }
            override fun onSetFailure(error: String?) = fail("set_offer_failed")
        }, SessionDescription(SessionDescription.Type.OFFER, sdp))
    }

    /** An answer to our outgoing offer arrived: apply it. */
    fun onRemoteAnswer(id: ByteArray, payload: String) {
        if (!id.contentEquals(callId)) return
        lg("answer received")
        val pc = this.pc ?: return
        val (theirs, sdp) = CallWire.unpackSdpWithShare(payload) ?: return fail("peer_outdated")
        val mine = myShare ?: return fail("no_media_key")
        if (!installMediaKey(CallMediaCrypto.deriveKey(mine, theirs, id))) return fail("media_key_failed")
        post(CallState.CONNECTING)
        pc.setRemoteDescription(object : SdpAdapter() {
            override fun onSetSuccess() {
                remoteDescSet = true; drainRemoteIce(); attachReceiverCryptors()
                if (isVideo) pc.receivers.firstOrNull { (it.track() as? VideoTrack) != null }?.let { r ->
                    val t = r.track() as VideoTrack
                    main.post { if (this@CallManager.pc != null) _video.value = _video.value.copy(remote = t) }
                }
            }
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
        lg("remote hangup/decline received")
        end(notifyPeer = false)
    }

    // ---- user actions ------------------------------------------------------------------------

    /** Declines an incoming call (tells the caller) or hangs up an active/outgoing one. */
    fun hangup() {
        end(notifyPeer = true)
    }

    fun setMuted(muted: Boolean) { localAudio?.setEnabled(!muted) }

    fun setSpeaker(on: Boolean) {
        speakerOn = on
        routeAudio()
    }

    // ---- audio route (owner 2026-12-02: Bluetooth headphones went silent once the call connected) --

    private var speakerOn: Boolean? = null
    private var routeCallbackOn = false

    /** A headset connected/disconnected mid-call: pick the route again. */
    private val deviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) { if (pc != null) routeAudio() }
        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) { if (pc != null) routeAudio() }
    }

    /**
     * Speaker if the user asked for it; otherwise a Bluetooth headset, then a wired/USB headset,
     * then the earpiece. MODE_IN_COMMUNICATION alone never moves the call to Bluetooth -- the ring
     * played there (normal media audio) but the call itself stayed on the phone.
     */
    private fun routeAudio() {
        val devs = try { audioManager.availableCommunicationDevices } catch (_: Exception) { return }
        fun first(vararg types: Int) = devs.firstOrNull { it.type in types }
        val headset = first(AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_HEARING_AID)
            ?: first(AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_USB_HEADSET)
        // speakerOn null = automatic: headphones if any, else the loudspeaker for video (like WhatsApp)
        // and the earpiece for a voice call. An explicit Altavoz tap overrides it.
        val pick = when (speakerOn) {
            true -> first(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER)
            false -> headset ?: first(AudioDeviceInfo.TYPE_BUILTIN_EARPIECE)
            null -> headset ?: if (isVideo) first(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER) else first(AudioDeviceInfo.TYPE_BUILTIN_EARPIECE)
        }
        if (pick != null) runCatching { audioManager.setCommunicationDevice(pick) }
    }

    private fun startAudioRoute() {
        speakerOn = null
        routeAudio()
        if (!routeCallbackOn) {
            runCatching { audioManager.registerAudioDeviceCallback(deviceCallback, main) }
            routeCallbackOn = true
        }
    }

    private fun stopAudioRoute() {
        if (routeCallbackOn) {
            runCatching { audioManager.unregisterAudioDeviceCallback(deviceCallback) }
            routeCallbackOn = false
        }
        runCatching { audioManager.clearCommunicationDevice() }
        speakerOn = null
    }

    // ---- internals ---------------------------------------------------------------------------

    private fun createPeerConnection() {
        val factory = ensureFactory()
        val servers = relayIce()?.takeIf { it.isNotEmpty() } ?: run { fail("no_relay"); return }
        val config = PeerConnection.RTCConfiguration(servers).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY
            // Relay candidates only: host/srflx candidates (which carry real IPs) are never gathered.
            iceTransportsType = PeerConnection.IceTransportsType.RELAY
        }
        val observer = object : PcObserver() {
            override fun onIceCandidate(candidate: IceCandidate) {
                // Until the offer/answer has gone out, candidates travel inside its SDP: just (re)start the quiet timer.
                val alreadySent = synchronized(sdpLock) { sdpSent }
                if (!alreadySent) {
                    main.removeCallbacks(sdpQuiet); main.postDelayed(sdpQuiet, LOCAL_SDP_QUIET_MS)
                    return
                }
                val p = peer; val id = callId; if (p != null && id != null) sendSignal(p, CallWire.Kind.ICE, id, encodeCandidate(candidate))
            }
            override fun onAddTrack(receiver: RtpReceiver?, streams: Array<out MediaStream>?) {
                attachReceiverCryptors()
                val t = try { receiver?.track() } catch (_: Exception) { null }
                if (t is VideoTrack) main.post { if (pc != null) _video.value = _video.value.copy(remote = t) }
            }
            override fun onIceConnectionChange(newState: PeerConnection.IceConnectionState?) { lg("ice $newState") }
            override fun onIceGatheringChange(newState: PeerConnection.IceGatheringState?) {
                lg("gathering $newState")
                if (newState == PeerConnection.IceGatheringState.COMPLETE) main.post { flushLocalSdp() }
            }
            override fun onConnectionChange(newState: PeerConnection.PeerConnectionState) {
                lg("pc $newState")
                when (newState) {
                    PeerConnection.PeerConnectionState.CONNECTED -> { main.removeCallbacks(disconnectEnd); cancelRingTimeout(); stopRingback(); post(CallState.CONNECTED) }
                    // DISCONNECTED is often a momentary Wi-Fi/relay blip that recovers by itself: wait before dropping.
                    PeerConnection.PeerConnectionState.DISCONNECTED -> { main.removeCallbacks(disconnectEnd); main.postDelayed(disconnectEnd, DISCONNECT_GRACE_MS) }
                    PeerConnection.PeerConnectionState.FAILED,
                    PeerConnection.PeerConnectionState.CLOSED -> { main.removeCallbacks(disconnectEnd); end(notifyPeer = false) }
                    else -> {}
                }
            }
        }
        val pc = factory.createPeerConnection(config, observer) ?: run { fail("pc_failed"); return }
        this.pc = pc
        // Set up communication audio routing (earpiece by default) and add the mic track.
        @Suppress("DEPRECATION")
        audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
        startAudioRoute()
        val src = factory.createAudioSource(MediaConstraints())
        val track = factory.createAudioTrack("audio0", src)
        track.setEnabled(true)
        val sender = pc.addTrack(track, listOf("stream0"))
        audioSource = src
        localAudio = track
        // Encrypt our outgoing audio frames. Until installMediaKey() runs, frames are dropped.
        if (sender == null || !attachSenderCryptor(factory, sender)) { fail("media_crypto_failed"); return }
        if (isVideo) { addLocalVideo(factory, pc); preferVp8(factory, pc) }
    }

    /**
     * Video codec = VP8 first (owner-reported 2026-12-02: no remote picture on v82). The end-to-end
     * FrameCryptor layer is most reliable on VP8, and every phone has a software VP8 codec, so it no
     * longer depends on each brand's hardware H.264 encoder. Applied to every video transceiver: ours
     * (caller) and the one created from the offer (callee, before answering). Best effort.
     */
    private fun preferVp8(factory: PeerConnectionFactory, pc: PeerConnection) {
        try {
            val caps = factory.getRtpSenderCapabilities(org.webrtc.MediaStreamTrack.MediaType.MEDIA_TYPE_VIDEO).codecs ?: return
            val vp8 = caps.filter { it.name.equals("VP8", ignoreCase = true) }
            if (vp8.isEmpty()) return
            val rest = caps.filter { c -> c.name.equals("rtx", true) || c.name.equals("red", true) || c.name.equals("ulpfec", true) }
            val ordered = vp8 + rest
            for (t in pc.transceivers) {
                if (t.mediaType == org.webrtc.MediaStreamTrack.MediaType.MEDIA_TYPE_VIDEO) t.setCodecPreferences(ordered)
            }
        } catch (e: Exception) {
            dlog( "codec prefs: ${e.javaClass.simpleName}")
        }
    }

    /**
     * Opens the camera (front by default) and sends it, encrypted by the same FrameCryptor key as the
     * audio. Without camera permission (or a camera) the call simply continues with voice only on our
     * side -- we still receive the other side's video.
     */
    private fun addLocalVideo(factory: PeerConnectionFactory, pc: PeerConnection) {
        if (androidx.core.content.ContextCompat.checkSelfPermission(appContext, android.Manifest.permission.CAMERA) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            _video.value = _video.value.copy(cameraOn = false)
            return
        }
        try {
            val eglCtx = egl?.eglBaseContext ?: return
            val enumerator = Camera2Enumerator(appContext)
            val names = enumerator.deviceNames
            val name = names.firstOrNull { enumerator.isFrontFacing(it) } ?: names.firstOrNull() ?: return
            val cap = enumerator.createCapturer(name, null) ?: return
            val helper = SurfaceTextureHelper.create("FCyberCapture", eglCtx)
            val src = factory.createVideoSource(false)
            cap.initialize(helper, appContext, src.capturerObserver)
            val track = factory.createVideoTrack("video0", src)
            track.setEnabled(true)
            val vSender = pc.addTrack(track, listOf("stream0"))
            if (vSender == null || !attachSenderCryptor(factory, vSender)) {
                // Never send video that is not end-to-end encrypted.
                try { cap.dispose() } catch (_: Exception) {}
                try { track.dispose() } catch (_: Exception) {}
                try { src.dispose() } catch (_: Exception) {}
                try { helper.dispose() } catch (_: Exception) {}
                _video.value = _video.value.copy(cameraOn = false)
                return
            }
            capturer = cap; captureHelper = helper; videoSource = src; localVideo = track
            if (uiVisible) startCapture()
            _video.value = _video.value.copy(local = track, cameraOn = true, front = enumerator.isFrontFacing(name))
        } catch (e: Exception) {
            dlog( "camera failed: ${e.javaClass.simpleName}")
            _video.value = _video.value.copy(cameraOn = false)
        }
    }

    private fun startCapture() {
        val cap = capturer ?: return
        if (capturing || !_video.value.cameraOn) return
        try { cap.startCapture(640, 480, 24); capturing = true } catch (_: Exception) {}
    }

    private fun stopCapture() {
        val cap = capturer ?: return
        if (!capturing) return
        try { cap.stopCapture() } catch (_: Exception) {}
        capturing = false
    }

    /** Camera on/off (the light goes off too, not just a black picture). */
    fun setCameraEnabled(on: Boolean) {
        if (capturer == null) return
        _video.value = _video.value.copy(cameraOn = on)
        localVideo?.setEnabled(on)
        if (on && uiVisible) startCapture() else if (!on) stopCapture()
    }

    /** Front <-> back camera. */
    fun switchCamera() {
        val cap = capturer ?: return
        try {
            cap.switchCamera(object : CameraVideoCapturer.CameraSwitchHandler {
                override fun onCameraSwitchDone(isFrontCamera: Boolean) {
                    main.post { _video.value = _video.value.copy(front = isFrontCamera) }
                }
                override fun onCameraSwitchError(errorDescription: String?) {}
            })
        } catch (_: Exception) {}
    }

    /**
     * Owner 2026-12-02 (privacy): the camera only runs while one of our screens is visible. Leaving
     * the app pauses it (Android would cut it off in the background anyway); coming back resumes it.
     * A COUNT of visible screens, not a flag: Android starts the new Activity before stopping the old
     * one (e.g. MainActivity -> CallActivity), so a flag would wrongly pause the camera.
     */
    private fun applyUiVisibility() {
        uiVisible = visibleScreens > 0
        if (!isVideo) return
        if (uiVisible) startCapture() else stopCapture()
    }

    companion object {
        // Static: an Activity can start before the service has built the CallManager; its count still counts.
        @Volatile private var visibleScreens = 0
        @Volatile private var current: CallManager? = null

        /** From each Activity's onStart (main thread). */
        fun uiShown() {
            visibleScreens++
            current?.applyUiVisibility()
        }

        /** From each Activity's onStop (main thread). */
        fun uiHidden() {
            visibleScreens = maxOf(0, visibleScreens - 1)
            current?.applyUiVisibility()
        }
    }

    init {
        current = this
        uiVisible = visibleScreens > 0
    }

    private fun ensureKeyProvider(): FrameCryptorKeyProvider =
        keyProvider ?: FrameCryptorFactory.createFrameCryptorKeyProvider(
            /* sharedKey = */ true,
            /* ratchetSalt = */ MEDIA_RATCHET_SALT,
            /* ratchetWindowSize = */ 0,
            /* uncryptedMagicBytes = */ ByteArray(0), // no "pass this frame in clear" escape hatch
            /* failureTolerance = */ -1,
            /* keyRingSize = */ 16,
            /* discardFrameWhenCryptorNotReady = */ true, // fail closed: never send/play clear frames
            // webrtc-sdk M150 (audit 2026-12-26) made the derivation explicit; PBKDF2 is what the
            // previous build always used, so a call with a phone still on the old app keeps working.
            /* keyDerivationAlgorithm = */ org.webrtc.FrameCryptorKeyDerivationAlgorithm.PBKDF2,
        ).also { keyProvider = it }

    private fun attachSenderCryptor(factory: PeerConnectionFactory, sender: RtpSender): Boolean = try {
        val c = FrameCryptorFactory.createFrameCryptorForRtpSender(
            factory, sender, "local", FrameCryptorAlgorithm.AES_GCM, ensureKeyProvider(),
        )
        c.setKeyIndex(0)
        c.setEnabled(true)
        c.setObserver { _, st -> dlog( "send cryptor: $st") }
        synchronized(cryptors) { cryptors.add(c) }
        true
    } catch (e: Exception) {
        dlog( "sender cryptor failed: ${e.javaClass.simpleName}")
        false
    }

    /** Wraps every remote audio receiver with a decrypting FrameCryptor (idempotent per receiver). */
    private fun attachReceiverCryptors() {
        val pc = this.pc ?: return
        val factory = this.factory ?: return
        val receivers = try { pc.receivers } catch (_: Exception) { return }
        for (r in receivers) {
            val rid = try { r.id() } catch (_: Exception) { continue }
            synchronized(cryptors) {
                if (!cryptedReceiverIds.add(rid)) return@synchronized
                try {
                    val c = FrameCryptorFactory.createFrameCryptorForRtpReceiver(
                        factory, r, "remote", FrameCryptorAlgorithm.AES_GCM, ensureKeyProvider(),
                    )
                    c.setKeyIndex(0)
                    c.setEnabled(true)
                    c.setObserver { _, st -> dlog( "recv cryptor: $st") }
                    cryptors.add(c)
                } catch (e: Exception) {
                    dlog( "receiver cryptor failed: ${e.javaClass.simpleName}")
                    cryptedReceiverIds.remove(rid)
                }
            }
        }
    }

    /** Hands the derived frame key to WebRTC (it keeps its own copy) and wipes ours. */
    private fun installMediaKey(key: ByteArray): Boolean = try {
        ensureKeyProvider().setSharedKey(0, key)
    } catch (_: Exception) {
        false
    } finally {
        key.fill(0)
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
        lg("end notifyPeer=" + notifyPeer)
        main.removeCallbacks(disconnectEnd)
        main.removeCallbacks(sdpQuiet); main.removeCallbacks(sdpCap)
        sendLocalSdp = null
        synchronized(sdpLock) { sdpSent = false }
        // Flip to IDLE first: closing the PeerConnection below re-fires onConnectionChange(CLOSED),
        // which calls end() again -- this guard makes that second pass (and a double hang-up) a no-op.
        state = CallState.IDLE
        cancelRingTimeout()
        stopRingback()
        stopRinging()
        if (notifyPeer) { val p = peer; val id = callId; if (p != null && id != null) sendSignal(p, CallWire.Kind.HANGUP, id, "") }
        val oldCryptors = synchronized(cryptors) { ArrayList(cryptors).also { cryptors.clear(); cryptedReceiverIds.clear() } }
        val oldKp = keyProvider
        keyProvider = null
        myShare?.fill(0); myShare = null
        remoteShare?.fill(0); remoteShare = null
        for (c in oldCryptors) try { c.setEnabled(false); c.dispose() } catch (_: Exception) {}
        stopCapture()
        val oldCap = capturer; val oldHelper = captureHelper; val oldVSrc = videoSource; val oldVTrack = localVideo
        capturer = null; captureHelper = null; videoSource = null; localVideo = null
        isVideo = false
        _video.value = CallVideoUi()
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
        try { oldCap?.dispose() } catch (_: Exception) {}
        try { oldVTrack?.dispose() } catch (_: Exception) {}
        try { oldVSrc?.dispose() } catch (_: Exception) {}
        try { oldHelper?.dispose() } catch (_: Exception) {}
        try { oldKp?.dispose() } catch (_: Exception) {}
        pendingRemoteIce.clear()
        remoteDescSet = false
        pendingOfferSdp = null
        stopAudioRoute()
        @Suppress("DEPRECATION")
        audioManager.mode = AudioManager.MODE_NORMAL
        callId = null
        peer = null
        main.post { onState(CallState.ENDED, null) }
    }

    private fun mediaConstraints() = MediaConstraints().apply {
        mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveAudio", "true"))
        mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveVideo", if (isVideo) "true" else "false"))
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
