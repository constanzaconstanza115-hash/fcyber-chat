package com.fcyber.chat.core.crypto

import com.fcyber.chat.core.wire.MoveWire
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.security.SecureRandom
import java.util.UUID

/** "Transferir a teléfono nuevo" (owner 2026-12-28): MOVED link signatures, package encryption, QR, decoders. */
class MoveCryptoTest {
    private val rnd = SecureRandom()
    private fun bytes(n: Int) = ByteArray(n).also { rnd.nextBytes(it) }
    private fun uuid() = UUID.randomUUID().toString()

    private val old = newHybridIdentity()
    private val new = newHybridIdentity()
    private val oldUuid = uuid()
    private val newUuid = uuid()

    private fun link(at: Long = 1_766_000_000_000L) =
        MoveCrypto.signLink(old, oldUuid, newUuid, new.classical.publicKey.serialize(), new.pq.publicKey, at)

    @Test
    fun aLinkSignedByTheOldKeysVerifiesAndRoundTrips() {
        val l = link()
        assertTrue(MoveCrypto.verifyLink(l))
        val enc = MoveWire.encodeMoved(l)
        assertTrue(enc.size < 16_000, "must fit one TEXT record: ${enc.size}")
        val back = MoveWire.decodeMoved(enc)!!
        assertEquals(newUuid, back.newUuid)
        assertArrayEquals(new.pq.publicKey, back.newPqik)
        assertTrue(MoveCrypto.verifyLink(back))
    }

    @Test
    fun changingAnySignedFieldBreaksTheLink() {
        val l = link()
        val other = newHybridIdentity()
        fun copy(
            newUuid: String = l.newUuid, newIk: ByteArray = l.newIk, newPqik: ByteArray = l.newPqik,
            oldIk: ByteArray = l.oldIk, oldPqik: ByteArray = l.oldPqik, at: Long = l.at, oldUuid: String = l.oldUuid,
        ) = MoveWire.Link(oldUuid, oldIk, oldPqik, newUuid, newIk, newPqik, at, l.sigC, l.sigPq)
        assertFalse(MoveCrypto.verifyLink(copy(newUuid = uuid())), "redirected to someone else's uuid")
        assertFalse(MoveCrypto.verifyLink(copy(newIk = other.classical.publicKey.serialize())), "new classical key swapped")
        assertFalse(MoveCrypto.verifyLink(copy(newPqik = other.pq.publicKey)), "new PQ key swapped")
        assertFalse(MoveCrypto.verifyLink(copy(at = l.at + 1)), "time changed")
        assertFalse(MoveCrypto.verifyLink(copy(oldUuid = uuid())), "applied to another old account")
        // someone else's keys named as the old keys: their own signature would be needed
        assertFalse(MoveCrypto.verifyLink(copy(oldIk = other.classical.publicKey.serialize(), oldPqik = other.pq.publicKey)))
    }

    @Test
    fun aLinkSignedOnlyClassicallyOrOnlyPqFails() {
        val l = link()
        val forged = MoveCrypto.signLink(newHybridIdentity(), oldUuid, newUuid, l.newIk, l.newPqik, l.at)
        // classical part genuine, PQ part from another key
        assertFalse(MoveCrypto.verifyLink(MoveWire.Link(l.oldUuid, l.oldIk, l.oldPqik, l.newUuid, l.newIk, l.newPqik, l.at, l.sigC, forged.sigPq)))
        // PQ part genuine, classical part from another key
        assertFalse(MoveCrypto.verifyLink(MoveWire.Link(l.oldUuid, l.oldIk, l.oldPqik, l.newUuid, l.newIk, l.newPqik, l.at, forged.sigC, l.sigPq)))
    }

    @Test
    fun chunksOnlyOpenWithTheRightSecretAndPosition() {
        val secret = bytes(32)
        val tid = bytes(16)
        val plain = bytes(5000)
        val ct = MoveCrypto.encryptChunk(secret, tid, 2, 5, plain)
        assertArrayEquals(plain, MoveCrypto.decryptChunk(secret, tid, 2, 5, ct))
        assertNull(MoveCrypto.decryptChunk(bytes(32), tid, 2, 5, ct), "wrong QR secret")
        assertNull(MoveCrypto.decryptChunk(secret, bytes(16), 2, 5, ct), "another transfer")
        assertNull(MoveCrypto.decryptChunk(secret, tid, 3, 5, ct), "moved to another position")
        assertNull(MoveCrypto.decryptChunk(secret, tid, 2, 4, ct), "total changed (truncation)")
        val bad = ct.copyOf().also { it[it.size - 1] = (it[it.size - 1].toInt() xor 1).toByte() }
        assertNull(MoveCrypto.decryptChunk(secret, tid, 2, 5, bad), "tampered")
    }

    @Test
    fun ackAndSas() {
        val secret = bytes(32)
        val tid = bytes(16)
        val ack = MoveWire.Ack(tid, MoveCrypto.ackTag(secret, tid))
        val decoded = MoveWire.decodeAck(MoveWire.encodeAck(ack))!!
        assertTrue(MoveCrypto.ackValid(secret, decoded))
        assertFalse(MoveCrypto.ackValid(bytes(32), decoded))
        val ik = new.classical.publicKey.serialize()
        val code = MoveCrypto.sas(secret, ik)
        assertEquals(6, code.length)
        assertTrue(code.all { it.isDigit() })
        assertEquals(code, MoveCrypto.sas(secret, ik))
        assertNotEquals(code, MoveCrypto.sas(bytes(32), ik), "a fake QR shows another code (1 in a million clash)")
    }

    @Test
    fun qrRoundTripAndRejectsJunk() {
        val q = MoveWire.Qr(newUuid, bytes(32), bytes(32), bytes(16), bytes(32))
        val text = MoveWire.encodeQr(q)
        assertTrue(text.length < 300, "fits a QR comfortably")
        val back = MoveWire.parseQr(text)!!
        assertEquals(newUuid, back.uuid)
        assertArrayEquals(q.secret, back.secret)
        assertNull(MoveWire.parseQr("https://example.com/add#CHAT1:xxx"))
        assertNull(MoveWire.parseQr(MoveWire.QR_PREFIX + "!!!"))
        assertNull(MoveWire.parseQr(text + "AA"))
    }

    @Test
    fun payloadRoundTripsWithContactsGroupsAndChain() {
        val c = newHybridIdentity()
        val p = MoveWire.Payload(
            oldUuid, old.classical.publicKey.serialize(), old.pq.publicKey,
            "Ana", "es", 30, "auto", "teal",
            chain = listOf(MoveWire.encodeMoved(link())),
            contacts = listOf(MoveWire.PContact(uuid(), "Beto", "B", null, c.classical.publicKey.serialize(), c.pq.publicKey, 123L)),
            groups = listOf(
                MoveWire.PGroup(bytes(16), "Trabajo", oldUuid, oldUuid, 3, bytes(64), bytes(3309), 1L,
                    listOf(MoveWire.PMember(oldUuid, 1, bytes(33), bytes(32), "Ana"), MoveWire.PMember(uuid(), 2, null, null, null))),
            ),
            blocked = listOf(uuid()),
            prefs = listOf(MoveWire.PPref("x", pinned = true, muted = false, archived = true)),
        )
        val enc = MoveWire.encodePayload(p)
        val back = MoveWire.decodePayload(enc)!!
        assertEquals("Ana", back.alias)
        assertEquals(1, back.contacts.size)
        assertEquals("B", back.contacts[0].nickname)
        assertEquals(2, back.groups[0].members.size)
        assertNull(back.groups[0].members[1].ik)
        assertTrue(back.prefs[0].archived && !back.prefs[0].muted)
        assertNotNull(MoveWire.decodeMoved(back.chain[0]))
        // any truncation or extra byte is refused
        assertNull(MoveWire.decodePayload(enc.copyOf(enc.size - 1)))
        assertNull(MoveWire.decodePayload(enc + byteArrayOf(0)))
    }

    @Test
    fun decodersNeverThrowOnGarbage() {
        val r = java.util.Random(7)
        val seeds = listOf(MoveWire.encodeMoved(link()), MoveWire.encodeAck(MoveWire.Ack(bytes(16), bytes(32))),
            MoveWire.encodeChunk(MoveWire.Chunk(bytes(16), 0, 1, bytes(100))))
        repeat(3000) {
            val base = seeds[it % seeds.size].copyOf()
            val n = 1 + r.nextInt(8)
            repeat(n) { base[r.nextInt(base.size)] = r.nextInt(256).toByte() }
            val cut = if (r.nextBoolean()) base.copyOf(r.nextInt(base.size + 1)) else base
            MoveWire.decodeMoved(cut); MoveWire.decodeAck(cut); MoveWire.decodeChunk(cut); MoveWire.decodePayload(cut)
            MoveWire.parseQr(MoveWire.QR_PREFIX + com.fcyber.chat.core.wire.Primitives.b64u(cut))
        }
    }
}
