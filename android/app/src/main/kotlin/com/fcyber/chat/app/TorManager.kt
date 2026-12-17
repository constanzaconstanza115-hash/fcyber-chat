package com.fcyber.chat.app

import android.content.Context
import android.util.Log
import io.github.androidpoet.tor.Tor
import io.github.androidpoet.tor.TorConfig
import io.github.androidpoet.tor.TorState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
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

    /** Privacy audit 2026-12-16: debug builds only. */
    private fun dlog(msg: String) { if (BuildConfig.DEBUG) Log.d(TAG, msg) }

    @Volatile
    private var tor: Tor? = null

    /** The running Tor instance once [start] has been called (may still be bootstrapping). */
    fun instance(): Tor? = tor

    /**
     * Suspends until Tor has finished bootstrapping (state Ready), so the relay connects over a live
     * Tor circuit on the FIRST try instead of failing and retrying while Tor is still coming up.
     * Returns immediately if Tor was never started (instance is null).
     */
    suspend fun awaitReady() {
        tor?.state?.first { it is TorState.Ready }
    }

    /** Idempotent: starts Tor once and bootstraps it in the background, logging progress. */
    @Synchronized
    fun start(context: Context) {
        if (tor != null) return
        // noBackupFilesDir so Android Auto Backup never copies Tor's keys/guard choice off the device.
        val dataDir = File(context.applicationContext.noBackupFilesDir, "tor").apply { mkdirs() }
        val t = Tor(TorConfig(dataDirectory = dataDir.absolutePath))
        tor = t

        scope.launch {
            launch { t.state.collect { s -> dlog( "estado Tor: $s") } }
            runCatching {
                dlog( "arrancando bootstrap de Tor...")
                t.bootstrap()
                dlog( "BOOTSTRAP OK -- Tor listo")
            }.onFailure { e -> dlog("bootstrap de Tor FALLO: ${e.javaClass.simpleName}") }
        }
    }
}
