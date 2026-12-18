package com.fcyber.chat.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat

/**
 * 2026-12-17: after a phone restart or an app update (including our own auto-update) Android
 * does not bring the service back, so calls and messages did not arrive until the user opened
 * the app by hand -- found when a freshly updated phone never rang. Both broadcasts are on
 * Android's list of allowed background foreground-service starts, and the service starts as
 * remoteMessaging (not restricted from BOOT_COMPLETED). A just-installed app that was never
 * opened gets neither broadcast (Android keeps it in the stopped state), so this never starts
 * the service before the user has set the app up.
 */
class StartOnBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED -> try {
                ContextCompat.startForegroundService(context, Intent(context, ChatForegroundService::class.java))
            } catch (_: Exception) {
                // Refused by the system (e.g. a vendor restriction): the app starts it on next open.
            }
        }
    }
}
