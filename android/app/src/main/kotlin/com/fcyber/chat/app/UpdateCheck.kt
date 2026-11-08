package com.fcyber.chat.app

import java.net.HttpURLConnection
import java.net.URL

/** Static JSON file next to the distributed APK (`chat-distrib`, A8), hand-updated on every release this app isn't on Play Store yet. */
const val VERSION_CHECK_URL = "https://chat-distrib-production.up.railway.app/version.json"

data class UpdateInfo(val versionCode: Int, val versionName: String, val url: String)

/**
 * No JSON library pulled in for one tiny fixed-shape file -- a plain regex extraction of the
 * three fields this app controls on both ends (it writes `version.json` at release time too).
 * Never throws: any shape mismatch or network failure is treated as "no update info available".
 */
object UpdateCheck {
    private val versionCodeRe = Regex("\"versionCode\"\\s*:\\s*(\\d+)")
    private val versionNameRe = Regex("\"versionName\"\\s*:\\s*\"([^\"]*)\"")
    private val urlRe = Regex("\"url\"\\s*:\\s*\"([^\"]*)\"")

    fun fetch(): UpdateInfo? {
        return try {
            val conn = (URL(VERSION_CHECK_URL).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 8_000
                readTimeout = 8_000
            }
            val text = conn.inputStream.bufferedReader().use { it.readText() }
            val versionCode = versionCodeRe.find(text)?.groupValues?.get(1)?.toIntOrNull() ?: return null
            val versionName = versionNameRe.find(text)?.groupValues?.get(1) ?: return null
            val url = urlRe.find(text)?.groupValues?.get(1) ?: return null
            if (!url.startsWith("https://")) return null
            UpdateInfo(versionCode, versionName, url)
        } catch (_: Exception) {
            null
        }
    }
}
