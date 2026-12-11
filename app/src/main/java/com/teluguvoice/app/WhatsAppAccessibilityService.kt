package com.teluguvoice.app

import android.accessibilityservice.AccessibilityService
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

object WhatsAppPendingState {
    @Volatile
    var waitingForSend: Boolean = false
}

class WhatsAppAccessibilityService : AccessibilityService() {

    private val channelId = "telugu_voice_a11y"
    private val notifId = 1002

    private val blockedBankingKeywords = listOf(
        "phonepe", "gpay", "paytm", "bhim", "upi", "bank", "hdfc",
        "icici", "sbi", "axis", "kotak", "yono", "password", "pin"
    )

    override fun onServiceConnected() {
        super.onServiceConnected()
        try {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val channel = NotificationChannel(
                channelId,
                "Telugu Voice Helper Active",
                NotificationManager.IMPORTANCE_LOW
            )
            nm.createNotificationChannel(channel)
            val notif = Notification.Builder(this, channelId)
                .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .setContentTitle("Telugu Voice Helper Active")
                .setContentText("Accessibility is ON (banking & password screens blocked)")
                .setOngoing(true)
                .build()
            nm.notify(notifId, notif)
        } catch (_: Exception) {
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        event ?: return
        val pkg = event.packageName?.toString()?.lowercase() ?: return

        if (blockedBankingKeywords.any { pkg.contains(it) }) {
            return
        }

        val root = rootInActiveWindow ?: return
        if (containsPasswordField(root)) {
            return
        }

        if (!WhatsAppPendingState.waitingForSend) return
        if (pkg != "com.whatsapp" && pkg != "com.whatsapp.w4b") return

        val sendNodes = root.findAccessibilityNodeInfosByViewId("com.whatsapp:id/send")
        if (!sendNodes.isNullOrEmpty()) {
            sendNodes[0].performAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS)
            WhatsAppPendingState.waitingForSend = false
        }
    }

    private fun containsPasswordField(node: AccessibilityNodeInfo?): Boolean {
        node ?: return false
        if (node.isPassword) return true
        for (i in 0 until node.childCount) {
            if (containsPasswordField(node.getChild(i))) return true
        }
        return false
    }

    override fun onInterrupt() {
        WhatsAppPendingState.waitingForSend = false
    }

    override fun onDestroy() {
        super.onDestroy()
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.cancel(notifId)
    }
}
