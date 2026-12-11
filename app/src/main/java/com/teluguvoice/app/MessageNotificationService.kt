package com.teluguvoice.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

data class IncomingMessage(
    val appName: String,
    val sender: String,
    val body: String
)

object MessageStore {
    private val messages = mutableListOf<IncomingMessage>()

    fun addMessage(msg: IncomingMessage) {
        synchronized(messages) {
            if (messages.size >= 10) {
                messages.removeAt(0)
            }
            messages.add(msg)
        }
    }

    fun getAndClearMessages(): List<IncomingMessage> {
        synchronized(messages) {
            val copy = messages.toList()
            messages.clear()
            return copy
        }
    }
}

class MessageNotificationService : NotificationListenerService() {

    private val channelId = "telugu_voice_active"
    private val notifId = 1001

    private val messagingPackages = setOf(
        "com.whatsapp",
        "com.whatsapp.w4b",
        "com.google.android.apps.messaging",
        "com.android.mms",
        "org.telegram.messenger",
        "com.facebook.orca",
        "com.instagram.android"
    )

    private val sensitiveKeywords = listOf(
        "otp", "one time password", "verification code", "passcode",
        "password", "cvv", "pin ", "debited", "credited", "upi",
        "bank", "a/c", "account", "txn", "ఓటీపీ", "పాస్‌వర్డ్"
    )

    override fun onListenerConnected() {
        super.onListenerConnected()
        showActiveNotification()
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.cancel(notifId)
    }

    private fun showActiveNotification() {
        try {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val channel = NotificationChannel(
                channelId,
                "Telugu Voice Active Status",
                NotificationManager.IMPORTANCE_LOW
            )
            nm.createNotificationChannel(channel)
            val notif = Notification.Builder(this, channelId)
                .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .setContentTitle("Telugu Voice Active")
                .setContentText("New message reading is ON (no data saved)")
                .setOngoing(true)
                .build()
            nm.notify(notifId, notif)
        } catch (_: Exception) {
        }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        sbn ?: return
        val pkg = sbn.packageName ?: return
        if (pkg == packageName) return
        if (pkg !in messagingPackages) return

        val notification = sbn.notification ?: return
        if ((notification.flags and Notification.FLAG_GROUP_SUMMARY) != 0) return
        if ((notification.flags and Notification.FLAG_ONGOING_EVENT) != 0) return

        val extras = notification.extras ?: return
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim() ?: return
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim() ?: return
        if (text.isBlank()) return

        val combinedLower = "$title $text".lowercase()
        val isSensitive = sensitiveKeywords.any { combinedLower.contains(it) }

        val appLabel = when {
            pkg.contains("whatsapp") -> "WhatsApp"
            pkg.contains("telegram") -> "Telegram"
            pkg.contains("instagram") -> "Instagram"
            pkg.contains("orca") -> "Messenger"
            else -> "SMS"
        }

        if (isSensitive) {
            MessageStore.addMessage(
                IncomingMessage(
                    appName = appLabel,
                    sender = title,
                    body = "బ్యాంక్ లేదా ఓటీపీ మెసేజ్ వచ్చింది, సేఫ్టీ కోసం చదవడం లేదు."
                )
            )
        } else {
            MessageStore.addMessage(
                IncomingMessage(
                    appName = appLabel,
                    sender = title,
                    body = text
                )
            )
        }
    }
}
