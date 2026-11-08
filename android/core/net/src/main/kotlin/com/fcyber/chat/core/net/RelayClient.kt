package com.fcyber.chat.core.net

import com.fcyber.chat.core.crypto.HybridIdentity
import com.fcyber.chat.core.crypto.signInboxAuth
import com.fcyber.chat.core.wire.RelayWireV2
import com.fcyber.chat.core.wire.RelayWireV2.ClientFrame
import com.fcyber.chat.core.wire.RelayWireV2.ServerFrame
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.security.SecureRandom
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.TimeUnit

/** PRODUCTION_PLAN.md A8: OkHttp WebSocket client for relay protocol v2. `wss://` only. */
sealed class RelayState {
    data object Disconnected : RelayState()
    data object Connecting : RelayState()
    data object Authenticating : RelayState()
    /** Authenticated and listening on the own inbox; ready to send/receive. */
    data object Ready : RelayState()
    data class Failed(val reason: String) : RelayState()
}

class RelayError(val reason: String) : Exception(reason)

class OutgoingSend(val to: ByteArray, val mid: ByteArray, val body: ByteArray)

class RelayClient(
    private val url: String,
    private val identity: HybridIdentity,
    private val uuid: String,
    private val serverName: String = "fcyber-chat-relay-v2",
    private val httpClient: OkHttpClient = OkHttpClient.Builder().pingInterval(30, TimeUnit.SECONDS).build(),
    private val scope: CoroutineScope = CoroutineScope(Dispatchers.Default),
    /**
     * TEST ONLY. Production code must never set this to `false`: PRODUCTION_PLAN.md B.3 point 5
     * requires `wss://` always. It exists only so a JVM test can point this client at a plain
     * `ws://` instance of the real A7 server running locally (no TLS cert to test against).
     */
    requireWss: Boolean = true,
) {
    init {
        require(!requireWss || url.startsWith("wss://")) { "RelayClient only connects over wss:// (PRODUCTION_PLAN.md B.3 point 5)" }
    }

    @Volatile var state: RelayState = RelayState.Disconnected
        private set
    var onStateChange: ((RelayState) -> Unit)? = null
    var onDeliver: ((mid: ByteArray, body: ByteArray, ageMin: Long) -> Unit)? = null

    private var ws: WebSocket? = null
    private var job: Job? = null
    private var closedByUser = false
    private var reconnectAttempt = 0

    // The wire protocol has no per-request id: one reply follows one request, in order, on a
    // given connection. `deliver` is the one unsolicited push, routed to `onDeliver` instead.
    private val pending = ConcurrentLinkedQueue<CompletableDeferred<ServerFrame>>()
    private val sendMutex = Mutex() // serialises outgoing requests so replies can be matched by order
    private val offlineQueue = ConcurrentLinkedQueue<OutgoingSend>()

    private fun setState(s: RelayState) {
        state = s
        onStateChange?.invoke(s)
    }

    fun connect() {
        closedByUser = false
        job?.cancel()
        job = scope.launch { connectLoop() }
    }

    fun close() {
        closedByUser = true
        job?.cancel()
        ws?.close(1000, "client closing")
        ws = null
        failAllPending("closed")
        setState(RelayState.Disconnected)
    }

    /** Push notifications are intentionally NOT wired up (owner decision E3: the `nogms` build only, no FCM/Google code at all). */
    fun registerPushToken(token: String?) {
        // Deliberately a no-op. Kept as a stub so callers have one place to call, not because it does anything.
    }

    /** Queues if not currently connected+authenticated; flushed in order once `Ready` again. */
    fun send(to: ByteArray, mid: ByteArray, body: ByteArray) {
        if (state != RelayState.Ready) {
            offlineQueue.add(OutgoingSend(to, mid, body))
            return
        }
        scope.launch {
            try {
                request(ClientFrame.Send(to, mid, body))
            } catch (_: Exception) {
                offlineQueue.add(OutgoingSend(to, mid, body)) // connection dropped mid-flight: keep it for the next reconnect
            }
        }
    }

    suspend fun ack(mid: ByteArray): ServerFrame = request(ClientFrame.Ack(mid))
    suspend fun putBundle(bundle: ByteArray): ServerFrame = request(ClientFrame.PutBundle(bundle))
    suspend fun getBundle(inbox: ByteArray): ServerFrame = request(ClientFrame.GetBundle(inbox))
    suspend fun requestCert(): ServerFrame = request(ClientFrame.Cert)

    private suspend fun connectLoop() {
        while (!closedByUser) {
            setState(RelayState.Connecting)
            val opened = CompletableDeferred<Unit>()
            val closedOrFailed = CompletableDeferred<String>()
            val request = Request.Builder().url(url).build()
            val socket = httpClient.newWebSocket(
                request,
                object : WebSocketListener() {
                    override fun onOpen(webSocket: WebSocket, response: Response) {
                        opened.complete(Unit)
                    }
                    override fun onMessage(webSocket: WebSocket, text: String) {
                        handleIncoming(text)
                    }
                    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                        webSocket.close(1000, null)
                    }
                    override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                        if (!closedOrFailed.isCompleted) closedOrFailed.complete(reason.ifBlank { "closed" })
                    }
                    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                        if (!closedOrFailed.isCompleted) closedOrFailed.complete(t.message ?: "failure")
                    }
                },
            )
            ws = socket
            try {
                val authResult = authenticateAndListen(socket)
                if (authResult) {
                    reconnectAttempt = 0
                    setState(RelayState.Ready)
                    flushOfflineQueue()
                    closedOrFailed.await() // sleeps here until the connection drops
                } else {
                    socket.close(1000, "auth failed")
                }
            } catch (_: Exception) {
                // fall through to reconnect
            }
            failAllPending("disconnected")
            ws = null
            if (closedByUser) break
            setState(RelayState.Failed("disconnected"))
            delay(backoffMs())
        }
    }

    /** Waits for the server's `challenge`, authenticates, and starts listening. Returns false on any failure (never throws past this point). */
    private suspend fun authenticateAndListen(socket: WebSocket): Boolean {
        setState(RelayState.Authenticating)
        val challengeFrame = waitForNext() as? ServerFrame.Challenge ?: return false
        val sig = signInboxAuth(identity, serverName, uuid, challengeFrame.nonce)
        val ik = identity.classical.publicKey.serialize()
        val authReply = sendAndWait(socket, ClientFrame.Auth(ik, uuid, sig))
        if (authReply !is ServerFrame.Ok) return false
        val listenReply = sendAndWait(socket, ClientFrame.Listen)
        return listenReply is ServerFrame.Ok
    }

    private fun handleIncoming(text: String) {
        val frame = RelayWireV2.parseServerFrame(text) ?: return
        if (frame is ServerFrame.Deliver) {
            onDeliver?.invoke(frame.mid, frame.body, frame.ageMin)
            return
        }
        pending.poll()?.complete(frame)
    }

    private fun failAllPending(reason: String) {
        var d = pending.poll()
        while (d != null) {
            d.completeExceptionally(RelayError(reason))
            d = pending.poll()
        }
    }

    private suspend fun waitForNext(): ServerFrame {
        val d = CompletableDeferred<ServerFrame>()
        pending.add(d)
        return d.await()
    }

    private suspend fun sendAndWait(socket: WebSocket, frame: ClientFrame): ServerFrame {
        val d = CompletableDeferred<ServerFrame>()
        pending.add(d)
        socket.send(String(RelayWireV2.encodeClientFrame(frame), Charsets.UTF_8))
        return d.await()
    }

    private suspend fun request(frame: ClientFrame): ServerFrame = sendMutex.withLock {
        val socket = ws ?: throw RelayError("not_connected")
        sendAndWait(socket, frame)
    }

    private suspend fun flushOfflineQueue() {
        while (state == RelayState.Ready) {
            val item = offlineQueue.poll() ?: break
            try {
                val reply = request(ClientFrame.Send(item.to, item.mid, item.body))
                if (reply !is ServerFrame.Ok) { offlineQueue.add(item); break }
            } catch (_: Exception) {
                offlineQueue.add(item)
                break
            }
        }
    }

    private fun backoffMs(): Long {
        reconnectAttempt++
        val base = minOf(30_000L, 1_000L * (1L shl minOf(reconnectAttempt, 5)))
        val jitter = SecureRandom().nextLong(base / 2 + 1)
        return base / 2 + jitter
    }
}
