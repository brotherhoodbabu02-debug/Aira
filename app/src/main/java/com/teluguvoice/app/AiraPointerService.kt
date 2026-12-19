package com.teluguvoice.app

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Color
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

/**
 * Stage 21 (Step 1): 100% Free Hybrid UI-Tree Screen Control Agent.
 * - Reads on-device Accessibility UI tree (0 API tokens, ~20ms latency).
 * - Performs tap / scroll / type / back / home with an animated floating pointer.
 * - Strictly blocks banking, UPI, password, and sensitive payment screens.
 */
class AiraPointerService : AccessibilityService() {

    private val mainHandler = Handler(Looper.getMainLooper())
    private var pointerView: View? = null
    private var windowManager: WindowManager? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        windowManager = getSystemService(WINDOW_SERVICE) as? WindowManager
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // On-demand only — we do not continuously scrape or upload screen content.
    }

    override fun onInterrupt() {
        removePointer()
    }

    override fun onDestroy() {
        removePointer()
        if (instance === this) {
            instance = null
        }
        super.onDestroy()
    }

    fun isCurrentAppBlocked(): Boolean {
        val pkg = rootInActiveWindow?.packageName?.toString().orEmpty().lowercase()
        if (pkg.isEmpty()) return false
        return BLOCKED_PACKAGE_KEYWORDS.any { pkg.contains(it) }
    }

    fun executeAction(action: String, target: String): Pair<Boolean, String> {
        if (AiraSafety.isPhoneLocked(this)) {
            return false to "ఫోన్ లాక్‌లో ఉంది. అన్‌లాక్ చేశాక చేయగలను."
        }
        if (isCurrentAppBlocked()) {
            return false to "భద్రత కోసం బ్యాంకింగ్ లేదా UPI యాప్స్‌లో స్క్రీన్ కంట్రోల్ పనిచేయదు."
        }

        return when (action.lowercase().trim()) {
            "back" -> {
                val ok = performGlobalAction(GLOBAL_ACTION_BACK)
                ok to if (ok) "వెనక్కి వెళ్ళాను." else "వెనక్కి వెళ్లలేకపోయాను."
            }
            "home" -> {
                val ok = performGlobalAction(GLOBAL_ACTION_HOME)
                ok to if (ok) "హోమ్ స్క్రీన్‌కి వెళ్ళాను." else "హోమ్‌కి వెళ్లలేకపోయాను."
            }
            "recents" -> {
                val ok = performGlobalAction(GLOBAL_ACTION_RECENTS)
                ok to if (ok) "రీసెంట్ యాప్స్ ఓపెన్ చేశాను." else "ఓపెన్ చేయలేకపోయాను."
            }
            "scroll_down" -> {
                val ok = performSwipe(direction = "down")
                ok to if (ok) "కిందికి స్క్రోల్ చేశాను." else "స్క్రోల్ చేయలేకపోయాను."
            }
            "scroll_up" -> {
                val ok = performSwipe(direction = "up")
                ok to if (ok) "పైకి స్క్రోల్ చేశాను." else "స్క్రోల్ చేయలేకపోయాను."
            }
            "scroll_left" -> {
                val ok = performSwipe(direction = "left")
                ok to if (ok) "ఎడమవైపు స్క్రోల్ చేశాను." else "స్క్రోల్ చేయలేకపోయాను."
            }
            "scroll_right" -> {
                val ok = performSwipe(direction = "right")
                ok to if (ok) "కుడివైపు స్క్రోల్ చేశాను." else "స్క్రోల్ చేయలేకపోయాను."
            }
            "type" -> {
                if (target.isBlank()) {
                    false to "టైప్ చేయాల్సిన మాట చెప్పండి."
                } else {
                    val ok = typeIntoFocusedField(target)
                    ok to if (ok) "'$target' అని టైప్ చేశాను." else "టైప్ చేసే బాక్స్ కనిపించలేదు."
                }
            }
            "tap" -> {
                val cleanTarget = target.trim()
                if (cleanTarget.isEmpty()) {
                    return false to "ఏ బటన్ నొక్కాలో చెప్పండి."
                }
                val lowerTarget = cleanTarget.lowercase()
                if (DANGEROUS_TAP_WORDS.any { lowerTarget.contains(it) }) {
                    return false to "భద్రత కోసం '$cleanTarget' బటన్‌ని మీరే నొక్కండి."
                }
                val node = findBestNode(rootInActiveWindow, cleanTarget)
                if (node == null) {
                    return false to "'$cleanTarget' బటన్ స్క్రీన్ మీద కనిపించలేదు."
                }
                val rect = Rect()
                node.getBoundsInScreen(rect)
                val cx = rect.exactCenterX()
                val cy = rect.exactCenterY()
                if (cx <= 0f || cy <= 0f) {
                    return false to "'$cleanTarget' స్థానం దొరకలేదు."
                }
                showPointerPulse(cx, cy)
                val clicked = performTap(cx, cy)
                clicked to if (clicked) "'$cleanTarget' నొక్కాను." else "నొక్కడం కుదరలేదు."
            }
            else -> false to "ఈ స్క్రీన్ యాక్షన్ నాకు అర్థం కాలేదు."
        }
    }

    private fun findBestNode(root: AccessibilityNodeInfo?, query: String): AccessibilityNodeInfo? {
        if (root == null) return null
        val qLower = query.trim().lowercase()
        val qNorm = normalize(qLower)

        var exactMatch: AccessibilityNodeInfo? = null
        var partialMatch: AccessibilityNodeInfo? = null

        val stack = ArrayDeque<AccessibilityNodeInfo>()
        stack.addLast(root)
        var visited = 0

        while (stack.isNotEmpty() && visited < 400) {
            val node = stack.removeLast()
            visited++

            val text = node.text?.toString()?.trim().orEmpty()
            val desc = node.contentDescription?.toString()?.trim().orEmpty()
            if (!node.isPassword && (text.isNotEmpty() || desc.isNotEmpty())) {
                val tLow = text.lowercase()
                val dLow = desc.lowercase()
                val tNorm = normalize(tLow)
                val dNorm = normalize(dLow)

                if (tLow == qLower || dLow == qLower || (qNorm.isNotEmpty() && (tNorm == qNorm || dNorm == qNorm))) {
                    exactMatch = node
                    break
                }
                if (partialMatch == null && (tLow.contains(qLower) || dLow.contains(qLower) || (qNorm.length >= 2 && (tNorm.contains(qNorm) || dNorm.contains(qNorm))))) {
                    partialMatch = node
                }
            }

            for (i in 0 until node.childCount) {
                val child = node.getChild(i)
                if (child != null) stack.addLast(child)
            }
        }
        return exactMatch ?: partialMatch
    }

    private fun normalize(s: String): String {
        return CommandHelper.teluguToEnglish(s).replace(Regex("[^a-z0-9]"), "")
    }

    private fun typeIntoFocusedField(text: String): Boolean {
        val root = rootInActiveWindow ?: return false
        val focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        val targetNode = if (focused != null && !focused.isPassword) focused else findEditableNode(root)
        targetNode ?: return false
        if (targetNode.isPassword) return false

        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        return targetNode.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    private fun findEditableNode(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val stack = ArrayDeque<AccessibilityNodeInfo>()
        stack.addLast(root)
        var visited = 0
        while (stack.isNotEmpty() && visited < 250) {
            val node = stack.removeLast()
            visited++
            if (node.isEditable && !node.isPassword) return node
            for (i in 0 until node.childCount) {
                val child = node.getChild(i)
                if (child != null) stack.addLast(child)
            }
        }
        return null
    }

    private fun performTap(x: Float, y: Float): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return false
        val path = Path().apply { moveTo(x, y) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, 90L))
            .build()
        return dispatchGesture(gesture, null, null)
    }

    private fun findScrollableNode(root: AccessibilityNodeInfo?, forward: Boolean): AccessibilityNodeInfo? {
        if (root == null) return null
        val actionId = if (forward) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        val stack = ArrayDeque<AccessibilityNodeInfo>()
        stack.addLast(root)
        var bestNode: AccessibilityNodeInfo? = null
        var bestArea = 0
        var visited = 0
        while (stack.isNotEmpty() && visited < 400) {
            val node = stack.removeLast()
            visited++
            val supportsAction = node.actionList?.any { it.id == actionId } == true
            if (node.isScrollable && supportsAction) {
                val rect = Rect()
                node.getBoundsInScreen(rect)
                val area = rect.width() * rect.height()
                if (area > bestArea) {
                    bestArea = area
                    bestNode = node
                }
            }
            for (i in 0 until node.childCount) {
                val child = node.getChild(i)
                if (child != null) stack.addLast(child)
            }
        }
        return bestNode
    }

    private fun performSwipe(direction: String): Boolean {
        val forward = direction == "down" || direction == "right"
        val scrollNode = findScrollableNode(rootInActiveWindow, forward)
        if (scrollNode != null) {
            val actionId = if (forward) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
            val scrolled = scrollNode.performAction(actionId)
            if (scrolled) {
                return true
            }
        }

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return false
        val dm = resources.displayMetrics
        val w = dm.widthPixels.toFloat()
        val h = dm.heightPixels.toFloat()
        val (x1, y1, x2, y2) = when (direction) {
            "up" -> listOf(w * 0.5f, h * 0.28f, w * 0.5f, h * 0.78f)
            "left" -> listOf(w * 0.82f, h * 0.5f, w * 0.18f, h * 0.5f)
            "right" -> listOf(w * 0.18f, h * 0.5f, w * 0.82f, h * 0.5f)
            else -> listOf(w * 0.5f, h * 0.78f, w * 0.5f, h * 0.22f)
        }
        val path = Path().apply {
            moveTo(x1, y1)
            lineTo(x2, y2)
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, 380L))
            .build()
        val callback = object : GestureResultCallback() {
            override fun onCancelled(gestureDescription: GestureDescription?) {
                AiraSafety.logActivity("Scroll gesture cancelled ($direction)")
            }
        }
        val dispatched = dispatchGesture(gesture, callback, mainHandler)
        if (!dispatched) {
            AiraSafety.logActivity("Scroll dispatch failed ($direction)")
        }
        return dispatched
    }

    private fun showPointerPulse(x: Float, y: Float) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(this)) {
            return
        }
        val wm = windowManager ?: return
        mainHandler.post {
            removePointer()
            val density = resources.displayMetrics.density
            val sizePx = (34 * density).toInt()
            val dot = View(this).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(Color.parseColor("#CC7AA7C7"))
                    setStroke((3 * density).toInt(), Color.WHITE)
                }
            }
            val overlayType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            } else {
                @Suppress("DEPRECATION")
                WindowManager.LayoutParams.TYPE_PHONE
            }
            val params = WindowManager.LayoutParams(
                sizePx,
                sizePx,
                overlayType,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                this.x = (x - sizePx / 2f).toInt().coerceAtLeast(0)
                this.y = (y - sizePx / 2f).toInt().coerceAtLeast(0)
            }
            try {
                wm.addView(dot, params)
                pointerView = dot
                mainHandler.postDelayed({ removePointer() }, 650L)
            } catch (_: Exception) {
                pointerView = null
            }
        }
    }

    private fun removePointer() {
        val view = pointerView ?: return
        try {
            windowManager?.removeView(view)
        } catch (_: Exception) { }
        pointerView = null
    }

    companion object {
        @Volatile
        var instance: AiraPointerService? = null
            private set

        private val BLOCKED_PACKAGE_KEYWORDS = listOf(
            "phonepe", "paisa", "gpay", "paytm", "upi", "bhim", "yono", "sbi",
            "hdfc", "icici", "axis", "kotak", "bank", "cred", "authenticator",
            "keyguard", "systemui.biometric"
        )

        private val DANGEROUS_TAP_WORDS = listOf(
            "pay ", "send money", "transfer", "delete account", "uninstall", "factory reset", "confirm payment"
        )
    }
}
