package com.fcyber.chat.app

/**
 * Whether this phone WRAPS outgoing messages in the post-quantum envelope (receiving always works).
 * Turned on only by the signed update manifest: `min_version >= [MIN_VERSION]` means every phone
 * has been forced onto an app that can open envelopes, so wrapping cannot make a message unreadable.
 * Set by [UpdateCheck.fetch] after the manifest signature verified; off until then (and on any failure).
 */
object PqEnvelopeGate {
    const val MIN_VERSION = 90
    @Volatile var enabled: Boolean = false

    /**
     * Strict mode (signed manifest `"pq_enforce": true`, flipped only once EVERY phone runs v90+): a
     * message from a contact whose post-quantum key we hold MUST arrive in a verified envelope (a plain
     * sealed blob is dropped), and sending NEVER falls back to a plain blob (it fails and is retried
     * instead). Off by default: turning it on early would drop messages from phones that cannot wrap yet.
     */
    @Volatile var enforce: Boolean = false
}
