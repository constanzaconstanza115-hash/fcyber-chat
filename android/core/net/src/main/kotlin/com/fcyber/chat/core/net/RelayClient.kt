package com.fcyber.chat.core.net

import com.fcyber.chat.core.crypto.HybridIdentity
import com.fcyber.chat.core.crypto.signInboxAuth
import com.fcyber.chat.core.crypto.signInboxAuthPq
import com.fcyber.chat.core.wire.RelayWireV2
import com.fcyber.chat.core.wire.RelayWireV2.ClientFrame
import com.fcyber.chat.core.wire.RelayWireV2.ServerFrame
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.security.KeyStore
import java.security.SecureRandom
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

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

/** True for a `ws://<host>.onion[:port][/...]` URL -- a Tor onion, where plain ws:// is allowed. */
private fun isOnionWs(u: String): Boolean =
    u.startsWith("ws://") && u.removePrefix("ws://").substringBefore('/').substringBefore(':').endsWith(".onion")

/**
 * Two kinds of connection (audit 2026-11-12):
 *  - ONE authenticated connection, signed with the own identity key: `listen` (receive), `ack`,
 *    `put_bundle`, `cert`. The relay necessarily knows whose inbox this is.
 *  - A fresh ANONYMOUS connection per `send` and per `get_bundle`: never authenticated, with its
 *    own TLS context (no session resumption that could tie it to the authenticated one). Before
 *    this, every send went over the authenticated connection, so the relay saw "identity X sent
 *    to inbox Y" live even though sealed sender hides X inside the message -- i.e. the contact
 *    graph. Now the relay only sees "somebody sent to inbox Y". What can still link the two is
 *    the network address and timing; hiding that needs a network-layer mix (Tor) on top, which
 *    only helps at all because of this split.
 */
private const val PQ_RETRY_MS = 10 * 60_000L
private const val PQ_ATTEMPT_MS = 20_000L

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
    /**
     * Applied to the fresh per-request ANONYMOUS OkHttp client (and only it). The app uses it to
     * route that client through embedded Tor (`.tor(tor)`) so a `send` never leaks the real IP; a
     * JVM test leaves it empty. Kept as a plain lambda so `:core:net` never depends on the Tor lib.
     */
    private val anonClientConfig: (OkHttpClient.Builder) -> Unit = {},
    /** Owner 2026-12-02: this app's version code, sent at login so the relay can refuse outdated apps. */
    private val clientVersion: Long? = null,
    /**
     * Owner 2026-12-11, optional post-quantum transport: the same relay protocol over TLS 1.3 with the
     * hybrid X25519MLKEM768 key exchange ([PqTls]) on a second port. Tried first whenever [pqEnabled]
     * says so; if it cannot even complete the handshake (port not published, old relay, no support),
     * the client falls back at once to the plain [url] exactly as before and retries the PQ port
     * only every 10 minutes. [pqHttpClient] is the authenticated-connection client for [pqUrl],
     * [pqAnonClientConfig] configures the per-request anonymous clients for it.
     */
    private val pqUrl: String? = null,
    private val pqHttpClient: OkHttpClient? = null,
    private val pqAnonClientConfig: ((OkHttpClient.Builder) -> Unit)? = null,
    private val pqEnabled: () -> Boolean = { false },
    /** Audit 2026-12-17: the still-valid sender certificate bytes (or null), sent with `auth` -- see ClientFrame.Auth.sc. */
    private val senderCert: () -> ByteArray? = { null },
) {
    @Volatile private var pqRetryAfterMs = 0L
    private fun pqActive(): Boolean = pqUrl != null && pqHttpClient != null && pqAnonClientConfig != null && pqEnabled() && System.currentTimeMillis() >= pqRetryAfterMs
    private fun pqFailed() { pqRetryAfterMs = System.currentTimeMillis() + PQ_RETRY_MS }
    /** The post-quantum attempt failed before the relay's first frame: nothing was sent, so trying the plain port is safe. */
    private class PqUnreachable : Exception()

    /** Last reason the relay refused our login ("outdated" = this app must be updated). */
    @Volatile private var lastAuthError: String? = null
    init {
        // wss:// everywhere, EXCEPT a Tor onion address: over Tor the onion layer already
        // authenticates and encrypts the hop end to end, so ws:// to a *.onion is safe (and onion
        // services commonly speak plain ws). Everything else must still be wss://.
        require(!requireWss || url.startsWith("wss://") || isOnionWs(url)) {
            "RelayClient only connects over wss:// (or ws:// to a .onion over Tor)"
        }
    }

    @Volatile var state: RelayState = RelayState.Disconnected
        private set
    var onStateChange: ((RelayState) -> Unit)? = null
    var onDeliver: ((mid: ByteArray, body: ByteArray, ageMin: Long) -> Unit)? = null

    /** Increments every time the authenticated connection becomes [RelayState.Ready], so a caller can notice "new connection" without owning [onStateChange]. */
    @Volatile var readyGeneration: Long = 0
        private set

    private var ws: WebSocket? = null
    private var job: Job? = null
    private var closedByUser = false
    private var reconnectAttempt = 0

    // The wire protocol has no per-request id: one reply follows one request, in order, on a
    // given connection. `deliver` is the one unsolicited push, routed to `onDeliver` instead.
    private val pending = ConcurrentLinkedQueue<CompletableDeferred<ServerFrame>>()
    private val sendMutex = Mutex() // serialises outgoing requests so replies can be matched by order
    private val offlineQueue = ConcurrentLinkedQueue<OutgoingSend>()
    private val flushMutex = Mutex()
    private val anonMutex = Mutex() // one anonymous send at a time, so messages leave in order
    @Volatile private var retryJob: Job? = null

    private fun setState(s: RelayState) {
        state = s
        if (s == RelayState.Ready) readyGeneration++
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
        retryJob?.cancel()
        ws?.close(1000, "client closing")
        ws = null
        failAllPending("closed")
        setState(RelayState.Disconnected)
    }

    /** Push notifications are intentionally NOT wired up (owner decision E3: the `nogms` build only, no FCM/Google code at all). */
    fun registerPushToken(token: String?) {
        // Deliberately a no-op. Kept as a stub so callers have one place to call, not because it does anything.
    }

    /**
     * Fire-and-forget send with an in-memory retry queue, for callers that do not need the
     * outcome. The app itself uses [sendNow] behind its own on-disk outbox instead, so a queued
     * message also survives the process being killed.
     */
    fun send(to: ByteArray, mid: ByteArray, body: ByteArray) {
        offlineQueue.add(OutgoingSend(to, mid, body))
        scope.launch { flushOfflineQueue() }
    }

    /**
     * One send over a fresh anonymous connection. Returns the relay's reply (`Ok`, or `Error` with
     * a reason); throws [RelayError] when the relay could not be reached at all.
     */
    suspend fun sendNow(to: ByteArray, mid: ByteArray, body: ByteArray): ServerFrame =
        anonMutex.withLock { anonRequest(ClientFrame.Send(to, mid, body)) }

    /** Anonymous too: looking up someone's bundle says who you are about to talk to. */
    suspend fun getBundle(inbox: ByteArray): ServerFrame = anonRequest(ClientFrame.GetBundle(inbox))

    suspend fun ack(mid: ByteArray): ServerFrame = request(ClientFrame.Ack(mid))
    suspend fun putBundle(bundle: ByteArray): ServerFrame = request(ClientFrame.PutBundle(bundle))
    suspend fun requestCert(): ServerFrame = request(ClientFrame.Cert)

    /** Owner 2026-12-01: TURN address + short-lived credentials, over the authenticated (Tor) connection. */
    suspend fun requestTurn(): ServerFrame = request(ClientFrame.Turn)

    private suspend fun connectLoop() {
        while (!closedByUser) {
            setState(RelayState.Connecting)
            val closedOrFailed = CompletableDeferred<String>()
            val viaPq = pqActive()
            var reachedReady = false
            val request = Request.Builder().url(if (viaPq) pqUrl!! else url).build()
            val socket = (if (viaPq) pqHttpClient!! else httpClient).newWebSocket(
                request,
                object : WebSocketListener() {
                    override fun onMessage(webSocket: WebSocket, text: String) {
                        handleIncoming(text)
                    }
                    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                        webSocket.close(1000, null)
                    }
                    override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                        if (!closedOrFailed.isCompleted) closedOrFailed.complete(reason.ifBlank { "closed" })
                        failAllPending("disconnected")
                    }
                    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                        if (!closedOrFailed.isCompleted) closedOrFailed.complete(t.message ?: "failure")
                        // Without this, a connection that fails before the server's challenge
                        // arrives left the handshake waiting forever and never reconnected.
                        failAllPending("disconnected")
                    }
                },
            )
            ws = socket
            try {
                val authResult = authenticateAndListen(socket)
                if (authResult) {
                    reachedReady = true
                    reconnectAttempt = 0
                    setState(RelayState.Ready)
                    scope.launch { flushOfflineQueue() }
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
            if (viaPq && !reachedReady) {
                // the PQ transport did not work: go straight to the plain port (no backoff), try PQ again in 10 min
                pqFailed()
                continue
            }
            setState(RelayState.Failed(lastAuthError ?: "disconnected"))
            delay(backoffMs())
        }
    }

    /** Waits for the server's `challenge`, authenticates, and starts listening. Returns false on any failure (never throws past this point). */
    private suspend fun authenticateAndListen(socket: WebSocket): Boolean {
        setState(RelayState.Authenticating)
        val challengeFrame = waitForNext() as? ServerFrame.Challenge ?: return false
        val sig = signInboxAuth(identity, serverName, uuid, challengeFrame.nonce)
        val ik = identity.classical.publicKey.serialize()
        val pqsig = signInboxAuthPq(identity, serverName, uuid, challengeFrame.nonce)
        val authReply = sendAndWait(socket, ClientFrame.Auth(ik, uuid, sig, identity.pq.publicKey, pqsig, clientVersion, runCatching { senderCert() }.getOrNull()))
        lastAuthError = (authReply as? ServerFrame.Error)?.reason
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

    // ---- anonymous one-shot connections -----------------------------------------------------

    /** A brand-new client with its own TLS context per request: no shared connection pool, no TLS session cache shared with the authenticated connection. */
    private fun anonHttpClient(viaPq: Boolean = false): OkHttpClient {
        val b = OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS)
        if (viaPq) { pqAnonClientConfig!!(b); return b.build() }
        if (url.startsWith("wss://")) {
            val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(null as KeyStore?) }
            val tm = tmf.trustManagers.first { it is X509TrustManager } as X509TrustManager
            val ctx = SSLContext.getInstance("TLS").apply { init(null, arrayOf(tm), null) }
            b.sslSocketFactory(ctx.socketFactory, tm)
        }
        anonClientConfig(b) // route through Tor when the app wired it (no-op in tests)
        return b.build()
    }

    private suspend fun anonRequest(frame: ClientFrame, timeoutMs: Long = 30_000): ServerFrame {
        if (pqActive()) {
            try {
                return anonRequestOnce(frame, minOf(timeoutMs, PQ_ATTEMPT_MS), true)
            } catch (_: PqUnreachable) {
                pqFailed()
            } catch (e: RelayError) {
                throw e
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                pqFailed() // the PQ client could not even be built on this phone: use the plain port
            }
        }
        return anonRequestOnce(frame, timeoutMs, false)
    }

    private suspend fun anonRequestOnce(frame: ClientFrame, timeoutMs: Long, viaPq: Boolean): ServerFrame {
        val client = anonHttpClient(viaPq)
        val replies = Channel<ServerFrame>(Channel.UNLIMITED)
        var sawFirstFrame = false
        val socket = client.newWebSocket(
            Request.Builder().url(if (viaPq) pqUrl!! else url).build(),
            object : WebSocketListener() {
                override fun onMessage(webSocket: WebSocket, text: String) {
                    RelayWireV2.parseServerFrame(text)?.let { replies.trySend(it) }
                }
                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    replies.close(RelayError("closed"))
                }
                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    replies.close(RelayError("network_error"))
                }
            },
        )
        try {
            return withTimeoutOrNull(timeoutMs) {
                if (replies.receive() !is ServerFrame.Challenge) throw RelayError("unexpected_frame")
                sawFirstFrame = true
                socket.send(String(RelayWireV2.encodeClientFrame(frame), Charsets.UTF_8))
                replies.receive()
            } ?: throw RelayError("timeout")
        } catch (e: RelayError) {
            if (viaPq && !sawFirstFrame) throw PqUnreachable()
            throw e
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            if (viaPq && !sawFirstFrame) throw PqUnreachable()
            throw RelayError("network_error")
        } finally {
            socket.close(1000, null)
            client.dispatcher.executorService.shutdown()
            client.connectionPool.evictAll()
        }
    }

    /** Reasons that will never succeed on retry; anything else (no connection, busy, rate limited, recipient not registered yet) is retried. */
    private val permanentErrors = setOf("too_big", "bad_message", "queue_full")

    private suspend fun flushOfflineQueue() = flushMutex.withLock {
        while (!closedByUser) {
            val item = offlineQueue.peek() ?: break
            val reply = try {
                sendNow(item.to, item.mid, item.body)
            } catch (_: Exception) {
                null
            }
            val done = reply is ServerFrame.Ok || (reply is ServerFrame.Error && reply.reason in permanentErrors)
            if (!done) {
                scheduleRetry()
                break
            }
            offlineQueue.poll()
        }
    }

    private fun scheduleRetry() {
        if (retryJob?.isActive == true) return
        retryJob = scope.launch {
            delay(3_000)
            flushOfflineQueue()
        }
    }

    private fun backoffMs(): Long {
        reconnectAttempt++
        val base = minOf(30_000L, 1_000L * (1L shl minOf(reconnectAttempt, 5)))
        val jitter = SecureRandom().nextLong(base / 2 + 1)
        return base / 2 + jitter
    }
}
