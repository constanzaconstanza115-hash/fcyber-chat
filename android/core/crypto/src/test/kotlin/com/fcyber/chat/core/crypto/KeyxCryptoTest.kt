package com.fcyber.chat.core.crypto

import com.fcyber.chat.core.wire.KeyxWire
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.security.SecureRandom

/** Ported from packages/protocol/test/prekeys.test.ts (K16-K18, the key-request channel). */
class KeyxCryptoTest {
    private val now = 1_800_000_000_000L
    private val rnd = SecureRandom()
    private fun randomBytes(n: Int) = ByteArray(n).also { rnd.nextBytes(it) }

    @Test
    fun `K16 control channel, round trip, wrong secret, wrong kind, every flipped byte rejected`() {
        val cs = randomBytes(32)
        val blob = ctrlSeal(cs, KeyxWire.KIND_REQ, "hello".toByteArray(Charsets.UTF_8))
        assertEquals("hello", String(ctrlOpen(cs, blob)!!.body, Charsets.UTF_8))
        assertNull(ctrlOpen(randomBytes(32), blob))
        for (i in blob.indices) {
            val b = blob.copyOf()
            b[i] = (b[i].toInt() xor 0x01).toByte()
            assertNull(ctrlOpen(cs, b), "byte $i")
        }
        assertNull(ctrlOpen(cs, blob.copyOf(blob.size - 1)))
        assertNull(ctrlOpen(cs, ByteArray(0)))
        assertFalse(ctrlSeal(cs, KeyxWire.KIND_REQ, "hello".toByteArray(Charsets.UTF_8)).contentEquals(blob), "fresh nonce each time")
    }

    @Test
    fun `K17 key request, signed by the asker, bound to the owner, forged altered or re-targeted requests fail`() {
        val alice = createAccount()
        val bob = createAccount()
        val carol = createAccount()
        val bobIk = bob.identity.classical.publicKey.serialize()
        val reply = randomBytes(32)
        val (rid, body) = buildKeyRequest(alice, bobIk, reply, now)
        val r = parseKeyRequest(body, bobIk)!!
        assertTrue(r.uuid == alice.uuid && r.rid.contentEquals(rid) && r.reply.contentEquals(reply) && r.ts == now)
        assertNull(parseKeyRequest(body, carol.identity.classical.publicKey.serialize()), "a request for Bob is not valid at Carol")

        val text = body.toString(Charsets.UTF_8)
        fun withField(key: String, value: String): ByteArray = text.replace("\"$key\":\"${extractStr(text, key)}\"", "\"$key\":\"$value\"").toByteArray(Charsets.UTF_8)
        assertNull(parseKeyRequest(withField("uuid", carol.uuid), bobIk), "claiming to be Carol")

        val tsText = text.replace("\"ts\":$now", "\"ts\":${now + 1}")
        assertNull(parseKeyRequest(tsText.toByteArray(Charsets.UTF_8), bobIk))

        val extraText = text.dropLast(1) + ",\"extra\":1}"
        assertNull(parseKeyRequest(extraText.toByteArray(Charsets.UTF_8), bobIk))

        assertNull(parseKeyRequest("not json".toByteArray(Charsets.UTF_8), bobIk))
    }

    private fun extractStr(json: String, key: String): String {
        val m = Regex("\"$key\":\"([^\"]*)\"").find(json) ?: error("key $key not found")
        return m.groupValues[1]
    }

    @Test
    fun `K18 key answer, bundle answer and refusal round trip`() {
        val o = TestKit.owner()
        val rid = randomBytes(16)
        val (bundle, _, _) = o.mgr.issue(now)
        val a = parseKeyAnswer(buildKeyAnswerOk(rid, bundle)) as KeyxWire.KeyAnswer.Ok
        assertTrue(a.rid.contentEquals(rid) && a.bundle.fields.pkId == bundle.fields.pkId)
        val d = parseKeyAnswer(buildKeyAnswerFail(rid, "contact_limit")) as KeyxWire.KeyAnswer.Fail
        assertEquals("contact_limit", d.reason)
        assertNull(parseKeyAnswer("{}".toByteArray(Charsets.UTF_8)))
        assertEquals(2, KeyxWire.KIND_RSP)
    }
}
