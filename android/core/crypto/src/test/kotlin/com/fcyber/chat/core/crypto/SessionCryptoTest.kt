package com.fcyber.chat.core.crypto

import com.fcyber.chat.core.wire.InnerWire
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.signal.libsignal.protocol.DuplicateMessageException
import org.signal.libsignal.protocol.UntrustedIdentityException
import org.signal.libsignal.protocol.message.SignalMessage

/**
 * Ported from packages/protocol/test/session.test.ts (T1-T9, P1-P2). The Java libsignal bindings
 * are synchronous, so nothing here needs `runBlocking`/suspend -- a straight port of the TS async
 * test bodies minus the `await`s.
 */
class SessionCryptoTest {

    @Test
    fun `T1 round trip both directions, PQXDH handshake with hybrid-verified bundle`() {
        val s = TestKit.setup()
        val m1 = TestKit.send(s.alice, s.bob, "hello bob")
        assertEquals(CipherType.PREKEY, m1.type)
        assertEquals("hello bob", String(TestKit.recv(s.bob, s.alice, m1), Charsets.UTF_8))
        assertFalse(s.bob.stores.pre.has(1), "one-time prekey removed")
        assertFalse(s.bob.stores.kyber.has(1), "kyber prekey consumed")
        assertEquals(1, s.bob.stores.kyber.used.size, "markKyberPreKeyUsed called once")
        val r1 = TestKit.send(s.bob, s.alice, "hello alice")
        assertEquals(CipherType.WHISPER, r1.type)
        assertEquals("hello alice", String(TestKit.recv(s.alice, s.bob, r1), Charsets.UTF_8))
        val m2 = TestKit.send(s.alice, s.bob, "second")
        assertEquals(CipherType.WHISPER, m2.type)
        assertEquals("second", String(TestKit.recv(s.bob, s.alice, m2), Charsets.UTF_8))
    }

    @Test
    fun `T2 100 alternating plus 50 in a row`() {
        val h = TestKit.handshake()
        for (i in 0 until 100) {
            val (a, b) = if (i % 2 == 0) h.alice to h.bob else h.bob to h.alice
            val m = TestKit.send(a, b, "msg$i")
            assertEquals("msg$i", String(TestKit.recv(b, a, m), Charsets.UTF_8))
        }
        for (i in 0 until 50) {
            val m = TestKit.send(h.alice, h.bob, "row$i")
            assertEquals("row$i", String(TestKit.recv(h.bob, h.alice, m), Charsets.UTF_8))
        }
    }

    @Test
    fun `T3 out of order delivery 5,3,1,2,4 before and after the handshake`() {
        val s = TestKit.setup()
        val ms = (1..5).map { TestKit.send(s.alice, s.bob, "m$it") }
        for (i in listOf(5, 3, 1, 2, 4)) assertEquals("m$i", String(TestKit.recv(s.bob, s.alice, ms[i - 1]), Charsets.UTF_8))
        TestKit.recv(s.alice, s.bob, TestKit.send(s.bob, s.alice, "reply"))
        val ws = (1..5).map { TestKit.send(s.alice, s.bob, "w$it") }
        for (i in listOf(5, 3, 1, 2, 4)) assertEquals("w$i", String(TestKit.recv(s.bob, s.alice, ws[i - 1]), Charsets.UTF_8))
    }

    @Test
    fun `T4 M4 replay rejected with DuplicateMessageException, whisper and prekey`() {
        val h = TestKit.handshake()
        val m = TestKit.send(h.alice, h.bob, "once")
        assertEquals("once", String(TestKit.recv(h.bob, h.alice, m), Charsets.UTF_8))
        assertThrows(DuplicateMessageException::class.java) { TestKit.recv(h.bob, h.alice, m) }

        val c = TestKit.setup()
        val pm = TestKit.send(c.alice, c.bob, "first")
        TestKit.recv(c.bob, c.alice, pm)
        assertThrows(DuplicateMessageException::class.java) { TestKit.recv(c.bob, c.alice, pm) }
    }

    @Test
    fun `T5 M4 tamper in version, header, body, MAC rejected, session still works, exhaustive bit flips`() {
        val h = TestKit.handshake()
        val text = "x".repeat(60)
        fun posOf(len: Int) = mapOf("version" to 0, "header" to 3, "body" to len / 2, "mac_first" to len - 8, "mac_last" to len - 1)
        for (cls in listOf("version", "header", "body", "mac_first", "mac_last")) {
            val m = TestKit.send(h.alice, h.bob, text)
            assertEquals(CipherType.WHISPER, m.type)
            val bad = m.bytes.copyOf()
            val pos = posOf(bad.size)[cls]!!
            bad[pos] = (bad[pos].toInt() xor 0x01).toByte()
            assertThrows(Exception::class.java) { decrypt(h.bob, h.alice.uuid, m.type, bad) }
            assertEquals(text, String(TestKit.recv(h.bob, h.alice, m), Charsets.UTF_8), "session still works after $cls")
        }
        val m = TestKit.send(h.alice, h.bob, text)
        var accepted = 0
        for (pos in m.bytes.indices) for (bit in listOf(0x01, 0x10, 0x80)) {
            val bad = m.bytes.copyOf()
            bad[pos] = (bad[pos].toInt() xor bit).toByte()
            try {
                decrypt(h.bob, h.alice.uuid, m.type, bad)
                accepted++
            } catch (_: Exception) {
                // expected
            }
        }
        assertEquals(0, accepted, "no tampered variant accepted")
        assertEquals(text, String(TestKit.recv(h.bob, h.alice, m), Charsets.UTF_8))
    }

    @Test
    fun `T6 M2 uniqueness proxy, 1000 encryptions all distinct, counters strictly increasing`() {
        val h = TestKit.handshake()
        val seen = mutableSetOf<String>()
        var last = -1
        for (i in 0 until 1000) {
            val ct = encrypt(h.alice, h.bob.uuid, "same plaintext".toByteArray(Charsets.UTF_8))
            assertEquals(CipherType.WHISPER, ct.type)
            seen += java.util.Base64.getEncoder().encodeToString(ct.bytes)
            val c = SignalMessage(ct.bytes).counter
            assertTrue(c > last, "counter strictly increasing")
            last = c
        }
        assertEquals(1000, seen.size)
    }

    @Test
    fun `T7 M5 forward-secrecy proxy, state after decrypt cannot decrypt the old message again`() {
        val h = TestKit.handshake()
        val m = TestKit.send(h.alice, h.bob, "secret-m1")
        val before = h.bob.stores.session.rawBytes(h.alice.address)!!
        assertEquals("secret-m1", String(TestKit.recv(h.bob, h.alice, m), Charsets.UTF_8))
        val after = h.bob.stores.session.rawBytes(h.alice.address)!!

        fun cloneBob(bytes: ByteArray): Account {
            val c = createAccount(uuid = h.bob.uuid, identity = h.bob.identity.classical)
            c.stores.session.setRaw(h.alice.address, bytes)
            c.stores.identity.retrust(h.alice.address, h.alice.identity.classical.publicKey)
            return c
        }
        assertEquals("secret-m1", String(TestKit.recv(cloneBob(before), h.alice, m), Charsets.UTF_8), "control: snapshot before decrypting can decrypt")
        assertThrows(Exception::class.java) { TestKit.recv(cloneBob(after), h.alice, m) }
        assertFalse(containsSubsequence(after, "secret-m1".toByteArray(Charsets.UTF_8)))
    }

    private fun containsSubsequence(haystack: ByteArray, needle: ByteArray): Boolean {
        if (needle.isEmpty() || needle.size > haystack.size) return false
        outer@ for (i in 0..haystack.size - needle.size) {
            for (j in needle.indices) if (haystack[i + j] != needle[j]) continue@outer
            return true
        }
        return false
    }

    @Test
    fun `T8 identity change refused until explicitly re-trusted`() {
        val h = TestKit.handshake()
        val bob2 = createAccount(uuid = h.bob.uuid)
        val bundle = makeBundle(bob2)
        assertThrows(UntrustedIdentityException::class.java) { startSession(h.alice, bundle) }
        h.alice.stores.identity.retrust(h.bob.address, bob2.identity.classical.publicKey)
        startSession(h.alice, bundle)
        val m = TestKit.send(h.alice, bob2, "to new identity")
        assertEquals("to new identity", String(TestKit.recv(bob2, h.alice, m), Charsets.UTF_8))
    }

    @Test
    fun `T9 PQ part is really used, PreKey message rejected if the ML-KEM key is missing, one-time prekey not burned`() {
        val s = TestKit.setup()
        val m = TestKit.send(s.alice, s.bob, "needs kyber")
        assertEquals(CipherType.PREKEY, m.type)
        assertTrue(m.bytes.size > 1500, "PreKey message carries an ML-KEM ciphertext (size ${m.bytes.size})")
        val saved = HashMap(s.bob.stores.kyber.m)
        s.bob.stores.kyber.m.clear()
        assertThrows(Exception::class.java) { TestKit.recv(s.bob, s.alice, m) }
        assertTrue(s.bob.stores.pre.has(1), "failed decrypt did not burn the one-time prekey")
        s.bob.stores.kyber.m.putAll(saved)
        assertEquals("needs kyber", String(TestKit.recv(s.bob, s.alice, m), Charsets.UTF_8))
    }

    @Test
    fun `P1 padding, multiple of 160, round trip, marker rules`() {
        for (n in listOf(0, 1, 100, 158, 159, 160, 161, 319, 320, 4000)) {
            val plain = ByteArray(n) { 0x41 }
            val p = InnerWire.pad(plain)
            assertEquals(0, p.size % InnerWire.PAD_BLOCK)
            assertTrue(p.size >= n + 1 && p.size < n + 1 + InnerWire.PAD_BLOCK)
            assertTrue(InnerWire.unpad(p).contentEquals(plain))
        }
        assertEquals(160, InnerWire.pad(ByteArray(159)).size)
        assertEquals(320, InnerWire.pad(ByteArray(160)).size)
        assertTrue(InnerWire.unpad(InnerWire.pad(byteArrayOf(1, 0, 0))).contentEquals(byteArrayOf(1, 0, 0)))
        assertTrue(InnerWire.unpad(InnerWire.pad(byteArrayOf(0x80.toByte()))).contentEquals(byteArrayOf(0x80.toByte())))
    }

    @Test
    fun `P2 bad padding rejected, no marker, all zero, empty, wrong block size, junk after marker`() {
        val junkAfterMarker = ByteArray(160).also { it[10] = 0x80.toByte(); it[11] = 0x01 }
        val bad = listOf(
            ByteArray(160),
            ByteArray(0),
            ByteArray(160) { 0x41 },
            ByteArray(159),
            byteArrayOf(0x80.toByte()) + ByteArray(100),
            junkAfterMarker,
        )
        for (b in bad) assertThrows(InnerWire.BadPaddingException::class.java) { InnerWire.unpad(b) }
    }
}
