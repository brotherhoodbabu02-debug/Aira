package com.teluguvoice.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.speech.tts.TextToSpeech
import java.util.Locale

class MessageNotificationService : NotificationListenerService() {

    companion object {
        private const val CHANNEL_ID = "aira_status"
        private const val ALERT_CHANNEL_ID = "aira_safety_alerts"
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

    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var lastCallAnnounceTime = 0L

    override fun onCreate() {
        super.onCreate()
        tts = TextToSpeech(this) { status ->
            if (status == TextToSpeech.SUCCESS) {
                tts?.language = Locale("te", "IN")
                ttsReady = true
            }
        }
    }

    override fun onDestroy() {
        tts?.shutdown()
        super.onDestroy()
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

        val extras = sbn.notification?.extras ?: return
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()

        // 4. Incoming Call Announce (Dialer apps)
        val dialerApps = setOf(
            "com.google.android.dialer",
            "com.android.incallui",
            "com.samsung.android.incallui",
            "com.android.dialer"
        )
        if (pkg in dialerApps) {
            val now = System.currentTimeMillis()
            if (now - lastCallAnnounceTime > 8000L) {
                val callAnnouncement = AiraSafety.buildIncomingCallAnnouncement(title, text)
                if (callAnnouncement != null && ttsReady) {
                    lastCallAnnounceTime = now
                    tts?.speak(callAnnouncement, TextToSpeech.QUEUE_FLUSH, null, "aira_call")
                }
            }
            return
        }

        val allowedMessageApps = setOf(
            "com.whatsapp",
            "com.whatsapp.w4b",
            "com.google.android.apps.messaging",
            "com.android.mms",
            "com.samsung.android.messaging"
        )
        if (pkg !in allowedMessageApps || text.isEmpty()) return

        // 1, 2, 3. Scam / OTP-on-call / Bank Debit check
        val urgentWarning = AiraSafety.inspectNotification(this, title, text)
        if (urgentWarning != null) {
            showUrgentSafetyNotification(urgentWarning)
            if (ttsReady) {
                tts?.speak(urgentWarning, TextToSpeech.QUEUE_FLUSH, null, "aira_alert")
            }
            return
        }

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

    private fun showUrgentSafetyNotification(message: String) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                ALERT_CHANNEL_ID,
                "Aira Safety Alerts",
                NotificationManager.IMPORTANCE_HIGH
            )
            nm.createNotificationChannel(channel)
        }
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, ALERT_CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        val notif = builder
            .setContentTitle("🚨 Aira భద్రత హెచ్చరిక")
            .setContentText(message)
            .setSmallIcon(android.R.drawable.ic_dialog_alert)
            .setAutoCancel(true)
            .build()
        nm.notify(1002, notif)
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
            .setContentText("స్కామ్, కాల్ & మెసేజ్ రక్షణ సిద్ధంగా ఉంది (ఫోన్ లోనే సురక్షితం)")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setOngoing(true)
            .build()
        nm.notify(NOTIF_ID, notif)
    }
}
