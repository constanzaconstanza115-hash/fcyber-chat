package com.fcyber.chat.core.crypto

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Ported from packages/protocol/test/prekeys.test.ts (K12-K15, `IssuePolicy`). */
class IssuePolicyTest {
    private val now = 1_800_000_000_000L
    private val hour = 3_600_000L
    private val day = 24 * hour

    @Test
    fun `K12 policy, a contact gets at most 3 bundles per day, not faster than one per 2s`() {
        val p = IssuePolicy()
        var granted = 0
        for (i in 0 until 50) { // 50 attempts, 3s apart
            val t = now + i * 3000
            if (p.check("c1", true, t, 20) is PolicyResult.Ok) { p.record("c1", true, t); granted++ }
        }
        assertEquals(3, granted)
        assertEquals(PolicyResult.Fail("contact_limit"), p.check("c1", true, now + 3000 * 50, 20))
        assertTrue(p.check("c1", true, now + day + 1, 20) is PolicyResult.Ok, "the window slides")
        val q = IssuePolicy()
        q.record("x", true, now)
        assertEquals(PolicyResult.Fail("too_fast"), q.check("x", true, now + 500, 20))
        assertTrue(q.check("x", true, now + 2000, 20) is PolicyResult.Ok)
    }

    @Test
    fun `K13 policy, strangers get 1 per identity, 5 per hour total, never below the reserve`() {
        val p = IssuePolicy()
        var granted = 0
        for (i in 0 until 100) { // 100 different made-up identities in one minute
            val t = now + i * 100
            if (p.check("s$i", false, t, 20) is PolicyResult.Ok) { p.record("s$i", false, t); granted++ }
        }
        assertEquals(5, granted)
        assertEquals(PolicyResult.Fail("stranger_global_limit"), p.check("s200", false, now + 10_000, 20))
        assertTrue(p.check("s201", false, now + hour + 1000, 20) is PolicyResult.Ok, "next hour")
        assertEquals(PolicyResult.Fail("stranger_limit"), p.check("s0", false, now + hour + 1000, 20), "the same identity again within a day")
        val r = IssuePolicy()
        assertEquals(PolicyResult.Fail("pool_reserved"), r.check("z", false, now, 5))
        assertTrue(r.check("z", false, now, 6) is PolicyResult.Ok)
        assertTrue(r.check("z", true, now, 0) is PolicyResult.Ok, "a contact may still use the reserve")
    }

    @Test
    fun `K14 policy, memory is bounded`() {
        val p = IssuePolicy(PolicyConfig(maxTracked = 50, strangerGlobalMax = 100_000))
        for (i in 0 until 500) p.record("s$i", false, now + i)
        val per = p.javaClass.getDeclaredField("per").also { it.isAccessible = true }.get(p) as Map<*, *>
        assertTrue(per.size <= 50)
    }

    @Test
    fun `K15 drain attempt against the manager through the policy, 500 requests from 100 identities take at most 5 plus 3 bundles`() {
        val o = TestKit.owner()
        val p = IssuePolicy()
        var t = now
        var taken = 0
        for (i in 0 until 500) {
            t += 200
            val id = "id${i % 100}"
            val contact = i % 100 == 0
            if (p.check(id, contact, t, o.mgr.stats().ecAvailable) is PolicyResult.Ok) {
                p.record(id, contact, t)
                o.mgr.issue(t)
                taken++
            }
        }
        assertTrue(taken <= 8, "taken $taken")
        assertTrue(o.mgr.stats().ecAvailable >= 12)
    }
}
