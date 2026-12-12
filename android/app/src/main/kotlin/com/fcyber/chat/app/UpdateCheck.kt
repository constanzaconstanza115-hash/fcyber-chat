package com.fcyber.chat.app

import com.fcyber.chat.core.crypto.ManifestVerify
import java.net.HttpURLConnection
import java.net.URL

/** Static JSON file next to the distributed APK (`chat-distrib`, A8), hand-updated on every release this app isn't on Play Store yet. */
const val VERSION_CHECK_URL = "https://chat-distrib-production.up.railway.app/version.json"

/**
 * [minVersion] (owner 2026-12-02): versions below it must update before the app works again.
 * [sha256] = the expected hash of the APK at [url]; the installer refuses a download that differs.
 */
data class UpdateInfo(val versionCode: Int, val versionName: String, val url: String, val minVersion: Int = 0, val sha256: String? = null)

/**
 * No JSON library pulled in for one tiny fixed-shape file -- a plain regex extraction of the
 * three fields this app controls on both ends (it writes `version.json` at release time too).
 * Never throws: any shape mismatch or network failure is treated as "no update info available".
 */
object UpdateCheck {
    private val versionCodeRe = Regex("\"versionCode\"\\s*:\\s*(\\d+)")
    private val versionNameRe = Regex("\"versionName\"\\s*:\\s*\"([^\"]*)\"")
    private val urlRe = Regex("\"url\"\\s*:\\s*\"([^\"]*)\"")
    // Owner 2026-12-01: the 32-bit (armeabi-v7a) build. Older apps' regex only matches "url" exactly.
    private val urlV7aRe = Regex("\"url_v7a\"\\s*:\\s*\"([^\"]*)\"")
    private val minVersionRe = Regex("\"min_version\"\\s*:\\s*(\\d+)")
    private val sha256Re = Regex("\"sha256\"\\s*:\\s*\"([0-9a-f]{64})\"")
    private val sha256V7aRe = Regex("\"sha256_v7a\"\\s*:\\s*\"([0-9a-f]{64})\"")

    /** True on a phone that can only run 32-bit ARM code. */
    private fun is32BitOnly(): Boolean {
        val abis = android.os.Build.SUPPORTED_ABIS.toList()
        return "arm64-v8a" !in abis && "armeabi-v7a" in abis
    }

    fun fetch(): UpdateInfo? {
        return try {
            val conn = (URL(VERSION_CHECK_URL).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 8_000
                readTimeout = 8_000
            }
            val bytes = conn.inputStream.use { it.readBytes() }
            // Owner 2026-12-11: the manifest must carry a valid HYBRID signature (Ed25519 + ML-DSA-65)
            // from the pinned release key; otherwise it is ignored (fail closed), so neither a hijacked
            // server/TLS nor a future quantum attacker can announce a fake update.
            val sigConn = (URL("$VERSION_CHECK_URL.sig").openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"; connectTimeout = 8_000; readTimeout = 8_000
            }
            val sig = sigConn.inputStream.bufferedReader().use { it.readText() }
            if (!ManifestVerify.verify(bytes, sig, ManifestKeys.ED25519, ManifestKeys.MLDSA65)) return null
            val text = String(bytes, Charsets.UTF_8)
            val versionCode = versionCodeRe.find(text)?.groupValues?.get(1)?.toIntOrNull() ?: return null
            val versionName = versionNameRe.find(text)?.groupValues?.get(1) ?: return null
            val v7a = is32BitOnly() && urlV7aRe.containsMatchIn(text)
            val url = (if (v7a) urlV7aRe.find(text)?.groupValues?.get(1) else null)
                ?: urlRe.find(text)?.groupValues?.get(1) ?: return null
            if (!url.startsWith("https://")) return null
            val minVersion = minVersionRe.find(text)?.groupValues?.get(1)?.toIntOrNull() ?: 0
            val sha = (if (v7a) sha256V7aRe else sha256Re).find(text)?.groupValues?.get(1)
            PqEnvelopeGate.enabled = minVersion >= PqEnvelopeGate.MIN_VERSION
            PqEnvelopeGate.enforce = Regex("\"pq_enforce\"\\s*:\\s*true").containsMatchIn(text)
            PqTunnelGate.enabled = Regex("\"pq_tunnel\"\\s*:\\s*true").containsMatchIn(text)
            PqTunnelGate.persist()
            UpdateInfo(versionCode, versionName, url, minVersion, sha)
        } catch (_: Exception) {
            null
        }
    }
}
