package com.teluguvoice.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

class MessageNotificationService : NotificationListenerService() {

    companion object {
        private const val CHANNEL_ID = "aira_status"
        private const val NOTIF_ID = 1001
        private val recentMessages = mutableListOf<String>()

        fun getRecentMessages(): List<String> = synchronized(recentMessages) {
            recentMessages.toList()
        }

        fun clearMessages() = synchronized(recentMessages) {
            recentMessages.clear()
        }

        private val sensitiveKeywords = listOf(
            "otp", "one time password", "pin", "cvv", "password",
            "debited", "credited", "a/c", "account", "upi", "bank",
            "balance", "transaction", "txn", "ఓటీపీ", "బ్యాంకు", "పిన్"
        )
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        showActiveStatusNotification()
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.cancel(NOTIF_ID)
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        sbn ?: return
        val pkg = sbn.packageName ?: return
        if (pkg == packageName) return

        val allowedApps = setOf(
            "com.whatsapp",
            "com.whatsapp.w4b",
            "com.google.android.apps.messaging",
            "com.android.mms",
            "com.samsung.android.messaging"
        )
        if (pkg !in allowedApps) return

        val extras = sbn.notification?.extras ?: return
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
        if (text.isEmpty()) return

        val combinedLower = "$title $text".lowercase()
        if (sensitiveKeywords.any { combinedLower.contains(it) }) {
            return
        }

        val formatted = if (title.isNotEmpty()) "$title నుండి మెసేజ్: $text" else text
        synchronized(recentMessages) {
            if (recentMessages.lastOrNull() != formatted) {
                recentMessages.add(formatted)
                if (recentMessages.size > 5) {
                    recentMessages.removeAt(0)
                }
            }
        }
    }

    private fun showActiveStatusNotification() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Aira Active Status",
                NotificationManager.IMPORTANCE_LOW
            )
            nm.createNotificationChannel(channel)
        }
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        val notif = builder
            .setContentTitle("Aira ఆన్ లో ఉంది")
            .setContentText("కొత్త మెసేజ్‌లు చదవడానికి సిద్ధంగా ఉంది (ఫోన్ లోనే సురక్షితం)")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setOngoing(true)
            .build()
        nm.notify(NOTIF_ID, notif)
    }
}
