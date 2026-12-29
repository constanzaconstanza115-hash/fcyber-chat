package com.fcyber.chat.feature.messaging

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Ported from packages/client/test/disappear.test.ts (13 tests + the FakeClock ordering test). */
class DisappearTest {
    private fun b(s: String) = s.toByteArray(Charsets.UTF_8)
    private val minMs = 60_000L

    private fun allZero(b: ByteArray) = b.all { it == 0.toByte() }
    private fun anyNonZero(b: ByteArray) = b.any { it != 0.toByte() }

    @Test
    fun `unopened message expires 1h after queueing minus the relay-reported age, bytes zeroed`() {
        val c = FakeClock()
        val d = Disappear(c)
        val bytes = b("unopened secret")
        val q = b("quoted")
        d.addIncoming("p", "m1", bytes, q, 10) // already 10 min old in the relay queue
        assertEquals(Preview.NEW, d.preview("p"))
        c.advance(UNOPENED_TTL_MS - 10 * minMs - 1)
        assertTrue(d.has("m1"))
        assertTrue(anyNonZero(bytes))
        c.advance(1)
        assertFalse(d.has("m1"))
        assertTrue(allZero(bytes) && allZero(q), "zero-filled")
        assertEquals(listOf(ViewItem.Expired(1)), d.view("p"))
        assertEquals(Preview.EXPIRED, d.preview("p"))
        assertEquals(0, c.pending(), "no timers left")
    }

    @Test
    fun `a message that arrives already older than 1h expires immediately`() {
        val c = FakeClock()
        val d = Disappear(c)
        val bytes = b("old")
        d.addIncoming("p", "m1", bytes, null, 181)
        assertFalse(d.has("m1"))
        assertTrue(allZero(bytes))
        assertEquals(listOf(ViewItem.Expired(1)), d.view("p"))
    }

    @Test
    fun `opened message is deleted at exactly 30s, before that text is available, after that nothing`() {
        val c = FakeClock()
        val d = Disappear(c)
        val bytes = b("read me")
        d.addIncoming("p", "m1", bytes, null, 0)
        c.advance(5 * 60_000)
        val o = d.open("m1")!!
        assertEquals("read me", String(o.text))
        assertNull(d.open("m1"), "text is handed out only once")
        c.advance(29_999)
        assertTrue(d.has("m1"))
        assertEquals("read me", String((d.view("p")[0] as ViewItem.Msg).text!!))
        c.advance(1)
        assertFalse(d.has("m1"))
        assertTrue(allZero(bytes), "original array is all zeros")
        assertEquals(listOf(ViewItem.Gone(1)), d.view("p"))
        assertNull(d.open("m1"))
        assertEquals(0, c.pending())
    }

    @Test
    fun `profile ttl 20s is honoured, only 20 or 30 accepted`() {
        val c = FakeClock()
        val d = Disappear(c, 20)
        d.addIncoming("p", "m1", b("x"), null, 0)
        d.open("m1")
        c.advance(19_999)
        assertTrue(d.has("m1"))
        c.advance(1)
        assertFalse(d.has("m1"))
        assertThrows(IllegalArgumentException::class.java) { d.setTtl(25) }
        assertThrows(IllegalArgumentException::class.java) { d.setTtl(0) }
        d.setTtl(30)
    }

    @Test
    fun `no timer value is ever exposed, view items carry no time fields, unopened items carry no text`() {
        val c = FakeClock()
        val d = Disappear(c)
        d.addIncoming("p", "m1", b("hidden"), b("hq"), 0)
        d.addIncoming("p", "m2", b("shown"), null, 0)
        d.open("m2")
        val v = d.view("p")
        val first = v[0] as ViewItem.Msg
        assertNull(first.text)
        assertNull(first.quote)
        assertEquals(ViewStatus.NEW, first.status)
        assertEquals(ViewStatus.OPENED, (v[1] as ViewItem.Msg).status)
    }

    @Test
    fun `quote is deleted together with its reply`() {
        val c = FakeClock()
        val d = Disappear(c)
        val t = b("reply")
        val q = b("the quoted original")
        d.addIncoming("p", "m1", t, q, 0)
        val o = d.open("m1")!!
        assertEquals("the quoted original", String(o.quote!!))
        c.advance(30_000)
        assertTrue(allZero(q))
        assertEquals(listOf(ViewItem.Gone(1)), d.view("p"))
    }

    @Test
    fun `consecutive deletions merge into one placeholder, a message in between splits them`() {
        val c = FakeClock()
        val d = Disappear(c)
        for (m in listOf("a", "b", "c")) { d.addIncoming("p", m, b(m), null, 0); d.open(m) }
        d.addIncoming("p", "keep", b("k"), null, 0) // stays unopened
        for (m in listOf("d", "e")) { d.addIncoming("p", m, b(m), null, 0); d.open(m) }
        c.advance(30_000)
        val shape = d.view("p").map {
            when (it) {
                is ViewItem.Gone -> "gone" to it.count
                is ViewItem.Msg -> "msg" to it.mid
                else -> "?" to null
            }
        }
        assertEquals(listOf("gone" to 3, "msg" to "keep", "gone" to 2), shape)
    }

    @Test
    fun `deleting out of order still merges neighbours correctly`() {
        val c = FakeClock()
        val d = Disappear(c)
        for (m in listOf("a", "b", "c")) d.addIncoming("p", m, b(m), null, 0)
        d.open("a"); c.advance(1000); d.open("c"); c.advance(1000); d.open("b")
        c.advance(30_000)
        assertEquals(listOf(ViewItem.Gone(3)), d.view("p"))
    }

    @Test
    fun `sender copy is shown then deleted at 30s, it cannot be opened`() {
        val c = FakeClock()
        val d = Disappear(c)
        val t = b("my words")
        d.addOutgoing("p", "o1", t, null)
        assertEquals(ViewStatus.SENT, (d.view("p")[0] as ViewItem.Msg).status)
        assertEquals("my words", String(d.textOf("o1")!!))
        assertNull(d.open("o1"))
        c.advance(29_999)
        assertTrue(d.has("o1"))
        c.advance(1)
        assertFalse(d.has("o1"))
        assertTrue(allZero(t))
    }

    @Test
    fun `textOf is available only for opened or own messages`() {
        val c = FakeClock()
        val d = Disappear(c)
        d.addIncoming("p", "m", b("t"), null, 0)
        assertNull(d.textOf("m"))
        d.open("m")
        assertTrue(d.textOf("m") != null)
    }

    @Test
    fun `wipe zeroes everything and clears timers, onChange fires per peer`() {
        val c = FakeClock()
        val d = Disappear(c)
        val seen = mutableListOf<String>()
        d.onChange = { p -> seen.add(p) }
        val a = b("aa")
        val bb = b("bb")
        d.addIncoming("p1", "m1", a, null, 0)
        d.addOutgoing("p2", "m2", bb, null)
        assertEquals(listOf("p1", "p2"), seen)
        d.wipe()
        assertTrue(allZero(a) && allZero(bb))
        assertEquals(0, d.size())
        assertEquals(0, c.pending())
    }

    @Test
    fun `duplicate mid is ignored and its bytes zeroed`() {
        val c = FakeClock()
        val d = Disappear(c)
        d.addIncoming("p", "m", b("one"), null, 0)
        val dup = b("two")
        d.addIncoming("p", "m", dup, null, 0)
        assertTrue(allZero(dup))
        assertEquals(1, d.view("p").size)
    }

    @Test
    fun `FakeClock fires timers in order and never early`() {
        val c = FakeClock()
        val order = mutableListOf<Int>()
        c.setTimeout(20) { order.add(2) }
        c.setTimeout(10) { order.add(1) }
        val h = c.setTimeout(15) { order.add(9) }
        c.clearTimeout(h)
        c.advance(9)
        assertEquals(emptyList<Int>(), order)
        c.advance(11)
        assertEquals(listOf(1, 2), order)
    }

    @Test
    fun `a contact that moved keeps its unopened messages under the new thread and they still expire`() {
        val c = FakeClock()
        val d = Disappear(c)
        d.addIncoming("old", "m1", b("hola"), null, 0)
        d.addIncoming("g", "m2", b("en grupo"), null, 0, sender = "old")
        d.renamePeer("old", "new")
        assertEquals(Preview.NONE, d.preview("old"))
        assertEquals(Preview.NEW, d.preview("new"))
        assertEquals("new", d.threadOf("m1"))
        assertEquals("new", (d.view("g").single() as ViewItem.Msg).sender)
        assertEquals("hola", String(d.open("m1")!!.text, Charsets.UTF_8))
        c.advance(UNOPENED_TTL_MS)
        assertFalse(d.has("m2"))
    }
}
