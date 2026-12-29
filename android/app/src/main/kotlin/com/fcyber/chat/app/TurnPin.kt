package com.fcyber.chat.app

import java.security.MessageDigest

/**
 * Audit 15 (2026-12-28): the TURN server addresses for calls come from the relay. Phones reach the
 * relay only through Tor, so the relay never sees anyone's IP -- but a phone connects to the TURN
 * server DIRECTLY during a call. Before this, the app took whatever turn:/turns: URL the relay sent,
 * so whoever controlled the relay could name their own TURN server and collect the real IP of every
 * phone that made or answered a call. Now only our own TURN host is accepted (self-hosted, never a
 * third party).
 *
 * Pinned as the SHA-256 of the host string, so this public repository does not list the server's
 * address. Moving TURN to a new address needs an app update that adds its hash here FIRST:
 * `printf '%s' "<host>" | sha256sum`.
 */
val ALLOWED_TURN_HOST_SHA256: Set<String> = setOf(
    "10a35ebf2dd083bffdbb6507e17e0112e067f4475be437a04bfb2c895f819791",
)

internal fun sha256Hex(s: String): String =
    MessageDigest.getInstance("SHA-256").digest(s.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

/** True only for `turn:` / `turns:` URLs whose host hashes to one of [ALLOWED_TURN_HOST_SHA256]. */
fun turnUrlAllowed(url: String, allowedHostSha256: Set<String> = ALLOWED_TURN_HOST_SHA256): Boolean {
    val rest = when {
        url.startsWith("turns:") -> url.removePrefix("turns:")
        url.startsWith("turn:") -> url.removePrefix("turn:")
        else -> return false
    }
    // RFC 7065: turn:host[:port][?transport=udp|tcp]. No user-info, no brackets (IPv6 not used here).
    val host = rest.substringBefore('?').substringBefore(':')
    return host.isNotEmpty() && sha256Hex(host) in allowedHostSha256
}
