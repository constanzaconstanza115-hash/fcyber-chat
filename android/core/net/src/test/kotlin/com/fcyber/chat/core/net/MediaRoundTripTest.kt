package com.fcyber.chat.core.net

import com.fcyber.chat.core.crypto.createAccount
import com.fcyber.chat.core.crypto.createTrust
import com.fcyber.chat.core.crypto.issueSenderCert
import com.fcyber.chat.core.crypto.makeBundle
import com.fcyber.chat.core.crypto.seal
import com.fcyber.chat.core.crypto.startSession
import com.fcyber.chat.core.crypto.unseal
import com.fcyber.chat.core.wire.InnerWire
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Test
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * Real bug found 2026-11-10 (reported over many rounds: "la foto / la nota de voz no llega"): an
 * end-to-end reproduction of exactly what `:app`'s `ChatSession.sendImage`/`sendVoice` and
 * `handleDelivery` do -- InnerWire encode + pad, libsignal sealed sender, the REAL relay server
 * (packages/server, spawned locally), the real `RelayClient` on both ends, then unseal + unpad +
 * decodeInner on the receiver -- asserting the receiver gets back the exact same bytes.
 *
 * Before the fix this failed with a timeout on the receiving side: the relay accepted the photo
 * (the sender saw "ok", so the app showed "✓ Foto enviada") and pushed the `deliver` frame to the
 * receiver, but the receiver's own frame parser (`RelayWireV2.parseServerFrame`) still had the old
 * 64 KB text-frame ceiling and silently dropped it.
 */
class MediaRoundTripTest {
    private val servers = mutableListOf<NodeServerProcess>()
    private val clients = mutableListOf<RelayClient>()

    @AfterEach
    fun teardown() {
        for (c in clients) c.close()
        for (s in servers) s.stop()
    }

    private fun roundTrip(kind: InnerWire.Meta.Kind, payload: ByteArray) = runBlocking {
        val server = NodeServerProcess.start().also { servers.add(it) }
        val alice = createAccount()
        val bob = createAccount()
        startSession(alice, makeBundle(bob))
        val trust = createTrust()
        val cert = issueSenderCert(trust, alice.uuid, alice.identity.classical.publicKey.publicKey, System.currentTimeMillis() + 86_400_000)

        val aliceClient = RelayClient(server.wsUrl, alice.identity, alice.uuid, requireWss = false).also { clients.add(it) }
        val bobClient = RelayClient(server.wsUrl, bob.identity, bob.uuid, requireWss = false).also { clients.add(it) }
        val delivered = CompletableDeferred<Pair<ByteArray, ByteArray>>()
        bobClient.onDeliver = { mid, body, _ -> if (!delivered.isCompleted) delivered.complete(mid to body) }
        aliceClient.connect()
        bobClient.connect()
        withTimeout(15_000) {
            while (aliceClient.state != RelayState.Ready || bobClient.state != RelayState.Ready) kotlinx.coroutines.delay(50)
        }

        // Same steps, in the same order, as ChatSession.sendImage/sendVoice.
        val mid = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val meta = InnerWire.Meta(mid = mid, kind = kind, lang = InnerWire.Lang.ES, sent = System.currentTimeMillis(), qmid = null, tl = payload.size, ql = 0)
        val padded = InnerWire.pad(InnerWire.encodeInner(meta, payload, null))
        val blob = seal(alice, bob.uuid, cert, padded)
        val wireMid = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val bobInbox = MessageDigest.getInstance("SHA-256").digest(bob.identity.classical.publicKey.serialize())
        aliceClient.send(bobInbox, wireMid, blob)

        // Same steps, in the same order, as ChatSession.handleDelivery.
        val (gotWireMid, body) = withTimeout(20_000) { delivered.await() }
        assertArrayEquals(wireMid, gotWireMid)
        val u = unseal(bob, body, trust.rootPub, System.currentTimeMillis())
        assertEquals(alice.uuid, u.senderUuid)
        val decoded = InnerWire.decodeInner(InnerWire.unpad(u.message))
        assertNotNull(decoded)
        assertEquals(kind, decoded!!.meta.kind)
        assertArrayEquals(mid, decoded.meta.mid)
        assertArrayEquals(payload, decoded.text)

        assertEquals(com.fcyber.chat.core.wire.RelayWireV2.ServerFrame.Ok("ack"), bobClient.ack(gotWireMid))
    }

    private fun random(n: Int) = ByteArray(n).also { SecureRandom().nextBytes(it) }

    @Test
    fun `M1 a realistic compressed photo (300 KB) arrives intact through the real relay`() = roundTrip(InnerWire.Meta.Kind.IMAGE, random(300 * 1024))

    @Test
    fun `M2 a photo at the exact client-side ceiling (MAX_IMAGE_BYTES) arrives intact`() = roundTrip(InnerWire.Meta.Kind.IMAGE, random(InnerWire.MAX_IMAGE_BYTES))

    @Test
    fun `M3 a full 15 second voice note (about 60 KB of AAC) arrives intact`() = roundTrip(InnerWire.Meta.Kind.VOICE, random(62 * 1024))

    @Test
    fun `M4 a voice note at the exact client-side ceiling (MAX_VOICE_BYTES) arrives intact`() = roundTrip(InnerWire.Meta.Kind.VOICE, random(InnerWire.MAX_VOICE_BYTES))

    @Test
    fun `M5 a short voice note (4 KB) still arrives intact`() = roundTrip(InnerWire.Meta.Kind.VOICE, random(4 * 1024))
}
