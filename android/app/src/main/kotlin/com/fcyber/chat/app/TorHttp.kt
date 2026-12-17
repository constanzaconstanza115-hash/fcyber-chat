package com.fcyber.chat.app

import io.github.androidpoet.tor.okhttp.tor
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Privacy audit 2026-12-16: the update check (version.json + signature) and the APK download used to
 * go DIRECTLY to the distribution server, so every phone revealed its real IP, rough location and
 * "uses FCyber Chat" every 2 hours, undoing what Tor hides for messages. Everything here goes ONLY
 * through the embedded Tor client and never falls back to a direct connection: if Tor is not ready,
 * the call fails and the caller simply tries again later.
 */
internal object TorHttp {
    private const val READY_WAIT_MS = 90_000L

    private fun client(readTimeoutMs: Long): OkHttpClient? {
        val t = TorManager.instance() ?: return null
        val ready = runBlocking { withTimeoutOrNull(READY_WAIT_MS) { TorManager.awaitReady(); true } } ?: false
        if (!ready) return null
        return OkHttpClient.Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(readTimeoutMs, TimeUnit.MILLISECONDS)
            .tor(t)
            .build()
    }

    /** GET over Tor; the body, or null on any failure. Call off the main thread. */
    fun getBytes(url: String, readTimeoutMs: Long = 30_000L): ByteArray? = try {
        client(readTimeoutMs)?.newCall(Request.Builder().url(url).get().build())?.execute()?.use { r ->
            if (r.isSuccessful) r.body?.bytes() else null
        }
    } catch (_: Exception) {
        null
    }

    /** Streams a GET over Tor into [file]; false on any failure. Call off the main thread. */
    fun download(url: String, file: File, readTimeoutMs: Long = 120_000L): Boolean = try {
        client(readTimeoutMs)?.newCall(Request.Builder().url(url).get().build())?.execute()?.use { r ->
            val body = r.body
            if (!r.isSuccessful || body == null) false
            else { body.byteStream().use { input -> file.outputStream().use { out -> input.copyTo(out) } }; true }
        } ?: false
    } catch (_: Exception) {
        false
    }
}
