package com.fcyber.chat.core.crypto

/**
 * Issuing policy: who may take one-time keys, and how fast. Pure logic with an injected clock.
 * Ported from packages/protocol/src/prekeys.ts `IssuePolicy`. A CONTACT is an identity whose keys
 * were scanned in person. Anyone else who presents the QR secret is a STRANGER.
 */
private const val HOUR_MS = 3_600_000L
private const val DAY_MS = 24 * HOUR_MS

class PolicyConfig(
    val contactMax: Int = 3, val contactWindowMs: Long = DAY_MS, val contactMinGapMs: Long = 2000,
    val strangerMax: Int = 1, val strangerWindowMs: Long = DAY_MS,
    val strangerGlobalMax: Int = 5, val strangerGlobalWindowMs: Long = HOUR_MS,
    /** strangers may not take the pool below this many unissued EC keys (kept for contacts) */
    val reserve: Int = 5,
    val maxTracked: Int = 1000,
)

sealed class PolicyResult {
    data object Ok : PolicyResult()
    data class Fail(val reason: String) : PolicyResult()
}

class IssuePolicy(val cfg: PolicyConfig = PolicyConfig()) {
    private val per = LinkedHashMap<String, MutableList<Long>>()
    private var globalStranger = mutableListOf<Long>()

    private fun recent(id: String, now: Long, windowMs: Long): MutableList<Long> =
        (per[id] ?: mutableListOf()).filter { now - it < windowMs }.toMutableList()

    /** Does not change state; call record() when the keys were really issued. */
    fun check(id: String, isContact: Boolean, now: Long, ecAvailable: Int): PolicyResult {
        val c = cfg
        val mine = recent(id, now, if (isContact) c.contactWindowMs else c.strangerWindowMs)
        if (isContact) {
            if (mine.isNotEmpty() && now - mine.last() < c.contactMinGapMs) return PolicyResult.Fail("too_fast")
            if (mine.size >= c.contactMax) return PolicyResult.Fail("contact_limit")
            return PolicyResult.Ok
        }
        if (mine.size >= c.strangerMax) return PolicyResult.Fail("stranger_limit")
        val gs = globalStranger.filter { now - it < c.strangerGlobalWindowMs }
        if (gs.size >= c.strangerGlobalMax) return PolicyResult.Fail("stranger_global_limit")
        if (ecAvailable <= c.reserve) return PolicyResult.Fail("pool_reserved")
        return PolicyResult.Ok
    }

    fun record(id: String, isContact: Boolean, now: Long) {
        val l = recent(id, now, maxOf(cfg.contactWindowMs, cfg.strangerWindowMs))
        l.add(now)
        per[id] = l
        globalStranger = globalStranger.filter { now - it < cfg.strangerGlobalWindowMs }.toMutableList()
        if (!isContact) globalStranger.add(now)
        if (per.size > cfg.maxTracked) { // bounded memory: forget the oldest-touched identities
            val drop = per.entries.sortedBy { it.value.lastOrNull() ?: 0L }.take(per.size - cfg.maxTracked)
            for (e in drop) per.remove(e.key)
        }
    }
}
