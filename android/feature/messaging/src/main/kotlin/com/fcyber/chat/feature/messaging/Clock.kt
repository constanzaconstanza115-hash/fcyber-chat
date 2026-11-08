package com.fcyber.chat.feature.messaging

import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/** Injected clock so the disappearing rules can be tested without waiting. Ported from packages/client/src/clock.ts. */
interface Clock {
    fun now(): Long
    fun setTimeout(ms: Long, fn: () -> Unit): Any
    fun clearTimeout(handle: Any?)
}

/** A single shared background thread is enough: this schedules deletions, nothing performance-sensitive. */
object RealClock : Clock {
    private val executor = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "chat-disappear-clock").also { it.isDaemon = true } }
    override fun now(): Long = System.currentTimeMillis()
    override fun setTimeout(ms: Long, fn: () -> Unit): Any = executor.schedule(fn, maxOf(0L, ms), TimeUnit.MILLISECONDS)
    override fun clearTimeout(handle: Any?) {
        (handle as? ScheduledFuture<*>)?.cancel(false)
    }
}

/** Manual clock: time only moves with advance(); due timers fire in order. Ported from packages/client/src/clock.ts `FakeClock`. */
class FakeClock(start: Long = 1_800_000_000_000L) : Clock {
    private var t = start
    private var seq = 0
    private val timers = LinkedHashMap<Int, Timer>()

    private class Timer(val at: Long, val fn: () -> Unit)

    override fun now(): Long = t
    override fun setTimeout(ms: Long, fn: () -> Unit): Any {
        val id = ++seq
        timers[id] = Timer(t + maxOf(0L, ms), fn)
        return id
    }
    override fun clearTimeout(handle: Any?) {
        (handle as? Int)?.let { timers.remove(it) }
    }

    fun pending(): Int = timers.size

    fun advance(ms: Long) {
        val target = t + ms
        while (true) {
            var nextId = -1
            var nextAt = Long.MAX_VALUE
            for ((id, tm) in timers) {
                if (tm.at <= target && (tm.at < nextAt || (tm.at == nextAt && id < nextId))) {
                    nextId = id
                    nextAt = tm.at
                }
            }
            if (nextId < 0) break
            val tm = timers.remove(nextId)!!
            t = maxOf(t, tm.at)
            tm.fn()
        }
        t = target
    }
}
