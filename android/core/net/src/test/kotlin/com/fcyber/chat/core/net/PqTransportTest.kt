package com.fcyber.chat.core.net

import com.fcyber.chat.core.crypto.newHybridIdentity
import com.fcyber.chat.core.wire.RelayWireV2.ServerFrame
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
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
import java.security.SecureRandom
import java.util.UUID

/** RelayClient with the optional post-quantum transport: preferred when enabled, safe fallback to the plain port, never used when disabled. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class PqTransportTest {
    private lateinit var dir: File
    private lateinit var server: NodeServerProcess
    private lateinit var pin: ByteArray
    private var tlsPort = 0
    private val deadPort = NodeServerProcess.freePort() // nothing listens here
    private val clients = mutableListOf<RelayClient>()

    @BeforeAll fun setUp() {
        dir = Files.createTempDirectory("pqtransport").toFile()
        val key = File(dir, "k.pem"); val cert = File(dir, "c.pem")
        val pb = ProcessBuilder("openssl", "req", "-x509", "-newkey", "ec", "-pkeyopt", "ec_paramgen_curve:prime256v1", "-nodes",
            "-keyout", key.absolutePath, "-out", cert.absolutePath, "-days", "30", "-subj", "/CN=test-relay")
        pb.redirectErrorStream(true)
        val ok = try { pb.start().let { it.inputStream.readBytes(); it.waitFor() == 0 } } catch (_: Exception) { false }
        assumeTrue(ok && cert.exists(), "openssl is needed to make a throwaway test certificate")
        pin = MessageDigest.getInstance("SHA-256").digest(CertificateFactory.getInstance("X.509").generateCertificate(cert.inputStream()).publicKey.encoded)
        tlsPort = NodeServerProcess.freePort()
        server = NodeServerProcess.start(extraEnv = mapOf("TLS_PORT" to tlsPort.toString(), "TLS_KEY_FILE" to key.absolutePath, "TLS_CERT_FILE" to cert.absolutePath))
        val end = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < end) { try { java.net.Socket("127.0.0.1", tlsPort).close(); break } catch (_: Exception) { Thread.sleep(100) } }
    }

    @AfterAll fun tearDown() {
        for (c in clients) c.close()
        if (::server.isInitialized) server.stop()
        if (::dir.isInitialized) dir.deleteRecursively()
    }

    private fun client(plainPort: Int, pqPort: Int, pqOn: Boolean): RelayClient {
        val c = RelayClient(
            url = "ws://127.0.0.1:$plainPort", identity = newHybridIdentity(), uuid = UUID.randomUUID().toString(), requireWss = false,
            pqUrl = "wss://127.0.0.1:$pqPort",
            pqHttpClient = OkHttpClient.Builder().also { PqTls.apply(it, pin) }.build(),
            pqAnonClientConfig = { b -> PqTls.apply(b, pin) },
            pqEnabled = { pqOn },
        )
        clients.add(c)
        return c
    }

    private suspend fun waitReady(c: RelayClient, ms: Long): Boolean {
        if (c.state == RelayState.Ready) return true
        val d = CompletableDeferred<Unit>()
        c.onStateChange = { s -> if (s == RelayState.Ready) d.complete(Unit) }
        return try { withTimeout(ms) { d.await() }; true } catch (_: Exception) { false }
    }

    @Test fun `P1 connects over the post-quantum port (the plain port is dead, so it must have used PQ)`() = runBlocking {
        val c = client(plainPort = deadPort, pqPort = tlsPort, pqOn = true)
        c.connect()
        assertTrue(waitReady(c, 15_000))
    }

    @Test fun `P2 falls back to the plain port when the PQ port is dead`() = runBlocking {
        val c = client(plainPort = server.port, pqPort = deadPort, pqOn = true)
        c.connect()
        assertTrue(waitReady(c, 15_000))
    }

    @Test fun `P3 disabled means the PQ port is never used`() = runBlocking {
        val c = client(plainPort = deadPort, pqPort = tlsPort, pqOn = false)
        c.connect()
        assertEquals(false, waitReady(c, 3_000))
    }

    @Test fun `P4 anonymous requests also go over PQ (plain port dead)`() = runBlocking {
        val c = client(plainPort = deadPort, pqPort = tlsPort, pqOn = true)
        val r = c.getBundle(ByteArray(32).also { SecureRandom().nextBytes(it) })
        assertTrue(r is ServerFrame.Error || r is ServerFrame.Bundle, "got $r")
    }

    @Test fun `P5 anonymous requests fall back to plain when the PQ port is dead`() = runBlocking {
        val c = client(plainPort = server.port, pqPort = deadPort, pqOn = true)
        val r = c.getBundle(ByteArray(32).also { SecureRandom().nextBytes(it) })
        assertTrue(r is ServerFrame.Error || r is ServerFrame.Bundle, "got $r")
    }
}
