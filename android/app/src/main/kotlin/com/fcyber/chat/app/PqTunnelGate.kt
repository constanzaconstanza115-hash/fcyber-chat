package com.fcyber.chat.app

/**
 * Whether the app tries the relay's post-quantum transport (TLS 1.3 + X25519MLKEM768 inside Tor, see
 * core/net PqTls) before the plain onion port. Turned on only by the signed update manifest
 * (`"pq_tunnel": true`, set by [UpdateCheck.fetch] after the signature verified), so it is switched
 * on only once the Dell relay really publishes that port. If the port is unreachable the client falls
 * back to the plain port by itself and retries every 10 minutes, so even a wrong flag cannot cut it off.
 */
object PqTunnelGate {
    @Volatile var enabled: Boolean = false

    private const val PREFS = "pq_flags"
    @Volatile private var appCtx: android.content.Context? = null

    /**
     * Restores the flags of the LAST manifest whose signature verified, so the very first relay connection
     * after the app starts already uses them (the manifest is only fetched after the connection is opened).
     * Only [persist] writes them, and it is called only after a verified manifest.
     */
    fun load(ctx: android.content.Context) {
        appCtx = ctx.applicationContext
        val p = ctx.applicationContext.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE)
        enabled = p.getBoolean("tunnel", false)
        PqEnvelopeGate.enabled = p.getBoolean("envelope", false)
        PqEnvelopeGate.enforce = p.getBoolean("enforce", false)
    }

    fun persist() {
        val c = appCtx ?: return
        c.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE).edit()
            .putBoolean("tunnel", enabled).putBoolean("envelope", PqEnvelopeGate.enabled)
            .putBoolean("enforce", PqEnvelopeGate.enforce).apply()
    }
}

/** The relay's PQ endpoint: a second virtual port on the same onion service, and the SHA-256 of its certificate's public key (SPKI). */
const val PQ_RELAY_URL = "wss://uqxakr4ffpoftk6xoxh5j4utc77zwh4jvnesy2yk3qultnuopzhpcyqd.onion:8443"
const val PQ_RELAY_PIN_HEX = "d03ae63d6dfa25824ffe27ee65a0675a7b9b0ac288b0858a35cecfb87a95be6a"
