package com.fcyber.chat.core.wire

import com.fcyber.chat.core.wire.Primitives.b64u
import com.fcyber.chat.core.wire.Primitives.fromB64u

/**
 * Relay protocol v1 frames (docs/WIRE_SPEC.md W12), as implemented by relay/relay.py. One JSON
 * object per WebSocket text frame, field `t` names the frame. KNOWN LIMITATION frozen in v1 (not
 * fixed here): the inbox secret travels inside `listen`/`put_bundle` frames as a bearer secret,
 * visible to a TLS-terminating proxy. This is for the test client only; production protocol v2
 * (PRODUCTION_PLAN.md B.3) replaces it with challenge-signature auth and is NOT implemented in
 * this module.
 */
object RelayWire {
    const val MAX_FRAME_CHARS = 65_536
    const val MAX_BODY_BYTES = 49_152
    const val MAX_BUNDLE_BYTES = 32_768

    sealed class ClientFrame {
        data class Listen(val secret: ByteArray) : ClientFrame()
        data class PutBundle(val secret: ByteArray, val bundle: ByteArray) : ClientFrame()
        data class GetBundle(val inbox: ByteArray) : ClientFrame()
        data class Send(val to: ByteArray, val mid: ByteArray, val body: ByteArray) : ClientFrame()
        data class Ack(val mid: ByteArray) : ClientFrame()
    }

    sealed class ServerFrame {
        data class Ok(val forFrame: String) : ServerFrame()
        data class Error(val reason: String) : ServerFrame()
        data class Bundle(val inbox: ByteArray, val bundle: ByteArray) : ServerFrame()
        data class Deliver(val mid: ByteArray, val body: ByteArray, val ageMin: Long) : ServerFrame()
    }

    fun encodeClientFrame(f: ClientFrame): ByteArray {
        val sb = StringBuilder(128)
        when (f) {
            is ClientFrame.Listen -> {
                sb.append("{\"t\":\"listen\",\"secret\":").append(FlatJson.writeString(b64u(f.secret))).append('}')
            }
            is ClientFrame.PutBundle -> {
                sb.append("{\"t\":\"put_bundle\",\"secret\":").append(FlatJson.writeString(b64u(f.secret)))
                sb.append(",\"bundle\":").append(FlatJson.writeString(b64u(f.bundle))).append('}')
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
        }
        return sb.toString().toByteArray(Charsets.UTF_8)
    }

    fun encodeServerFrame(f: ServerFrame): ByteArray {
        val sb = StringBuilder(128)
        when (f) {
            is ServerFrame.Ok -> {
                sb.append("{\"t\":\"ok\",\"for\":").append(FlatJson.writeString(f.forFrame)).append('}')
            }
            is ServerFrame.Error -> {
                sb.append("{\"t\":\"error\",\"reason\":").append(FlatJson.writeString(f.reason)).append('}')
            }
            is ServerFrame.Bundle -> {
                sb.append("{\"t\":\"bundle\",\"inbox\":").append(FlatJson.writeString(b64u(f.inbox)))
                sb.append(",\"bundle\":").append(FlatJson.writeString(b64u(f.bundle))).append('}')
            }
            is ServerFrame.Deliver -> {
                sb.append("{\"t\":\"deliver\",\"mid\":").append(FlatJson.writeString(b64u(f.mid)))
                sb.append(",\"body\":").append(FlatJson.writeString(b64u(f.body)))
                sb.append(",\"age_min\":").append(f.ageMin).append('}')
            }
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
            "listen" -> fromB64u(strField("secret"), 32)?.let { ClientFrame.Listen(it) }
            "put_bundle" -> {
                val secret = fromB64u(strField("secret"), 32) ?: return null
                val bundle = fromB64u(strField("bundle")) ?: return null
                if (bundle.isEmpty() || bundle.size > MAX_BUNDLE_BYTES) return null
                ClientFrame.PutBundle(secret, bundle)
            }
            "get_bundle" -> fromB64u(strField("inbox"), 32)?.let { ClientFrame.GetBundle(it) }
            "send" -> {
                val to = fromB64u(strField("to"), 32) ?: return null
                val mid = fromB64u(strField("mid"), 16) ?: return null
                val body = fromB64u(strField("body")) ?: return null
                if (body.isEmpty() || body.size > MAX_BODY_BYTES) return null
                ClientFrame.Send(to, mid, body)
            }
            "ack" -> fromB64u(strField("mid"), 16)?.let { ClientFrame.Ack(it) }
            else -> null
        }
    }

    fun parseServerFrame(text: String): ServerFrame? {
        if (text.length > MAX_FRAME_CHARS) return null
        val o = FlatJson.parseObject(text) ?: return null
        val t = (o["t"] as? FlatJson.Value.Str)?.value ?: return null

        fun strField(key: String): String? = (o[key] as? FlatJson.Value.Str)?.value
        return when (t) {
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
            else -> null
        }
    }
}
