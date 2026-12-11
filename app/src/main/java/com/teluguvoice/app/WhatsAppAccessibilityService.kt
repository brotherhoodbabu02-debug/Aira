package com.teluguvoice.app

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

object WhatsAppPendingState {
    @Volatile
    var waitingForSend: Boolean = false
}

class WhatsAppAccessibilityService : AccessibilityService() {

    private val blockedBankingKeywords = listOf(
        "phonepe", "gpay", "paytm", "bhim", "upi", "bank", "hdfc",
        "icici", "sbi", "axis", "kotak", "yono", "password", "pin"
    )

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        event ?: return
        val pkg = event.packageName?.toString()?.lowercase() ?: return

        // Safety Rule 5: Stop immediately on any banking or password screen
        if (blockedBankingKeywords.any { pkg.contains(it) }) {
            return
        }

        val root = rootInActiveWindow ?: return
        if (containsPasswordField(root)) {
            return
        }

        if (!WhatsAppPendingState.waitingForSend) return
        if (pkg != "com.whatsapp" && pkg != "com.whatsapp.w4b") return

        // Focus the WhatsApp Send button if visible (user still presses the final button - Safety Rule 1)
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
}
