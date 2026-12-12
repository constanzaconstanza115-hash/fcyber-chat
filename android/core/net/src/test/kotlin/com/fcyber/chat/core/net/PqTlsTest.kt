package com.fcyber.chat.core.net

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import java.security.cert.CertificateFactory
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * The relay's post-quantum transport against the REAL Node server: TLS 1.3 with the hybrid group
 * X25519MLKEM768 only. Proves (a) our Bouncy Castle client negotiates it and receives the relay's
 * first frame, (b) a client limited to a classical group is refused (no silent downgrade),
 * (c) a wrong pinned key is refused.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class PqTlsTest {
    private lateinit var dir: File
    private lateinit var server: NodeServerProcess
    private lateinit var pin: ByteArray
    private var tlsPort = 0

    @BeforeAll fun setUp() {
        dir = Files.createTempDirectory("pqtls").toFile()
        val key = File(dir, "k.pem"); val cert = File(dir, "c.pem")
        val pb = ProcessBuilder("openssl", "req", "-x509", "-newkey", "ec", "-pkeyopt", "ec_paramgen_curve:prime256v1", "-nodes",
            "-keyout", key.absolutePath, "-out", cert.absolutePath, "-days", "30", "-subj", "/CN=test-relay")
        pb.redirectErrorStream(true)
        val ok = try { pb.start().let { it.inputStream.readBytes(); it.waitFor() == 0 } } catch (_: Exception) { false }
        assumeTrue(ok && cert.exists(), "openssl is needed to make a throwaway test certificate")
        val leaf = CertificateFactory.getInstance("X.509").generateCertificate(cert.inputStream())
        pin = MessageDigest.getInstance("SHA-256").digest(leaf.publicKey.encoded)
        tlsPort = NodeServerProcess.freePort()
        server = NodeServerProcess.start(extraEnv = mapOf("TLS_PORT" to tlsPort.toString(), "TLS_KEY_FILE" to key.absolutePath, "TLS_CERT_FILE" to cert.absolutePath))
        // wait for the TLS listener too
        val end = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < end) { try { java.net.Socket("127.0.0.1", tlsPort).close(); break } catch (_: Exception) { Thread.sleep(100) } }
    }

    @AfterAll fun tearDown() { if (::server.isInitialized) server.stop(); if (::dir.isInitialized) dir.deleteRecursively() }

    /** true = connected and got the relay's first frame; false = handshake/connection failed. */
    private fun connect(pinned: ByteArray, groups: Array<String>): Boolean {
        val b = OkHttpClient.Builder().connectTimeout(10, TimeUnit.SECONDS).readTimeout(10, TimeUnit.SECONDS)
        PqTls.apply(b, pinned, groups)
        val client = b.build()
        val got = CountDownLatch(1); val failed = CountDownLatch(1)
        val ws = client.newWebSocket(Request.Builder().url("wss://127.0.0.1:$tlsPort").build(), object : WebSocketListener() {
            override fun onMessage(webSocket: WebSocket, text: String) { got.countDown() }
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) { failed.countDown() }
        })
        val result = got.await(8, TimeUnit.SECONDS)
        ws.cancel(); client.dispatcher.executorService.shutdown(); client.connectionPool.evictAll()
        return result
    }

    @Test fun hybridClientConnectsAndGetsTheRelaysFirstFrame() = assertTrue(connect(pin, arrayOf(PqTls.GROUP)))

    @Test fun classicalOnlyClientIsRefused() = assertEquals(false, connect(pin, arrayOf("x25519")))

    @Test fun wrongPinnedKeyIsRefused() = assertEquals(false, connect(ByteArray(32), arrayOf(PqTls.GROUP)))
}
