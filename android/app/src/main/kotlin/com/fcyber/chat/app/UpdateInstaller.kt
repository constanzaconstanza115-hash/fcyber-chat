package com.fcyber.chat.app

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Owner decision (2026-11-09): "un boton en la app para actualizarse con solo precional" --
 * collapses the manual browser-download-folder-install chain to one tap in the app plus the one
 * tap Android's own install confirmation requires and cannot be skipped (no non-system app may
 * silently replace itself -- that confirmation is a deliberate OS security boundary, not
 * something missing here).
 */
object UpdateInstaller {
    /** Downloads [url] to the app's cache dir and hands it straight to the system installer. Returns false on any failure (network, disk, or no installer available) -- never throws. */
    fun downloadAndInstall(context: Context, url: String): Boolean {
        val file = File(context.cacheDir, "fcyber-chat-update.apk")
        try {
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 15_000
                readTimeout = 60_000
            }
            conn.inputStream.use { input ->
                file.outputStream().use { output -> input.copyTo(output) }
            }
        } catch (_: Exception) {
            return false
        }

        return try {
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            true
        } catch (_: Exception) {
            false
        }
    }
}
