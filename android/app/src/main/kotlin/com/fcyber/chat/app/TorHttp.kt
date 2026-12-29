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

    // Audit 20 (2026-12-28): the signed manifest vouches only for the APK's hash, checked AFTER the
    // download. Before, nothing capped the size: whoever controlled the distribution server (or its
    // hosting) could stream endless data and fill the phone's storage, or crash the app with a huge
    // version.json read into memory, every 2 hours. version.json and its .sig are a few KB; the APK
    // is about 30 MB.
    const val MAX_SMALL_BYTES = 64 * 1024
    const val MAX_DOWNLOAD_BYTES = 150L * 1024 * 1024

    /** Reads at most [max] bytes; null if the stream has more. */
    internal fun readCapped(input: java.io.InputStream, max: Int): ByteArray? = input.use {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(8 * 1024)
        while (true) {
            val n = it.read(buf); if (n < 0) break
            if (out.size() + n > max) return null
            out.write(buf, 0, n)
        }
        out.toByteArray()
    }

    /** Copies at most [max] bytes; false if the stream has more. */
    internal fun copyCapped(input: java.io.InputStream, out: java.io.OutputStream, max: Long): Boolean {
        val buf = ByteArray(64 * 1024)
        var total = 0L
        while (true) {
            val n = input.read(buf); if (n < 0) return true
            total += n
            if (total > max) return false
            out.write(buf, 0, n)
        }
    }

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
            val body = r.body
            if (!r.isSuccessful || body == null) null else readCapped(body.byteStream(), MAX_SMALL_BYTES)
        }
    } catch (_: Exception) {
        null
    }

    /** Streams a GET over Tor into [file]; false on any failure. Call off the main thread. */
    fun download(url: String, file: File, readTimeoutMs: Long = 120_000L): Boolean = try {
        client(readTimeoutMs)?.newCall(Request.Builder().url(url).get().build())?.execute()?.use { r ->
            val body = r.body
            if (!r.isSuccessful || body == null) false
            else body.byteStream().use { input -> file.outputStream().use { out -> copyCapped(input, out, MAX_DOWNLOAD_BYTES) } }
        } ?: false
    } catch (_: Exception) {
        false
    }
}
