package com.fcyber.chat.core.wire

/**
 * A strict, minimal JSON parser for FLAT objects only (no nesting): every wire structure in this
 * protocol (bundle, QR payload, key request/answer, inner meta) is exactly `{string: scalar}`.
 * `:core:wire` is a pure Kotlin/JVM module (PRODUCTION_PLAN.md B.1) with no JSON library dependency
 * -- `org.json` is Android-platform-only and not available in a plain JVM unit test, and a general
 * recursive-descent library is unnecessary complexity for a format this narrow.
 *
 * Deliberately strict: a duplicate key is accepted syntactically (last value wins, matching
 * JSON.parse in the Node reference) but the raw text retains the duplicate, so the bundle parser's
 * reserialize-and-byte-compare check (W4) still rejects it, exactly like the TS implementation.
 */
object FlatJson {

    sealed class Value {
        data class Str(val value: String) : Value()
        /** `raw` keeps the exact token text so the bundle parser can reject "1.0", "1e3", "+1", etc. */
        data class Num(val raw: String, val value: Long) : Value()
        data class Bool(val value: Boolean) : Value()
        object Null : Value()
    }

    /** Returns null (never throws) on anything that is not a well-formed flat JSON object. */
    fun parseObject(text: String): LinkedHashMap<String, Value>? {
        val p = Parser(text)
        return try {
            p.skipWs()
            if (!p.consume('{')) return null
            val out = LinkedHashMap<String, Value>()
            p.skipWs()
            if (p.peek() == '}') {
                p.pos++
            } else {
                while (true) {
                    p.skipWs()
                    val key = p.parseString() ?: return null
                    p.skipWs()
                    if (!p.consume(':')) return null
                    p.skipWs()
                    val value = p.parseValue() ?: return null
                    out[key] = value // last value wins on duplicate key, same as JSON.parse
                    p.skipWs()
                    when {
                        p.consume(',') -> continue
                        p.consume('}') -> break
                        else -> return null
                    }
                }
            }
            p.skipWs()
            if (!p.atEnd()) return null
            out
        } catch (_: Exception) {
            null
        }
    }

    fun writeString(s: String): String {
        val sb = StringBuilder(s.length + 2)
        sb.append('"')
        for (c in s) {
            when (c) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> if (c.code < 0x20) sb.append("\\u%04x".format(c.code)) else sb.append(c)
            }
        }
        sb.append('"')
        return sb.toString()
    }

    private class Parser(private val s: String) {
        var pos = 0

        fun atEnd() = pos >= s.length
        fun peek(): Char? = if (pos < s.length) s[pos] else null
        fun consume(c: Char): Boolean {
            if (peek() == c) { pos++; return true }
            return false
        }

        fun skipWs() {
            while (pos < s.length && (s[pos] == ' ' || s[pos] == '\t' || s[pos] == '\n' || s[pos] == '\r')) pos++
        }

        fun parseValue(): Value? {
            return when (peek()) {
                '"' -> parseString()?.let { Value.Str(it) }
                't' -> if (s.startsWith("true", pos)) { pos += 4; Value.Bool(true) } else null
                'f' -> if (s.startsWith("false", pos)) { pos += 5; Value.Bool(false) } else null
                'n' -> if (s.startsWith("null", pos)) { pos += 4; Value.Null } else null
                else -> parseNumber()
            }
        }

        fun parseString(): String? {
            if (!consume('"')) return null
            val sb = StringBuilder()
            while (true) {
                if (pos >= s.length) return null
                val c = s[pos++]
                when {
                    c == '"' -> return sb.toString()
                    c == '\\' -> {
                        if (pos >= s.length) return null
                        when (val esc = s[pos++]) {
                            '"' -> sb.append('"')
                            '\\' -> sb.append('\\')
                            '/' -> sb.append('/')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'u' -> {
                                if (pos + 4 > s.length) return null
                                val hex = s.substring(pos, pos + 4)
                                val code = hex.toIntOrNull(16) ?: return null
                                sb.append(code.toChar())
                                pos += 4
                            }
                            else -> return null
                        }
                    }
                    c.code < 0x20 -> return null // raw control character in a string: reject
                    else -> sb.append(c)
                }
            }
        }

        /** Only integer tokens are accepted (this protocol never puts a fraction on the wire); the
         * raw token is kept so the bundle parser can tell "1" from "1.0" or "01" (spec issue 7). */
        fun parseNumber(): Value.Num? {
            val start = pos
            if (peek() == '-') pos++
            if (pos >= s.length || !s[pos].isDigit()) return null
            if (s[pos] == '0' && pos + 1 < s.length && s[pos + 1].isDigit()) return null // leading zero: non-canonical
            while (pos < s.length && s[pos].isDigit()) pos++
            // A fraction or exponent makes this a non-canonical integer token for our purposes: the
            // bundle's reserialize check will reject it; other callers reject on toLongOrNull() too.
            if (pos < s.length && (s[pos] == '.' || s[pos] == 'e' || s[pos] == 'E')) {
                while (pos < s.length && (s[pos].isDigit() || s[pos] in ".eE+-")) pos++
            }
            val raw = s.substring(start, pos)
            val value = raw.toLongOrNull() ?: return Value.Num(raw, Long.MIN_VALUE) // non-integer token: value is a sentinel, raw is what matters
            return Value.Num(raw, value)
        }
    }
}
