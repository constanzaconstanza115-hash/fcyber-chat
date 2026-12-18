package com.fcyber.chat.core.wire

import com.fcyber.chat.core.wire.Primitives.b64u
import com.fcyber.chat.core.wire.Primitives.fromB64u
import com.fcyber.chat.core.wire.Primitives.isValidUuid
import com.fcyber.chat.core.wire.Primitives.lp
import com.fcyber.chat.core.wire.Primitives.str

/**
 * Relay protocol v2 frames (PRODUCTION_PLAN.md A7/B.3), as implemented by
 * packages/server/src/wire.ts. Replaces v1's bearer-secret `listen`/`put_bundle`/`ack` with a
 * challenge/signature handshake: the server sends an unsolicited `challenge` the instant a
 * connection is accepted; the client proves it owns the inbox (SHA-256 of its classical identity
 * public key) by signing `authSignedBytes` with that key (`:core:crypto`'s job -- this module only
 * builds the bytes to sign and the frame shapes, never calls into libsignal/BC itself). `send`
 * and `get_bundle` stay public, same as v1; `listen`/`put_bundle`/`ack`/`cert` need a prior
 * successful `auth` on that connection (enforced server-side; this module just encodes/parses).
 */
object RelayWireV2 {
    // Real bug found 2026-11-10 (reported over many rounds as "la foto / la nota de voz no
    // funciona", with the sender even seeing "✓ Foto enviada"): when view-once photos and voice
    // notes were added, the SERVER's limits (packages/server/src/wire.ts MAX_FRAME/MAX_BODY) were
    // raised to fit a ~900 KB photo -- but these, the CLIENT's own copies, were left at the old
    // 64 KB / 48 KB text-only values. The relay accepted the photo (so the sender got "ok") and
    // pushed it to the receiver, whose `parseServerFrame` below then silently returned null for
    // any frame over 64 KB -- RelayClient just ignores an unparseable frame, never acks it, and
    // the same drop repeats on every reconnect until the server's 1h TTL deletes it. Every photo
    // and every voice note longer than a few seconds vanished on the receiving phone with no
    // error anywhere. Must stay equal to wire.ts's MAX_FRAME/MAX_BODY (MediaRoundTripTest in
    // :core:net sends real photo/voice-sized payloads end to end through the real relay).
    const val MAX_FRAME_CHARS = 2200 * 1024
    const val MAX_BODY_BYTES = 1536 * 1024
    const val MAX_BUNDLE_BYTES = 32_768
    const val AUTH_CHALLENGE_BYTES = 32
    const val AUTH_CTX = "CHAT-INBOX-AUTH-v2"

    /** `authSignedBytes`: what `:core:crypto` signs with the classical identity private key. */
    fun authSignedBytes(serverName: String, uuid: String, ik: ByteArray, challenge: ByteArray): ByteArray =
        str(AUTH_CTX) + str(serverName) + str(uuid) + lp(ik) + challenge

    /** Audit step 6: domain tag of the ML-DSA-65 co-signature on inbox auth (server `AUTH_PQ_CTX`). */
    const val AUTH_PQ_CTX = "CHAT-INBOX-AUTH-PQ-v1"
    const val ML_DSA_65_PUB_LEN = 1952
    const val ML_DSA_65_SIG_LEN = 3309

    /** Bytes the ML-DSA-65 co-signature covers: both keys, server name, uuid, challenge (server `authSignedBytesPq`). */
    fun authSignedBytesPq(serverName: String, uuid: String, ik: ByteArray, pqk: ByteArray, challenge: ByteArray): ByteArray =
        str(AUTH_PQ_CTX) + str(serverName) + str(uuid) + lp(ik) + lp(pqk) + challenge

    sealed class ClientFrame {
        /** [pqk]/[pqsig] are the ML-DSA-65 co-signature (both null = classical-only, pre-v70 form). */
        data class Auth(
            val ik: ByteArray,
            val uuid: String,
            val sig: ByteArray,
            val pqk: ByteArray? = null,
            val pqsig: ByteArray? = null,
            /** Owner 2026-12-02: this app's version code, so the relay can refuse outdated apps. */
            val cv: Long? = null,
            /** Audit 2026-12-17: the sender certificate this relay issued us, shown back so a relay restart cannot hand our uuid to someone else. */
            val sc: ByteArray? = null,
        ) : ClientFrame()
        data object Listen : ClientFrame()
        data class PutBundle(val bundle: ByteArray) : ClientFrame()
        data class GetBundle(val inbox: ByteArray) : ClientFrame()
        data class Send(val to: ByteArray, val mid: ByteArray, val body: ByteArray) : ClientFrame()
        data class Ack(val mid: ByteArray) : ClientFrame()
        data object Cert : ClientFrame()
        /** Owner 2026-12-01: ask the relay for the self-hosted TURN address + short-lived credentials. */
        data object Turn : ClientFrame()
    }

    sealed class ServerFrame {
        data class Challenge(val nonce: ByteArray) : ServerFrame()
        data class Ok(val forFrame: String) : ServerFrame()
        data class Error(val reason: String) : ServerFrame()
        data class Bundle(val inbox: ByteArray, val bundle: ByteArray) : ServerFrame()
        data class Deliver(val mid: ByteArray, val body: ByteArray, val ageMin: Long) : ServerFrame()
        data class Cert(val cert: ByteArray) : ServerFrame()
        /** [urls] comma-separated turn:/turns: URLs; [user]/[pass] TURN REST credentials valid [ttl] seconds. */
        data class Turn(val urls: String, val user: String, val pass: String, val ttl: Long) : ServerFrame()
    }

    fun encodeClientFrame(f: ClientFrame): ByteArray {
        val sb = StringBuilder(128)
        when (f) {
            is ClientFrame.Auth -> {
                sb.append("{\"t\":\"auth\",\"ik\":").append(FlatJson.writeString(b64u(f.ik)))
                sb.append(",\"uuid\":").append(FlatJson.writeString(f.uuid))
                sb.append(",\"sig\":").append(FlatJson.writeString(b64u(f.sig)))
                if (f.pqk != null && f.pqsig != null) {
                    sb.append(",\"pqk\":").append(FlatJson.writeString(b64u(f.pqk)))
                    sb.append(",\"pqsig\":").append(FlatJson.writeString(b64u(f.pqsig)))
                }
                if (f.cv != null) sb.append(",\"cv\":").append(f.cv)
                if (f.sc != null) sb.append(",\"sc\":").append(FlatJson.writeString(b64u(f.sc)))
                sb.append('}')
            }
            is ClientFrame.Listen -> sb.append("{\"t\":\"listen\"}")
            is ClientFrame.PutBundle -> {
                sb.append("{\"t\":\"put_bundle\",\"bundle\":").append(FlatJson.writeString(b64u(f.bundle))).append('}')
            }
            is ClientFrame.GetBundle -> {
                sb.append("{\"t\":\"get_bundle\",\"inbox\":").append(FlatJson.writeString(b64u(f.inbox))).append('}')
            }
            is ClientFrame.Send -> {
                sb.append("{\"t\":\"send\",\"to\":").append(FlatJson.writeString(b64u(f.to)))
                sb.append(",\"mid\":").append(FlatJson.writeString(b64u(f.mid)))
                sb.append(",\"body\":").append(FlatJson.writeString(b64u(f.body))).append('}')
            }
            is ClientFrame.Ack -> {
                sb.append("{\"t\":\"ack\",\"mid\":").append(FlatJson.writeString(b64u(f.mid))).append('}')
            }
            is ClientFrame.Cert -> sb.append("{\"t\":\"cert\"}")
            is ClientFrame.Turn -> sb.append("{\"t\":\"turn\"}")
        }
        return sb.toString().toByteArray(Charsets.UTF_8)
    }

    fun encodeServerFrame(f: ServerFrame): ByteArray {
        val sb = StringBuilder(128)
        when (f) {
            is ServerFrame.Challenge -> {
                sb.append("{\"t\":\"challenge\",\"nonce\":").append(FlatJson.writeString(b64u(f.nonce))).append('}')
            }
            is ServerFrame.Ok -> sb.append("{\"t\":\"ok\",\"for\":").append(FlatJson.writeString(f.forFrame)).append('}')
            is ServerFrame.Error -> sb.append("{\"t\":\"error\",\"reason\":").append(FlatJson.writeString(f.reason)).append('}')
            is ServerFrame.Bundle -> {
                sb.append("{\"t\":\"bundle\",\"inbox\":").append(FlatJson.writeString(b64u(f.inbox)))
                sb.append(",\"bundle\":").append(FlatJson.writeString(b64u(f.bundle))).append('}')
            }
            is ServerFrame.Deliver -> {
                sb.append("{\"t\":\"deliver\",\"mid\":").append(FlatJson.writeString(b64u(f.mid)))
                sb.append(",\"body\":").append(FlatJson.writeString(b64u(f.body)))
                sb.append(",\"age_min\":").append(f.ageMin).append('}')
            }
            is ServerFrame.Cert -> sb.append("{\"t\":\"cert\",\"cert\":").append(FlatJson.writeString(b64u(f.cert))).append('}')
            is ServerFrame.Turn -> sb.append("{\"t\":\"turn\",\"urls\":").append(FlatJson.writeString(f.urls))
                .append(",\"user\":").append(FlatJson.writeString(f.user))
                .append(",\"pass\":").append(FlatJson.writeString(f.pass))
                .append(",\"ttl\":").append(f.ttl).append('}')
        }
        return sb.toString().toByteArray(Charsets.UTF_8)
    }

    /** Returns null for anything that is not a well-formed, known client frame. */
    fun parseClientFrame(text: String): ClientFrame? {
        if (text.length > MAX_FRAME_CHARS) return null
        val o = FlatJson.parseObject(text) ?: return null
        val t = (o["t"] as? FlatJson.Value.Str)?.value ?: return null

        fun strField(key: String): String? = (o[key] as? FlatJson.Value.Str)?.value
        return when (t) {
            "auth" -> {
                val cv: Long? = if (o.containsKey("cv")) {
                    val v = (o["cv"] as? FlatJson.Value.Num)?.value ?: return null
                    if (v < 0 || v > 1_000_000_000L) return null
                    v
                } else null
                val sc: ByteArray? = if (o.containsKey("sc")) {
                    val b = fromB64u(strField("sc")) ?: return null
                    if (b.isEmpty() || b.size > 2048) return null
                    b
                } else null
                val n = o.size - (if (cv != null) 1 else 0) - (if (sc != null) 1 else 0)
                if (n != 4 && n != 6) return null
                val ik = fromB64u(strField("ik"), 33) ?: return null
                val sig = fromB64u(strField("sig"), 64) ?: return null
                val uuid = strField("uuid") ?: return null
                if (!isValidUuid(uuid)) return null
                if (n == 4) return ClientFrame.Auth(ik, uuid, sig, cv = cv, sc = sc)
                val pqk = fromB64u(strField("pqk"), ML_DSA_65_PUB_LEN) ?: return null
                val pqsig = fromB64u(strField("pqsig"), ML_DSA_65_SIG_LEN) ?: return null
                ClientFrame.Auth(ik, uuid, sig, pqk, pqsig, cv, sc)
            }
            "listen" -> if (o.size == 1) ClientFrame.Listen else null
            "put_bundle" -> {
                if (o.size != 2) return null
                val bundle = fromB64u(strField("bundle")) ?: return null
                if (bundle.isEmpty() || bundle.size > MAX_BUNDLE_BYTES) return null
                ClientFrame.PutBundle(bundle)
            }
            "get_bundle" -> {
                if (o.size != 2) return null
                fromB64u(strField("inbox"), 32)?.let { ClientFrame.GetBundle(it) }
            }
            "send" -> {
                if (o.size != 4) return null
                val to = fromB64u(strField("to"), 32) ?: return null
                val mid = fromB64u(strField("mid"), 16) ?: return null
                val body = fromB64u(strField("body")) ?: return null
                if (body.isEmpty() || body.size > MAX_BODY_BYTES) return null
                ClientFrame.Send(to, mid, body)
            }
            "ack" -> {
                if (o.size != 2) return null
                fromB64u(strField("mid"), 16)?.let { ClientFrame.Ack(it) }
            }
            "cert" -> if (o.size == 1) ClientFrame.Cert else null
            "turn" -> if (o.size == 1) ClientFrame.Turn else null
            else -> null
        }
    }

    fun parseServerFrame(text: String): ServerFrame? {
        if (text.length > MAX_FRAME_CHARS) return null
        val o = FlatJson.parseObject(text) ?: return null
        val t = (o["t"] as? FlatJson.Value.Str)?.value ?: return null

        fun strField(key: String): String? = (o[key] as? FlatJson.Value.Str)?.value
        return when (t) {
            "challenge" -> fromB64u(strField("nonce"), AUTH_CHALLENGE_BYTES)?.let { ServerFrame.Challenge(it) }
            "ok" -> strField("for")?.let { ServerFrame.Ok(it) }
            "error" -> strField("reason")?.let { ServerFrame.Error(it) }
            "bundle" -> {
                val inbox = fromB64u(strField("inbox"), 32) ?: return null
                val bundle = fromB64u(strField("bundle")) ?: return null
                ServerFrame.Bundle(inbox, bundle)
            }
            "deliver" -> {
                val mid = fromB64u(strField("mid"), 16) ?: return null
                val body = fromB64u(strField("body")) ?: return null
                val ageMin = (o["age_min"] as? FlatJson.Value.Num)?.value ?: return null
                ServerFrame.Deliver(mid, body, ageMin)
            }
            "cert" -> fromB64u(strField("cert"))?.let { ServerFrame.Cert(it) }
            "turn" -> {
                val urls = strField("urls") ?: return null
                val user = strField("user") ?: return null
                val pass = strField("pass") ?: return null
                val ttl = (o["ttl"] as? FlatJson.Value.Num)?.value ?: return null
                if (urls.isBlank() || ttl <= 0) return null
                ServerFrame.Turn(urls, user, pass, ttl)
            }
            else -> null
        }
    }
}
