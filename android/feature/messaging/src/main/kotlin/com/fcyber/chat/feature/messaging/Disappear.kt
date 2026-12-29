package com.fcyber.chat.feature.messaging

/**
 * Disappearing-message rules (PRODUCTION_PLAN.md A9, ported from packages/client/src/disappear.ts).
 *  - Plaintext is kept ONLY as `ByteArray` inside this object, never written anywhere.
 *  - Unopened: expires 1h after the relay first queued it (arrival time minus the relay-reported age).
 *  - Opened: deleted exactly `ttl` seconds (30, or 20 if the profile says so) after opening. No countdown is exposed.
 *  - Own sent copy: deleted `ttl` seconds after sending.
 *  - Deletion zero-fills the bytes, drops every reference, and leaves a placeholder; consecutive ones merge.
 */
const val UNOPENED_TTL_MS = 1L * 3_600_000L

enum class Dir { IN, OUT }
enum class EntryState { UNOPENED, OPENED, SENT }

private class Entry(
    val mid: String,
    var peer: String, // the THREAD this message belongs to: a 1:1 peer uuid, or a group thread key
    val dir: Dir,
    val text: ByteArray,
    val quote: ByteArray?,
    var state: EntryState,
    var opened: Boolean, // text already handed to the UI by open()
    var timer: Any?,
    var sender: String? = null, // group only: who actually sent an incoming message (for per-sender labels); null in a 1:1 thread, where the thread IS the sender
) {
    /** Owner 2026-12-02: an OUTGOING message reached the other phone (a delivery receipt came back). */
    var delivered: Boolean = false
    /** Owner 2026-12-03: the other person OPENED it (✓✓). */
    var seen: Boolean = false
    /** Owner 2026-12-02: emoji reactions, by who reacted ("me" for ourselves). Gone with the message. */
    val reactions: MutableMap<String, String> = LinkedHashMap()
}

sealed class LogItem {
    data class Msg(val mid: String) : LogItem()
    data class Gone(var count: Int) : LogItem()
    data class Expired(var count: Int) : LogItem()
    data object PeerWiped : LogItem()
}

enum class ViewStatus { NEW, OPENED, SENT }

sealed class ViewItem {
    data class Msg(
        val mid: String,
        val dir: Dir,
        val status: ViewStatus,
        val text: ByteArray? = null,
        val quote: ByteArray? = null,
        val sender: String? = null,
        /** Outgoing only: ✓ once it arrived on the other phone, ✓✓ ([seen]) once they opened it. */
        val delivered: Boolean = false,
        val seen: Boolean = false,
        /** Emoji reactions on this message, one per person. */
        val reactions: List<String> = emptyList(),
    ) : ViewItem()
    data class Gone(val count: Int) : ViewItem()
    data class Expired(val count: Int) : ViewItem()
    data object PeerWiped : ViewItem()
}

enum class Preview { NONE, NEW, OPENED, EXPIRED, WIPED }

class OpenedMessage(val text: ByteArray, val quote: ByteArray?, val peer: String)

/**
 * Real bug found 2026-11-10: in the real app this object is touched from three threads at once --
 * incoming messages (including photos/voice notes) are added from a background network coroutine,
 * the deletion timers fire on `RealClock`'s own thread, and the screen reads [view]/[open] on the
 * main thread. Its plain `LinkedHashMap`/`HashMap` are not safe for that: a photo arriving or
 * expiring while the conversation was on screen could make [view] crash (`entries[x.mid]!!` on a
 * half-removed entry, or a ConcurrentModificationException). Every public entry point (and the
 * timer-driven [remove]) is now `@Synchronized` on this instance -- same rules, one at a time.
 */
class Disappear(private val clock: Clock, ttlSeconds: Int = 30) {
    private var ttlMs: Long = ttlSeconds * 1000L
    private val entries = LinkedHashMap<String, Entry>()
    private val logs = HashMap<String, MutableList<LogItem>>()
    var onChange: (String) -> Unit = {}

    init {
        requireValidTtl(ttlSeconds)
    }

    @Synchronized fun ttlSeconds(): Long = ttlMs / 1000
    @Synchronized fun setTtl(seconds: Int) {
        requireValidTtl(seconds)
        ttlMs = seconds * 1000L
    }
    private fun requireValidTtl(seconds: Int) {
        require(seconds == 20 || seconds == 30) { "bad_ttl" }
    }

    private fun log(peer: String): MutableList<LogItem> = logs.getOrPut(peer) { mutableListOf() }

    /** Takes ownership of `text` and `quote` (they are zero-filled on deletion; the caller must not keep copies). */
    @Synchronized fun addIncoming(peer: String, mid: String, text: ByteArray, quote: ByteArray?, ageMin: Long, sender: String? = null) {
        if (entries.containsKey(mid)) {
            text.fill(0)
            quote?.fill(0)
            return
        }
        val remaining = UNOPENED_TTL_MS - maxOf(0L, ageMin) * 60_000L
        val e = Entry(mid, peer, Dir.IN, text, quote, EntryState.UNOPENED, false, null, sender)
        entries[mid] = e
        log(peer).add(LogItem.Msg(mid))
        if (remaining <= 0) {
            remove(e, expired = true)
            return
        }
        e.timer = clock.setTimeout(remaining) { remove(e, expired = true) }
        onChange(peer)
    }

    @Synchronized fun addOutgoing(peer: String, mid: String, text: ByteArray, quote: ByteArray?) {
        val e = Entry(mid, peer, Dir.OUT, text, quote, EntryState.SENT, true, null)
        entries[mid] = e
        log(peer).add(LogItem.Msg(mid))
        e.timer = clock.setTimeout(ttlMs) { remove(e, expired = false) }
        onChange(peer)
    }

    /** Hands the text to the caller ONCE and starts the deletion timer. Returns null if unknown, expired, own, or already opened. */
    @Synchronized fun open(mid: String): OpenedMessage? {
        val e = entries[mid] ?: return null
        if (e.dir != Dir.IN || e.opened) return null
        e.opened = true
        e.state = EntryState.OPENED
        clock.clearTimeout(e.timer)
        e.timer = clock.setTimeout(ttlMs) { remove(e, expired = false) }
        onChange(e.peer)
        return OpenedMessage(e.text, e.quote, e.peer)
    }

    /**
     * Opens a VOICE note WITHOUT starting the normal read-TTL countdown (owner 2026-11-23). A voice
     * note's deletion is driven by playback instead: the caller removes it with [finishVoice] the
     * moment the note finishes playing (or its viewer is closed). [safetyMs] is only a backstop so a
     * note can never live forever if playback hangs or the viewer is left open; it is set well over
     * the longest possible note. Returns null if unknown, expired, own, or already opened. Text and
     * photos keep using [open] (deleted on the TTL from the instant they are opened) -- unchanged.
     */
    @Synchronized fun openVoice(mid: String, safetyMs: Long): OpenedMessage? {
        val e = entries[mid] ?: return null
        if (e.dir != Dir.IN || e.opened) return null
        e.opened = true
        e.state = EntryState.OPENED
        clock.clearTimeout(e.timer)
        e.timer = clock.setTimeout(safetyMs) { remove(e, expired = false) }
        onChange(e.peer)
        return OpenedMessage(e.text, e.quote, e.peer)
    }

    /** Deletes an opened voice note now -- its playback finished or its viewer was closed. No-op if already gone or not yet opened. */
    @Synchronized fun finishVoice(mid: String) {
        val e = entries[mid] ?: return
        if (!e.opened) return
        remove(e, expired = false)
    }

    /** Alive text for a reply quote (opened or own messages only). */
    @Synchronized fun textOf(mid: String): ByteArray? {
        val e = entries[mid] ?: return null
        return if (e.opened || e.dir == Dir.OUT) e.text else null
    }

    @Synchronized private fun remove(e: Entry, expired: Boolean) {
        clock.clearTimeout(e.timer)
        e.text.fill(0)
        e.quote?.fill(0)
        entries.remove(e.mid)
        val l = log(e.peer)
        val i = l.indexOfFirst { it is LogItem.Msg && it.mid == e.mid }
        if (i >= 0) {
            val replacement: LogItem = if (expired) LogItem.Expired(1) else LogItem.Gone(1)
            l[i] = replacement
            val next = l.getOrNull(i + 1)
            if (next != null && sameKind(next, replacement)) {
                addCount(replacement, countOf(next))
                l.removeAt(i + 1)
            }
            val prev = l.getOrNull(i - 1)
            if (prev != null && sameKind(prev, l[i])) {
                addCount(prev, countOf(l[i]))
                l.removeAt(i)
            }
        }
        onChange(e.peer)
    }

    private fun sameKind(a: LogItem, b: LogItem): Boolean =
        (a is LogItem.Gone && b is LogItem.Gone) || (a is LogItem.Expired && b is LogItem.Expired)
    private fun countOf(x: LogItem): Int = when (x) { is LogItem.Gone -> x.count; is LogItem.Expired -> x.count; else -> 0 }
    private fun addCount(x: LogItem, n: Int) {
        when (x) { is LogItem.Gone -> x.count += n; is LogItem.Expired -> x.count += n; else -> {} }
    }

    @Synchronized fun view(peer: String): List<ViewItem> = log(peer).map { x ->
        when (x) {
            is LogItem.PeerWiped -> ViewItem.PeerWiped
            is LogItem.Gone -> ViewItem.Gone(x.count)
            is LogItem.Expired -> ViewItem.Expired(x.count)
            is LogItem.Msg -> {
                val e = entries[x.mid]!!
                if (e.state == EntryState.UNOPENED) {
                    ViewItem.Msg(e.mid, Dir.IN, ViewStatus.NEW, sender = e.sender)
                } else {
                    val status = if (e.state == EntryState.SENT) ViewStatus.SENT else ViewStatus.OPENED
                    ViewItem.Msg(e.mid, e.dir, status, e.text, e.quote, e.sender, e.delivered, e.seen, e.reactions.values.toList())
                }
            }
        }
    }

    @Synchronized fun preview(peer: String): Preview {
        val l = log(peer)
        if (l.isEmpty()) return Preview.NONE
        if (l.any { it is LogItem.Msg && entries[it.mid]?.state == EntryState.UNOPENED }) return Preview.NEW
        return when (val last = l.last()) {
            is LogItem.Expired -> Preview.EXPIRED
            is LogItem.PeerWiped -> Preview.WIPED
            else -> Preview.OPENED
        }
    }

    @Synchronized fun unreadCount(peer: String): Int =
        log(peer).count { it is LogItem.Msg && entries[it.mid]?.state == EntryState.UNOPENED }

    @Synchronized fun has(mid: String): Boolean = entries.containsKey(mid)

    /** The other person opened one of OUR messages (owner 2026-12-03). Unknown mid = ignored. */
    @Synchronized fun markSeen(mid: String) {
        val e = entries[mid] ?: return
        if (e.dir != Dir.OUT || e.seen) return
        e.delivered = true
        e.seen = true
        onChange(e.peer)
    }

    /** A delivery receipt for one of OUR messages arrived (owner 2026-12-02). Unknown mid = ignored. */
    @Synchronized fun markDelivered(mid: String) {
        val e = entries[mid] ?: return
        if (e.dir != Dir.OUT || e.delivered) return
        e.delivered = true
        onChange(e.peer)
    }

    /**
     * Sets (or, with an empty [emoji], removes) [who]'s reaction on [mid]. Only on a message that is
     * still alive; a reaction to a message already gone is simply dropped. Returns the thread changed.
     */
    @Synchronized fun setReaction(mid: String, who: String, emoji: String): String? {
        val e = entries[mid] ?: return null
        if (emoji.isEmpty()) e.reactions.remove(who) else e.reactions[who] = emoji
        onChange(e.peer)
        return e.peer
    }

    /** The thread a live message belongs to, or null. */
    @Synchronized fun threadOf(mid: String): String? = entries[mid]?.peer
    @Synchronized fun size(): Int = entries.size

    /**
     * "Delete chat": zero-fills and forgets every message of one conversation (sent, opened, unopened), cancels
     * their timers and drops the history of placeholders. With `byPeer` the only thing left is one neutral line
     * saying the other person deleted it. Returns how many messages were erased.
     */
    @Synchronized fun wipePeer(peer: String, byPeer: Boolean): Int {
        var n = 0
        for (e in entries.values.toList()) {
            if (e.peer != peer) continue
            clock.clearTimeout(e.timer)
            e.timer = null
            e.text.fill(0)
            e.quote?.fill(0)
            entries.remove(e.mid)
            n++
        }
        if (byPeer) logs[peer] = mutableListOf(LogItem.PeerWiped) else logs.remove(peer)
        onChange(peer)
        return n
    }

    /**
     * Owner 2026-12-28 ("Transferir a teléfono nuevo"): a contact moved to a new uuid. Their messages here
     * (unopened ones included) follow them to the new thread instead of being lost, and in group threads
     * the sender label follows too. Timers keep running unchanged.
     */
    @Synchronized fun renamePeer(oldPeer: String, newPeer: String) {
        if (oldPeer == newPeer) return
        for (e in entries.values) {
            if (e.peer == oldPeer) e.peer = newPeer
            if (e.sender == oldPeer) e.sender = newPeer
        }
        val moved = logs.remove(oldPeer)
        if (moved != null) logs[newPeer] = (logs[newPeer] ?: mutableListOf()).also { it.addAll(0, moved) }
        onChange(newPeer)
    }

    /** Shutdown: zero everything. */
    @Synchronized fun wipe() {
        for (e in entries.values) {
            clock.clearTimeout(e.timer)
            e.text.fill(0)
            e.quote?.fill(0)
        }
        entries.clear()
        logs.clear()
    }
}
