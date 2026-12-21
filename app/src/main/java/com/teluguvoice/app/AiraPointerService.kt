package com.teluguvoice.app

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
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
 * Stage 22: 100% Free Voice-Access Style Number Overlay + Real Gesture Screen Control.
 * - Draws numbered badges (1, 2, 3...) over clickable buttons on screen (0 API tokens, ~20ms).
 * - Taps by number (English or Telugu), by label, scrolls with real finger swipes, types, goes back/home.
 * - Strictly blocks banking, UPI, password, and sensitive payment screens.
 */
class AiraPointerService : AccessibilityService() {

    private data class NumberedTarget(
        val number: Int,
        val rect: Rect,
        val label: String
    )

    private val mainHandler = Handler(Looper.getMainLooper())
    private var pointerView: View? = null
    private var numberOverlayView: NumberOverlayView? = null
    private var windowManager: WindowManager? = null
    private var numberedTargets: List<NumberedTarget> = emptyList()

    @Volatile
    private var numbersShowing: Boolean = false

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
        hideNumberOverlay()
    }

    override fun onDestroy() {
        removePointer()
        hideNumberOverlay()
        if (instance === this) {
            instance = null
        }
        super.onDestroy()
    }

    fun isNumbersVisible(): Boolean = numbersShowing

    fun launchIntentSafely(intent: Intent): Boolean {
        return try {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(intent)
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun getActiveAppRoot(): AccessibilityNodeInfo? {
        val direct = rootInActiveWindow
        val directPkg = direct?.packageName?.toString().orEmpty()
        if (direct != null && directPkg.isNotEmpty() && directPkg != "com.android.systemui") {
            return direct
        }
        try {
            val allWindows = windows
            if (!allWindows.isNullOrEmpty()) {
                val appWin = allWindows.firstOrNull { w ->
                    w.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION &&
                        w.root != null &&
                        w.root?.packageName?.toString().orEmpty() != "com.android.systemui"
                }
                if (appWin?.root != null) return appWin.root
            }
        } catch (_: Exception) { }
        return direct
    }

    fun isCurrentAppBlocked(): Boolean {
        val pkg = getActiveAppRoot()?.packageName?.toString().orEmpty().lowercase()
        if (pkg.isEmpty()) return false
        return BLOCKED_PACKAGE_KEYWORDS.any { pkg.contains(it) }
    }

    fun executeAction(action: String, target: String): Pair<Boolean, String> {
        if (AiraSafety.isPhoneLocked(this)) {
            return false to "Phone is locked. Unlock first."
        }
        if (isCurrentAppBlocked()) {
            hideNumberOverlay()
            return false to "Screen control is blocked on banking and UPI apps for your safety."
        }

        return when (action.lowercase().trim()) {
            "show_numbers", "numbers" -> showNumberOverlay()
            "hide_numbers", "clear_numbers" -> {
                hideNumberOverlay()
                true to "Numbers hidden."
            }
            "tap_number", "number" -> tapByNumber(target)
            "back" -> {
                val ok = performGlobalAction(GLOBAL_ACTION_BACK)
                if (ok && numbersShowing) scheduleNumberRefresh(700L)
                ok to if (ok) "Went back." else "Could not go back."
            }
            "home" -> {
                hideNumberOverlay()
                val ok = performGlobalAction(GLOBAL_ACTION_HOME)
                ok to if (ok) "Went home." else "Could not go home."
            }
            "recents" -> {
                hideNumberOverlay()
                val ok = performGlobalAction(GLOBAL_ACTION_RECENTS)
                ok to if (ok) "Opened recent apps." else "Could not open recents."
            }
            "scroll_down" -> {
                val ok = performSmartScroll(direction = "down")
                if (ok && numbersShowing) scheduleNumberRefresh(750L)
                ok to if (ok) "Scrolled down." else "Could not scroll down."
            }
            "scroll_up" -> {
                val ok = performSmartScroll(direction = "up")
                if (ok && numbersShowing) scheduleNumberRefresh(750L)
                ok to if (ok) "Scrolled up." else "Could not scroll up."
            }
            "scroll_left" -> {
                val ok = performSwipe(direction = "left")
                if (ok && numbersShowing) scheduleNumberRefresh(750L)
                ok to if (ok) "Scrolled left." else "Could not scroll left."
            }
            "scroll_right" -> {
                val ok = performSwipe(direction = "right")
                if (ok && numbersShowing) scheduleNumberRefresh(750L)
                ok to if (ok) "Scrolled right." else "Could not scroll right."
            }
            "type" -> {
                if (target.isBlank()) {
                    false to "Tell me what text to type."
                } else {
                    val ok = typeIntoFocusedField(target)
                    ok to if (ok) "Typed '$target'." else "No text box found on screen."
                }
            }
            "tap" -> {
                val cleanTarget = target.trim()
                if (cleanTarget.isEmpty()) {
                    return false to "Tell me which button to tap."
                }
                val parsedNum = parseSpokenNumber(cleanTarget)
                if (parsedNum != null && numbersShowing) {
                    return tapByNumber(parsedNum.toString())
                }
                val lowerTarget = cleanTarget.lowercase()
                if (DANGEROUS_TAP_WORDS.any { lowerTarget.contains(it) }) {
                    return false to "For safety, please tap '$cleanTarget' yourself."
                }
                val node = findBestNode(getActiveAppRoot(), cleanTarget)
                if (node == null) {
                    return false to "Could not find '$cleanTarget' on screen."
                }
                val rect = Rect()
                node.getBoundsInScreen(rect)
                val cx = rect.exactCenterX()
                val cy = rect.exactCenterY()
                val nativeClicked = clickNodeOrParent(node)
                val clicked = if (nativeClicked) {
                    if (cx > 0f && cy > 0f) showPointerPulse(cx, cy)
                    true
                } else {
                    if (cx <= 0f || cy <= 0f) {
                        return false to "Could not locate '$cleanTarget'."
                    }
                    performTap(cx, cy)
                }
                if (clicked && numbersShowing) scheduleNumberRefresh(850L)
                clicked to if (clicked) "Tapped '$cleanTarget'." else "Tap failed."
            }
            else -> false to "Unknown screen action."
        }
    }

    private fun showNumberOverlay(): Pair<Boolean, String> {
        val items = collectClickableTargets(getActiveAppRoot())
        if (items.isEmpty()) {
            hideNumberOverlay()
            return false to "No clickable buttons found on this screen."
        }
        numberedTargets = items
        numbersShowing = true
        renderNumberOverlay(items)
        return true to "Showing ${items.size} numbers. Say any number to tap."
    }

    private fun tapByNumber(raw: String): Pair<Boolean, String> {
        val num = parseSpokenNumber(raw) ?: return false to "Tell me a valid number."
        if (numberedTargets.isEmpty()) {
            val refreshed = collectClickableTargets(getActiveAppRoot())
            if (refreshed.isNotEmpty()) {
                numberedTargets = refreshed
            }
        }
        val match = numberedTargets.firstOrNull { it.number == num }
            ?: return false to "Number $num is not on screen."

        val lowerLabel = match.label.lowercase()
        if (DANGEROUS_TAP_WORDS.any { lowerLabel.contains(it) }) {
            return false to "For safety, please tap number $num yourself."
        }

        val cx = match.rect.exactCenterX()
        val cy = match.rect.exactCenterY()
        val hitNode = findClickableNodeAt(getActiveAppRoot(), cx.toInt(), cy.toInt())
        val clicked = if (hitNode != null && clickNodeOrParent(hitNode)) {
            showPointerPulse(cx, cy)
            true
        } else {
            performTap(cx, cy)
        }
        if (clicked && numbersShowing) {
            scheduleNumberRefresh(900L)
        }
        return clicked to if (clicked) "Tapped $num." else "Could not tap $num."
    }

    private fun scheduleNumberRefresh(delayMs: Long) {
        mainHandler.postDelayed({
            if (!numbersShowing) return@postDelayed
            if (isCurrentAppBlocked()) {
                hideNumberOverlay()
                return@postDelayed
            }
            val refreshed = collectClickableTargets(getActiveAppRoot())
            numberedTargets = refreshed
            if (refreshed.isEmpty()) {
                hideNumberOverlay()
            } else {
                renderNumberOverlay(refreshed)
            }
        }, delayMs)
    }

    private fun collectClickableTargets(root: AccessibilityNodeInfo?): List<NumberedTarget> {
        if (root == null) return emptyList()
        val dm = resources.displayMetrics
        val screenW = dm.widthPixels
        val screenH = dm.heightPixels
        val results = mutableListOf<NumberedTarget>()
        val usedCenters = mutableListOf<Pair<Int, Int>>()

        val stack = ArrayDeque<AccessibilityNodeInfo>()
        stack.addLast(root)
        var visited = 0

        while (stack.isNotEmpty() && visited < 450 && results.size < 30) {
            val node = stack.removeLast()
            visited++

            if (node.isVisibleToUser && !node.isPassword && (node.isClickable || node.isEditable)) {
                val rect = Rect()
                node.getBoundsInScreen(rect)
                val w = rect.width()
                val h = rect.height()
                val inBounds = rect.left >= 0 && rect.top >= 0 &&
                    rect.right <= screenW + 10 && rect.bottom <= screenH + 10
                val reasonableSize = w >= 32 && h >= 32 && !(w > screenW * 0.92 && h > screenH * 0.85)
                if (inBounds && reasonableSize) {
                    val cx = rect.centerX()
                    val cy = rect.centerY()
                    val tooClose = usedCenters.any { (ux, uy) ->
                        kotlin.math.abs(ux - cx) < 36 && kotlin.math.abs(uy - cy) < 36
                    }
                    if (!tooClose) {
                        val label = (node.text?.toString() ?: node.contentDescription?.toString() ?: "").trim()
                        usedCenters.add(cx to cy)
                        results.add(NumberedTarget(results.size + 1, rect, label))
                    }
                }
            }

            for (i in node.childCount - 1 downTo 0) {
                val child = node.getChild(i)
                if (child != null) stack.addLast(child)
            }
        }
        return results
    }

    private fun renderNumberOverlay(targets: List<NumberedTarget>) {
        val wm = windowManager ?: return
        mainHandler.post {
            val existing = numberOverlayView
            if (existing != null) {
                existing.updateTargets(targets)
                return@post
            }
            val overlay = NumberOverlayView(this, targets).apply {
                setWillNotDraw(false)
            }
            val dm = resources.displayMetrics
            fun buildParams(type: Int) = WindowManager.LayoutParams(
                dm.widthPixels,
                dm.heightPixels,
                type,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                x = 0
                y = 0
            }
            var added = false
            try {
                wm.addView(overlay, buildParams(WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY))
                numberOverlayView = overlay
                overlay.postInvalidate()
                added = true
            } catch (e1: Exception) {
                AiraSafety.logActivity("AccOverlay fallback: ${e1.javaClass.simpleName}")
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && Settings.canDrawOverlays(this)) {
                    try {
                        wm.addView(overlay, buildParams(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY))
                        numberOverlayView = overlay
                        overlay.postInvalidate()
                        added = true
                    } catch (e2: Exception) {
                        AiraSafety.logActivity("AppOverlay err: ${e2.javaClass.simpleName}")
                    }
                }
            }
            if (!added) {
                numberOverlayView = null
                numbersShowing = false
            }
        }
    }

    private fun hideNumberOverlay() {
        numbersShowing = false
        numberedTargets = emptyList()
        mainHandler.post {
            val view = numberOverlayView ?: return@post
            try {
                windowManager?.removeView(view)
            } catch (_: Exception) { }
            numberOverlayView = null
        }
    }

    private class NumberOverlayView(
        context: Context,
        private var targets: List<NumberedTarget>
    ) : View(context) {
        private val density = resources.displayMetrics.density
        private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#E61D4ED8")
            style = Paint.Style.FILL
        }
        private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = 1.6f * density
        }
        private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 12f * density
            typeface = Typeface.DEFAULT_BOLD
            textAlign = Paint.Align.CENTER
        }
        private val boxRect = RectF()

        fun updateTargets(newTargets: List<NumberedTarget>) {
            targets = newTargets
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val badgeW = 28f * density
            val badgeH = 22f * density
            val radius = 11f * density
            val fm = textPaint.fontMetrics
            val textOffset = -(fm.ascent + fm.descent) / 2f

            for (t in targets) {
                val left = (t.rect.left + 4f * density).coerceIn(4f * density, width - badgeW - 4f * density)
                val top = (t.rect.top + 4f * density).coerceIn(4f * density, height - badgeH - 4f * density)
                boxRect.set(left, top, left + badgeW, top + badgeH)
                canvas.drawRoundRect(boxRect, radius, radius, bgPaint)
                canvas.drawRoundRect(boxRect, radius, radius, borderPaint)
                canvas.drawText(
                    t.number.toString(),
                    boxRect.centerX(),
                    boxRect.centerY() + textOffset,
                    textPaint
                )
            }
        }
    }

    private fun stripUiFillerWords(raw: String): String {
        val fillers = setOf("bar", "button", "btn", "icon", "box", "field", "option", "tab", "key", "menu", "link")
        val kept = raw.trim().lowercase()
            .split(Regex("\\s+"))
            .filter { it.isNotEmpty() && it !in fillers }
        return if (kept.isNotEmpty()) kept.joinToString(" ") else raw.trim().lowercase()
    }

    private fun findBestNode(root: AccessibilityNodeInfo?, query: String): AccessibilityNodeInfo? {
        if (root == null) return null
        val qLower = stripUiFillerWords(query)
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
        val root = getActiveAppRoot() ?: return false
        val focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        val targetNode = if (focused != null && !focused.isPassword) focused else findEditableNode(root)
        targetNode ?: return false
        if (targetNode.isPassword) return false

        targetNode.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        targetNode.performAction(AccessibilityNodeInfo.ACTION_CLICK)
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

    private fun clickNodeOrParent(startNode: AccessibilityNodeInfo): Boolean {
        var cur: AccessibilityNodeInfo? = startNode
        var depth = 0
        while (cur != null && depth < 5) {
            if (cur.isClickable) {
                if (cur.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                    return true
                }
            }
            cur = cur.parent
            depth++
        }
        return false
    }

    private fun findClickableNodeAt(root: AccessibilityNodeInfo?, x: Int, y: Int): AccessibilityNodeInfo? {
        if (root == null) return null
        var bestNode: AccessibilityNodeInfo? = null
        var bestArea = Long.MAX_VALUE
        val stack = ArrayDeque<AccessibilityNodeInfo>()
        stack.addLast(root)
        var visited = 0
        while (stack.isNotEmpty() && visited < 450) {
            val node = stack.removeLast()
            visited++
            if (node.isVisibleToUser && !node.isPassword && (node.isClickable || node.isEditable)) {
                val rect = Rect()
                node.getBoundsInScreen(rect)
                if (rect.contains(x, y)) {
                    val area = rect.width().toLong() * rect.height().toLong()
                    if (area > 0 && area < bestArea) {
                        bestArea = area
                        bestNode = node
                    }
                }
            }
            for (i in 0 until node.childCount) {
                val child = node.getChild(i)
                if (child != null) stack.addLast(child)
            }
        }
        return bestNode
    }

    private fun performSmartScroll(direction: String): Boolean {
        // 1. Try native Accessibility scroll on the TALLEST vertically scrollable list
        //    (skips small horizontal filter bars like WhatsApp's All/Unread/Groups row).
        val nativeOk = performNativeVerticalScroll(forward = (direction == "down"))
        if (nativeOk) {
            val dm = resources.displayMetrics
            val pulseY = if (direction == "down") dm.heightPixels * 0.35f else dm.heightPixels * 0.65f
            showPointerPulse(dm.widthPixels * 0.5f, pulseY)
            return true
        }
        // 2. Fallback to real finger swipe gesture (for Reels, Shorts, WebViews, etc.).
        return performSwipe(direction)
    }

    private fun performNativeVerticalScroll(forward: Boolean): Boolean {
        val root = getActiveAppRoot() ?: return false
        val dm = resources.displayMetrics
        val minHeightPx = (dm.heightPixels * 0.25f).toInt()
        val directionalActionId = if (forward) {
            AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN.id
        } else {
            AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_UP.id
        }
        val genericActionId = if (forward) {
            AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
        } else {
            AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        }

        val strictVertical = mutableListOf<Pair<Int, AccessibilityNodeInfo>>()
        val listFallback = mutableListOf<Pair<Int, AccessibilityNodeInfo>>()
        val stack = ArrayDeque<AccessibilityNodeInfo>()
        stack.addLast(root)
        var visited = 0

        while (stack.isNotEmpty() && visited < 450) {
            val node = stack.removeLast()
            visited++
            if (node.isVisibleToUser && node.isScrollable) {
                val cls = node.className?.toString().orEmpty().lowercase()
                val isHorizontalPager = cls.contains("viewpager") || cls.contains("horizontalscrollview")
                if (!isHorizontalPager) {
                    val rect = Rect()
                    node.getBoundsInScreen(rect)
                    if (rect.height() >= minHeightPx) {
                        val hasDirectional = node.actionList.any { it.id == directionalActionId }
                        val hasGeneric = node.actionList.any { it.id == genericActionId }
                        if (hasDirectional) {
                            strictVertical.add(rect.height() to node)
                        } else if (hasGeneric && (cls.contains("recyclerview") || cls.contains("listview") || cls.contains("scrollview"))) {
                            listFallback.add(rect.height() to node)
                        }
                    }
                }
            }
            for (i in 0 until node.childCount) {
                val child = node.getChild(i)
                if (child != null) stack.addLast(child)
            }
        }

        for ((_, node) in strictVertical.sortedByDescending { it.first }) {
            if (node.performAction(directionalActionId)) return true
            if (node.performAction(genericActionId)) return true
        }
        for ((_, node) in listFallback.sortedByDescending { it.first }) {
            if (node.performAction(genericActionId)) return true
        }
        return false
    }

    private fun performTap(x: Float, y: Float): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return false
        val path = Path().apply { moveTo(x, y) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, 90L))
            .build()
        val callback = object : GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) {
                showPointerPulse(x, y)
            }
        }
        mainHandler.post {
            dispatchGesture(gesture, callback, mainHandler)
        }
        return true
    }

    private fun performSwipe(direction: String): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return false
        val dm = resources.displayMetrics
        val w = dm.widthPixels.toFloat()
        val h = dm.heightPixels.toFloat()
        val (x1, y1, x2, y2) = when (direction) {
            "up" -> listOf(w * 0.5f, h * 0.28f, w * 0.5f, h * 0.78f)
            "left" -> listOf(w * 0.85f, h * 0.5f, w * 0.15f, h * 0.5f)
            "right" -> listOf(w * 0.15f, h * 0.5f, w * 0.85f, h * 0.5f)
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
            override fun onCompleted(gestureDescription: GestureDescription?) {
                showPointerPulse(x2, y2)
            }
            override fun onCancelled(gestureDescription: GestureDescription?) {
                AiraSafety.logActivity("Scroll cancelled ($direction)")
            }
        }
        mainHandler.post {
            val dispatched = dispatchGesture(gesture, callback, mainHandler)
            if (!dispatched) {
                AiraSafety.logActivity("Scroll dispatch failed ($direction)")
            }
        }
        return true
    }

    private fun showPointerPulse(x: Float, y: Float) {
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
            val overlayType = WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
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

        fun parseSpokenNumber(input: String): Int? {
            val clean = input.trim().lowercase()
            Regex("\\d+").find(clean)?.value?.toIntOrNull()?.let { num ->
                if (num in 1..30) return num
            }
            val wordMap = mapOf(
                "one" to 1, "first" to 1, "ఒకటి" to 1, "ఒకటో" to 1, "okati" to 1,
                "two" to 2, "second" to 2, "రెండు" to 2, "రెండో" to 2, "rendu" to 2,
                "three" to 3, "third" to 3, "మూడు" to 3, "మూడో" to 3, "moodu" to 3,
                "four" to 4, "fourth" to 4, "నాలుగు" to 4, "నాలుగో" to 4, "nalugu" to 4,
                "five" to 5, "fifth" to 5, "ఐదు" to 5, "ఐదో" to 5, "aidu" to 5,
                "six" to 6, "ఆరు" to 6, "aaru" to 6,
                "seven" to 7, "ఏడు" to 7, "edu" to 7,
                "eight" to 8, "ఎనిమిది" to 8, "enimidi" to 8,
                "nine" to 9, "తొమ్మిది" to 9, "tommidi" to 9,
                "ten" to 10, "పది" to 10, "padi" to 10
            )
            for ((k, v) in wordMap) {
                if (clean == k || clean.contains(k)) return v
            }
            return null
        }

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
