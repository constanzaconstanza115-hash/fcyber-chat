package com.fcyber.chat.core.wire

import java.security.MessageDigest
import java.util.Base64

/**
 * Wire v2 primitives (docs/WIRE_SPEC.md W1). Ported byte-for-byte from
 * packages/protocol/src/bundle.ts (b64u/fromB64u) and hybrid.ts (u32/u64/lp/str).
 */
object Primitives {

    private val B64U_ENCODER: Base64.Encoder = Base64.getUrlEncoder().withoutPadding()
    private val B64U_DECODER: Base64.Decoder = Base64.getUrlDecoder()
    private val B64U_CHARSET = Regex("^[A-Za-z0-9_-]*$")

    fun b64u(b: ByteArray): String = B64U_ENCODER.encodeToString(b)

    /**
     * Canonical-only decode: re-encodes the result and rejects the input if it differs (this
     * rejects padding, the wrong alphabet, non-zero trailing bits, whitespace). Returns null,
     * never throws, on anything malformed -- callers never see an exception from bad input.
     */
    fun fromB64u(s: String?, len: Int? = null): ByteArray? {
        if (s == null || !B64U_CHARSET.matches(s)) return null
        val b = try {
            B64U_DECODER.decode(s)
        } catch (_: IllegalArgumentException) {
            return null
        }
        if (b64u(b) != s) return null
        if (len != null && b.size != len) return null
        return b
    }

    /** Unsigned big-endian u32. Throws (never wraps) if the value does not fit -- spec issue 7. */
    fun u32(n: Long): ByteArray {
        require(n in 0..0xFFFFFFFFL) { "u32 out of range: $n" }
        return byteArrayOf(
            (n ushr 24).toByte(), (n ushr 16).toByte(), (n ushr 8).toByte(), n.toByte(),
        )
    }

    /** Unsigned big-endian u64. Every u64 in this protocol carries a value <= 2^53 - 1. */
    fun u64(n: Long): ByteArray {
        require(n >= 0) { "u64 out of range: $n" }
        return byteArrayOf(
            (n ushr 56).toByte(), (n ushr 48).toByte(), (n ushr 40).toByte(), (n ushr 32).toByte(),
            (n ushr 24).toByte(), (n ushr 16).toByte(), (n ushr 8).toByte(), n.toByte(),
        )
    }

    /** `lp(x) = u32(len(x)) || x` */
    fun lp(x: ByteArray): ByteArray = u32(x.size.toLong()) + x

    /** `str(s) = lp(utf8(s))` -- UTF-8, no normalisation, no terminator. */
    fun str(s: String): ByteArray = lp(s.toByteArray(Charsets.UTF_8))

    fun sha256(vararg parts: ByteArray): ByteArray {
        val d = MessageDigest.getInstance("SHA-256")
        for (p in parts) d.update(p)
        return d.digest()
    }

    private val UUID_RE = Regex("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$")

    /** W1 uuid: lower-case canonical text only; upper case is rejected. */
    fun isValidUuid(s: String): Boolean = UUID_RE.matches(s)

    /**
     * W1 alias: 1 to 32 UTF-16 code units (matches JS `.length` / Kotlin `String.length`), no
     * Unicode category C* characters (control, format, surrogate, private use, unassigned), no
     * U+2028 / U+2029, and trimming it must not change it.
     */
    /**
     * Owner-reported 2026-12-01: names were refused because the phone keyboard adds a space after
     * an auto-completed word ("Juan "). Every place that takes a typed alias cleans it first: no
     * leading/trailing spaces, runs of whitespace collapsed to one space.
     */
    fun normalizeAlias(s: String): String = s.trim().replace(Regex("\\s+"), " ")

    fun isValidAlias(s: String): Boolean {
        if (s.length !in 1..32) return false
        if (s.trim() != s) return false
        for (cp in s.codePoints()) {
            if (cp == 0x2028 || cp == 0x2029) return false
            val type = Character.getType(cp)
            when (type) {
                Character.CONTROL.toInt(), Character.FORMAT.toInt(), Character.SURROGATE.toInt(),
                Character.PRIVATE_USE.toInt(), Character.UNASSIGNED.toInt() -> return false
            }
        }
        return true
    }

    /**
     * Audit 2026-12-26 (6th round): an alias that arrives from someone ELSE (the intro record, a message
     * request) used to be shown after only collapsing whitespace -- so a sender could use invisible or
     * direction-reversing characters (U+200B, U+202E...) to look like another contact and dodge the
     * duplicate-name warning. Drops every code point [isValidAlias] rejects, then normalizes and caps it;
     * returns "" if nothing valid is left (the receiver then shows the uuid-based fallback and can rename).
     */
    /**
     * Audit 22 (2026-12-28): a group's name is chosen by its admin and was shown on every member's
     * phone exactly as signed: any length (up to the 16 KB record), line breaks, invisible and
     * direction-reversing characters -- enough to look like another group or a system notice.
     * Same character filter as [cleanForeignAlias], at most [MAX_GROUP_NAME] UTF-16 units; "" if
     * nothing is left (the caller shows a fallback).
     */
    const val MAX_GROUP_NAME = 48
    fun cleanGroupName(s: String): String {
        // Line breaks and tabs become spaces first (they are control characters and would otherwise glue words).
        var n = normalizeAlias(dropUnsafeCodePoints(s.replace(Regex("[\\s\u2028\u2029]+"), " ")))
        while (n.length > MAX_GROUP_NAME) n = n.dropLast(1).trimEnd()
        while (n.isNotEmpty() && Character.isHighSurrogate(n.last())) n = n.dropLast(1).trimEnd()
        return n
    }

    private fun dropUnsafeCodePoints(s: String): String {
        val sb = StringBuilder()
        for (cp in s.codePoints()) {
            if (cp == 0x2028 || cp == 0x2029) continue
            when (Character.getType(cp)) {
                Character.CONTROL.toInt(), Character.FORMAT.toInt(), Character.SURROGATE.toInt(),
                Character.PRIVATE_USE.toInt(), Character.UNASSIGNED.toInt() -> continue
            }
            sb.appendCodePoint(cp)
        }
        return sb.toString()
    }

    fun cleanForeignAlias(s: String): String {
        val sb = StringBuilder()
        for (cp in s.codePoints()) {
            if (cp == 0x2028 || cp == 0x2029) continue
            when (Character.getType(cp)) {
                Character.CONTROL.toInt(), Character.FORMAT.toInt(), Character.SURROGATE.toInt(),
                Character.PRIVATE_USE.toInt(), Character.UNASSIGNED.toInt() -> continue
            }
            sb.appendCodePoint(cp)
        }
        var n = normalizeAlias(sb.toString())
        while (n.length > 32) n = n.dropLast(1).trimEnd() // never cut a surrogate pair in half
        while (n.isNotEmpty() && Character.isHighSurrogate(n.last())) n = n.dropLast(1).trimEnd()
        return if (isValidAlias(n)) n else ""
    }

    /**
     * Audit 2026-12-27: a received reaction is shown next to the bubble as-is, so it must look like an
     * emoji, not text. "" (= remove my reaction) is fine. Refused: letters (a sender could put
     * "PAGA AQUI" there), control characters, direction overrides (U+202A-202E, U+2066-2069,
     * U+200E/200F, U+061C), line breaks and private or unassigned code points. Allowed: emoji with
     * joiners (U+200D), variation selectors, skin tones, flags and keycaps (1️⃣ has a digit).
     */
    fun isAcceptableReaction(s: String): Boolean {
        if (s.isEmpty()) return true
        for (cp in s.codePoints()) {
            if (Character.isLetter(cp) || Character.isWhitespace(cp)) return false
            if (cp == 0x2028 || cp == 0x2029 || cp == 0x200E || cp == 0x200F || cp == 0x061C) return false
            if (cp in 0x202A..0x202E || cp in 0x2066..0x2069) return false
            when (Character.getType(cp)) {
                Character.CONTROL.toInt(), Character.SURROGATE.toInt(),
                Character.PRIVATE_USE.toInt(), Character.UNASSIGNED.toInt() -> return false
            }
        }
        return true
    }

    /** `n` is a non-negative integer that fits in a JS safe integer (`n <= 2^53 - 1`). */
    fun isSafeNonNegative(n: Long): Boolean = n in 0..MAX_SAFE_INTEGER

    fun isU32Range(n: Long): Boolean = n in 0..0xFFFFFFFFL

    const val MAX_SAFE_INTEGER: Long = 9007199254740991L // 2^53 - 1
}
