package com.fcyber.chat.core.net

import com.fcyber.chat.core.crypto.HybridIdentity
import com.fcyber.chat.core.crypto.newHybridIdentity
import com.fcyber.chat.core.wire.RelayWireV2.ServerFrame
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.security.SecureRandom
import java.util.UUID

/** PRODUCTION_PLAN.md A8: JVM tests against the real A7 server, started locally as a subprocess. */
class RelayClientTest {
    private val servers = mutableListOf<NodeServerProcess>()
    private val clients = mutableListOf<RelayClient>()

    private fun server(): NodeServerProcess = NodeServerProcess.start().also { servers.add(it) }

    private fun client(server: NodeServerProcess, identity: HybridIdentity = newHybridIdentity(), uuid: String = UUID.randomUUID().toString()): RelayClient {
        val c = RelayClient(server.wsUrl, identity, uuid, requireWss = false)
        clients.add(c)
        return c
    }

    @AfterEach
    fun teardown() {
        for (c in clients) c.close()
        for (s in servers) s.stop()
        clients.clear()
        servers.clear()
    }

    private suspend fun waitForState(c: RelayClient, timeoutMs: Long = 10_000, predicate: (RelayState) -> Boolean) {
        if (predicate(c.state)) return
        val d = CompletableDeferred<Unit>()
        val previous = c.onStateChange
        c.onStateChange = { s -> previous?.invoke(s); if (predicate(s)) d.complete(Unit) }
        withTimeout(timeoutMs) { d.await() }
    }

    private suspend fun waitForDeliver(c: RelayClient, timeoutMs: Long = 10_000): Triple<ByteArray, ByteArray, Long> {
        val d = CompletableDeferred<Triple<ByteArray, ByteArray, Long>>()
        c.onDeliver = { mid, body, ageMin -> if (!d.isCompleted) d.complete(Triple(mid, body, ageMin)) }
        return withTimeout(timeoutMs) { d.await() }
    }

    @Test
    fun `T1 connects, authenticates and starts listening`() = runBlocking {
        val s = server()
        val c = client(s)
        c.connect()
        waitForState(c) { it is RelayState.Ready }
        assertEquals(RelayState.Ready, c.state)
    }

    @Test
    fun `T2 send, deliver and ack round trip between two clients`() = runBlocking {
        val s = server()
        val bob = newHybridIdentity()
        val bobInbox = bobInboxId(bob)
        val alice = client(s)
        val bobClient = client(s, bob)
        alice.connect()
        bobClient.connect()
        waitForState(alice) { it is RelayState.Ready }
        waitForState(bobClient) { it is RelayState.Ready }

        val mid = ByteArray(16).also { SecureRandom().nextBytes(it) }
        alice.send(bobInbox, mid, "hello bob".toByteArray())

        val (deliveredMid, deliveredBody, ageMin) = waitForDeliver(bobClient)
        assertTrue(deliveredMid.contentEquals(mid))
        assertEquals("hello bob", String(deliveredBody))
        assertEquals(0L, ageMin)

        val ackReply = bobClient.ack(deliveredMid)
        assertEquals(ServerFrame.Ok("ack"), ackReply)
    }

    @Test
    fun `T3 ws URL is refused by the client itself`() {
        val identity = newHybridIdentity()
        assertThrows(IllegalArgumentException::class.java) {
            RelayClient("ws://127.0.0.1:9", identity, UUID.randomUUID().toString())
        }
    }

    @Test
    fun `T4 oversize frame is reported as too_big`() = runBlocking {
        val s = server()
        val c = client(s)
        c.connect()
        waitForState(c) { it is RelayState.Ready }
        val reply = c.putBundle(ByteArray(60_000))
        assertEquals(ServerFrame.Error("too_big"), reply)
    }

    @Test
    fun `T5 getBundle for an unknown inbox maps to a no_bundle error`() = runBlocking {
        val s = server()
        val c = client(s)
        c.connect()
        waitForState(c) { it is RelayState.Ready }
        val unknownInbox = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val reply = c.getBundle(unknownInbox)
        assertEquals(ServerFrame.Error("no_bundle"), reply)
    }

    @Test
    fun `T6 reconnects after a server restart and does not lose a message queued while offline`() = runBlocking {
        val s = server()
        val bob = newHybridIdentity()
        val bobInbox = bobInboxId(bob)
        val alice = client(s)
        val bobClient = client(s, bob)
        alice.connect()
        bobClient.connect()
        waitForState(alice) { it is RelayState.Ready }
        waitForState(bobClient) { it is RelayState.Ready }

        s.stop()
        waitForState(alice) { it is RelayState.Failed }
        val mid = ByteArray(16).also { SecureRandom().nextBytes(it) }
        alice.send(bobInbox, mid, "queued while offline".toByteArray()) // goes into the offline queue, no exception

        s.launch() // same port, same process object -- see restart() below for the equivalent one-call form
        waitForState(alice) { it is RelayState.Ready }
        waitForState(bobClient) { it is RelayState.Ready }

        val (deliveredMid, deliveredBody, _) = waitForDeliver(bobClient, timeoutMs = 15_000)
        assertTrue(deliveredMid.contentEquals(mid))
        assertEquals("queued while offline", String(deliveredBody))
    }

    private fun bobInboxId(identity: HybridIdentity): ByteArray =
        java.security.MessageDigest.getInstance("SHA-256").digest(identity.classical.publicKey.serialize())
}
