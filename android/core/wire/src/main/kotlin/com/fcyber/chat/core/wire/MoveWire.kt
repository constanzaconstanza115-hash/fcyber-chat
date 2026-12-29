package com.fcyber.chat.core.wire

import com.fcyber.chat.core.wire.Primitives.lp
import com.fcyber.chat.core.wire.Primitives.str
import com.fcyber.chat.core.wire.Primitives.u32
import com.fcyber.chat.core.wire.Primitives.u64

/**
 * "Transferir a teléfono nuevo" (owner 2026-12-28, plan docs/PLAN_TRANSFERIR_A_TELEFONO_NUEVO.md).
 *
 * The new phone never receives the old identity keys: it makes its own, and the old phone signs a
 * MOVED link ("old uuid + old keys now live at new uuid + new keys") with BOTH of its identity keys.
 * Every contact checks that link against the old keys it already pinned, swaps the contact over and
 * from then on ignores the old uuid -- so the old account dies on the contacts' phones even if the
 * old phone was never wiped. Nothing changes on the relay.
 *
 * Records here ride the ordinary end-to-end encrypted 1:1 channel as TEXT bodies recognised by their
 * magic (same discipline as IntroWire/GroupWire/CallWire), never shown as chat:
 *  - [encodeMoved]: one signed MOVED link (about 7.4 KB, under the 16 KB TEXT cap).
 *  - [encodeChunk]: one encrypted piece of the transfer package (old phone -> new phone).
 *  - [encodeAck]: "package received" (new phone -> old phone).
 * The QR the new phone shows is [encodeQr]/[parseQr]; the package itself is [encodePayload].
 * Every decoder is strict (canonical, bounded) and never throws.
 */
object MoveWire {
    private fun magic(tag: String): ByteArray = byteArrayOf(0) + tag.toByteArray(Charsets.US_ASCII)
    val MOVED_MAGIC: ByteArray = magic("FCMOVED") // 8 bytes, starts with 0x00 like every control record
    val CHUNK_MAGIC: ByteArray = magic("FCMOVEP")
    val ACK_MAGIC: ByteArray = magic("FCMOVEA")
    private const val V1 = 1L

    const val TRANSFER_ID_LEN = 16
    const val SECRET_LEN = 32
    const val ACK_TAG_LEN = 32
    const val IK_LEN = 33
    const val PQIK_LEN = 1952
    const val MAX_SIG_C = 64
    const val MAX_SIG_PQ = 3309
    const val MAX_UUID_BYTES = 64
    const val MAX_TEXT_BYTES = 512
    /** A contact that changed phones over and over: at most this many links are kept and forwarded. */
    const val MAX_CHAIN = 5
    const val MAX_CONTACTS = 2000
    const val MAX_GROUPS = 300
    const val MAX_MEMBERS = 512
    const val MAX_BLOCKED = 5000
    const val MAX_PREFS = 3000
    /** Plaintext bytes per chunk: chunk record + headers stays well under the 16 KB TEXT body cap. */
    const val CHUNK_PLAIN = 10_000
    const val MAX_CHUNKS = 600
    const val MAX_PAYLOAD = CHUNK_PLAIN * MAX_CHUNKS
    private const val MAX_CHUNK_CT = CHUNK_PLAIN + 12 + 16
    const val QR_PREFIX = "FCYBERMOVE1:"

    fun isMoved(b: ByteArray) = startsWith(b, MOVED_MAGIC)
    fun isChunk(b: ByteArray) = startsWith(b, CHUNK_MAGIC)
    fun isAck(b: ByteArray) = startsWith(b, ACK_MAGIC)
    private fun startsWith(b: ByteArray, m: ByteArray): Boolean {
        if (b.size < m.size) return false
        for (i in m.indices) if (b[i] != m[i]) return false
        return true
    }

    // ---- MOVED link ----------------------------------------------------------------------------

    class Link(
        val oldUuid: String,
        val oldIk: ByteArray,
        val oldPqik: ByteArray,
        val newUuid: String,
        val newIk: ByteArray,
        val newPqik: ByteArray,
        val at: Long,
        val sigC: ByteArray,
        val sigPq: ByteArray,
    )

    /** The exact bytes both signatures cover (domain-separated; the PQ signature adds its own context). */
    fun linkSignedBytes(oldUuid: String, oldIk: ByteArray, oldPqik: ByteArray, newUuid: String, newIk: ByteArray, newPqik: ByteArray, at: Long): ByteArray =
        "FCYBER-MOVED-v1".toByteArray(Charsets.US_ASCII) +
            str(oldUuid) + lp(oldIk) + lp(oldPqik) + str(newUuid) + lp(newIk) + lp(newPqik) + u64(at)

    fun encodeMoved(l: Link): ByteArray {
        checkLinkShape(l.oldUuid, l.oldIk, l.oldPqik, l.newUuid, l.newIk, l.newPqik, l.at)
        require(l.sigC.size in 1..MAX_SIG_C && l.sigPq.size in 1..MAX_SIG_PQ) { "bad_sig" }
        return MOVED_MAGIC + u32(V1) + str(l.oldUuid) + lp(l.oldIk) + lp(l.oldPqik) + str(l.newUuid) + lp(l.newIk) + lp(l.newPqik) +
            u64(l.at) + lp(l.sigC) + lp(l.sigPq)
    }

    private fun checkLinkShape(oldUuid: String, oldIk: ByteArray, oldPqik: ByteArray, newUuid: String, newIk: ByteArray, newPqik: ByteArray, at: Long) {
        require(validUuid(oldUuid) && validUuid(newUuid) && oldUuid != newUuid) { "bad_uuid" }
        require(oldIk.size == IK_LEN && newIk.size == IK_LEN && oldPqik.size == PQIK_LEN && newPqik.size == PQIK_LEN) { "bad_key" }
        require(at in 0..Primitives_MAX_SAFE) { "bad_time" }
    }

    fun decodeMoved(b: ByteArray): Link? {
        if (b.size > 16_000 || !isMoved(b)) return null
        val r = Reader(b, MOVED_MAGIC.size)
        if (r.u32() != V1) return null
        val oldUuid = r.str(MAX_UUID_BYTES) ?: return null
        val oldIk = r.lp(IK_LEN) ?: return null
        val oldPqik = r.lp(PQIK_LEN) ?: return null
        val newUuid = r.str(MAX_UUID_BYTES) ?: return null
        val newIk = r.lp(IK_LEN) ?: return null
        val newPqik = r.lp(PQIK_LEN) ?: return null
        val at = r.u64() ?: return null
        val sigC = r.lp(MAX_SIG_C) ?: return null
        val sigPq = r.lp(MAX_SIG_PQ) ?: return null
        if (!r.atEnd()) return null
        val l = Link(oldUuid, oldIk, oldPqik, newUuid, newIk, newPqik, at, sigC, sigPq)
        val re = try { encodeMoved(l) } catch (_: Exception) { return null }
        return if (re.contentEquals(b)) l else null
    }

    // ---- transfer QR (shown by the NEW phone) ---------------------------------------------------

    /** [inbox] = sha256(newIk); [keysHash] = sha256(newIk || newPqik); [secret] never leaves the two phones. */
    class Qr(val uuid: String, val inbox: ByteArray, val keysHash: ByteArray, val transferId: ByteArray, val secret: ByteArray)

    fun encodeQr(q: Qr): String {
        require(validUuid(q.uuid) && q.inbox.size == 32 && q.keysHash.size == 32 && q.transferId.size == TRANSFER_ID_LEN && q.secret.size == SECRET_LEN) { "bad_qr" }
        return QR_PREFIX + Primitives.b64u(str(q.uuid) + q.inbox + q.keysHash + q.transferId + q.secret)
    }

    fun parseQr(text: String): Qr? {
        val t = text.trim()
        if (!t.startsWith(QR_PREFIX) || t.length > 600) return null
        val b = Primitives.fromB64u(t.removePrefix(QR_PREFIX)) ?: return null
        val r = Reader(b, 0)
        val uuid = r.str(MAX_UUID_BYTES) ?: return null
        val inbox = r.fixed(32) ?: return null
        val keysHash = r.fixed(32) ?: return null
        val tid = r.fixed(TRANSFER_ID_LEN) ?: return null
        val secret = r.fixed(SECRET_LEN) ?: return null
        if (!r.atEnd() || !validUuid(uuid)) return null
        return Qr(uuid, inbox, keysHash, tid, secret)
    }

    // ---- encrypted chunk (old -> new) and ack (new -> old) ---------------------------------------

    class Chunk(val transferId: ByteArray, val index: Int, val total: Int, val ciphertext: ByteArray)

    fun encodeChunk(c: Chunk): ByteArray {
        require(c.transferId.size == TRANSFER_ID_LEN && c.total in 1..MAX_CHUNKS && c.index in 0 until c.total && c.ciphertext.size in 29..MAX_CHUNK_CT) { "bad_chunk" }
        return CHUNK_MAGIC + u32(V1) + c.transferId + u32(c.index.toLong()) + u32(c.total.toLong()) + lp(c.ciphertext)
    }

    fun decodeChunk(b: ByteArray): Chunk? {
        if (b.size > 16_000 || !isChunk(b)) return null
        val r = Reader(b, CHUNK_MAGIC.size)
        if (r.u32() != V1) return null
        val tid = r.fixed(TRANSFER_ID_LEN) ?: return null
        val idx = r.u32() ?: return null
        val total = r.u32() ?: return null
        val ct = r.lp(MAX_CHUNK_CT) ?: return null
        if (!r.atEnd() || total < 1 || total > MAX_CHUNKS || idx >= total || ct.size < 29) return null
        return Chunk(tid, idx.toInt(), total.toInt(), ct)
    }

    /** Additional data bound into each chunk's AEAD: the transfer, the position and the count. */
    fun chunkAad(transferId: ByteArray, index: Int, total: Int): ByteArray =
        "FCYBER-MOVEP-v1".toByteArray(Charsets.US_ASCII) + transferId + u32(index.toLong()) + u32(total.toLong())

    class Ack(val transferId: ByteArray, val tag: ByteArray)

    fun encodeAck(a: Ack): ByteArray {
        require(a.transferId.size == TRANSFER_ID_LEN && a.tag.size == ACK_TAG_LEN) { "bad_ack" }
        return ACK_MAGIC + u32(V1) + a.transferId + a.tag
    }

    fun decodeAck(b: ByteArray): Ack? {
        if (b.size != ACK_MAGIC.size + 4 + TRANSFER_ID_LEN + ACK_TAG_LEN || !isAck(b)) return null
        val r = Reader(b, ACK_MAGIC.size)
        if (r.u32() != V1) return null
        return Ack(r.fixed(TRANSFER_ID_LEN) ?: return null, r.fixed(ACK_TAG_LEN) ?: return null)
    }

    // ---- the transfer package --------------------------------------------------------------------

    class PContact(val uuid: String, val alias: String?, val nickname: String?, val fullName: String?, val ik: ByteArray, val pqik: ByteArray, val lastIat: Long?)
    class PMember(val uuid: String, val joinedEpoch: Long, val ik: ByteArray?, val pqikHash: ByteArray?, val alias: String?)
    class PGroup(
        val groupId: ByteArray, val name: String, val createdBy: String, val adminUuid: String, val epoch: Long,
        val sigC: ByteArray, val sigPq: ByteArray, val createdAt: Long, val members: List<PMember>,
    )
    class PPref(val threadKey: String, val pinned: Boolean, val muted: Boolean, val archived: Boolean)

    class Payload(
        val oldUuid: String,
        val oldIk: ByteArray,
        val oldPqik: ByteArray,
        val alias: String,
        val lang: String,
        val ttlSeconds: Int,
        val themeMode: String,
        val accent: String,
        /** The OLD phone's own earlier MOVED links (oldest first), each an encoded [encodeMoved] record. */
        val chain: List<ByteArray>,
        val contacts: List<PContact>,
        val groups: List<PGroup>,
        val blocked: List<String>,
        val prefs: List<PPref>,
    )

    fun encodePayload(p: Payload): ByteArray {
        require(validUuid(p.oldUuid) && p.oldIk.size == IK_LEN && p.oldPqik.size == PQIK_LEN) { "bad_payload" }
        require(p.chain.size <= MAX_CHAIN && p.contacts.size <= MAX_CONTACTS && p.groups.size <= MAX_GROUPS && p.blocked.size <= MAX_BLOCKED && p.prefs.size <= MAX_PREFS) { "too_many" }
        val w = java.io.ByteArrayOutputStream()
        fun put(b: ByteArray) = w.write(b)
        fun putStr(s: String) { require(s.toByteArray(Charsets.UTF_8).size <= MAX_TEXT_BYTES) { "long_text" }; put(str(s)) }
        fun putOpt(s: String?) { if (s == null) put(byteArrayOf(0)) else { put(byteArrayOf(1)); putStr(s) } }
        fun putOptBytes(b: ByteArray?) { if (b == null) put(byteArrayOf(0)) else { put(byteArrayOf(1)); put(lp(b)) } }
        put(u32(V1)); putStr(p.oldUuid); put(lp(p.oldIk)); put(lp(p.oldPqik))
        putStr(p.alias); putStr(p.lang); put(u32(p.ttlSeconds.toLong())); putStr(p.themeMode); putStr(p.accent)
        put(u32(p.chain.size.toLong())); p.chain.forEach { require(decodeMoved(it) != null) { "bad_chain" }; put(lp(it)) }
        put(u32(p.contacts.size.toLong()))
        for (c in p.contacts) {
            require(validUuid(c.uuid) && c.ik.size == IK_LEN && c.pqik.size == PQIK_LEN) { "bad_contact" }
            putStr(c.uuid); putOpt(c.alias); putOpt(c.nickname); putOpt(c.fullName); put(lp(c.ik)); put(lp(c.pqik))
            if (c.lastIat == null) put(byteArrayOf(0)) else { put(byteArrayOf(1)); put(u64(c.lastIat)) }
        }
        put(u32(p.groups.size.toLong()))
        for (g in p.groups) {
            require(g.groupId.size == 16 && g.members.size in 1..MAX_MEMBERS && validUuid(g.adminUuid) && validUuid(g.createdBy)) { "bad_group" }
            put(g.groupId); putStr(g.name); putStr(g.createdBy); putStr(g.adminUuid); put(u64(g.epoch))
            require(g.sigC.size <= MAX_SIG_C && g.sigPq.size <= MAX_SIG_PQ) { "bad_group_sig" }
            put(lp(g.sigC)); put(lp(g.sigPq)); put(u64(g.createdAt))
            put(u32(g.members.size.toLong()))
            for (m in g.members) {
                require(validUuid(m.uuid) && (m.ik == null || m.ik.size == IK_LEN) && (m.pqikHash == null || m.pqikHash.size == 32)) { "bad_member" }
                putStr(m.uuid); put(u64(m.joinedEpoch)); putOptBytes(m.ik); putOptBytes(m.pqikHash); putOpt(m.alias)
            }
        }
        put(u32(p.blocked.size.toLong())); p.blocked.forEach { require(validUuid(it)) { "bad_blocked" }; putStr(it) }
        put(u32(p.prefs.size.toLong()))
        for (x in p.prefs) { putStr(x.threadKey); put(byteArrayOf(((if (x.pinned) 1 else 0) or (if (x.muted) 2 else 0) or (if (x.archived) 4 else 0)).toByte())) }
        val out = w.toByteArray()
        require(out.size <= MAX_PAYLOAD) { "payload_too_big" }
        return out
    }

    fun decodePayload(b: ByteArray): Payload? {
        if (b.size > MAX_PAYLOAD) return null
        return try {
            val r = Reader(b, 0)
            fun s(): String = r.str(MAX_TEXT_BYTES) ?: throw IllegalStateException()
            fun opt(): String? = when (r.byte()) { 0 -> null; 1 -> s(); else -> throw IllegalStateException() }
            fun optBytes(max: Int, exact: Int): ByteArray? = when (r.byte()) {
                0 -> null
                1 -> (r.lp(max) ?: throw IllegalStateException()).also { if (it.size != exact) throw IllegalStateException() }
                else -> throw IllegalStateException()
            }
            fun count(max: Int): Int { val n = r.u32() ?: throw IllegalStateException(); if (n > max) throw IllegalStateException(); return n.toInt() }
            if (r.u32() != V1) return null
            val oldUuid = s()
            val oldIk = r.lp(IK_LEN)?.takeIf { it.size == IK_LEN } ?: return null
            val oldPqik = r.lp(PQIK_LEN)?.takeIf { it.size == PQIK_LEN } ?: return null
            val alias = s(); val lang = s()
            val ttl = (r.u32() ?: return null).toInt(); val theme = s(); val accent = s()
            val chain = List(count(MAX_CHAIN)) { (r.lp(16_000) ?: throw IllegalStateException()).also { if (decodeMoved(it) == null) throw IllegalStateException() } }
            val contacts = List(count(MAX_CONTACTS)) {
                val uuid = s(); val a = opt(); val n = opt(); val f = opt()
                val ik = r.lp(IK_LEN)?.takeIf { it.size == IK_LEN } ?: throw IllegalStateException()
                val pq = r.lp(PQIK_LEN)?.takeIf { it.size == PQIK_LEN } ?: throw IllegalStateException()
                val iat = when (r.byte()) { 0 -> null; 1 -> r.u64() ?: throw IllegalStateException(); else -> throw IllegalStateException() }
                if (!validUuid(uuid)) throw IllegalStateException()
                PContact(uuid, a, n, f, ik, pq, iat)
            }
            val groups = List(count(MAX_GROUPS)) {
                val gid = r.fixed(16) ?: throw IllegalStateException()
                val name = s(); val createdBy = s(); val admin = s()
                val epoch = r.u64() ?: throw IllegalStateException()
                val sigC = r.lp(MAX_SIG_C) ?: throw IllegalStateException()
                val sigPq = r.lp(MAX_SIG_PQ) ?: throw IllegalStateException()
                val createdAt = r.u64() ?: throw IllegalStateException()
                val nm = count(MAX_MEMBERS); if (nm < 1) throw IllegalStateException()
                val members = List(nm) {
                    val u = s(); val je = r.u64() ?: throw IllegalStateException()
                    val ik = optBytes(IK_LEN, IK_LEN); val h = optBytes(32, 32); val a = opt()
                    if (!validUuid(u)) throw IllegalStateException()
                    PMember(u, je, ik, h, a)
                }
                if (!validUuid(admin) || !validUuid(createdBy)) throw IllegalStateException()
                PGroup(gid, name, createdBy, admin, epoch, sigC, sigPq, createdAt, members)
            }
            val blocked = List(count(MAX_BLOCKED)) { s().also { if (!validUuid(it)) throw IllegalStateException() } }
            val prefs = List(count(MAX_PREFS)) {
                val k = s(); val f = r.byte()
                if (f < 0 || f > 7) throw IllegalStateException()
                PPref(k, f and 1 != 0, f and 2 != 0, f and 4 != 0)
            }
            if (!r.atEnd() || !validUuid(oldUuid)) return null
            Payload(oldUuid, oldIk, oldPqik, alias, lang, ttl, theme, accent, chain, contacts, groups, blocked, prefs)
        } catch (_: Exception) {
            null
        }
    }

    /** A uuid as this app makes them (java.util.UUID text) -- strict, so nothing odd is ever stored. */
    fun validUuid(s: String): Boolean = s.length == 36 && UUID_RE.matches(s)
    private val UUID_RE = Regex("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$")
    private const val Primitives_MAX_SAFE = 9007199254740991L

    private class Reader(private val b: ByteArray, private var off: Int) {
        fun atEnd() = off == b.size
        fun byte(): Int { if (off >= b.size) throw IllegalStateException(); return b[off++].toInt() and 0xFF }
        fun u32(): Long? {
            if (off + 4 > b.size) return null
            var v = 0L
            for (i in 0 until 4) v = (v shl 8) or (b[off + i].toLong() and 0xFF)
            off += 4
            return v
        }
        fun u64(): Long? {
            if (off + 8 > b.size) return null
            var v = 0L
            for (i in 0 until 8) v = (v shl 8) or (b[off + i].toLong() and 0xFF)
            off += 8
            return if (v in 0..Primitives_MAX_SAFE) v else null
        }
        fun fixed(n: Int): ByteArray? {
            if (off + n > b.size) return null
            return b.copyOfRange(off, off + n).also { off += n }
        }
        fun lp(max: Int): ByteArray? {
            val n = u32() ?: return null
            if (n > max || off + n > b.size) return null
            return fixed(n.toInt())
        }
        fun str(max: Int): String? {
            val raw = lp(max) ?: return null
            val s = String(raw, Charsets.UTF_8)
            return if (s.toByteArray(Charsets.UTF_8).contentEquals(raw)) s else null
        }
    }
}
