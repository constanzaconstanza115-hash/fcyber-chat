package com.fcyber.chat.app

import android.content.Context
import android.util.Log
import io.github.androidpoet.tor.Tor
import io.github.androidpoet.tor.TorConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.File

/**
 * Embedded Tor client (owner 2026-11-30). Lets the app reach the self-hosted relay's `.onion`
 * WITHOUT Orbot -- it bundles Tor (Arti) and runs it in-process. This is the privacy that the paid
 * tier sells: no IP / no metadata to any third party, and it also bypasses T-Mobile's inbound block
 * because an onion client only makes OUTBOUND connections.
 *
 * STAGE A (this version): just start Tor and log its bootstrap, to prove the native library loads
 * and Tor reaches the network on a real phone. Wiring RelayClient's WebSocket through it + pointing
 * at the `.onion` is the next stage.
 */
object TorManager {
    private const val TAG = "FCyberTor"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var tor: Tor? = null

    /** The running Tor instance once [start] has been called (may still be bootstrapping). */
    fun instance(): Tor? = tor

    /** Idempotent: starts Tor once and bootstraps it in the background, logging progress. */
    @Synchronized
    fun start(context: Context) {
        if (tor != null) return
        // noBackupFilesDir so Android Auto Backup never copies Tor's keys/guard choice off the device.
        val dataDir = File(context.applicationContext.noBackupFilesDir, "tor").apply { mkdirs() }
        val t = Tor(TorConfig(dataDirectory = dataDir.absolutePath))
        tor = t

        scope.launch {
            launch { t.state.collect { s -> Log.i(TAG, "estado Tor: $s") } }
            runCatching {
                Log.i(TAG, "arrancando bootstrap de Tor...")
                t.bootstrap()
                Log.i(TAG, "BOOTSTRAP OK -- Tor listo")
            }.onFailure { e -> Log.e(TAG, "bootstrap de Tor FALLO: ${e.message}", e) }
        }
    }
}
