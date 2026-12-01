package com.fcyber.chat.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationManagerCompat

/**
 * Handles the "Decline" action on the incoming-call notification (owner 2026-11-29: a WhatsApp-style
 * call notification with Answer/Decline buttons). Declining just hangs up -- no microphone, no UI --
 * so it runs here. Answering instead opens the Activity (it needs the mic in the foreground), so the
 * Answer button is a getActivity PendingIntent, not this receiver.
 */
class CallActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_DECLINE) return
        ChatForegroundService.currentCallManager?.hangup()
        try {
            NotificationManagerCompat.from(context).cancel(ChatForegroundService.CALL_NOTIFICATION_ID)
        } catch (_: Exception) {}
    }

    companion object {
        const val ACTION_DECLINE = "com.fcyber.chat.app.CALL_DECLINE"
        // The Answer button's Activity intent action (handled by MainActivity, which has the mic in
        // the foreground to actually accept); kept here next to ACTION_DECLINE for one place.
        const val ACTION_ANSWER = "com.fcyber.chat.app.CALL_ANSWER"
    }
}
