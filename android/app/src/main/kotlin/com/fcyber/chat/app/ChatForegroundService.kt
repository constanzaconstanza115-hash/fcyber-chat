package com.fcyber.chat.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Binder
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.app.NotificationCompat
import com.fcyber.chat.core.wire.CallWire
import org.webrtc.PeerConnection
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Owner decision (2026-11-09): "si si la app solo se active cuando llegue un msn no siempre
 * activa se puede" / confirmed wanting the always-on option after being told its real cost (a
 * permanent "FCyber Chat conectado" notification Android does not let this hide, plus extra
 * battery -- there is no Google-free way to wake the app only on demand; that is exactly what
 * FCM solves, and this project's E3 decision deliberately has no Google code at all).
 *
 * Owns the ONE real [ChatSession] for the process's lifetime, independent of `MainActivity`'s own
 * lifecycle, so the relay connection (and therefore real message delivery) survives the app UI
 * being closed. `MainActivity` no longer creates a `ChatSession` itself -- it starts this service
 * and awaits [awaitSession].
 *
 * Notifications this posts are deliberately content-free (see PRODUCTION_PLAN.md F2's own design
 * rule for the FCM path this project chose not to take, applied here for the same reason): never
 * the sender, never the message text, matching the no-Google design's own privacy bar.
 */
class ChatForegroundService : Service() {
    companion object {
        const val CONNECTION_CHANNEL_ID = "fcyber_chat_connection"
        const val ALERTS_CHANNEL_ID = "fcyber_chat_alerts"
        // High-importance channel just for an incoming voice call, so it heads-up / full-screens like
        // a real call. It is kept SILENT (CallManager plays the ringtone + vibration itself, so it can
        // honour the ringer switch); this channel only provides the pop-up + lock-screen visibility.
        const val CALLS_CHANNEL_ID = "fcyber_chat_calls"
        const val CONNECTION_NOTIFICATION_ID = 1
        const val GROUP_CALL_NOTIFICATION_ID = 7
        const val NEW_MESSAGE_NOTIFICATION_ID = 2
        const val UPDATE_NOTIFICATION_ID = 3
        const val STRICT_REJECT_NOTIFICATION_ID = 8
        const val CALL_NOTIFICATION_ID = 4

        /** Owner decision (2026-11-09): piggyback the update check on this same always-on service so a stale install gets flagged even without opening the app. */
        private val UPDATE_CHECK_INTERVAL_MS = 2L * 3_600_000L

        private var sessionDeferred = CompletableDeferred<ChatSession>()

        /** Suspends until the service has created its one real session -- `MainActivity` calls this right after starting the service. */
        suspend fun awaitSession(): ChatSession = sessionDeferred.await()

        /**
         * The live-call engine now lives in this service (created in [onCreate]) -- NOT in
         * `MainActivity` -- so an incoming call rings and can be answered with the app FULLY closed:
         * the call offer arrives on this service's session even when no Activity exists, and
         * [CallManager.onRemoteOffer] rings + posts the full-screen call notification on its own. The
         * microphone is only opened on `accept()`, which always runs from the Activity (after the user
         * taps that notification), so this service never needs a microphone foreground-service type.
         *
         * `MainActivity` gets the manager through [awaitCallManager] to drive the call buttons, and
         * observes the call state through [onCallUi] (plus the [lastCallState]/[lastCallPeer] snapshot
         * it reads when it opens straight onto an already-ringing call). [onCallUi]/[onCallError] are
         * plain assignments, like `relay.onStateChange`: a reattaching Activity overwrites them, and
         * with no Activity present the manager still rings and keeps the snapshot up to date itself.
         */
        private var callManagerDeferred = CompletableDeferred<CallManager>()
        suspend fun awaitCallManager(): CallManager = callManagerDeferred.await()

        @Volatile var lastCallState: CallState = CallState.IDLE
        @Volatile var lastCallPeer: String? = null
        var onCallUi: ((CallState, String?) -> Unit)? = null
        var onCallError: ((String) -> Unit)? = null

        /**
         * The live CallManager, for the incoming-call notification's Decline button (via
         * [CallActionReceiver]) to hang up without opening the UI. Answering goes through the
         * Activity instead (it needs the mic in the foreground), so there is no accept() here.
         */
        @Volatile var currentCallManager: CallManager? = null

        /** Owner 2026-12-02: the group voice-call engine (same service, one call of either kind at a time). */
        @Volatile var currentGroupCallManager: GroupCallManager? = null
        private val _groupCallReady = kotlinx.coroutines.flow.MutableStateFlow<GroupCallManager?>(null)
        val groupCallManagerFlow: kotlinx.coroutines.flow.StateFlow<GroupCallManager?> = _groupCallReady

        /**
         * The live-call state as a flow, for the dedicated [CallActivity] (the WhatsApp-style
         * call screen shown over the lock screen) to observe. Fed from the CallManager's onState,
         * alongside the [onCallUi] callback the in-app overlay still uses.
         */
        data class CallUiSnapshot(val state: CallState, val peer: String?)
        private val _callUi = kotlinx.coroutines.flow.MutableStateFlow(CallUiSnapshot(CallState.IDLE, null))
        val callUi: kotlinx.coroutines.flow.StateFlow<CallUiSnapshot> = _callUi

        /**
         * Real bug found 2026-11-10 (reported: sending a photo or voice note failed with "the
         * coroutine scope left the composition", and nothing sent at all): `MainActivity` used to
         * launch the actual compress+send work on `rememberCoroutineScope()`, a scope tied to the
         * ACTIVITY's own composition. Opening the system Camera/Gallery (or just Android killing
         * the Activity's process in the background on a real, memory-constrained phone) can tear
         * that composition down mid-flight, cancelling the coroutine before the send completes --
         * with no way for the send to ever finish once that happens. This service is a foreground
         * service specifically so the relay connection survives exactly that kind of background
         * killing; routing sends through its own `serviceScope` (tied to the SERVICE's lifecycle,
         * not the Activity's) means a send started here keeps running even if the screen that
         * started it gets torn down and rebuilt in the meantime. Falls back to a short-lived scope
         * only if the service somehow isn't running (should not normally happen -- MainActivity
         * always starts it before this could be called).
         */
        private var runningInstance: ChatForegroundService? = null
        fun launchDurable(block: suspend () -> Unit) {
            val scope = runningInstance?.serviceScope ?: CoroutineScope(SupervisorJob() + Dispatchers.IO)
            scope.launch { block() }
        }
    }

    private val binder = object : Binder() {}
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val main = Handler(Looper.getMainLooper())
    private var updateCheckJob: Job? = null

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onCreate() {
        super.onCreate()
        runningInstance = this
        createNotificationChannels()
        // startForeground must happen synchronously in onCreate (Android requires it within a
        // few seconds of the start request) -- but ChatSession's own constructor does blocking
        // SQLCipher/Keystore disk I/O, so building it here on the main thread risked an ANR on a
        // slow first run (found 2026-11-09). It moves to serviceScope/IO below instead.
        // Explicit type: the manifest also lists microphone (for calls), and a bare startForeground
        // would ask for every listed type -- refused when the service starts in the background.
        // Audit 2026-12-28 (emulator log): when Android restarts this sticky service on its own while the
        // app is in the background (e.g. after a crash), Android 12+ may refuse startForeground and the
        // refusal crashed the app again in a loop. Now the service just stops; opening the app starts it.
        try {
            startForeground(CONNECTION_NOTIFICATION_ID, buildConnectionNotification(), android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING)
        } catch (e: android.app.ForegroundServiceStartNotAllowedException) {
            if (runningInstance === this) runningInstance = null
            stopSelf()
            return
        }

        // STAGE A (embedded Tor): start Tor and let it bootstrap in the background so we can confirm
        // on a real phone that the native lib loads and Tor reaches the network. Not yet wired to the
        // relay connection -- that is the next stage.
        TorManager.start(this)

        // Audit 2026-11-12: plaintext media temp files (camera photo, voice recording, voice
        // playback) left behind by a crash or a killed process, plus an already-installed update
        // download. The process just started, so none of them is in use.
        serviceScope.launch {
            cacheDir.listFiles { f ->
                f.name.startsWith("camera-") || f.name.startsWith("voice-rec-") ||
                    f.name.startsWith("voice-play-") || f.name.startsWith("video-play-") ||
                    f.name.startsWith("videorec-") || f.name.startsWith("share-") || // privacy audit 2026-12-16
                    f.name == "fcyber-chat-update.apk"
            }?.forEach { it.delete() }
        }

        serviceScope.launch {
            if (!sessionDeferred.isCompleted) {
                val s = openSessionWhenUnlocked()
                s.onIncomingMessage = { thread -> if (!s.isMuted(thread)) postNewMessageNotification() } // owner 2026-12-02: silenced chats don't notify
                // The ONE CallManager lives here (see awaitCallManager's doc). Wiring s.onCallSignal
                // here -- not in MainActivity -- is what lets a call ring with the app fully closed.
                val cm = CallManager(
                    appContext = applicationContext,
                    sendSignal = { to, kind, id, payload ->
                        launchDurable { s.sendCallSignal(to, kind, id, payload) }
                    },
                    onState = { st, p ->
                        setMicForeground(st == CallState.OUTGOING || st == CallState.CONNECTING || st == CallState.CONNECTED)
                        lastCallState = if (st == CallState.ENDED) CallState.IDLE else st
                        lastCallPeer = if (lastCallState == CallState.IDLE) null else p
                        onCallUi?.invoke(st, p)
                        _callUi.value = CallUiSnapshot(lastCallState, lastCallPeer)
                    },
                    onError = { msg -> onCallError?.invoke(msg) },
                    isBusyElsewhere = { (currentGroupCallManager?.state ?: GroupCallUi.State.IDLE) != GroupCallUi.State.IDLE },
                    relayIce = {
                        s.currentTurn()?.let { t ->
                            t.urls.map { u ->
                                PeerConnection.IceServer.builder(u).setUsername(t.user).setPassword(t.pass)
                                    // our coturn uses a self-signed cert on 443; the media is end-to-end
                                    // encrypted independently (FrameCryptor), this TLS only disguises it
                                    .setTlsCertPolicy(PeerConnection.TlsCertPolicy.TLS_CERT_POLICY_INSECURE_NO_CHECK)
                                    .createIceServer()
                            }
                        }
                    },
                )
                // Call signalling arrives on a background coroutine; hop to the main thread before
                // touching the CallManager (its state is also read/written by the UI there).
                s.onCallSignal = { sender, signal ->
                    main.post {
                        when (signal.kind) {
                            CallWire.Kind.OFFER -> cm.onRemoteOffer(sender, signal.callId, signal.payload)
                            // Audit 12: everything but a new offer must come from the person the call is with.
                            CallWire.Kind.ANSWER -> if (cm.isCurrentPeer(sender)) cm.onRemoteAnswer(signal.callId, signal.payload)
                            CallWire.Kind.ICE -> if (cm.isCurrentPeer(sender)) cm.onRemoteIce(signal.callId, signal.payload)
                            CallWire.Kind.HANGUP, CallWire.Kind.BUSY -> if (cm.isCurrentPeer(sender)) cm.onRemoteHangup(signal.callId)
                        }
                    }
                }
                currentCallManager = cm
                if (!callManagerDeferred.isCompleted) callManagerDeferred.complete(cm)
                // Owner 2026-12-02: group voice calls (mesh over the same TURN relay).
                val gcm = GroupCallManager(
                    appContext = applicationContext,
                    selfUuid = s.uuid,
                    sendSignal = { to, kind, callId, gid, payload ->
                        val rec = com.fcyber.chat.core.wire.GroupCallWire.encode(kind, callId, gid, payload)
                        s.keepRelayWarm(120_000L) // 2026-12-26: the next signals of this call leave on ready Tor connections
                        launchDurable { runCatching { s.sendGroupCallSignal(to, rec, gid) } }
                    },
                    membersOf = { gid -> s.groupMembersExceptMe(gid) },
                    relayIce = {
                        s.currentTurn()?.let { t ->
                            t.urls.map { u ->
                                PeerConnection.IceServer.builder(u).setUsername(t.user).setPassword(t.pass)
                                    .setTlsCertPolicy(PeerConnection.TlsCertPolicy.TLS_CERT_POLICY_INSECURE_NO_CHECK)
                                    .createIceServer()
                            }
                        }
                    },
                    isBusyElsewhere = { cm.currentState != CallState.IDLE },
                    onError = { msg -> onCallError?.invoke(msg) },
                )
                s.onGroupCallSignal = { sender, sig -> gcm.onSignal(sender, sig) }
                s.onStrictReject = { postStrictRejectNotification() }
                currentGroupCallManager = gcm
                _groupCallReady.value = gcm
                serviceScope.launch {
                    gcm.ui.collect { ui ->
                        main.post {
                            setMicForeground(ui.state == GroupCallUi.State.ACTIVE || lastCallState.let { it == CallState.OUTGOING || it == CallState.CONNECTING || it == CallState.CONNECTED })
                            if (ui.state == GroupCallUi.State.RINGING) postGroupCallNotification() else cancelGroupCallNotification()
                        }
                    }
                }
                // Wait for embedded Tor to finish bootstrapping before the first relay attempt, so it
                // connects over a live Tor circuit at once instead of failing/retrying while Tor rises.
                PqTunnelGate.load(applicationContext)
                TorManager.awaitReady()
                s.relay.connect()
                sessionDeferred.complete(s)
            }
        }

        updateCheckJob = serviceScope.launch {
            // So the manifest anti-rollback check can read/save the newest trusted version (audit 2026-12-17).
            PqTunnelGate.load(applicationContext)
            while (true) {
                try {
                    val info = UpdateCheck.fetch()
                    if (info != null && info.versionCode > BuildConfig.VERSION_CODE) postUpdateNotification(info)
                } catch (_: Exception) {
                    // a failed check just tries again next interval, never crashes the service
                }
                delay(UPDATE_CHECK_INTERVAL_MS)
            }
        }
    }

    /**
     * Owner-reported 2026-12-01: the service crashed (KeyStoreException DEVICE_LOCKED) when Android
     * started it while the phone was locked -- after an update, a reboot, or a restart in the
     * background. The database key is deliberately usable only on an unlocked phone, so instead of
     * crashing we wait for the unlock and then open it. Any other failure is retried with backoff
     * rather than killing the always-on service.
     */
    private suspend fun openSessionWhenUnlocked(): ChatSession {
        val km = getSystemService(android.app.KeyguardManager::class.java)
        var backoff = 2_000L
        while (true) {
            while (km?.isDeviceLocked == true) delay(2_000L)
            // Owner 2026-12-28: this phone handed its account to a new phone. Never create a new account
            // behind the owner's back: wait until they choose "start a new account" on this phone.
            if (com.fcyber.chat.core.store.ChatStorage.accountMoved(applicationContext)) {
                runCatching { com.fcyber.chat.core.store.ChatStorage.wipeAfterMove(applicationContext) }
                // Nothing to run here any more: no "connected" notification for an account that is gone.
                // Starting a new account kills the process, and the next start brings the service back.
                withContext(Dispatchers.Main) {
                    runCatching { stopForeground(android.app.Service.STOP_FOREGROUND_REMOVE) }
                    stopSelf()
                }
                kotlinx.coroutines.awaitCancellation()
            }
            try {
                return withContext(Dispatchers.IO) { ChatSession(applicationContext) }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                delay(backoff)
                backoff = minOf(backoff * 2, 60_000L)
            }
        }
    }

    private fun createNotificationChannels() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CONNECTION_CHANNEL_ID, AppLang.t(this, "Conexión", "Connection"), NotificationManager.IMPORTANCE_MIN),
        )
        nm.createNotificationChannel(
            NotificationChannel(ALERTS_CHANNEL_ID, AppLang.t(this, "Mensajes y actualizaciones", "Messages and updates"), NotificationManager.IMPORTANCE_DEFAULT),
        )
        nm.createNotificationChannel(
            NotificationChannel(CALLS_CHANNEL_ID, AppLang.t(this, "Llamadas", "Calls"), NotificationManager.IMPORTANCE_HIGH).apply {
                description = AppLang.t(this@ChatForegroundService, "Avisa de una llamada de voz entrante", "Tells you about an incoming call")
                setSound(null, null) // CallManager rings; this channel only pops the call up on screen
                enableVibration(false)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            },
        )
    }

    private var micForeground = false

    /**
     * Owner 2026-12-02: the other side stopped hearing you when you switched to another app. Since
     * Android 11 the mic only works in the background for a foreground service of type MICROPHONE,
     * and ours was only REMOTE_MESSAGING. While a call is live the service adds MICROPHONE (the call
     * was placed/answered from the app's own screen, which Android requires for this); back to
     * messaging-only when it ends. A refusal is swallowed -- the call still works with the app open.
     */
    private fun setMicForeground(on: Boolean) {
        if (on == micForeground) return
        val type = android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING or
            (if (on) android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0)
        try {
            startForeground(CONNECTION_NOTIFICATION_ID, buildConnectionNotification(), type)
            micForeground = on
        } catch (_: Exception) {
        }
    }

    private fun buildConnectionNotification(): Notification {
        val openIntent = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CONNECTION_CHANNEL_ID)
            .setContentTitle(AppLang.t(this, "FCyber Chat conectado", "FCyber Chat connected"))
            .setSmallIcon(R.drawable.ic_notification)
            .setOngoing(true)
            .setContentIntent(openIntent)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .build()
    }

    /** Never names the sender or shows the text -- only that something arrived. */
    /** Owner 2026-12-02: an incoming group call while the app may be closed -- content-free, opens the app. */
    private fun postGroupCallNotification() {
        val openIntent = PendingIntent.getActivity(this, 3, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val notif = NotificationCompat.Builder(this, CALLS_CHANNEL_ID)
            .setContentTitle("FCyber Chat")
            .setContentText(AppLang.t(this, "Llamada grupal entrante", "Incoming group call"))
            .setSmallIcon(R.drawable.ic_notification)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setOngoing(true)
            .setFullScreenIntent(openIntent, true)
            .setContentIntent(openIntent)
            .build()
        runCatching { getSystemService(NotificationManager::class.java).notify(GROUP_CALL_NOTIFICATION_ID, notif) }
    }

    private fun cancelGroupCallNotification() {
        runCatching { getSystemService(NotificationManager::class.java).cancel(GROUP_CALL_NOTIFICATION_ID) }
    }

    private fun postNewMessageNotification() {
        val openIntent = PendingIntent.getActivity(
            this, 1,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val notif = NotificationCompat.Builder(this, ALERTS_CHANNEL_ID)
            .setContentTitle("FCyber Chat")
            .setContentText(AppLang.t(this, "Tienes un mensaje nuevo", "You have a new message"))
            .setSmallIcon(R.drawable.ic_notification)
            .setAutoCancel(true)
            .setContentIntent(openIntent)
            .build()
        getSystemService(NotificationManager::class.java).notify(NEW_MESSAGE_NOTIFICATION_ID, notif)
    }

    private fun postStrictRejectNotification() {
        val notif = NotificationCompat.Builder(this, ALERTS_CHANNEL_ID)
            .setContentTitle(AppLang.t(this, "Un mensaje fue rechazado", "A message was refused"))
            .setContentText(AppLang.t(this, "Un contacto escribe con una versión sin el sobre poscuántico. Pídele que actualice la app.", "A contact is writing from a version without the post-quantum envelope. Ask them to update the app."))
            .setStyle(NotificationCompat.BigTextStyle().bigText(AppLang.t(this, "Un contacto escribe con una versión sin el sobre poscuántico y su mensaje no se mostró. Pídele que actualice la app.", "A contact is writing from a version without the post-quantum envelope and their message was not shown. Ask them to update the app.")))
            .setSmallIcon(R.drawable.ic_notification)
            .setAutoCancel(true)
            .build()
        getSystemService(NotificationManager::class.java).notify(STRICT_REJECT_NOTIFICATION_ID, notif)
    }

    private fun postUpdateNotification(info: UpdateInfo) {
        val downloadIntent = PendingIntent.getActivity(
            this, 2,
            // Privacy audit 2026-12-16: open the app (which downloads over Tor), never the browser (direct IP).
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val notif = NotificationCompat.Builder(this, ALERTS_CHANNEL_ID)
            .setContentTitle(AppLang.t(this, "Hay una versión nueva de FCyber Chat", "A new version of FCyber Chat is available"))
            .setContentText(AppLang.t(this, "Toca para descargarla (${info.versionName})", "Tap to download it (${info.versionName})"))
            .setSmallIcon(R.drawable.ic_notification)
            .setAutoCancel(true)
            .setContentIntent(downloadIntent)
            .build()
        getSystemService(NotificationManager::class.java).notify(UPDATE_NOTIFICATION_ID, notif)
    }

    override fun onDestroy() {
        updateCheckJob?.cancel()
        if (runningInstance === this) runningInstance = null
        super.onDestroy()
    }
}
