@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.fcyber.chat.app

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Settings
import androidx.compose.ui.res.painterResource
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.foundation.background
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.fcyber.chat.core.crypto.ChatError
import com.fcyber.chat.core.net.RelayState
import com.fcyber.chat.core.store.ChatStorage
import com.fcyber.chat.core.store.ConsentStore
import com.fcyber.chat.core.store.MessageRequestStore
import com.fcyber.chat.core.store.ProfileStore
import com.fcyber.chat.core.wire.BundleWire
import com.fcyber.chat.core.wire.QrWire
import com.fcyber.chat.feature.chat.ChatFilter
import com.fcyber.chat.feature.chat.ChatKey
import com.fcyber.chat.feature.chat.ChatListItem
import com.fcyber.chat.feature.chat.ChatListScreen
import com.fcyber.chat.feature.chat.ChatStrings
import com.fcyber.chat.feature.chat.ConversationScreen
import com.fcyber.chat.feature.chat.CreateGroupScreen
import com.fcyber.chat.feature.chat.GroupMemberOption
import com.fcyber.chat.feature.chat.GroupMemberRow
import com.fcyber.chat.feature.chat.ManageGroupScreen
import com.fcyber.chat.feature.messaging.Preview
import com.fcyber.chat.feature.onboarding.OnboardingKey
import com.fcyber.chat.feature.onboarding.OnboardingScreen
import com.fcyber.chat.feature.onboarding.OnboardingStrings
import com.fcyber.chat.feature.onboarding.CONSENT_VERSION
import com.fcyber.chat.feature.onboarding.ReconsentDialog
import com.fcyber.chat.feature.settings.SettingsKey
import com.fcyber.chat.feature.settings.SettingsStrings
import com.fcyber.chat.feature.qr.MyQrScreen
import com.fcyber.chat.feature.qr.ScanQrScreen
import com.fcyber.chat.feature.settings.SettingsScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

/**
 * Single activity (PRODUCTION_PLAN.md B.1). FLAG_SECURE is set here, before any screen content, so
 * it covers every screen this app ever shows -- blocks screenshots and casting/non-secure display
 * mirroring (PRODUCTION_PLAN.md C7, B.8).
 *
 * Theme/language/TTL state here is in-memory only (`remember`, not `ProfileStore`) -- that part of
 * A10 (persisting the owner's own choices) is still pending; see docs/PINS.md. What IS real as of
 * A10 (2026-11-08): on launch, this opens the real Keystore-backed `ChatStorage` (A6), builds the
 * real hybrid identity and a bootstrap prekey bundle, connects `RelayClient` to the real deployed
 * staging server (docs/PHASE_A_RESULTS.md), and publishes that bundle -- `ChatSession.kt` has the
 * full wiring and the reasoning for not routing it through `:core:crypto`'s `Account` type.
 */
class MainActivity : ComponentActivity() {
    /** What to run once the phone's own unlock screen (transfer) comes back OK. */
    private var pendingUnlockAction: (() -> Unit)? = null
    // Owner 2026-12-02: a video call's camera runs only while one of our screens is visible.
    override fun onStart() { super.onStart(); CallManager.uiShown(); uiVisible.value = true }
    override fun onStop() { CallManager.uiHidden(); uiVisible.value = false; super.onStop() }

    // 2026-12-26: while the app is on screen, keep Tor connections to the relay ready so a message
    // or a call leaves at once (see RelayClient.keepWarm). Off the screen nothing is kept open.
    private val uiVisible = kotlinx.coroutines.flow.MutableStateFlow(false)

    // Owner 2026-11-28: a tapped invite link (App Link https://.../add#CHAT1:... , or the
    // fcyberchat://add fallback) arrives as this Activity's intent. We stash the whole URL here --
    // the CHAT1 token is in the fragment -- and the composition adds the contact once the session
    // and relay are ready, through the very same addContactFromQr() path that scanning uses.
    private val pendingDeepLink = androidx.compose.runtime.mutableStateOf<String?>(null)

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        captureDeepLink(intent)
    }

    private fun captureDeepLink(intent: android.content.Intent?) {
        val data = intent?.dataString ?: return
        if (data.contains(QrWire.QR_PREFIX)) pendingDeepLink.value = data
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        captureDeepLink(intent)
        // Lock-screen answering is handled by the dedicated CallActivity, not here -- MainActivity
        // deliberately never shows over the lock screen, so the chat list is never exposed there.
        window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        // Audit 14 (2026-12-28): other apps' overlays ("draw over other apps") are hidden while this
        // window shows, so none can cover the chat with a fake layer or steer a tap (minSdk 31 = API 31+).
        window.setHideOverlayWindows(true)
        setContent { NoKeyboardLearning {
            val notificationPermissionLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
                androidx.activity.result.contract.ActivityResultContracts.RequestPermission(),
            ) { /* a denial just means the connected/new-message notifications stay invisible -- the service and relay still run */ }
            LaunchedEffect(Unit) {
                if (android.os.Build.VERSION.SDK_INT >= 33) {
                    notificationPermissionLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                }
            }

            // Owner 2026-11-29 ("la llamada bloqueada solo sonaba, no aparecía en pantalla"): on
            // Android 14+ the full-screen intent that makes an incoming call wake the screen and show
            // Answer/Decline is NOT auto-granted anymore -- it must be enabled once in settings.
            // Send the user there while it is missing; once granted this stops firing.
            val fullScreenIntentSettings = androidx.activity.compose.rememberLauncherForActivityResult(
                androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult(),
            ) { }
            LaunchedEffect(Unit) {
                if (android.os.Build.VERSION.SDK_INT >= 34) {
                    val nm = getSystemService(android.app.NotificationManager::class.java)
                    if (nm != null && !nm.canUseFullScreenIntent()) {
                        runCatching {
                            fullScreenIntentSettings.launch(
                                android.content.Intent(
                                    android.provider.Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT,
                                    android.net.Uri.parse("package:$packageName"),
                                ),
                            )
                        }
                    }
                }
            }

            // Starts from the last saved language (not always "es"), so the screen and notifications never
            // flip to Spanish for a moment while the profile loads.
            var lang by remember { mutableStateOf(AppLang.stored(applicationContext) ?: "es") }
            // Audit 2026-12-29: ~75 screen texts here were Spanish only, even for people who chose English.
            fun tr(es: String, en: String): String = if (lang == "es") es else en
            androidx.compose.runtime.SideEffect { AppLang.set(applicationContext, lang) }
            var themeModeStr by remember { mutableStateOf("auto") }
            var accentStr by remember { mutableStateOf("teal") }
            var ttlSeconds by remember { mutableStateOf(30) }
            // Real bug found 2026-11-10 (reported: a photo picked from the camera or gallery
            // "selecciona pero nunca se envía", with zero error shown): opening an external
            // Camera/Gallery activity can get this Activity killed in the background on a real,
            // memory-constrained phone. The ActivityResult callback still fires correctly when the
            // user returns (that part of the API is designed to survive process death) -- but
            // plain `remember` does NOT survive it, so by the time the callback ran, `currentPeer`
            // (and `screen`) had silently reset to their initial defaults, and `handlePickedImage`
            // below found no peer to send to and did nothing, with no exception to report. Same
            // reasoning applies to voice notes (`isRecordingVoice`/`recordingSecondsLeft` don't
            // need this -- recording never leaves this Activity to another one).
            var screen by rememberSaveable { mutableStateOf("home") }
            // Audit 2026-12-29: the phone's Back button closed the whole app from any inner screen (Settings,
            // a chat...). It now does what the back arrow in the top bar does.
            androidx.activity.compose.BackHandler(enabled = screen != "home") {
                screen = if (screen == "managegroup" || screen == "rekey") "conversation" else "home"
            }
            // All/Groups/Direct filter + its three-dot overflow menu for the chat list (owner
            // feedback 2026-11-23: the chip row distorted the screen; moved into the ⋮ menu).
            var chatFilter by rememberSaveable { mutableStateOf(ChatFilter.ALL) }
            var chatMenuOpen by remember { mutableStateOf(false) }
            // Which tab the unified QR screen shows: 0 = Mi código, 1 = Escanear (owner 2026-11-30,
            // WhatsApp-style: "Mi QR" and the scanner used to be two separate places).
            var qrTab by rememberSaveable { mutableStateOf(0) }
            // Only "All" is sticky. Groups/Direct are temporary: 30 s after choosing one, snap back to
            // All on its own (owner 2026-11-23). Otherwise a phone left filtered on Groups with no groups
            // shows an empty list, as if there were no contacts at all. Any re-pick restarts the 30 s
            // (the effect is keyed on chatFilter); going back to All cancels it (the branch does nothing).
            LaunchedEffect(chatFilter) {
                if (chatFilter != ChatFilter.ALL) {
                    delay(30_000L)
                    chatFilter = ChatFilter.ALL
                }
            }

            // Owner decision 2026-11-10: replaces the old permanent "los mensajes se borran..."
            // notice that used to repeat on every single conversation screen -- a small, temporary
            // banner on the home screen, once per app open, instead of a fixed line shown forever
            // everywhere. `remember` (not rememberSaveable, not hoisted into the home-screen branch
            // itself) so it starts true exactly once per cold start/process, regardless of how many
            // times the user navigates back to "home" afterward, and resets on the next real launch.
            var mostrarAvisoInicio by remember { mutableStateOf(true) }
            LaunchedEffect(Unit) {
                delay(4000)
                mostrarAvisoInicio = false
            }
            var alias by remember { mutableStateOf("") }

            var session by remember { mutableStateOf<ChatSession?>(null) }
            LaunchedEffect(session) {
                val s = session ?: return@LaunchedEffect
                uiVisible.collectLatest { visible ->
                    if (!visible) { s.stopRelayWarm(); return@collectLatest }
                    while (true) { s.keepRelayWarm(90_000L); delay(60_000L) }
                }
            }
            var relayState by remember { mutableStateOf<RelayState>(RelayState.Disconnected) }
            var qrText by remember { mutableStateOf<String?>(null) }
            // Bumped when our invitation pass was used or changed, so a fresh link/QR is built.
            var inviteRev by remember { mutableStateOf(0) }
            // "Solicitudes de mensaje" (owner 2026-12-02): strangers who wrote without a valid link.
            var requests by remember { mutableStateOf(listOf<MessageRequestStore.Request>()) }
            var startupError by remember { mutableStateOf<String?>(null) }
            var contacts by remember { mutableStateOf(listOf<ChatListItem>()) }
            var scanError by remember { mutableStateOf<String?>(null) }
            var scanAttempt by remember { mutableStateOf(0) }
            var updateInfo by remember { mutableStateOf<UpdateInfo?>(null) }
            var profileLoaded by remember { mutableStateOf(false) }
            var needsOnboarding by remember { mutableStateOf(false) }
            // Owner 2026-12-28: shown once after an account with data was wiped (see ChatStorage.resetAndOpen).
            var showResetNotice by remember { mutableStateOf(false) }
            // Owner 2026-12-28 ("Transferir a teléfono nuevo"): this phone handed its account over / is receiving one.
            var accountMovedHere by remember { mutableStateOf(ChatStorage.accountMoved(applicationContext)) }
            var transferInActive by remember { mutableStateOf(false) }
            var movedNotes by remember { mutableStateOf<Set<String>>(emptySet()) }
            val unlockLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
                androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult(),
            ) { r -> if (r.resultCode == android.app.Activity.RESULT_OK) pendingUnlockAction?.invoke(); pendingUnlockAction = null }
            /** Asks for the phone's own unlock (PIN/pattern/fingerprint) before [onOk]; a phone with no lock just continues. */
            fun requireUnlock(onOk: () -> Unit) {
                val km = getSystemService(android.app.KeyguardManager::class.java)
                @Suppress("DEPRECATION")
                val i = if (km?.isDeviceSecure == true) km.createConfirmDeviceCredentialIntent(
                    if (lang == "es") "Confirma que eres tú" else "Confirm it's you",
                    if (lang == "es") "Para transferir tu cuenta a otro teléfono" else "To transfer your account to another phone",
                ) else null
                if (i == null) onOk() else { pendingUnlockAction = onOk; unlockLauncher.launch(i) }
            }
            var consentAccepted by remember { mutableStateOf(false) }
            var currentPeer by rememberSaveable { mutableStateOf<String?>(null) }
            // Audit 11: the contact whose changed key is being confirmed by scanning their QR ("rekey" screen).
            var keyScanPeer by rememberSaveable { mutableStateOf<String?>(null) }
            var draft by rememberSaveable { mutableStateOf("") }
            var quotingMid by rememberSaveable { mutableStateOf<String?>(null) }
            var disappearTick by remember { mutableStateOf(0) }
            var sendError by remember { mutableStateOf<String?>(null) }
            var renamingPeer by remember { mutableStateOf<String?>(null) }
            var renameDraft by remember { mutableStateOf("") }
            var renameFullDraft by remember { mutableStateOf("") }
            var updating by remember { mutableStateOf(false) }
            var updateError by remember { mutableStateOf<String?>(null) }
            var showLegalDialog by remember { mutableStateOf(false) }
            // v4 (2026-12-27): someone who accepted an older version of the terms is asked again.
            var needsReconsent by remember { mutableStateOf(false) }

            val context = LocalContext.current
            val coroutineScope = rememberCoroutineScope()

            // ---- live voice call (first version: app open on both sides) --------------------------
            // Seed from the service snapshot so a cold start FROM a ringing call already knows it is
            // in a call on the first frame -- otherwise the LaunchedEffect(callState) below would first
            // see IDLE and switch OFF the show-over-lock-screen that onCreate just turned on.
            var callState by remember {
                mutableStateOf(
                    if (ChatForegroundService.lastCallState == CallState.ENDED) CallState.IDLE
                    else ChatForegroundService.lastCallState,
                )
            }
            var callPeer by remember { mutableStateOf(if (callState == CallState.IDLE) null else ChatForegroundService.lastCallPeer) }
            var callMuted by remember { mutableStateOf(false) }
            var callSpeaker by remember { mutableStateOf(false) }
            var pendingCallPeer by remember { mutableStateOf<String?>(null) }
            // The CallManager now lives in ChatForegroundService (so a call rings / can be answered
            // with the app fully closed). This Activity obtains it from the service below once ready
            // and drives the call buttons through it; null until then. Its state is observed via
            // ChatForegroundService.onCallUi (wired in the same effect).
            var callManager by remember { mutableStateOf<CallManager?>(null) }
            var pendingCallVideo by remember { mutableStateOf(false) }
            fun hasPerm(p: String) = androidx.core.content.ContextCompat.checkSelfPermission(context, p) ==
                android.content.pm.PackageManager.PERMISSION_GRANTED
            val callPermLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
                androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions(),
            ) { _ ->
                val p = pendingCallPeer
                pendingCallPeer = null
                // The mic is required; the camera is not (without it the video call still goes, our
                // side just sends no picture).
                if (hasPerm(android.Manifest.permission.RECORD_AUDIO) && p != null) callManager?.startCall(p, pendingCallVideo)
                else sendError = if (lang == "es") "Se necesita permiso del micrófono para llamar" else "Microphone permission is needed to call"
            }
            /** Owner 2026-12-02: [video] = videollamada (1:1). */
            fun startCallWithPermission(peerUuid: String, video: Boolean = false) {
                val need = buildList {
                    if (!hasPerm(android.Manifest.permission.RECORD_AUDIO)) add(android.Manifest.permission.RECORD_AUDIO)
                    if (video && !hasPerm(android.Manifest.permission.CAMERA)) add(android.Manifest.permission.CAMERA)
                }
                if (need.isEmpty()) {
                    callManager?.startCall(peerUuid, video)
                } else {
                    pendingCallPeer = peerUuid
                    pendingCallVideo = video
                    callPermLauncher.launch(need.toTypedArray())
                }
            }
            // Answering: the mic is required (2026-12-17: before this, answering on a fresh install
            // never asked for it, so the call connected with no audio from our side). The camera is
            // optional for a video call -- answer either way, our side just sends no picture.
            val acceptPermLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
                androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions(),
            ) { _ ->
                if (hasPerm(android.Manifest.permission.RECORD_AUDIO)) callManager?.accept()
                else sendError = if (lang == "es") "Se necesita permiso del micrófono para contestar" else "Microphone permission is needed to answer"
            }
            // ---- group voice calls (owner 2026-12-02) ----
            var pendingMicAction by remember { mutableStateOf<(() -> Unit)?>(null) }
            val micLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
                androidx.activity.result.contract.ActivityResultContracts.RequestPermission(),
            ) { granted ->
                val a = pendingMicAction
                pendingMicAction = null
                if (granted) a?.invoke() else sendError = tr("Se necesita permiso del micrófono para la llamada", "The call needs microphone permission")
            }
            fun withMicPermission(action: () -> Unit) {
                if (hasPerm(android.Manifest.permission.RECORD_AUDIO)) action()
                else { pendingMicAction = action; micLauncher.launch(android.Manifest.permission.RECORD_AUDIO) }
            }
            val groupCallManager by ChatForegroundService.groupCallManagerFlow.collectAsState()
            val groupCallUi = groupCallManager?.ui?.collectAsState()?.value ?: GroupCallUi()
            var groupMuted by remember { mutableStateOf(false) }
            var groupSpeaker by remember { mutableStateOf(true) }
            LaunchedEffect(groupCallUi.state) {
                if (groupCallUi.state == GroupCallUi.State.IDLE) { groupMuted = false; groupSpeaker = true }
            }

            fun acceptCall() {
                val need = buildList {
                    if (!hasPerm(android.Manifest.permission.RECORD_AUDIO)) add(android.Manifest.permission.RECORD_AUDIO)
                    if (callManager?.incomingIsVideo == true && !hasPerm(android.Manifest.permission.CAMERA)) add(android.Manifest.permission.CAMERA)
                }
                if (need.isEmpty()) callManager?.accept() else acceptPermLauncher.launch(need.toTypedArray())
            }
            // The call-UI callbacks are static fields on the service (they must survive this Activity
            // so the service can reach the on-screen UI). Clear them when this composition leaves so a
            // destroyed Activity is not held alive through them -- the CallManager keeps ringing and
            // updating its snapshot on its own, and the next Activity re-registers these on attach.
            DisposableEffect(Unit) {
                onDispose {
                    ChatForegroundService.onCallUi = null
                    ChatForegroundService.onCallError = null
                }
            }

            // Same reasoning as scanErrorLabel's "network_error" case further down: never show a
            // raw exception's own .message (technical, often long) -- ChatSession already
            // normalizes a connectivity failure to ChatError("network_error") before it gets here.
            fun friendlySendError(prefix: String, e: Throwable): String =
                if (e.message == "network_error") tr("No hay conexión a internet. Conéctate y vuelve a intentarlo.", "No internet connection. Connect and try again.")
                else "$prefix: ${e::class.simpleName}: ${e.message ?: tr("(sin mensaje)", "(no message)")}"

            var imageError by remember { mutableStateOf<String?>(null) }

            // Real bug found 2026-11-10 (reported: picking/taking a photo "selecciona pero nunca
            // se envía", no error shown): opening the system Camera or Gallery app can get this
            // Activity's whole process killed in the background on a real, memory-constrained
            // phone. The ActivityResult callback below still fires correctly on return (that part
            // of the API is designed to survive process death), but `session` takes a moment to
            // reconnect after a cold restart (ChatForegroundService.awaitSession() again) -- the
            // OLD code called handlePickedImage() straight from the callback and silently did
            // nothing if `session`/`currentPeer` weren't ready yet at that exact instant, with no
            // exception to report. `pendingImageUri` is Parcelable and `rememberSaveable`, so it
            // survives the same process death the callback does, and this effect just waits for
            // session+peer to be ready before actually processing it -- however long that takes.
            var pendingImageUri by rememberSaveable { mutableStateOf<android.net.Uri?>(null) }

            // Real bug found 2026-11-10 (reported: "the coroutine scope left the composition",
            // nothing sent): this LaunchedEffect's own coroutine is tied to ITS keys
            // (session/currentPeer/pendingImageUri) -- clearing pendingImageUri as the first
            // step, right here inside the effect it's a key of, cancels and restarts the effect
            // immediately, aborting whatever compress/send call was already in flight. The actual
            // work now runs on ChatForegroundService.launchDurable instead, which survives both
            // that restart and the Activity being torn down entirely -- this effect's only job is
            // deciding WHEN it's safe to hand the picked photo off, not doing the work itself.
            LaunchedEffect(session, currentPeer, pendingImageUri) {
                val s = session
                val peer = currentPeer
                val uri = pendingImageUri
                if (s != null && peer != null && uri != null) {
                    pendingImageUri = null
                    imageError = null
                    // Diagnostic instrumentation added 2026-11-10: after several real-device
                    // reports of "selecciona pero nunca se envía" that survived multiple targeted
                    // fixes, this now distinguishes "nothing happened" from "it failed with X"
                    // from "it actually worked" -- `catch (e: Exception)` alone misses
                    // OutOfMemoryError (a real risk decoding a large camera photo's bitmap, even
                    // with inSampleSize) and any other non-Exception Throwable, so those were
                    // being silently swallowed by the coroutine machinery with nothing shown here.
                    ChatForegroundService.launchDurable {
                        try {
                            val compressed = ImageCodec.compress(context.contentResolver, uri, com.fcyber.chat.core.wire.InnerWire.MAX_IMAGE_BYTES)
                            if (compressed == null) {
                                imageError = tr("No se pudo preparar esa foto (el archivo puede estar dañado o no ser una imagen)", "That photo could not be prepared (the file may be damaged or not a picture)")
                            } else {
                                // A group thread fans the photo out (B.7); a 1:1 thread sends over its single session.
                                val gid = groupIdFromThreadKey(peer)
                                if (gid != null) s.sendGroupImage(gid, compressed) else s.sendImage(peer, compressed)
                                // Owner decision 2026-11-10: the "✓ Foto enviada" diagnostic text
                                // was only ever meant to tell success from silent failure while
                                // chasing the real bug (found and fixed) -- it had no way to clear
                                // itself, so it just sat on screen forever. Now that send+receive
                                // are both confirmed working, a successful send says nothing at all.
                            }
                        } catch (e: Throwable) {
                            imageError = friendlySendError(tr("No se pudo enviar la foto", "Could not send the photo"), e)
                        } finally {
                            // Audit 2026-11-12: a photo taken with the camera was written to the
                            // cache dir and never deleted -- a plaintext copy of every photo sent.
                            context.cacheDir.listFiles { f -> f.name.startsWith("camera-") }?.forEach { it.delete() }
                        }
                    }
                }
            }

            val pickImageLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
                androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia(),
            ) { uri -> if (uri != null) pendingImageUri = uri }

            // Owner-reported bug 2026-11-09: the photo button only opened the gallery picker,
            // never offered a camera. TakePicture() needs a destination Uri up front (unlike the
            // gallery picker, which returns one) -- the file lives in the app's own cache dir
            // (covered by the existing FileProvider's "." cache-path, same one update installs
            // use) and is only ever read back as bytes, then left for the OS to reclaim like any
            // other cache file; it is never a second long-lived copy of the sent photo.
            // Also `rememberSaveable` for the same process-death reason as pendingImageUri above.
            var pendingCameraUri by rememberSaveable { mutableStateOf<android.net.Uri?>(null) }
            val takePhotoLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
                androidx.activity.result.contract.ActivityResultContracts.TakePicture(),
            ) { success ->
                if (success) pendingImageUri = pendingCameraUri
                // Audit 19 (2026-12-28): a cancelled or failed shot left its (possibly partly written)
                // camera-*.jpg in the cache until the next app start. Delete it now.
                else context.cacheDir.listFiles { f -> f.name.startsWith("camera-") }?.forEach { it.delete() }
            }

            // ---- owner 2026-12-02: documents and short videos ----
            var mediaError by remember { mutableStateOf<String?>(null) }
            fun readUri(uri: android.net.Uri): ByteArray? = try {
                context.contentResolver.openInputStream(uri)?.use { input ->
                    // Read at most one byte over the limit, so a huge file is refused without loading it all.
                    val limit = com.fcyber.chat.core.wire.InnerWire.MAX_FILE_BYTES + 1
                    val buf = java.io.ByteArrayOutputStream()
                    val chunk = ByteArray(64 * 1024)
                    while (buf.size() < limit) {
                        val n = input.read(chunk, 0, minOf(chunk.size, limit - buf.size()))
                        if (n < 0) break
                        buf.write(chunk, 0, n)
                    }
                    buf.toByteArray()
                }
            } catch (_: Exception) { null }
            fun uriName(uri: android.net.Uri): String = try {
                context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                    if (c.moveToFirst()) c.getString(0) else null
                }
            } catch (_: Exception) { null } ?: "documento"
            fun sendMedia(isVideo: Boolean, bytes: ByteArray?, name: String, mime: String) {
                val s = session; val peer = currentPeer
                if (s == null || peer == null) { mediaError = tr("No hay una conversación abierta", "No conversation is open"); return }
                if (bytes == null || bytes.isEmpty()) { mediaError = tr("No se pudo leer el archivo", "Could not read the file"); return }
                if (bytes.size > com.fcyber.chat.core.wire.InnerWire.MAX_FILE_BYTES) {
                    mediaError = if (isVideo) tr("El video pesa más de 1,3 MB. Grábalo más corto (unos 20 segundos).", "The video is over 1.3 MB. Record a shorter one (about 20 seconds).") else tr("El documento pesa más de 1,3 MB, todavía no se puede enviar.", "The document is over 1.3 MB and cannot be sent yet.")
                    return
                }
                // Owner 2026-12-29: videos and pictures sent as files lose their hidden data (GPS location,
                // recording time, phone model) before leaving; formats that cannot be cleaned are not sent.
                var sendName = name // a cleaned picture/video also loses its original name (it often holds the date)
                val clean: ByteArray = when (val r = if (isVideo) com.fcyber.chat.core.wire.MediaScrub.video(bytes) else com.fcyber.chat.core.wire.MediaScrub.file(bytes)) {
                    is com.fcyber.chat.core.wire.MediaScrub.Result.Clean -> { sendName = r.name.ifEmpty { name }; r.bytes }
                    com.fcyber.chat.core.wire.MediaScrub.Result.NotMedia -> bytes
                    com.fcyber.chat.core.wire.MediaScrub.Result.Unsupported -> {
                        mediaError = if (isVideo) tr("Este video no se puede limpiar de datos ocultos (como la ubicación), así que no se envió. Grábalo con el botón de video de la app.", "This video cannot be cleaned of hidden data (such as the location), so it was not sent. Record it with the app's video button.")
                        else tr("Esta foto o video puede llevar datos ocultos (como tu ubicación) y ese formato no se puede limpiar, así que no se envió. Para fotos, usa el botón de foto.", "This photo or video may carry hidden data (such as your location) and its format cannot be cleaned, so it was not sent. For photos, use the photo button.")
                        return
                    }
                }
                mediaError = null
                ChatForegroundService.launchDurable {
                    try {
                        if (isVideo) s.sendVideo(peer, clean) else s.sendFile(peer, sendName, mime, clean)
                    } catch (e: Throwable) {
                        mediaError = friendlySendError(if (isVideo) tr("No se pudo enviar el video", "Could not send the video") else "No se pudo enviar el documento", e)
                    }
                }
            }
            val pickFileLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
                androidx.activity.result.contract.ActivityResultContracts.OpenDocument(),
            ) { uri -> if (uri != null) sendMedia(false, readUri(uri), uriName(uri), context.contentResolver.getType(uri) ?: "application/octet-stream") }
            val pickVideoLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
                androidx.activity.result.contract.ActivityResultContracts.OpenDocument(),
            ) { uri -> if (uri != null) sendMedia(true, readUri(uri), "video.mp4", "video/mp4") }
            var pendingVideoFile by rememberSaveable { mutableStateOf<String?>(null) }
            val recordVideoLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
                androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult(),
            ) { result ->
                val path = pendingVideoFile
                pendingVideoFile = null
                if (path != null) {
                    val f = java.io.File(path)
                    if (result.resultCode == android.app.Activity.RESULT_OK && f.exists()) sendMedia(true, runCatching { f.readBytes() }.getOrNull(), "video.mp4", "video/mp4")
                    f.delete() // never keep a plaintext copy of what was sent
                }
            }
            // Saving a received document where the user chooses (its bytes held only until then).
            var pendingSave by remember { mutableStateOf<ByteArray?>(null) }
            val saveFileLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
                androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult(),
            ) { result ->
                val bytes = pendingSave
                pendingSave = null
                val uri = result.data?.data
                if (result.resultCode == android.app.Activity.RESULT_OK && uri != null && bytes != null) {
                    runCatching { context.contentResolver.openOutputStream(uri)?.use { it.write(bytes) } }
                        .onFailure { mediaError = tr("No se pudo guardar el documento", "Could not save the document") }
                }
            }

            var isRecordingVoice by remember { mutableStateOf(false) }
            var recordingSecondsLeft by remember { mutableStateOf(0) }
            var voiceError by remember { mutableStateOf<String?>(null) }
            val voiceRecorder = remember { VoiceRecorder(context) }

            fun sendRecordedVoice(bytes: ByteArray?) {
                if (bytes == null) {
                    voiceError = tr("La nota de voz no se pudo grabar (salió vacía)", "The voice note could not be recorded (it was empty)")
                    return
                }
                val s = session
                val peer = currentPeer
                if (s == null || peer == null) {
                    voiceError = tr("No se pudo enviar: no hay una conversación abierta todavía", "Could not send: no conversation is open yet")
                    return
                }
                // Same reasoning as the photo path above: runs on the service's durable scope,
                // not the Activity's rememberCoroutineScope(), so it survives the Activity being
                // torn down mid-send.
                ChatForegroundService.launchDurable {
                    try {
                        // A group thread fans the voice note out (B.7); a 1:1 thread sends over its single session.
                        val gid = groupIdFromThreadKey(peer)
                        if (gid != null) s.sendGroupVoice(gid, bytes) else s.sendVoice(peer, bytes)
                        // Same reasoning as the photo path: no more leftover "✓ enviada" text
                        // with no way to clear itself, now that this is confirmed working.
                    } catch (e: Throwable) {
                        voiceError = friendlySendError(tr("No se pudo enviar la nota de voz", "Could not send the voice note"), e)
                    }
                }
            }

            fun reallyStartRecording() {
                voiceError = null
                recordingSecondsLeft = com.fcyber.chat.core.wire.InnerWire.MAX_VOICE_SECONDS
                try {
                    voiceRecorder.start(onMaxDurationReached = {
                        // Real cap enforced by MediaRecorder itself (the UI countdown below is
                        // only cosmetic) -- same auto-stop-and-send path as the "Enviar" button.
                        isRecordingVoice = false
                        sendRecordedVoice(voiceRecorder.stop())
                    })
                    isRecordingVoice = true
                } catch (e: Exception) {
                    voiceError = tr("No se pudo grabar: ${e.message ?: e.toString()}", "Could not record: ${e.message ?: e.toString()}")
                }
            }

            val recordAudioPermissionLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
                androidx.activity.result.contract.ActivityResultContracts.RequestPermission(),
            ) { granted ->
                if (granted) reallyStartRecording() else voiceError = tr("Se necesita permiso del micrófono para grabar una nota de voz", "Recording a voice note needs microphone permission")
            }

            // Audit 2026-12-29: leaving the chat (back arrow or the phone's Back) while recording left the
            // microphone on with nothing on screen, and at the time limit the note went to whichever chat
            // was open then. Leaving the chat now cancels the recording; nothing is sent.
            LaunchedEffect(screen, currentPeer) {
                if (isRecordingVoice) {
                    isRecordingVoice = false
                    voiceRecorder.cancel()
                }
            }
            // Same if the app leaves the screen (home button, screen off): the mic never keeps going unseen.
            val recLifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current
            DisposableEffect(recLifecycle) {
                val obs = androidx.lifecycle.LifecycleEventObserver { _, ev ->
                    if (ev == androidx.lifecycle.Lifecycle.Event.ON_STOP && isRecordingVoice) {
                        isRecordingVoice = false
                        voiceRecorder.cancel()
                    }
                }
                recLifecycle.lifecycle.addObserver(obs)
                onDispose { recLifecycle.lifecycle.removeObserver(obs) }
            }

            LaunchedEffect(isRecordingVoice) {
                while (isRecordingVoice && recordingSecondsLeft > 0) {
                    delay(1000)
                    recordingSecondsLeft--
                }
            }

            fun reloadContacts(s: ChatSession) {
                movedNotes = runCatching { s.movedContactsToNote() }.getOrDefault(emptySet())
                val direct = s.stores.contacts.all()
                    .filter { it.isContact }
                    .map { c ->
                        // Prefer the owner's local nickname, then the contact's self-declared name; if
                        // neither exists yet (a brand-new contact before its intro arrived), show a
                        // friendly "Contacto nuevo" with a short code fragment -- never the raw uuid --
                        // so two unnamed contacts are still distinguishable and it looks finished.
                        val name = c.nickname ?: c.fullName ?: c.alias ?: run {
                            val short = c.uuid.take(4) + "…" + c.uuid.takeLast(4)
                            (if (lang == "es") "Contacto nuevo" else "New contact") + " · " + short
                        }
                        ChatListItem(c.uuid, name, s.disappear.preview(c.uuid))
                    }
                // Groups thread under their reserved key (B.7 step 5); they sort above direct chats here.
                val groups = s.stores.groups.list().map { g ->
                    val tk = groupThreadKey(g.groupId)
                    ChatListItem(tk, g.name, s.disappear.preview(tk), isGroup = true)
                }
                // Owner 2026-12-02: pin / mute / archive flags and the security-key warning, per chat.
                val prefs = s.chatPrefs()
                val changed = s.keyChangedContacts()
                contacts = (groups + direct).map { it ->
                    val p = prefs[it.peerUuid]
                    it.copy(
                        pinned = p?.pinned == true, muted = p?.muted == true, archived = p?.archived == true,
                        keyChanged = it.peerUuid in changed,
                    )
                }
            }

            /** If [newUuid]'s display name matches an already-known contact, prompts to rename the new one so the two can be told apart. */
            fun checkNameCollision(s: ChatSession, newUuid: String) {
                val added = s.stores.contacts.get(newUuid) ?: return
                val collides = s.stores.contacts.all()
                    .any { it.isContact && it.uuid != newUuid && it.displayName == added.displayName }
                if (collides) {
                    renameDraft = ""
                    renameFullDraft = ""
                    renamingPeer = newUuid
                }
            }

            LaunchedEffect(Unit) {
                try {
                    // Owner decision 2026-11-09: a real, always-running service owns the one
                    // ChatSession/relay connection now, so messages still arrive with the app
                    // closed -- this just starts it (a no-op if already running) and waits for
                    // the session it creates, instead of creating its own and calling connect().
                    androidx.core.content.ContextCompat.startForegroundService(
                        context,
                        Intent(context, ChatForegroundService::class.java),
                    )
                    // Real bug found 2026-11-09: with no timeout, a service that never finishes
                    // starting (silently blocked -- e.g. a stricter foreground-service-start
                    // policy on some real devices/Android versions) left this suspended forever,
                    // stuck on "Cargando..." with zero feedback and no exception ever thrown
                    // (reported on a real S25; same build opened fine on an A33). A bounded wait
                    // turns that silent hang into a visible, readable error.
                    // Owner-reported 2026-12-01 (A33): opened while the phone was locked, the service
                    // (correctly) waits for the unlock to open the encrypted database -- and this gave
                    // up after 20 s, leaving "Generando tu QR..." forever. Keep waiting while the phone
                    // is locked; only a slow start on an UNLOCKED phone is a real error.
                    val km = context.getSystemService(android.app.KeyguardManager::class.java)
                    var got: ChatSession? = null
                    while (got == null) {
                        got = try {
                            withTimeout(20_000) { ChatForegroundService.awaitSession() }
                        } catch (e: TimeoutCancellationException) {
                            // Audit 2026-12-28 (slow emulator): this used to give up for good after 20 s,
                            // leaving the error on screen even when the session came up seconds later.
                            // Now the hint shows while it keeps waiting, and goes away once it is ready.
                            if (km?.isDeviceLocked != true) startupError = tr("Está tardando más de lo normal en conectarse. Espera un momento; si no avanza, cierra la app por completo y ábrela de nuevo.", "Connecting is taking longer than usual. Wait a moment; if nothing happens, close the app completely and open it again.")
                            null
                        }
                    }
                    startupError = null
                    val s: ChatSession = got!!
                    // Real bug found 2026-11-09: the service connects independently of any
                    // Activity, so by the time this attaches, the relay may ALREADY be Ready --
                    // onStateChange only fires on FUTURE transitions, so a state that was already
                    // stable before this ran would never reach this screen (symptom: "Mi QR" stuck
                    // on "Generando tu QR..." forever after reopening an app that was already
                    // connected in the background). Read the current state too, not just listen.
                    relayState = s.relay.state
                    s.relay.onStateChange = { relayState = it }
                    s.disappear.onChange = { disappearTick++; reloadContacts(s) }
                    s.onContactAdded = { uuid ->
                        reloadContacts(s)
                        checkNameCollision(s, uuid)
                    }
                    s.onGroupsChanged = { reloadContacts(s) }
                    s.onInviteUsed = { inviteRev++ }
                    s.onKeyChanged = { reloadContacts(s) }
                    s.onRequestsChanged = { requests = s.messageRequests() }
                    requests = s.messageRequests()
                    // The live-call engine is owned by the service now (so a call rings / can be
                    // answered with the app fully closed, incl. this Activity being opened by tapping
                    // the incoming-call notification). Get it, observe its state, and pick up a call
                    // that may already be ringing/active at the moment this Activity attaches. The
                    // service itself wires s.onCallSignal -> the CallManager; nothing to do here.
                    callManager = ChatForegroundService.awaitCallManager()
                    ChatForegroundService.onCallUi = { st, p ->
                        // Collapse ENDED to IDLE for the UI: the overlay hides and the call button
                        // reappears. callPeer is kept only while a call is live.
                        callState = if (st == CallState.ENDED) CallState.IDLE else st
                        if (callState == CallState.IDLE) { callPeer = null; callMuted = false; callSpeaker = false } else {
                            // A video call starts on the loudspeaker (like WhatsApp): show the button as on.
                            if (callPeer == null) callSpeaker = ChatForegroundService.currentCallManager?.video?.value?.video == true
                            callPeer = p
                        }
                    }
                    ChatForegroundService.onCallError = { msg ->
                        sendError = when {
                            msg == "no_relay" && lang == "es" -> "No se pudo preparar la llamada todavía. Espera unos segundos a estar conectado y prueba de nuevo."
                            msg == "no_relay" -> "The call could not be set up yet. Wait a few seconds until connected and try again."
                            lang == "es" -> "Error en la llamada: $msg"
                            else -> "Call error: $msg"
                        }
                    }
                    callState = if (ChatForegroundService.lastCallState == CallState.ENDED) CallState.IDLE else ChatForegroundService.lastCallState
                    callPeer = if (callState == CallState.IDLE) null else ChatForegroundService.lastCallPeer
                    session = s
                    val profile = withContext(Dispatchers.IO) { ProfileStore(s.stores.db).get() }
                    if (profile != null) {
                        alias = profile.ownAlias
                        lang = profile.lang
                        ttlSeconds = profile.ttlSeconds
                        themeModeStr = profile.themeMode
                        accentStr = profile.accent
                        s.disappear.setTtl(profile.ttlSeconds)
                        needsReconsent = withContext(Dispatchers.IO) {
                            ConsentStore(s.stores.db).get()?.termsVersion != CONSENT_VERSION
                        }
                        needsOnboarding = false
                    } else {
                        needsOnboarding = true
                    }
                    profileLoaded = true
                    showResetNotice = withContext(Dispatchers.IO) { ChatStorage.resetNoticePending(applicationContext) }
                    withContext(Dispatchers.IO) { reloadContacts(s) }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    // Not a failure: Compose cancelled this effect (screen left). Never shown.
                    throw e
                } catch (e: Exception) {
                    startupError = e.message ?: e.toString()
                }
            }

            LaunchedEffect(Unit) {
                val info = withContext(Dispatchers.IO) { UpdateCheck.fetch() }
                if (info != null && info.versionCode > BuildConfig.VERSION_CODE) {
                    updateInfo = info
                    // Owner 2026-12-02: install by itself (no tap) when not in a call. From the second
                    // self-update on Android usually skips the confirmation entirely.
                    if (callState == CallState.IDLE) {
                        updating = true
                        val ok = withContext(Dispatchers.IO) { UpdateInstaller.downloadAndInstall(context, info.url, info.sha256) }
                        updating = false
                        if (!ok) updateError = tr("No se pudo descargar la actualización -- toca Actualizar para intentar de nuevo", "Could not download the update -- tap Update to try again")
                    }
                }
            }
            // Android wants the user to confirm this update (first self-update): show its screen.
            val confirmIntent by UpdateInstaller.pendingConfirm.collectAsState()
            LaunchedEffect(confirmIntent) {
                confirmIntent?.let { i ->
                    runCatching { context.startActivity(i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }
                    UpdateInstaller.confirmShown()
                }
            }

            LaunchedEffect(relayState, session, alias, inviteRev, profileLoaded, needsOnboarding) {
                val s = session ?: return@LaunchedEffect
                // Owner-reported 2026-12-01 (fresh install on a moto g play): the relay could be Ready
                // BEFORE the profile was read, so the link was built with an empty alias -> "Error al
                // iniciar: bad_alias", which also hid the welcome screen. Wait for the profile and a
                // real alias.
                if (relayState == RelayState.Ready && profileLoaded && !needsOnboarding &&
                    com.fcyber.chat.core.wire.Primitives.isValidAlias(com.fcyber.chat.core.wire.Primitives.normalizeAlias(alias))) {
                    try {
                        // Audit 2026-11-12: the same persisted bundle every time (only re-signed),
                        // instead of brand-new keys with the same ids on every reconnect.
                        val bundle = withContext(Dispatchers.IO) { s.ensureBundlePublished() }
                        // Owner 2026-11-28: build the shareable LINK (QR + copyable text), not the
                        // bare token. Scanning in-app still works -- parseQr reads the CHAT1: token
                        // out of the link. Key material stays in the URL fragment (never hits a server).
                        // Owner 2026-12-01: the link carries our current single-use invitation pass.
                        val pass = withContext(Dispatchers.IO) { s.currentInvite() }
                        qrText = QrWire.buildLink(com.fcyber.chat.core.wire.Primitives.normalizeAlias(alias), s.inboxId, bundle, pass)
                        startupError = null
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        // Owner-reported 2026-11-15: "Error al iniciar: The coroutine scope left
                        // the composition" on EVERY app open. Not a real failure: at startup the
                        // keys of this effect change in quick succession (session, then alias is
                        // loaded from the profile), Compose cancels the run already in flight and
                        // starts a new one -- the old catch(Exception) caught that cancellation
                        // and showed it as an error, which then never cleared. Let it propagate.
                        throw e
                    } catch (e: Exception) {
                        startupError = e.message ?: e.toString()
                    }
                }
            }

            // The relay is reached over Tor (ONION_RELAY_URL), whose first circuit takes ~10-25 s --
            // so show a plain "Conectando…" meanwhile (no need to expose the word "Tor" to the user).
            fun relayStatusLabel(): String = when (val st = relayState) {
                RelayState.Disconnected -> tr("Conectando…", "Connecting…")
                RelayState.Connecting -> tr("Conectando…", "Connecting…")
                RelayState.Authenticating -> tr("Conectando… (casi listo)", "Connecting… (almost ready)")
                RelayState.Ready -> tr("Conectado", "Connected")
                is RelayState.Failed -> tr("Conectando…", "Connecting…")
            }

            fun scanErrorLabel(reason: String): String = when (reason) {
                "bad_qr" -> tr("Ese código no es de FCyber Chat", "That code is not from FCyber Chat")
                "qr_ik_mismatch", "qr_pq_mismatch", "qr_hash_mismatch" -> tr("El código no coincide con los datos reales de esa persona", "The code does not match that person's real data")
                "not_found" -> tr("No se encontró a esa persona en el servidor (puede que no haya abierto la app todavía)", "That person was not found on the server (they may not have opened the app yet)")
                "bad_bundle" -> tr("Los datos recibidos del servidor están dañados", "The data received from the server is damaged")
                "identity_mismatch" -> tr("¡Alerta! Esta persona ya era un contacto y sus llaves cambiaron. Si cambió de teléfono, abre su chat y toca \"Escanear su QR\"", "Warning! This person was already a contact and their keys changed. If they changed phones, open their chat and tap \"Scan their QR\"")
                "qr_other_person" -> tr("Ese QR es de otra persona, no de este contacto", "That QR belongs to someone else, not this contact")
                "no_key_change" -> tr("Ya no hay ninguna llave nueva pendiente para este contacto", "There is no pending new key for this contact anymore")
                "rollback", "expired", "not_yet_valid", "bad_signature" -> tr("No se pudo verificar la identidad de esa persona de forma segura", "That person's identity could not be verified safely")
                "not_connected" -> tr("Todavía no estás conectado al servidor, espera un momento", "You are not connected to the server yet, wait a moment")
                "network_error" -> tr("No hay conexión a internet. Conéctate y vuelve a escanear el código.", "No internet connection. Connect and scan the code again.")
                else -> tr("No se pudo agregar el contacto ($reason)", "Could not add the contact ($reason)")
            }

            // Owner 2026-11-28: a tapped invite link lands in `pendingDeepLink`. Once the session and
            // relay are ready (and onboarding is done), add that contact exactly like a scanned code:
            // on success jump to the chat list, on error surface it on the scan screen. Consumed once.
            // Audit 2026-12-26 (2nd round): a link used to add the contact AND send them our name at
            // once, with no question asked -- and the fcyberchat:// form can be fired by any web page
            // or app, so a disguised link could make this phone introduce itself to a stranger. Now
            // the user confirms first (scanning in-app is already a deliberate act and is unchanged).
            if (showResetNotice) {
                // The profile (and its language) went with the wipe, so follow the phone's language.
                val esNotice = androidx.compose.ui.platform.LocalConfiguration.current.locales[0].language == "es"
                val closeNotice = {
                    showResetNotice = false
                    coroutineScope.launch(Dispatchers.IO) { ChatStorage.clearResetNotice(applicationContext) }
                    Unit
                }
                androidx.compose.material3.AlertDialog(
                    onDismissRequest = closeNotice,
                    title = { Text(if (esNotice) "Tu cuenta se reinició" else "Your account was reset") },
                    text = {
                        Text(
                            if (esNotice) "Este teléfono ya no podía abrir la caja fuerte cifrada de la app (pasa, por ejemplo, si se quitó o cambió el bloqueo de pantalla, o si los datos se dañaron). Para proteger tus mensajes nadie puede recuperarla, así que se borró y se creó una cuenta nueva.\n\nTus contactos y grupos anteriores ya no están. Pídeles que te agreguen otra vez con tu QR nuevo."
                            else "This phone could no longer open the app's encrypted vault (this happens, for example, if the screen lock was removed or changed, or the data got damaged). To protect your messages nobody can recover it, so it was erased and a new account was created.\n\nYour previous contacts and groups are gone. Ask them to add you again with your new QR.",
                        )
                    },
                    confirmButton = { androidx.compose.material3.TextButton(onClick = closeNotice) { Text(if (esNotice) "Entendido" else "OK") } },
                )
            }

            val deepLink = pendingDeepLink.value
            var confirmedLink by remember { mutableStateOf<String?>(null) }
            if (deepLink != null && confirmedLink != deepLink && session != null && !needsOnboarding) {
                val alias = remember(deepLink) {
                    QrWire.parseQr(deepLink)?.alias.orEmpty().filter { !it.isISOControl() }.take(40).ifBlank { "esta persona" }
                }
                androidx.compose.material3.AlertDialog(
                    onDismissRequest = { pendingDeepLink.value = null },
                    title = { Text(tr("¿Agregar contacto?", "Add contact?")) },
                    text = { Text(tr("Abriste un enlace de invitación de «$alias». Si lo agregas, le llega tu nombre y podrán escribirse. Agrégalo solo si sabes quién te lo mandó.", "You opened an invitation link from “$alias”. If you add them, they get your name and you can write to each other. Add them only if you know who sent it.")) },
                    confirmButton = { androidx.compose.material3.TextButton(onClick = { confirmedLink = deepLink }) { Text(tr("Agregar", "Add")) } },
                    dismissButton = { androidx.compose.material3.TextButton(onClick = { pendingDeepLink.value = null }) { Text(tr("Cancelar", "Cancel")) } },
                )
            }
            LaunchedEffect(deepLink, confirmedLink, session, relayState, needsOnboarding) {
                val s = session
                if (deepLink != null && confirmedLink == deepLink && s != null && relayState == RelayState.Ready && !needsOnboarding) {
                    pendingDeepLink.value = null
                    confirmedLink = null
                    // Found 2026-12-28 on real phones: clearing the two keys above restarts THIS effect,
                    // which cancelled the add half-way ("left the composition"), so a confirmed invite
                    // link silently added nobody. The add now runs in the activity-wide scope instead.
                    coroutineScope.launch {
                    val result = withContext(Dispatchers.IO) { s.addContactFromQr(deepLink) }
                    when (result) {
                        is AddContactResult.Ok -> {
                            withContext(Dispatchers.IO) {
                                reloadContacts(s)
                                checkNameCollision(s, result.uuid)
                            }
                            screen = "home"
                        }
                        is AddContactResult.Error -> {
                            scanError = scanErrorLabel(result.reason)
                            scanAttempt += 1
                            qrTab = 1
                            screen = "qr"
                        }
                    }
                    }
                }
            }

            FCyberChatTheme(themeModeFromString(themeModeStr), AccentColor.fromId(accentStr)) {
                Surface(modifier = Modifier.fillMaxSize().safeDrawingPadding()) {
                    // Owner 2026-12-02: a mandatory update -- version.json's min_version, or the relay
                    // refusing this version ("outdated") -- blocks the whole app until it is updated.
                    val mustUpdate = (updateInfo?.minVersion ?: 0) > BuildConfig.VERSION_CODE ||
                        (relayState as? RelayState.Failed)?.reason == "outdated"
                    if (mustUpdate) {
                        Column(
                            modifier = Modifier.fillMaxSize().padding(32.dp),
                            verticalArrangement = Arrangement.Center,
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            NeonIcons.Shield?.let { Icon(it, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(64.dp)) }
                            Text(tr("Actualización obligatoria", "Required update"), style = MaterialTheme.typography.headlineSmall, modifier = Modifier.padding(top = 16.dp))
                            Text(
                                tr("Hay una versión nueva de FCyber Chat que es obligatoria. Actualizá para seguir usándola.", "There is a required new version of FCyber Chat. Update to keep using it."),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(vertical = 12.dp),
                            )
                            Button(enabled = !updating, onClick = {
                                updating = true
                                updateError = null
                                coroutineScope.launch {
                                    val info = updateInfo ?: withContext(Dispatchers.IO) { UpdateCheck.fetch() }?.also { updateInfo = it }
                                    val ok = info != null && withContext(Dispatchers.IO) { UpdateInstaller.downloadAndInstall(context, info.url, info.sha256) }
                                    updating = false
                                    if (!ok) updateError = tr("No se pudo descargar -- revisa tu conexión e intenta de nuevo", "Could not download -- check your connection and try again")
                                }
                            }) { Text(if (updating) "Descargando..." else tr("Actualizar", "Update")) }
                            updateError?.let { Text(it, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(top = 8.dp)) }
                        }
                        return@Surface
                    }
                    // Live-call overlay: a full-screen dialog on top of whatever is below. Shown only
                    // while a call exists; back/outside taps are ignored so a tap can't drop a call.
                    if (groupCallUi.state != GroupCallUi.State.IDLE) {
                        androidx.compose.ui.window.Dialog(
                            onDismissRequest = { },
                            properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false, dismissOnBackPress = false, dismissOnClickOutside = false),
                        ) {
                            val dialogWindow = (androidx.compose.ui.platform.LocalView.current.parent as? androidx.compose.ui.window.DialogWindowProvider)?.window
                            androidx.compose.runtime.SideEffect {
                                dialogWindow?.setLayout(android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.MATCH_PARENT)
                            }
                            val gid = groupCallUi.groupId
                            val gname = gid?.let { g -> session?.stores?.groups?.get(g)?.name } ?: tr("Grupo", "Group")
                            GroupCallScreen(
                                es = lang == "es",
                                ui = groupCallUi,
                                groupName = gname,
                                nameOf = { u ->
                                    gid?.let { g -> session?.groupMemberAlias(g, u) }
                                        ?: contacts.firstOrNull { it.peerUuid == u }?.alias
                                        ?: ("Miembro · " + u.take(4))
                                },
                                muted = groupMuted,
                                speaker = groupSpeaker,
                                onAccept = { withMicPermission { groupCallManager?.accept() } },
                                onDecline = { groupCallManager?.decline() },
                                onHangup = { groupCallManager?.hangup() },
                                onToggleMute = { groupMuted = !groupMuted; groupCallManager?.setMuted(groupMuted) },
                                onToggleSpeaker = { groupSpeaker = !groupSpeaker; groupCallManager?.setSpeaker(groupSpeaker) },
                            )
                        }
                    }
                    if (callState != CallState.IDLE) {
                        androidx.compose.ui.window.Dialog(
                            onDismissRequest = { },
                            properties = androidx.compose.ui.window.DialogProperties(
                                usePlatformDefaultWidth = false,
                                dismissOnBackPress = false,
                                dismissOnClickOutside = false,
                            ),
                        ) {
                            // Owner-reported 2026-12-02 (logcat on the A33): this dialog window was laid out
                            // full-width but WRAP-height, so the video views got height 0 and never received
                            // a surface ("EglRenderer: Dropping frame - No surface"). Force it full screen.
                            val dialogWindow = (androidx.compose.ui.platform.LocalView.current.parent as? androidx.compose.ui.window.DialogWindowProvider)?.window
                            androidx.compose.runtime.SideEffect {
                                dialogWindow?.setLayout(android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.MATCH_PARENT)
                            }
                            val callName = contacts.firstOrNull { it.peerUuid == callPeer }?.alias ?: (callPeer ?: "")
                            CallScreen(
                                state = callState,
                                peerName = callName,
                                lang = lang,
                                muted = callMuted,
                                speaker = callSpeaker,
                                onAccept = { acceptCall() },
                                onHangup = { callManager?.hangup() },
                                onToggleMute = { callMuted = !callMuted; callManager?.setMuted(callMuted) },
                                onToggleSpeaker = { callSpeaker = !callSpeaker; callManager?.setSpeaker(callSpeaker) },
                                video = callManager?.video?.collectAsState()?.value ?: CallVideoUi(),
                                eglContext = callManager?.eglContext,
                                onToggleCamera = { callManager?.let { cm -> cm.setCameraEnabled(!cm.video.value.cameraOn) } },
                                onSwitchCamera = { callManager?.switchCamera() },
                            )
                        }
                    }
                    if (accountMovedHere) {
                        val movedLang = ChatStorage.movedLang(applicationContext) ?: androidx.compose.ui.platform.LocalConfiguration.current.locales[0].language.let { if (it == "es") "es" else "en" }
                        MovedAwayScreen(movedLang) {
                            ChatStorage.startFreshAfterMove(applicationContext)
                            android.widget.Toast.makeText(applicationContext, if (movedLang == "es") "Abre la app otra vez" else "Open the app again", android.widget.Toast.LENGTH_LONG).show()
                            finishAndRemoveTask()
                            android.os.Process.killProcess(android.os.Process.myPid())
                        }
                    } else if (!profileLoaded) {
                        Column(modifier = Modifier.fillMaxSize().padding(24.dp)) {
                            Text(tr("Cargando...", "Loading..."))
                            // Real bug found 2026-11-09: a startup failure here used to set
                            // startupError but the text was only ever rendered on the home screen
                            // further down -- which is never reached if startup itself is what
                            // failed. Result: stuck on "Cargando..." forever with zero feedback
                            // (reported on a real S25; same build opened fine on an A33). Show it
                            // here too so a real failure is visible instead of silent.
                            startupError?.let { Text(tr("Error al iniciar: $it", "Startup error: $it")) }
                        }
                    } else if (needsOnboarding && transferInActive) {
                        TransferInScreen(
                            session = session, relayState = relayState, lang = lang,
                            onCancel = { session?.cancelTransfer(); transferInActive = false },
                            onFinished = {
                                val s = session
                                if (s != null) coroutineScope.launch {
                                    val profile = withContext(Dispatchers.IO) { ProfileStore(s.stores.db).get() }
                                    if (profile != null) {
                                        alias = profile.ownAlias; lang = profile.lang; ttlSeconds = profile.ttlSeconds
                                        themeModeStr = profile.themeMode; accentStr = profile.accent
                                        s.disappear.setTtl(profile.ttlSeconds)
                                    }
                                    withContext(Dispatchers.IO) { reloadContacts(s) }
                                    s.transfer.value = ChatSession.Transfer.Idle
                                    transferInActive = false
                                    // An account that came without a name still has to pick one on the normal screen.
                                    needsOnboarding = profile == null
                                }
                            },
                        )
                    } else if (needsOnboarding) {
                        OnboardingScreen(
                            lang = lang,
                            onLangChange = { lang = it },
                            alias = alias,
                            onAliasChange = { alias = it },
                            consentAccepted = consentAccepted,
                            onConsentAcceptedChange = { consentAccepted = it },
                            onContinue = { finalAlias, finalLang, consentVersion, consentText ->
                                val s = session
                                if (s != null) {
                                    val now = System.currentTimeMillis()
                                    coroutineScope.launch {
                                        withContext(Dispatchers.IO) {
                                            ProfileStore(s.stores.db).save(finalAlias, finalLang, ttlSeconds, themeModeStr, accentStr)
                                            ConsentStore(s.stores.db).record(consentVersion, consentText, now)
                                        }
                                    }
                                    alias = finalAlias
                                    lang = finalLang
                                    needsOnboarding = false
                                }
                            },
                            termsText = SettingsStrings.t(lang, SettingsKey.TERMS_BODY),
                            privacyText = SettingsStrings.t(lang, SettingsKey.PRIVACY_BODY),
                            onTransferIn = { chosenLang, consentVersion, consentText ->
                                val s = session
                                if (s != null) {
                                    val now = System.currentTimeMillis()
                                    lang = chosenLang
                                    coroutineScope.launch {
                                        withContext(Dispatchers.IO) { ConsentStore(s.stores.db).record(consentVersion, consentText, now) }
                                        transferInActive = true
                                    }
                                }
                            },
                        )
                    } else {
                    if (needsReconsent) {
                        ReconsentDialog(
                            lang = lang,
                            termsText = SettingsStrings.t(lang, SettingsKey.TERMS_BODY),
                            privacyText = SettingsStrings.t(lang, SettingsKey.PRIVACY_BODY),
                            onAccept = { version, text ->
                                val s = session
                                if (s != null) {
                                    val now = System.currentTimeMillis()
                                    coroutineScope.launch {
                                        withContext(Dispatchers.IO) { ConsentStore(s.stores.db).record(version, text, now) }
                                        needsReconsent = false
                                    }
                                }
                            },
                            onExit = { (context as? android.app.Activity)?.finish() },
                        )
                    }
                    if (showLegalDialog) {
                        AlertDialog(
                            onDismissRequest = { showLegalDialog = false },
                            title = { Text("Aviso legal -- v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})") },
                            text = { Text(OnboardingStrings.t(lang, OnboardingKey.CONSENT_BODY)) },
                            confirmButton = { TextButton(onClick = { showLegalDialog = false }) { Text(tr("Cerrar", "Close")) } },
                        )
                    }
                    Scaffold(
                        topBar = {
                            Column {
                                // Owner asked 2026-11-09 to hide this while they're the only one using
                                // the app, to see the real screens without the warning banner in the
                                // way -- not removed, just commented out, since the legal dialog itself
                                // (showLegalDialog/CONSENT_BODY) is still a real pending item before
                                // anyone else uses this build (see chat-legal-bis-y-consentimiento memory).
                                // Surface(
                                //     color = MaterialTheme.colorScheme.error,
                                //     modifier = Modifier.fillMaxWidth().clickable { showLegalDialog = true },
                                // ) {
                                //     Row(
                                //         modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp, horizontal = 12.dp),
                                //         horizontalArrangement = Arrangement.Center,
                                //         verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                                //     ) {
                                //         Icon(
                                //             Icons.Filled.Info, contentDescription = null,
                                //             tint = MaterialTheme.colorScheme.onError,
                                //             modifier = Modifier.size(14.dp),
                                //         )
                                //         Text(
                                //             "  Versión de prueba -- toca para ver el aviso legal",
                                //             color = MaterialTheme.colorScheme.onError,
                                //             style = MaterialTheme.typography.labelSmall,
                                //         )
                                //     }
                                // }
                                TopAppBar(
                                    title = {
                                        // Owner's design 2026-12-02: on the home screen, the shield + "FCyber Chat".
                                        if (screen == "home") {
                                            Row(verticalAlignment = Alignment.CenterVertically) {
                                                NeonIcons.Shield?.let {
                                                    Icon(it, contentDescription = null, tint = MaterialTheme.colorScheme.onSurface, modifier = Modifier.size(30.dp))
                                                }
                                                Text("FCyber Chat", modifier = Modifier.padding(start = 12.dp), style = MaterialTheme.typography.titleLarge)
                                            }
                                        } else Text(
                                            when (screen) {
                                                "qr" -> "QR"
                                                "settings" -> tr("Ajustes", "Settings")
                                                "transfer_out" -> if (lang == "es") "Teléfono nuevo" else "New phone"
                                                "scan" -> tr("Agregar contacto", "Add contact")
                                                "newgroup" -> if (lang == "es") "Nuevo grupo" else "New group"
                                                "managegroup" -> if (lang == "es") "Administrar grupo" else "Manage group"
                                                "rekey" -> if (lang == "es") "Confirmar llave nueva" else "Confirm new key"
                                                "conversation" -> contacts.firstOrNull { it.peerUuid == currentPeer }?.alias ?: "Chat"
                                                else -> "FCyber Chat"
                                            },
                                        )
                                    },
                                    navigationIcon = {
                                        // Audit 2026-12-29: no back arrow while the account is going to the new phone.
                                        val tState = session?.transfer?.collectAsState()?.value
                                        val transferBusy = screen == "transfer_out" && (tState is ChatSession.Transfer.OutSending || tState is ChatSession.Transfer.OutNotifying || tState is ChatSession.Transfer.OutDone)
                                        if (screen != "home" && !transferBusy) {
                                            // Managing a group backs out to its conversation, not all the way home.
                                            IconButton(onClick = { screen = if (screen == "managegroup" || screen == "rekey") "conversation" else "home" }) {
                                                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = tr("Atrás", "Back"))
                                            }
                                        }
                                    },
                                    actions = {
                                        // In a group conversation, offer the manage-group screen (B.7 step 6).
                                        if (screen == "conversation" && currentPeer?.let { isGroupThread(it) } == true) {
                                            // Owner 2026-12-02: group VOICE call (neon, like the 1:1 buttons).
                                            currentPeer?.let { p ->
                                                NeonTopButton(NeonIcons.Call, "📞", tr("Llamada grupal", "Group call")) {
                                                    groupIdFromThreadKey(p)?.let { gid -> withMicPermission { ChatForegroundService.currentGroupCallManager?.start(gid) } }
                                                }
                                            }
                                            IconButton(onClick = { screen = "managegroup" }) {
                                                Icon(Icons.Filled.Info, contentDescription = if (lang == "es") "Administrar grupo" else "Manage group")
                                            }
                                        }
                                        // In a 1:1 conversation, offer a voice call (first version: both apps open).
                                        // Uses a phone emoji to avoid pulling in material-icons-extended (~33 MB).
                                        if (screen == "conversation" && currentPeer?.let { isGroupThread(it) } == false && callState == CallState.IDLE) {
                                            currentPeer?.let { p ->
                                                // Owner 2026-12-02: same neon style as the call buttons.
                                                NeonTopButton(NeonIcons.Videocam, "🎥", tr("Videollamada", "Video call")) { startCallWithPermission(p, video = true) }
                                                NeonTopButton(NeonIcons.Call, "📞", tr("Llamar", "Call")) { startCallWithPermission(p) }
                                            }
                                        }
                                        // Chat-list three-dot menu (WhatsApp-style): All/Groups/Direct
                                        // filter + New group, so they do not crowd the screen.
                                        if (screen == "home") {
                                            Text(
                                                "v" + BuildConfig.VERSION_CODE,
                                                style = MaterialTheme.typography.labelLarge,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                            IconButton(onClick = { chatMenuOpen = true }) {
                                                Icon(Icons.Filled.MoreVert, contentDescription = if (lang == "es") "Opciones" else "Options")
                                            }
                                            DropdownMenu(expanded = chatMenuOpen, onDismissRequest = { chatMenuOpen = false }) {
                                                DropdownMenuItem(
                                                    leadingIcon = { if (chatFilter == ChatFilter.ALL) Icon(Icons.Filled.Check, contentDescription = null) },
                                                    text = { Text(ChatStrings.t(lang, ChatKey.FILTER_ALL)) },
                                                    onClick = { chatFilter = ChatFilter.ALL; chatMenuOpen = false },
                                                )
                                                DropdownMenuItem(
                                                    leadingIcon = { if (chatFilter == ChatFilter.GROUPS) Icon(Icons.Filled.Check, contentDescription = null) },
                                                    text = { Text(ChatStrings.t(lang, ChatKey.FILTER_GROUPS)) },
                                                    onClick = { chatFilter = ChatFilter.GROUPS; chatMenuOpen = false },
                                                )
                                                DropdownMenuItem(
                                                    leadingIcon = { if (chatFilter == ChatFilter.DIRECT) Icon(Icons.Filled.Check, contentDescription = null) },
                                                    text = { Text(ChatStrings.t(lang, ChatKey.FILTER_DIRECT)) },
                                                    onClick = { chatFilter = ChatFilter.DIRECT; chatMenuOpen = false },
                                                )
                                                HorizontalDivider()
                                                DropdownMenuItem(
                                                    leadingIcon = { Icon(Icons.Filled.Add, contentDescription = null) },
                                                    text = { Text(ChatStrings.t(lang, ChatKey.NEW_GROUP_TITLE)) },
                                                    onClick = { chatMenuOpen = false; screen = "newgroup" },
                                                )
                                                HorizontalDivider()
                                                // Owner 2026-12-26: the voluntary payment, on the front screen too (it also
                                                // stays in Ajustes). Same page and same behavior as the Ajustes button.
                                                val menuUriHandler = androidx.compose.ui.platform.LocalUriHandler.current
                                                DropdownMenuItem(
                                                    leadingIcon = { Text("💙") },
                                                    text = { Text(if (lang == "es") "Apoya FCyber Chat" else "Support FCyber Chat") },
                                                    onClick = {
                                                        chatMenuOpen = false
                                                        runCatching { menuUriHandler.openUri(com.fcyber.chat.feature.settings.supportUrl(lang)) }
                                                    },
                                                )
                                                // Settings lives here now (owner 2026-11-30, WhatsApp-style:
                                                // moved out of the bottom bar into the three-dot menu).
                                                DropdownMenuItem(
                                                    leadingIcon = { Icon(Icons.Filled.Settings, contentDescription = null) },
                                                    text = { Text(tr("Ajustes", "Settings")) },
                                                    onClick = { chatMenuOpen = false; screen = "settings" },
                                                )
                                            }
                                        }
                                        // Owner asked 2026-11-09: swap the big red "versión de
                                        // prueba" banner for just a small, unobtrusive version number.
                                        // Home already shows it next to the menu (2026-12-02), so skip it there.
                                        if (screen != "home") Text(
                                            "v${BuildConfig.VERSION_CODE}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.padding(end = 12.dp),
                                        )
                                    },
                                )
                            }
                        },
                        bottomBar = {
                            if (screen == "home" || screen == "qr" || screen == "settings") {
                                NavigationBar {
                                    NavigationBarItem(
                                        selected = screen == "home",
                                        onClick = { screen = "home" },
                                        icon = { Icon(painterResource(R.drawable.ic_chat), contentDescription = null) },
                                        label = { Text("Chats") },
                                    )
                                    NavigationBarItem(
                                        selected = screen == "qr",
                                        onClick = { qrTab = 0; screen = "qr" },
                                        icon = { Icon(painterResource(R.drawable.ic_qr_code), contentDescription = null) },
                                        label = { Text("QR") },
                                    )
                                    // Ajustes se movió al menú ⋮ (estilo WhatsApp) -- ya no está aquí.
                                }
                            }
                        },
                        floatingActionButton = {
                            if (screen == "home") {
                                // Just the add-contact FAB now; "New group" lives in the top-bar
                                // three-dot menu (owner feedback: the big floating button, and later
                                // the chip row, crowded the screen).
                                FloatingActionButton(shape = androidx.compose.foundation.shape.CircleShape, onClick = {
                                    scanError = null
                                    scanAttempt += 1
                                    qrTab = 1 // open the QR screen straight on the Escanear tab
                                    screen = "qr"
                                }) { Icon(Icons.Filled.Add, contentDescription = tr("Agregar", "Add")) }
                            }
                        },
                    ) { innerPadding ->
                    Column(modifier = Modifier.fillMaxSize().padding(innerPadding)) {
                        renamingPeer?.let { peerUuid ->
                            Surface(color = androidx.compose.ui.graphics.Color(0xFF2E7D6B), modifier = Modifier.fillMaxWidth()) {
                                Column(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
                                    Text(
                                        tr("Ponle un apodo y, si quieres, su nombre completo (solo lo ves tú)", "Give them a nickname and, if you like, their full name (only you see it)"),
                                        color = androidx.compose.ui.graphics.Color.White,
                                        style = MaterialTheme.typography.labelMedium,
                                    )
                                    androidx.compose.material3.OutlinedTextField(
                                        value = renameDraft,
                                        onValueChange = { renameDraft = it },
                                        label = { Text(tr("Apodo", "Nickname")) },
                                        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                                    )
                                    androidx.compose.material3.OutlinedTextField(
                                        value = renameFullDraft,
                                        onValueChange = { renameFullDraft = it },
                                        label = { Text(tr("Nombre completo (opcional)", "Full name (optional)")) },
                                        singleLine = true,
                                        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                                    )
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 8.dp)) {
                                        Button(enabled = renameDraft.isNotBlank() || renameFullDraft.isNotBlank(), onClick = {
                                            val s = session
                                            val nickname = renameDraft.trim()
                                            val fullName = renameFullDraft.trim().take(80)
                                            if (s != null) {
                                                coroutineScope.launch {
                                                    withContext(Dispatchers.IO) {
                                                        val own = s.stores.contacts.get(peerUuid)?.alias
                                                        // A nickname equal to what the contact calls themselves is no nickname at all.
                                                        s.stores.contacts.setNickname(peerUuid, nickname.takeIf { it.isNotBlank() && it != own })
                                                        s.stores.contacts.setFullName(peerUuid, fullName.ifBlank { null })
                                                        reloadContacts(s)
                                                    }
                                                }
                                            }
                                            renamingPeer = null
                                        }) { Text(tr("Guardar", "Save")) }
                                        TextButton(onClick = { renamingPeer = null }) { Text(tr("Después", "Later")) }
                                    }
                                }
                            }
                        }

                        updateInfo?.let { info ->
                            Surface(color = androidx.compose.ui.graphics.Color(0xFFB8860B), modifier = Modifier.fillMaxWidth()) {
                                Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                    ) {
                                        Text(
                                            if (updating) tr("Descargando la actualización...", "Downloading the update...") else tr("Hay una versión nueva (${info.versionName}) -- la tuya está vieja", "A new version is available (${info.versionName}) -- yours is out of date"),
                                            color = androidx.compose.ui.graphics.Color.White,
                                            modifier = Modifier.weight(1f),
                                            style = MaterialTheme.typography.labelMedium,
                                        )
                                        Button(enabled = !updating, onClick = {
                                            updating = true
                                            updateError = null
                                            coroutineScope.launch {
                                                val ok = withContext(Dispatchers.IO) { UpdateInstaller.downloadAndInstall(context, info.url, info.sha256) }
                                                updating = false
                                                if (!ok) updateError = tr("No se pudo descargar -- revisa tu conexión e intenta de nuevo", "Could not download -- check your connection and try again")
                                            }
                                        }) { Text(tr("Actualizar", "Update")) }
                                    }
                                    updateError?.let { Text(it, color = androidx.compose.ui.graphics.Color.White, style = MaterialTheme.typography.labelSmall) }
                                }
                            }
                        }

                        when (screen) {
                            "settings" -> SettingsScreen(
                                lang = lang,
                                onLangChange = { newLang ->
                                    lang = newLang
                                    session?.let { s -> coroutineScope.launch { withContext(Dispatchers.IO) { ProfileStore(s.stores.db).setLang(newLang) } } }
                                },
                                alias = alias,
                                onAliasChange = { newAlias ->
                                    alias = newAlias
                                    val s = session
                                    val clean = com.fcyber.chat.core.wire.Primitives.normalizeAlias(newAlias)
                                    if (s != null && com.fcyber.chat.core.wire.Primitives.isValidAlias(clean)) {
                                        coroutineScope.launch { withContext(Dispatchers.IO) { ProfileStore(s.stores.db).setAlias(clean) } }
                                    }
                                },
                                ttlSeconds = ttlSeconds,
                                onTtlChange = { newTtl ->
                                    ttlSeconds = newTtl
                                    session?.let { s ->
                                        s.disappear.setTtl(newTtl)
                                        coroutineScope.launch { withContext(Dispatchers.IO) { ProfileStore(s.stores.db).setTtl(newTtl) } }
                                    }
                                },
                                themeMode = themeModeStr,
                                onThemeModeChange = { newMode ->
                                    themeModeStr = newMode
                                    session?.let { s -> coroutineScope.launch { withContext(Dispatchers.IO) { ProfileStore(s.stores.db).setThemeMode(newMode) } } }
                                },
                                accent = accentStr,
                                onAccentChange = { newAccent ->
                                    accentStr = newAccent
                                    session?.let { s -> coroutineScope.launch { withContext(Dispatchers.IO) { ProfileStore(s.stores.db).setAccent(newAccent) } } }
                                },
                                onTransferOut = { session?.cancelTransfer(); screen = "transfer_out" },
                            )
                            "transfer_out" -> TransferOutScreen(
                                session = session,
                                lang = lang,
                                requireUnlock = { ok -> requireUnlock(ok) },
                                onExit = { session?.cancelTransfer(); screen = "settings" },
                                onAccountGone = {
                                    finishAndRemoveTask()
                                    android.os.Process.killProcess(android.os.Process.myPid())
                                },
                            )
                            "qr" -> {
                                // Unified QR screen with two tabs (owner 2026-11-30, WhatsApp-style):
                                // Mi código (show your QR) and Escanear (camera). They used to be two
                                // separate places (a bottom-nav tab and the + button).
                                Column(modifier = Modifier.fillMaxSize()) {
                                    TabRow(selectedTabIndex = qrTab) {
                                        Tab(
                                            selected = qrTab == 0,
                                            onClick = { qrTab = 0 },
                                            text = { Text(if (lang == "es") "Mi código" else "My code") },
                                        )
                                        Tab(
                                            selected = qrTab == 1,
                                            onClick = { scanError = null; scanAttempt += 1; qrTab = 1 },
                                            text = { Text(if (lang == "es") "Escanear" else "Scan") },
                                        )
                                    }
                                    if (qrTab == 0) {
                                        val text = qrText
                                        if (text != null) {
                                            MyQrScreen(
                                                qrText = text,
                                                lang = lang,
                                                onChangeLink = {
                                                    val s = session
                                                    if (s != null) coroutineScope.launch {
                                                        withContext(Dispatchers.IO) { s.changeLink() }
                                                        inviteRev++
                                                    }
                                                },
                                            )
                                        } else {
                                            Text(tr("Generando tu QR...", "Generating your QR..."), modifier = Modifier.padding(24.dp))
                                        }
                                    } else {
                                        key(scanAttempt) {
                                            ScanQrScreen(
                                                lang = lang,
                                                errorText = scanError,
                                                onResult = { text ->
                                                    val s = session
                                                    if (s == null) {
                                                        scanError = scanErrorLabel("not_connected")
                                                    } else {
                                                        coroutineScope.launch {
                                                            val result = withContext(Dispatchers.IO) { s.addContactFromQr(text) }
                                                            when (result) {
                                                                is AddContactResult.Ok -> {
                                                                    withContext(Dispatchers.IO) {
                                                                        reloadContacts(s)
                                                                        checkNameCollision(s, result.uuid)
                                                                    }
                                                                    screen = "home"
                                                                }
                                                                is AddContactResult.Error -> {
                                                                    scanError = scanErrorLabel(result.reason)
                                                                    scanAttempt += 1 // remount ScanQrScreen to retry the same code
                                                                }
                                                            }
                                                        }
                                                    }
                                                },
                                            )
                                        }
                                    }
                                }
                            }
                            "rekey" -> {
                                val s = session
                                val peer = keyScanPeer
                                if (s == null || peer == null) {
                                    Text(if (lang == "es") "Todavía no hay conexión" else "Not connected yet", modifier = Modifier.padding(24.dp))
                                } else {
                                    val name = contacts.firstOrNull { it.peerUuid == peer }?.alias ?: ""
                                    Column(modifier = Modifier.fillMaxSize()) {
                                        Text(
                                            if (lang == "es") "Escanea el QR de $name en persona (o pega el link que te mandó por otro medio). Así la app comprueba que la llave nueva es de verdad suya."
                                            else "Scan $name's QR in person (or paste the link they sent you another way). That way the app checks the new key really is theirs.",
                                            modifier = Modifier.padding(16.dp),
                                        )
                                        key(scanAttempt) {
                                            ScanQrScreen(
                                                lang = lang,
                                                errorText = scanError,
                                                onResult = { text ->
                                                    coroutineScope.launch {
                                                        val r = withContext(Dispatchers.IO) {
                                                            runCatching { s.acceptNewKeyFromQr(peer, text) }.getOrDefault(ChatSession.KeyCheck.Failed("network_error"))
                                                        }
                                                        when (r) {
                                                            is ChatSession.KeyCheck.Failed -> {
                                                                scanError = scanErrorLabel(r.reason)
                                                                scanAttempt += 1
                                                            }
                                                            else -> {
                                                                withContext(Dispatchers.IO) { reloadContacts(s) }
                                                                if (r is ChatSession.KeyCheck.Unchanged) {
                                                                    mediaError = if (lang == "es") "Su QR tiene la misma llave de siempre: el aviso no venía de su teléfono. Se mantiene la llave anterior."
                                                                    else "Their QR has the same key as always: the notice did not come from their phone. The old key is kept."
                                                                }
                                                                keyScanPeer = null
                                                                currentPeer = peer
                                                                screen = "conversation"
                                                            }
                                                        }
                                                    }
                                                },
                                            )
                                        }
                                    }
                                }
                            }
                            "newgroup" -> {
                                val s = session
                                if (s == null) {
                                    Text(tr("Error: todavía no hay conexión", "Error: not connected yet"), modifier = Modifier.padding(24.dp))
                                } else {
                                    val options = contacts.filter { !it.isGroup }.map { GroupMemberOption(it.peerUuid, it.alias) }
                                    CreateGroupScreen(
                                        contacts = options,
                                        lang = lang,
                                        onCreate = { name, memberUuids ->
                                            coroutineScope.launch {
                                                withContext(Dispatchers.IO) {
                                                    val gid = s.createGroup(name, memberUuids)
                                                    reloadContacts(s)
                                                    // Hand the signed roster to the members so their phones accept the group.
                                                    // Best-effort: the outbox retries anyone offline (see announceRoster).
                                                    try {
                                                        s.announceRoster(gid)
                                                    } catch (_: Exception) {
                                                    }
                                                }
                                                screen = "home"
                                            }
                                        },
                                    )
                                }
                            }
                            "managegroup" -> {
                                val peer = currentPeer
                                val s = session
                                val gid = peer?.let { groupIdFromThreadKey(it) }
                                val group = gid?.let { s?.stores?.groups?.get(it) }
                                if (s == null || gid == null || group == null) {
                                    Text(tr("Error: no hay grupo abierto", "Error: no group is open"), modifier = Modifier.padding(24.dp))
                                } else {
                                    // Recomputed on every reloadContacts (onGroupsChanged fires after add/remove),
                                    // since `contacts` is read below and is Compose state.
                                    val roster = s.stores.groups.members(gid)
                                    val inGroup = roster.map { it.uuid }.toHashSet()
                                    val memberRows = roster.map { m ->
                                        // The name frozen at join (group v2) first, the same one every member sees.
                                        val name = m.alias
                                            ?: contacts.firstOrNull { !it.isGroup && it.peerUuid == m.uuid }?.alias
                                            ?: if (m.uuid == s.uuid) alias else ("Miembro · " + m.uuid.take(4))
                                        GroupMemberRow(
                                            m.uuid, name,
                                            isAdmin = m.uuid == group.adminUuid,
                                            isSelf = m.uuid == s.uuid,
                                            isBlocked = s.stores.blocked.isBlocked(m.uuid),
                                        )
                                    }
                                    val addable = contacts.filter { !it.isGroup && it.peerUuid !in inGroup }
                                        .map { GroupMemberOption(it.peerUuid, it.alias) }
                                    ManageGroupScreen(
                                        groupName = group.name,
                                        isAdmin = group.adminUuid == s.uuid,
                                        members = memberRows,
                                        addable = addable,
                                        lang = lang,
                                        onAdd = { uuids ->
                                            // Durable scope + roster fan-out retried by the outbox: survives the
                                            // Activity being torn down mid-announce (same as a group send).
                                            ChatForegroundService.launchDurable {
                                                try {
                                                    s.addMembers(gid, uuids)
                                                } catch (e: Throwable) {
                                                    sendError = friendlySendError(tr("No se pudo agregar al grupo", "Could not add to the group"), e)
                                                }
                                            }
                                        },
                                        onRemove = { uuid ->
                                            ChatForegroundService.launchDurable {
                                                try {
                                                    s.removeMembers(gid, listOf(uuid))
                                                } catch (e: Throwable) {
                                                    sendError = friendlySendError(tr("No se pudo quitar del grupo", "Could not remove from the group"), e)
                                                }
                                            }
                                        },
                                        onRename = { newName ->
                                            ChatForegroundService.launchDurable {
                                                try {
                                                    s.renameGroup(gid, newName)
                                                } catch (e: Throwable) {
                                                    sendError = friendlySendError(tr("No se pudo renombrar el grupo", "Could not rename the group"), e)
                                                }
                                            }
                                        },
                                        onDelete = {
                                            // Durable: the revocation roster to every member is retried by the
                                            // outbox even if the Activity is torn down. Leave the group screen
                                            // right away -- it is gone locally once deleteGroup runs.
                                            ChatForegroundService.launchDurable {
                                                try {
                                                    s.deleteGroup(gid)
                                                } catch (e: Throwable) {
                                                    sendError = friendlySendError(tr("No se pudo eliminar el grupo", "Could not delete the group"), e)
                                                }
                                            }
                                            currentPeer = null
                                            screen = "home"
                                        },
                                        onBlock = { uuid ->
                                            // Owner 2026-11-28: silence this member on THIS phone (any viewer).
                                            // reloadContacts triggers recomposition so the row flips to "bloqueado".
                                            s.blockPeer(uuid)
                                            reloadContacts(s)
                                        },
                                        onUnblock = { uuid ->
                                            s.stores.blocked.unblock(uuid)
                                            reloadContacts(s)
                                        },
                                        onLeave = {
                                            // Durable: the leave notice to the admin is retried by the outbox.
                                            // The group is gone locally as soon as leaveGroup runs, so go home.
                                            ChatForegroundService.launchDurable {
                                                try {
                                                    s.leaveGroup(gid)
                                                } catch (e: Throwable) {
                                                    sendError = friendlySendError(tr("No se pudo salir del grupo", "Could not leave the group"), e)
                                                }
                                            }
                                            currentPeer = null
                                            screen = "home"
                                        },
                                    )
                                }
                            }
                            "conversation" -> {
                                val peer = currentPeer
                                val s = session
                                if (peer == null || s == null) {
                                    Text(tr("Error: no hay conversación abierta", "Error: no conversation is open"), modifier = Modifier.padding(24.dp))
                                } else {
                                    // Real bug found 2026-11-10 (reported: a voice note "se envió
                                    // pero no se escucha" -- arrived, but playing it produced no
                                    // sound): `key(disappearTick)` here discards and rebuilds this
                                    // WHOLE subtree -- including ConversationScreen's own internal
                                    // `remember`ed dialog state (`viewingImage`/`viewingVoice`) --
                                    // every time it changes. Opening a message calls
                                    // `Disappear.open()`, which fires `onChange` and bumps
                                    // `disappearTick` as its OWN side effect, so the very act of
                                    // tapping "toca para escuchar" discarded the just-opened
                                    // viewer's state on the next recomposition, before playback
                                    // had a real chance to start. `items`/`quotingText` still need
                                    // to recompute on every `disappearTick` change, but that only
                                    // needs disappearTick to be READ in this scope, not `key()`'s
                                    // much stronger "throw away all child state" behavior.
                                    @Suppress("UNUSED_EXPRESSION") disappearTick
                                    run {
                                        val items = s.disappear.view(peer)
                                        val quotingText = quotingMid?.let { mid -> s.disappear.textOf(mid)?.toString(Charsets.UTF_8) }
                                        Column(modifier = Modifier.fillMaxSize()) {
                                            sendError?.let { Text(it, modifier = Modifier.padding(horizontal = 16.dp)) }
                                            imageError?.let { Text(it, modifier = Modifier.padding(horizontal = 16.dp)) }
                                            voiceError?.let { Text(it, modifier = Modifier.padding(horizontal = 16.dp)) }
                                            mediaError?.let { Text(it, modifier = Modifier.padding(horizontal = 16.dp)) }
                                            ConversationScreen(
                                                items = items,
                                                lang = lang,
                                                draft = draft,
                                                onDraftChange = { draft = it },
                                                quotingText = quotingText,
                                                onSetQuote = { mid -> quotingMid = mid },
                                                onCancelQuote = { quotingMid = null },
                                                onOpenMessage = { mid -> s.openMessage(mid) },
                                                isImage = { mid -> s.isImage(mid) },
                                                onOpenImage = { mid -> s.openMessage(mid)?.text },
                                                onPickImage = {
                                                    imageError = null
                                                    pickImageLauncher.launch(
                                                        androidx.activity.result.PickVisualMediaRequest(
                                                            androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia.ImageOnly,
                                                        ),
                                                    )
                                                },
                                                onTakePhoto = {
                                                    imageError = null
                                                    val f = java.io.File.createTempFile("camera-", ".jpg", context.cacheDir)
                                                    val uri = androidx.core.content.FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", f)
                                                    pendingCameraUri = uri
                                                    takePhotoLauncher.launch(uri)
                                                },
                                                isFile = { mid -> s.isFile(mid) },
                                                isVideo = { mid -> s.isVideo(mid) },
                                                onOpenMedia = { mid -> s.openMediaMessage(mid)?.text },
                                                onMediaFinished = { mid ->
                                                    s.finishVoiceMessage(mid)
                                                    context.cacheDir.listFiles { f -> f.name.startsWith("share-") }?.forEach { it.delete() }
                                                },
                                                onPickFile = { mediaError = null; pickFileLauncher.launch(arrayOf("*/*")) },
                                                onPickVideo = { mediaError = null; pickVideoLauncher.launch(arrayOf("video/*")) },
                                                onRecordVideo = {
                                                    mediaError = null
                                                    val f = java.io.File.createTempFile("videorec-", ".mp4", context.cacheDir)
                                                    val uri = androidx.core.content.FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", f)
                                                    pendingVideoFile = f.absolutePath
                                                    val i = android.content.Intent(android.provider.MediaStore.ACTION_VIDEO_CAPTURE).apply {
                                                        putExtra(android.provider.MediaStore.EXTRA_OUTPUT, uri)
                                                        putExtra(android.provider.MediaStore.EXTRA_DURATION_LIMIT, 20)
                                                        putExtra(android.provider.MediaStore.EXTRA_SIZE_LIMIT, com.fcyber.chat.core.wire.InnerWire.MAX_VIDEO_BYTES.toLong())
                                                        putExtra(android.provider.MediaStore.EXTRA_VIDEO_QUALITY, 0)
                                                        addFlags(android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION or android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                                    }
                                                    runCatching { recordVideoLauncher.launch(i) }.onFailure { mediaError = tr("No hay una app de cámara para grabar video", "There is no camera app to record video") }
                                                },
                                                onOpenFileWith = { name, mime, bytes ->
                                                    runCatching {
                                                        // Audit 2026-12-26: the name comes from the SENDER. Keep only a plain file
                                                        // name (no "/", "\", "..", control chars) so it can never point outside the cache.
                                                        val safe = name.substringAfterLast('/').substringAfterLast('\\')
                                                            .replace(Regex("[^A-Za-z0-9._ -]"), "_").replace("..", "_").trim().take(80).ifBlank { "archivo" }
                                                        // Audit 2026-12-26 (3rd round): the MIME type came from the sender too. Declared as
                                                        // an APK, "Abrir" offered the package installer -- and this app holds the install
                                                        // permission (for its own updates), so a contact could push a spy app in two taps.
                                                        // Now the type comes from the cleaned name's extension, and installers are never opened.
                                                        val safeMime = openableMime(safe)
                                                        if (safeMime == null || looksLikeAndroidPackage(bytes)) {
                                                            mediaError = tr("Por seguridad, FCyber Chat no abre instaladores de apps recibidos.", "For safety, FCyber Chat does not open app installers it receives.")
                                                            return@runCatching
                                                        }
                                                        val f = java.io.File(context.cacheDir, "share-" + safe)
                                                        f.writeBytes(bytes)
                                                        // Audit 13 (2026-12-28): this plaintext copy was deleted only when the viewer was
                                                        // closed here, or when the service restarted (often days later). If the user went
                                                        // straight to the other app and never came back, a disappearing document stayed on
                                                        // disk. Now it also goes after 5 minutes, the same backstop the message itself has.
                                                        ChatForegroundService.launchDurable {
                                                            kotlinx.coroutines.delay(5 * 60_000L)
                                                            f.delete()
                                                        }
                                                        val uri = androidx.core.content.FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", f)
                                                        val view = android.content.Intent(android.content.Intent.ACTION_VIEW).apply {
                                                            setDataAndType(uri, safeMime)
                                                            addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                                        }
                                                        context.startActivity(android.content.Intent.createChooser(view, tr("Abrir con", "Open with")))
                                                    }.onFailure { mediaError = tr("No hay una app para abrir este documento", "There is no app to open this document") }
                                                },
                                                onSaveFile = { name, mime, bytes ->
                                                    pendingSave = bytes
                                                    val i = android.content.Intent(android.content.Intent.ACTION_CREATE_DOCUMENT).apply {
                                                        addCategory(android.content.Intent.CATEGORY_OPENABLE)
                                                        type = mime.ifBlank { "application/octet-stream" }
                                                        putExtra(android.content.Intent.EXTRA_TITLE, name)
                                                    }
                                                    runCatching { saveFileLauncher.launch(i) }.onFailure { pendingSave = null; mediaError = tr("No se pudo abrir el selector para guardar", "Could not open the save dialog") }
                                                },
                                                onReact = { mid, emoji ->
                                                    ChatForegroundService.launchDurable { runCatching { s.sendReaction(peer, mid, emoji) } }
                                                },
                                                movedNoticeName = if (!isGroupThread(peer) && peer in movedNotes) contacts.firstOrNull { it.peerUuid == peer }?.alias else null,
                                                onDismissMovedNotice = {
                                                    movedNotes = movedNotes - peer
                                                    coroutineScope.launch(Dispatchers.IO) { runCatching { s.dismissMovedNote(peer) } }
                                                },
                                                keyChangedName = if (!isGroupThread(peer) && contacts.firstOrNull { it.peerUuid == peer }?.keyChanged == true)
                                                    contacts.firstOrNull { it.peerUuid == peer }?.alias else null,
                                                onAcceptNewKey = {
                                                    // Audit 11: only by scanning their QR (the relay cannot fake it).
                                                    keyScanPeer = peer
                                                    scanError = null
                                                    scanAttempt += 1
                                                    screen = "rekey"
                                                },
                                                onBlockKeyChange = {
                                                    s.blockPeer(peer)
                                                    reloadContacts(s)
                                                    currentPeer = null
                                                    screen = "home"
                                                },
                                                isVoice = { mid -> s.isVoice(mid) },
                                                onOpenVoice = { mid -> s.openVoiceMessage(mid)?.text },
                                                onVoiceFinished = { mid -> s.finishVoiceMessage(mid) },
                                                maxVoiceSeconds = com.fcyber.chat.core.wire.InnerWire.MAX_VOICE_SECONDS,
                                                isRecordingVoice = isRecordingVoice,
                                                recordingSecondsLeft = recordingSecondsLeft,
                                                onStartRecordingVoice = {
                                                    voiceError = null
                                                    if (androidx.core.content.ContextCompat.checkSelfPermission(context, android.Manifest.permission.RECORD_AUDIO) ==
                                                        android.content.pm.PackageManager.PERMISSION_GRANTED
                                                    ) {
                                                        reallyStartRecording()
                                                    } else {
                                                        recordAudioPermissionLauncher.launch(android.Manifest.permission.RECORD_AUDIO)
                                                    }
                                                },
                                                onStopRecordingVoice = {
                                                    isRecordingVoice = false
                                                    sendRecordedVoice(voiceRecorder.stop())
                                                },
                                                onCancelRecordingVoice = {
                                                    isRecordingVoice = false
                                                    voiceRecorder.cancel()
                                                },
                                                ttlSeconds = ttlSeconds,
                                                onSend = {
                                                    val text = draft
                                                    if (text.isNotBlank()) {
                                                        val quoteBytes = quotingMid?.let { mid -> s.disappear.textOf(mid) }
                                                        draft = ""
                                                        quotingMid = null
                                                        sendError = null
                                                        // Same reasoning as the photo/voice sends: durable scope, survives the
                                                        // Activity being torn down mid-send (see ChatForegroundService.launchDurable).
                                                        ChatForegroundService.launchDurable {
                                                            try {
                                                                // A group thread fans out (B.7); a 1:1 thread sends over its single session.
                                                                val gid = groupIdFromThreadKey(peer)
                                                                if (gid != null) s.sendGroupText(gid, text.toByteArray(Charsets.UTF_8), quoteBytes)
                                                                else s.sendText(peer, text.toByteArray(Charsets.UTF_8), quoteBytes)
                                                            } catch (e: Throwable) {
                                                                sendError = friendlySendError(tr("No se pudo enviar", "Could not send"), e)
                                                            }
                                                        }
                                                    }
                                                },
                                                onDeleteChat = { s.wipePeer(peer) },
                                                // Owner 2026-11-28: 1:1 only (hidden in groups). Remove or block the contact,
                                                // then refresh the list and go back home so the now-gone chat isn't left open.
                                                onRemoveContact = {
                                                    s.removeContact(peer)
                                                    reloadContacts(s)
                                                    currentPeer = null
                                                    screen = "home"
                                                },
                                                onBlock = {
                                                    s.blockPeer(peer)
                                                    reloadContacts(s)
                                                    currentPeer = null
                                                    screen = "home"
                                                },
                                                showContactActions = !isGroupThread(peer),
                                                // In a group, label each incoming message with its sender's name, and hide
                                                // photo/voice (group media is a later step); a 1:1 chat keeps both off/on as before.
                                                resolveSender = if (isGroupThread(peer)) {
                                                    // Group v2 (owner 2026-12-02): everyone in the group sees the SAME name -- the one
                                                    // frozen when the member joined, signed by the admin -- even for our own contacts,
                                                    // so nobody can pass as another member by renaming. Old v1 rosters fall back.
                                                    { u ->
                                                        val gidForName = groupIdFromThreadKey(peer)
                                                        gidForName?.let { g -> session?.groupMemberAlias(g, u) }
                                                            ?: contacts.firstOrNull { !it.isGroup && it.peerUuid == u }?.alias
                                                            ?: ("Miembro · " + u.take(4))
                                                    }
                                                } else null,
                                                // Group photos/voice notes now fan out (B.7); media is enabled for groups too.
                                                allowMedia = true,
                                            )
                                        }
                                    }
                                }
                            }
                            else -> Column(modifier = Modifier.fillMaxSize()) {
                                // Same fix as the "conversation" branch above: read disappearTick
                                // to keep this recomposing on change, without key()'s "discard all
                                // child state" side effect.
                                @Suppress("UNUSED_EXPRESSION") disappearTick
                                run {
                                    // Connection banner (owner 2026-11-30): the relay is reached over
                                    // Tor, whose first circuit takes ~10-25 s, so show "Conectando por
                                    // Tor…" meanwhile instead of looking frozen. Hidden once Ready.
                                    if (relayState != RelayState.Ready) {
                                        // Owner's design 2026-12-02: a small glowing dot + the status, no banner.
                                        Row(
                                            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            androidx.compose.foundation.layout.Box(
                                                Modifier.size(9.dp).background(MaterialTheme.colorScheme.primary.copy(alpha = 0.75f), androidx.compose.foundation.shape.CircleShape),
                                            )
                                            Text(
                                                relayStatusLabel(),
                                                style = MaterialTheme.typography.bodyMedium,
                                                color = MaterialTheme.colorScheme.primary.copy(alpha = 0.85f),
                                                modifier = Modifier.padding(start = 10.dp),
                                            )
                                        }
                                    }
                                    if (mostrarAvisoInicio) {
                                        Text(
                                            tr("Los mensajes se borran después de verse", "Messages are deleted after they are seen"),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)
                                                .clickable { mostrarAvisoInicio = false },
                                        )
                                    }
                                    session?.let { s ->
                                        MessageRequestsSection(
                                            lang = lang,
                                            requests = requests,
                                            onAccept = { peer ->
                                                coroutineScope.launch {
                                                    val ok = runCatching { s.acceptRequest(peer) }.getOrDefault(false)
                                                    if (ok) reloadContacts(s)
                                                    else android.widget.Toast.makeText(this@MainActivity, tr("No se pudo aceptar ahora. Revisa la conexión e inténtalo de nuevo.", "Could not accept right now. Check the connection and try again."), android.widget.Toast.LENGTH_LONG).show()
                                                }
                                            },
                                            onReject = { peer -> s.rejectRequest(peer) },
                                            onBlock = { peer -> s.blockRequest(peer); reloadContacts(s) },
                                        )
                                    }
                                    if (contacts.isEmpty()) {
                                        Column(modifier = Modifier.padding(24.dp)) {
                                            Text(tr("Todavía no tienes contactos. Toca \"Agregar\" y escanea el QR de alguien.", "You have no contacts yet. Tap \"Add\" and scan someone's QR."))
                                        }
                                    } else {
                                        ChatListScreen(
                                            items = contacts,
                                            lang = lang,
                                            onOpenPeer = { uuid ->
                                                currentPeer = uuid
                                                draft = ""
                                                quotingMid = null
                                                sendError = null
                                                screen = "conversation"
                                            },
                                            onRenamePeer = { uuid ->
                                                val stored = session?.stores?.contacts?.get(uuid)
                                                renameDraft = stored?.nickname ?: stored?.alias ?: contacts.firstOrNull { it.peerUuid == uuid }?.alias ?: ""
                                                renameFullDraft = stored?.fullName ?: ""
                                                renamingPeer = uuid
                                            },
                                            filter = chatFilter,
                                            onTogglePin = { k -> session?.let { s -> s.setPinned(k, contacts.firstOrNull { it.peerUuid == k }?.pinned != true); reloadContacts(s) } },
                                            onToggleMute = { k -> session?.let { s -> s.setMuted(k, contacts.firstOrNull { it.peerUuid == k }?.muted != true); reloadContacts(s) } },
                                            onToggleArchive = { k -> session?.let { s -> s.setArchived(k, contacts.firstOrNull { it.peerUuid == k }?.archived != true); reloadContacts(s) } },
                                        )
                                    }
                                }
                                Column(modifier = Modifier.padding(24.dp)) {
                                    // Owner asked 2026-11-09 to hide the connection-status line while
                                    // they're the only one testing, to see the clean screen -- the
                                    // startup error stays visible (real failures, not cosmetic).
                                    startupError?.let { Text(tr("Error al iniciar: $it", "Startup error: $it")) }
                                }
                            }
                        }
                    }
                    }
                    }
                }
            }
        } } // NoKeyboardLearning + setContent
    }
}

/**
 * "Solicitudes de mensaje" (owner 2026-12-02). Shown on the chat list only when there is at least one
 * request: people who are not contacts and wrote with an old, used or expired link. Collapsed to one
 * line; opened, each request shows the name the person typed (unverified -- they chose it) with
 * Aceptar / Rechazar / Bloquear. Nothing they sent before being accepted was kept.
 */
@androidx.compose.runtime.Composable
private fun MessageRequestsSection(
    lang: String,
    requests: List<MessageRequestStore.Request>,
    onAccept: (String) -> Unit,
    onReject: (String) -> Unit,
    onBlock: (String) -> Unit,
) {
    if (requests.isEmpty()) return
    fun tr(es: String, en: String): String = if (lang == "es") es else en
    var open by remember { mutableStateOf(false) }
    Surface(color = MaterialTheme.colorScheme.tertiaryContainer, modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
            Text(
                tr("Solicitudes de mensaje (${requests.size})", "Message requests (${requests.size})") + if (open) "" else " · tocar para ver",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onTertiaryContainer,
                modifier = Modifier.fillMaxWidth().clickable { open = !open }.padding(vertical = 6.dp),
            )
            if (open) {
                Text(
                    tr("Personas que no son tus contactos y usaron un link viejo o ya usado. El nombre lo escribieron ellas. Si aceptas, tendrán que escribirte de nuevo.", "People who are not your contacts and used an old or already-used link. They wrote the name themselves. If you accept, they will have to write to you again."),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onTertiaryContainer,
                    modifier = Modifier.padding(bottom = 6.dp),
                )
                for (r in requests) {
                    val name = r.alias ?: (tr("Sin nombre", "No name") + " · " + r.uuid.take(4) + "…" + r.uuid.takeLast(4))
                    Column(modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                        Text(name, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onTertiaryContainer)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = { onAccept(r.uuid) }) { Text(tr("Aceptar", "Accept")) }
                            TextButton(onClick = { onReject(r.uuid) }) { Text(tr("Rechazar", "Reject")) }
                            TextButton(onClick = { onBlock(r.uuid) }) { Text(tr("Bloquear", "Block")) }
                        }
                    }
                }
            }
        }
    }
}
