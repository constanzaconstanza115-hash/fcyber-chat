package com.fcyber.chat.app

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import java.security.MessageDigest

/**
 * One-tap (and, when Android allows, no-tap) self-update.
 *
 * Owner 2026-12-02: updates should install by themselves. Android 12+ lets an app update ITSELF
 * without asking (`USER_ACTION_NOT_REQUIRED`) once it is the "installer of record" -- i.e. from the
 * second update on: the very first install came from the browser/file manager, so that one update
 * still shows Android's confirmation. Whenever Android does want a confirmation, the confirm screen
 * is handed to the visible Activity ([pendingConfirm]).
 *
 * Safety: Android only accepts an update signed with the SAME key as the installed app, so a
 * tampered download can never install; on top of that the APK's SHA-256 must match the one
 * published in version.json (when present), so a corrupted or swapped file is refused before
 * Android even sees it.
 */
object UpdateInstaller {
    private val _pendingConfirm = MutableStateFlow<Intent?>(null)
    /** A confirmation screen Android wants shown (first update, or Android declined to skip it). */
    val pendingConfirm: StateFlow<Intent?> = _pendingConfirm

    fun confirmShown() { _pendingConfirm.value = null }

    /** Downloads, checks and installs. Returns false on any failure (network, hash, installer) -- never throws. */
    fun downloadAndInstall(context: Context, url: String, sha256: String? = null): Boolean {
        // Audit 2026-12-26 (2nd round): never install an APK whose hash the signed manifest did not
        // vouch for (a manifest missing the field used to mean "install unchecked").
        if (sha256 == null || !sha256.matches(Regex("[0-9a-fA-F]{64}"))) return false
        val file = File(context.cacheDir, "fcyber-chat-update.apk")
        try {
            // Privacy audit 2026-12-16: the APK is downloaded only over embedded Tor, never direct.
            if (!TorHttp.download(url, file)) { file.delete(); return false }
            val d = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buf = ByteArray(64 * 1024)
                while (true) { val n = input.read(buf); if (n < 0) break; d.update(buf, 0, n) }
            }
            val got = d.digest().joinToString("") { "%02x".format(it) }
            if (!got.equals(sha256, ignoreCase = true)) { file.delete(); return false }
        } catch (_: Exception) {
            file.delete()
            return false
        }

        return try {
            val installer = context.packageManager.packageInstaller
            val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
                setAppPackageName(context.packageName)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
                }
            }
            val id = installer.createSession(params)
            installer.openSession(id).use { session ->
                session.openWrite("base.apk", 0, file.length()).use { out ->
                    file.inputStream().use { it.copyTo(out) }
                    session.fsync(out)
                }
                val intent = Intent(context, UpdateResultReceiver::class.java)
                val pi = PendingIntent.getBroadcast(
                    context, id, intent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE, // the installer fills in the result
                )
                session.commit(pi.intentSender)
            }
            true
        } catch (_: Exception) {
            false
        } finally {
            file.delete()
        }
    }

    internal fun onResult(intent: Intent) {
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val confirm = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                else intent.getParcelableExtra(Intent.EXTRA_INTENT)
                _pendingConfirm.value = confirm
            }
            else -> Unit // success: Android restarts the app on the new version; failure: next check retries
        }
    }
}

/** Receives the system installer's result for [UpdateInstaller]. Not exported. */
class UpdateResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) = UpdateInstaller.onResult(intent)
}
