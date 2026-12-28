package com.teluguvoice.app

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import java.util.concurrent.TimeUnit
import java.util.concurrent.CountDownLatch
import java.io.ByteArrayOutputStream
import android.view.Display
import android.graphics.Bitmap
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.os.Build
import android.view.KeyEvent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo

/**
 * Stage 23: 100% Free Voice-Access Style Number Overlay + Deterministic List Row Tapping + Real Gesture Screen Control.
 * - Draws numbered badges (1, 2, 3...) in clean top-to-bottom order over clickable buttons (0 API tokens, ~20ms).
 * - Deterministically opens 1st/2nd/3rd... chat, contact, or search result row from top to bottom (ignoring toolbar/search bar/profile pic).
 * - Taps by number (English or Telugu), by label (top-to-bottom, skipping Search EditText), scrolls, types, goes back/home.
 * - Strictly blocks banking, UPI, password, and sensitive payment screens.
 */
class AiraPointerService : AccessibilityService() {

    private data class NumberedTarget(
        val number: Int,
        val rect: Rect,
        val label: String
    )

    private data class ListRowTarget(
        val node: AccessibilityNodeInfo,
        val rect: Rect,
        val label: String
    )

    private data class IndexedElement(
        val id: Int,
        val kind: String,
        val label: String,
        val rect: Rect
    )

    private val mainHandler = Handler(Looper.getMainLooper())
    private var pointerView: View? = null
    private var numberOverlayView: NumberOverlayView? = null
    private var statusPillView: View? = null
    private var statusPillText: android.widget.TextView? = null
    private var statusPillDot: View? = null
    private var windowManager: WindowManager? = null
    private var numberedTargets: List<NumberedTarget> = emptyList()
    @Volatile
    private var lastUiMap: List<IndexedElement> = emptyList()

    @Volatile
    private var numbersShowing: Boolean = false

    @Volatile
    private var lastWindowChangeMs: Long = 0L

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        windowManager = getSystemService(WINDOW_SERVICE) as? WindowManager
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Privacy-first: never scrape or upload passively — only timestamp UI transitions for fast smart settle.
        val et = event?.eventType ?: return
        if (et == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED || et == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) {
            lastWindowChangeMs = System.currentTimeMillis()
        }
    }

    /** Waits dynamically until the screen actually updates (fast apps proceed in ~60ms, slow apps wait up to maxWaitMs). */
    fun waitForScreenChange(sinceMs: Long, minWaitMs: Long = 50L, maxWaitMs: Long = 700L) {
        val deadline = System.currentTimeMillis() + maxWaitMs
        try {
            if (minWaitMs > 0L) Thread.sleep(minWaitMs)
            while (System.currentTimeMillis() < deadline) {
                if (lastWindowChangeMs > sinceMs) {
                    Thread.sleep(45L)
                    return
                }
                Thread.sleep(30L)
            }
        } catch (_: InterruptedException) { }
    }

    override fun onInterrupt() {
        removePointer()
        hideNumberOverlay()
        hideStatusPill()
    }

    override fun onDestroy() {
        removePointer()
        hideNumberOverlay()
        hideStatusPill()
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
            hideNumberOverlay()
            hideStatusPill()
            return false to "Phone is locked. Unlock first."
        }
        if (isCurrentAppBlocked()) {
            hideNumberOverlay()
            hideStatusPill()
            return false to "Screen control is blocked on banking and UPI apps for your safety."
        }

        return when (action.lowercase().trim()) {
            "tap_xy", "tap_coord" -> tapNormalizedXY(target, longPress = false)
            "long_press_xy" -> tapNormalizedXY(target, longPress = true)
            "show_numbers", "numbers" -> showNumberOverlay()
            "hide_numbers", "clear_numbers" -> {
                hideNumberOverlay()
                true to "Numbers hidden."
            }
            "tap_item", "open_item", "select_item", "tap_result", "open_chat_item" -> tapListItem(target)
            "tap_number", "number" -> {
                if (numbersShowing) {
                    tapByNumber(target)
                } else {
                    // When numbered overlay is NOT visible, "1 / 2 / 3" means 1st/2nd/3rd list item (e.g. chat/contact).
                    tapListItem(target)
                }
            }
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
            "type_and_enter", "search_for", "search_query" -> {
                if (target.isBlank()) {
                    false to "Tell me what to search."
                } else {
                    showStatusPill("Searching...", Color.parseColor("#34D399"))
                    val ok = performTypeAndEnter(target)
                    ok to if (ok) "Searched '$target'." else "Could not find search box."
                }
            }
            "tap" -> {
                val cleanTarget = target.trim()
                if (cleanTarget.isEmpty()) {
                    return false to "Tell me which button to tap."
                }
                val parsedNum = parseSpokenNumber(cleanTarget)
                if (parsedNum != null && numbersShowing && isPureNumberPhrase(cleanTarget)) {
                    return tapByNumber(parsedNum.toString())
                }
                val ordinalIdx = parseOrdinalListIndex(cleanTarget)
                if (ordinalIdx != null) {
                    return tapListItem(ordinalIdx.toString())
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
                if (node.isEditable) {
                    node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
                }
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
            "read_screen", "read", "screen_text", "scan_screen" -> {
                showStatusPill("Scanning screen...", Color.parseColor("#60A5FA"))
                val text = readScreenText(getActiveAppRoot())
                if (text.isBlank()) {
                    false to "No readable elements found on this screen."
                } else {
                    true to text
                }
            }
            "tap_element", "tap_id", "click_id" -> {
                showStatusPill("Tapping...", Color.parseColor("#60A5FA"))
                tapIndexedElement(target)
            }
            "find_and_tap", "scroll_and_tap", "find_tap" -> {
                if (target.isBlank()) {
                    false to "Tell me what button or option to find."
                } else {
                    showStatusPill("Finding $target...", Color.parseColor("#60A5FA"))
                    performFindAndTap(target)
                }
            }
            "wait", "wait_loading", "pause_step" -> {
                val ms = target.trim().toLongOrNull()?.coerceIn(400L, 3500L) ?: 1200L
                showStatusPill("Waiting...", Color.parseColor("#FBBF24"))
                try { Thread.sleep(ms) } catch (_: InterruptedException) {}
                true to "Waited ${ms}ms."
            }
            "press_enter", "enter", "submit", "search_submit" -> {
                showStatusPill("Searching...", Color.parseColor("#FBBF24"))
                val ok = pressEnterOrSearch()
                if (ok && numbersShowing) scheduleNumberRefresh(900L)
                ok to if (ok) "Pressed Enter/Search." else "Could not find Search/Enter key."
            }
            "backspace", "delete", "delete_char", "del", "erase" -> {
                val count = target.trim().toIntOrNull()?.coerceIn(1, 30) ?: 1
                showStatusPill("Deleting...", Color.parseColor("#F87171"))
                val ok = performBackspace(count)
                ok to if (ok) "Deleted $count character(s)." else "Could not find text box or Backspace key."
            }
            "delete_word", "erase_word" -> {
                showStatusPill("Deleting word...", Color.parseColor("#F87171"))
                val ok = performDeleteWord()
                ok to if (ok) "Deleted last word." else "Could not delete word."
            }
            "clear_text", "delete_all", "erase_all", "clear" -> {
                showStatusPill("Clearing text...", Color.parseColor("#F87171"))
                val ok = performClearText()
                ok to if (ok) "Cleared text." else "Could not clear text."
            }
            "take_photo", "shutter", "capture_photo" -> {
                showStatusPill("Taking photo...", Color.parseColor("#34D399"))
                // If camera is still launching from Aira, wait briefly so we never tap Aira's own UI.
                waitForCameraReady(maxWaitMs = 1500L)
                val ok = tapCameraShutter()
                ok to if (ok) "Captured photo." else "Could not find camera shutter button."
            }
            "switch_camera", "selfie_camera", "front_camera", "flip_camera" -> {
                showStatusPill("Switching camera...", Color.parseColor("#60A5FA"))
                waitForCameraReady(maxWaitMs = 1500L)
                val ok = tapSwitchCameraButton()
                ok to if (ok) "Switched camera." else "Could not find camera switch button."
            }
            "open_last_photo", "open_photo", "view_photo", "latest_photo" -> {
                showStatusPill("Opening photo...", Color.parseColor("#34D399"))
                val ok = openLastPhotoThumbnail()
                ok to if (ok) "Opened latest photo." else "Could not open latest photo."
            }
            "hide_pill" -> {
                hideStatusPill()
                true to "Status pill hidden."
            }
            "media_pause", "pause", "pause_music" -> {
                val ok = sendMediaKey(KeyEvent.KEYCODE_MEDIA_PAUSE)
                showStatusPill("Paused", Color.parseColor("#60A5FA"))
                ok to if (ok) "Paused." else "Could not pause media."
            }
            "media_play", "media_resume", "resume", "resume_music" -> {
                val ok = sendMediaKey(KeyEvent.KEYCODE_MEDIA_PLAY)
                showStatusPill("Playing", Color.parseColor("#34D399"))
                ok to if (ok) "Resumed." else "Could not resume media."
            }
            "media_next", "next_song", "skip" -> {
                val ok = sendMediaKey(KeyEvent.KEYCODE_MEDIA_NEXT)
                showStatusPill("Next track", Color.parseColor("#60A5FA"))
                ok to if (ok) "Skipped to next." else "Could not skip track."
            }
            "media_prev", "previous_song", "prev_song" -> {
                val ok = sendMediaKey(KeyEvent.KEYCODE_MEDIA_PREVIOUS)
                showStatusPill("Previous track", Color.parseColor("#60A5FA"))
                ok to if (ok) "Went to previous." else "Could not go to previous."
            }
            "volume_up" -> {
                adjustSystemVolume(AudioManager.ADJUST_RAISE)
                true to "Volume up."
            }
            "volume_down" -> {
                adjustSystemVolume(AudioManager.ADJUST_LOWER)
                true to "Volume down."
            }
            "volume_mute", "mute" -> {
                adjustSystemVolume(AudioManager.ADJUST_TOGGLE_MUTE)
                true to "Toggled mute."
            }
            "append_text", "add_text" -> {
                if (target.isBlank()) {
                    false to "Tell me what text to add."
                } else {
                    showStatusPill("Typing...", Color.parseColor("#A78BFA"))
                    val ok = performAppendText(target)
                    ok to if (ok) "Added text." else "No text box found on screen."
                }
            }
            "newline", "new_line", "next_line" -> {
                val ok = performAppendText("\n", addSpaceIfNeeded = false)
                ok to if (ok) "Added new line." else "No text box found on screen."
            }
            "select_all" -> {
                val ok = performSelectAll()
                ok to if (ok) "Selected all text." else "No text box found to select."
            }
            "copy_text", "copy" -> {
                showStatusPill("Copying...", Color.parseColor("#60A5FA"))
                val ok = performCopyText()
                ok to if (ok) "Copied to clipboard." else "Nothing found to copy."
            }
            "paste_text", "paste" -> {
                showStatusPill("Pasting...", Color.parseColor("#A78BFA"))
                val ok = performPasteText()
                ok to if (ok) "Pasted from clipboard." else "Clipboard is empty or no text box found."
            }
            "hide_keyboard", "close_keyboard", "dismiss_keyboard" -> {
                val ok = performHideKeyboard()
                ok to if (ok) "Closed keyboard." else "Keyboard is already closed."
            }
            "screenshot", "take_screenshot" -> {
                showStatusPill("Screenshot...", Color.parseColor("#34D399"))
                val ok = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    hideStatusPill()
                    try { Thread.sleep(140L) } catch (_: InterruptedException) {}
                    performGlobalAction(GLOBAL_ACTION_TAKE_SCREENSHOT)
                } else {
                    false
                }
                ok to if (ok) "Screenshot taken." else "Screenshot requires Android 9 or higher."
            }
            "notifications", "open_notifications", "notification_shade" -> {
                val ok = performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)
                ok to if (ok) "Opened notifications." else "Could not open notifications."
            }
            "quick_settings", "control_center", "quick_panel" -> {
                val ok = performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS)
                ok to if (ok) "Opened quick settings." else "Could not open quick settings."
            }
            "lock_screen", "lock_phone", "screen_off" -> {
                val ok = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    hideStatusPill()
                    performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN)
                } else {
                    false
                }
                ok to if (ok) "Locked screen." else "Lock screen requires Android 9 or higher."
            }
            "power_dialog", "power_menu" -> {
                val ok = performGlobalAction(GLOBAL_ACTION_POWER_DIALOG)
                ok to if (ok) "Opened power menu." else "Could not open power menu."
            }
            "split_screen" -> {
                val ok = performGlobalAction(GLOBAL_ACTION_TOGGLE_SPLIT_SCREEN)
                ok to if (ok) "Toggled split screen." else "Split screen not available here."
            }
            "close_app", "close_this_app", "exit_app" -> {
                showStatusPill("Closing app...", Color.parseColor("#F87171"))
                val openedRecents = performGlobalAction(GLOBAL_ACTION_RECENTS)
                if (openedRecents) {
                    try { Thread.sleep(360L) } catch (_: InterruptedException) {}
                    performSwipe("down")
                    try { Thread.sleep(220L) } catch (_: InterruptedException) {}
                    performGlobalAction(GLOBAL_ACTION_HOME)
                }
                openedRecents to if (openedRecents) "Closed app." else "Could not close app."
            }
            "long_press", "press_and_hold", "hold" -> {
                showStatusPill("Holding...", Color.parseColor("#60A5FA"))
                performLongPressTarget(target)
            }
            "double_tap", "double_click" -> {
                showStatusPill("Double tapping...", Color.parseColor("#F472B6"))
                performDoubleTapTarget(target)
            }
            "zoom_in", "pinch_out" -> {
                showStatusPill("Zooming in...", Color.parseColor("#38BDF8"))
                val ok = performPinchZoom(zoomIn = true)
                ok to if (ok) "Zoomed in." else "Zoom failed."
            }
            "zoom_out", "pinch_in" -> {
                showStatusPill("Zooming out...", Color.parseColor("#38BDF8"))
                val ok = performPinchZoom(zoomIn = false)
                ok to if (ok) "Zoomed out." else "Zoom failed."
            }
            "scroll_top", "go_top", "scroll_to_top" -> {
                showStatusPill("Scrolling top...", Color.parseColor("#38BDF8"))
                repeat(4) {
                    performSwipe("up")
                    try { Thread.sleep(160L) } catch (_: InterruptedException) {}
                }
                true to "Scrolled to top."
            }
            "scroll_bottom", "go_bottom", "scroll_to_bottom" -> {
                showStatusPill("Scrolling bottom...", Color.parseColor("#38BDF8"))
                repeat(4) {
                    performSwipe("down")
                    try { Thread.sleep(160L) } catch (_: InterruptedException) {}
                }
                true to "Scrolled to bottom."
            }
            "open_settings", "settings_panel" -> {
                val ok = openSystemSettingsPage(target)
                ok to if (ok) "Opened settings." else "Could not open that settings page."
            }
            "ringer_silent", "silent_mode" -> {
                val ok = setRingerModeSafe(AudioManager.RINGER_MODE_SILENT)
                ok to if (ok) "Phone set to silent." else "Opened sound settings for silent mode."
            }
            "ringer_vibrate", "vibrate_mode" -> {
                val ok = setRingerModeSafe(AudioManager.RINGER_MODE_VIBRATE)
                ok to if (ok) "Phone set to vibrate." else "Opened sound settings for vibrate mode."
            }
            "ringer_normal", "ring_mode", "unmute_ringer" -> {
                val ok = setRingerModeSafe(AudioManager.RINGER_MODE_NORMAL)
                ok to if (ok) "Ringer set to normal." else "Opened sound settings."
            }
            else -> false to "Unknown screen action."
        }
    }

    private fun tapListItem(raw: String): Pair<Boolean, String> {
        val index = parseOrdinalListIndex(raw) ?: parseSpokenNumber(raw)
            ?: return false to "Tell me which item number to open (for example, 1st, 2nd, or 3rd)."

        val rows = collectListRows(getActiveAppRoot())
        if (rows.isEmpty()) {
            return false to "Could not find a list of chats or items on this screen."
        }
        if (index < 1 || index > rows.size) {
            return false to "Only ${rows.size} items are visible on screen right now."
        }

        val chosen = rows[index - 1]
        val lowerLabel = chosen.label.lowercase()
        if (DANGEROUS_TAP_WORDS.any { lowerLabel.contains(it) }) {
            return false to "For safety, please tap item $index yourself."
        }

        // For wide list rows, tap slightly right of center (avoids left DP/checkbox & right 3-dot menu).
        // For grid cards (Amazon/Flipkart/Gallery), tap exact center.
        val screenW = resources.displayMetrics.widthPixels
        val tapX = if (chosen.rect.width() >= (screenW * 0.60f).toInt()) {
            chosen.rect.left + chosen.rect.width() * 0.56f
        } else {
            chosen.rect.exactCenterX()
        }
        val tapY = chosen.rect.exactCenterY()
        val nativeClicked = chosen.node.performAction(AccessibilityNodeInfo.ACTION_CLICK) ||
            clickNodeOrParent(chosen.node)
        val clicked = if (nativeClicked) {
            showPointerPulse(tapX, tapY)
            true
        } else {
            performTap(tapX, tapY)
        }
        if (clicked && numbersShowing) {
            scheduleNumberRefresh(900L)
        }
        val shortLabel = chosen.label.take(40)
        return clicked to if (clicked) {
            if (shortLabel.isNotEmpty()) "Opened #$index ($shortLabel)." else "Opened item #$index."
        } else {
            "Could not open item #$index."
        }
    }

    private fun collectListRows(root: AccessibilityNodeInfo?): List<ListRowTarget> {
        if (root == null) return emptyList()
        val dm = resources.displayMetrics
        val screenW = dm.widthPixels
        val screenH = dm.heightPixels
        val density = dm.density

        // 1. Find the main vertical scrollable list container (e.g., WhatsApp search RecyclerView).
        val listContainers = mutableListOf<Pair<Long, AccessibilityNodeInfo>>()
        val scanStack = ArrayDeque<AccessibilityNodeInfo>()
        scanStack.addLast(root)
        var scanned = 0
        while (scanStack.isNotEmpty() && scanned < 450) {
            val node = scanStack.removeLast()
            scanned++
            if (node.isVisibleToUser && node.isScrollable) {
                val cls = node.className?.toString().orEmpty().lowercase()
                val isHorizontal = cls.contains("viewpager") || cls.contains("horizontalscrollview")
                if (!isHorizontal) {
                    val r = Rect()
                    node.getBoundsInScreen(r)
                    if (r.width() >= (screenW * 0.65f).toInt() && r.height() >= (screenH * 0.20f).toInt()) {
                        val area = r.width().toLong() * r.height().toLong()
                        listContainers.add(area to node)
                    }
                }
            }
            for (i in node.childCount - 1 downTo 0) {
                val child = node.getChild(i)
                if (child != null) scanStack.addLast(child)
            }
        }

        val container = listContainers.maxByOrNull { it.first }?.second ?: root
        val containerRect = Rect()
        container.getBoundsInScreen(containerRect)
        val effectiveW = containerRect.width().coerceAtLeast((screenW * 0.7f).toInt())
        // Support 1-column lists (WhatsApp, YouTube, Gmail, Settings, Contacts, Chrome)
        // AND 2-column / 3-column grids (Amazon, Flipkart, Meesho, Instagram, Gallery),
        // while still ignoring small icons (DP photos, 3-dot menus, like/share buttons < 26% width).
        val minItemW = (effectiveW * 0.27f).toInt()
        val minItemH = (42f * density).toInt()
        val maxItemH = (screenH * 0.62f).toInt().coerceAtLeast((360f * density).toInt())
        // Skip top app-bar / search-bar band when falling back to root.
        val minTopY = if (container === root) (screenH * 0.14f).toInt() else (containerRect.top - (8f * density).toInt())
        val maxBottomY = (screenH * 0.94f).toInt()

        val candidates = mutableListOf<ListRowTarget>()
        val rowStack = ArrayDeque<AccessibilityNodeInfo>()
        rowStack.addLast(container)
        var visited = 0
        while (rowStack.isNotEmpty() && visited < 650) {
            val node = rowStack.removeLast()
            visited++
            if (node !== container && node.isVisibleToUser && !node.isPassword && !node.isEditable) {
                val cls = node.className?.toString().orEmpty().lowercase()
                val isContainerClass = cls.contains("recyclerview") || cls.contains("listview") ||
                    cls.contains("scrollview") || cls.contains("viewpager")
                if (!isContainerClass && node.isClickable) {
                    val r = Rect()
                    node.getBoundsInScreen(r)
                    val w = r.width()
                    val h = r.height()
                    val isFullScreenWrapper = w >= (screenW * 0.95f).toInt() && h >= (screenH * 0.60f).toInt()
                    val inBounds = r.top >= minTopY && r.bottom <= maxBottomY && r.left >= -8 && r.right <= screenW + 12
                    if (!isFullScreenWrapper && inBounds && w >= minItemW && h in minItemH..maxItemH && !containsEditableDescendant(node)) {
                        val label = extractNodeSummaryText(node)
                        val isImageTile = cls.contains("image") || w >= (effectiveW * 0.28f).toInt() && h >= (80f * density).toInt()
                        if (label.isNotEmpty() || isImageTile) {
                            candidates.add(ListRowTarget(node, r, label))
                        }
                    }
                }
            }
            for (i in node.childCount - 1 downTo 0) {
                val child = node.getChild(i)
                if (child != null) rowStack.addLast(child)
            }
        }

        // 2. Deduplicate nested wrappers / inner buttons using 2D bounding-box overlap
        //    (keeps outer card/row while preserving side-by-side 2-column & 3-column grid cards).
        val byAreaDesc = candidates.sortedByDescending { it.rect.width().toLong() * it.rect.height().toLong() }
        val deduped = mutableListOf<ListRowTarget>()
        for (cand in byAreaDesc) {
            val overlapsExisting = deduped.any { prev ->
                val ix1 = maxOf(prev.rect.left, cand.rect.left)
                val iy1 = maxOf(prev.rect.top, cand.rect.top)
                val ix2 = minOf(prev.rect.right, cand.rect.right)
                val iy2 = minOf(prev.rect.bottom, cand.rect.bottom)
                val iw = (ix2 - ix1).coerceAtLeast(0)
                val ih = (iy2 - iy1).coerceAtLeast(0)
                val interArea = iw.toLong() * ih.toLong()
                val candArea = (cand.rect.width().toLong() * cand.rect.height().toLong()).coerceAtLeast(1L)
                val prevArea = (prev.rect.width().toLong() * prev.rect.height().toLong()).coerceAtLeast(1L)
                val minArea = minOf(candArea, prevArea)
                interArea * 100L >= minArea * 45L
            }
            if (!overlapsExisting) {
                deduped.add(cand)
            }
        }

        // 3. Sort in exact visual reading order: top-to-bottom row band, then left-to-right.
        val rowBandPx = (40f * density).toInt().coerceAtLeast(1)
        return deduped.sortedWith(compareBy<ListRowTarget>({ it.rect.top / rowBandPx }, { it.rect.left }))
    }

    private fun containsEditableDescendant(root: AccessibilityNodeInfo): Boolean {
        val stack = ArrayDeque<AccessibilityNodeInfo>()
        stack.addLast(root)
        var checked = 0
        while (stack.isNotEmpty() && checked < 25) {
            val n = stack.removeLast()
            checked++
            if (n.isEditable) return true
            for (i in 0 until n.childCount) {
                val c = n.getChild(i)
                if (c != null) stack.addLast(c)
            }
        }
        return false
    }

    private fun extractNodeSummaryText(root: AccessibilityNodeInfo): String {
        val parts = mutableListOf<String>()
        val stack = ArrayDeque<AccessibilityNodeInfo>()
        stack.addLast(root)
        var checked = 0
        while (stack.isNotEmpty() && checked < 30 && parts.size < 3) {
            val n = stack.removeLast()
            checked++
            val t = n.text?.toString()?.trim().orEmpty()
            val d = n.contentDescription?.toString()?.trim().orEmpty()
            if (t.isNotEmpty() && t !in parts) parts.add(t)
            else if (d.isNotEmpty() && d !in parts) parts.add(d)
            for (i in n.childCount - 1 downTo 0) {
                val c = n.getChild(i)
                if (c != null) stack.addLast(c)
            }
        }
        return parts.joinToString(" - ").trim()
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
        val bandPx = (36f * dm.density).toInt().coerceAtLeast(1)
        val rawTargets = mutableListOf<Pair<Rect, String>>()
        val usedCenters = mutableListOf<Pair<Int, Int>>()

        val stack = ArrayDeque<AccessibilityNodeInfo>()
        stack.addLast(root)
        var visited = 0

        while (stack.isNotEmpty() && visited < 450 && rawTargets.size < 30) {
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
                        rawTargets.add(rect to label)
                    }
                }
            }

            for (i in node.childCount - 1 downTo 0) {
                val child = node.getChild(i)
                if (child != null) stack.addLast(child)
            }
        }

        // Assign badges in clean top-to-bottom, left-to-right visual reading order.
        val sorted = rawTargets.sortedWith(compareBy<Pair<Rect, String>>({ it.first.top / bandPx }, { it.first.left }))
        return sorted.mapIndexed { idx, (rect, label) ->
            NumberedTarget(idx + 1, rect, label)
        }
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

    private fun getNodeHint(node: AccessibilityNodeInfo): String {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            node.hintText?.toString()?.trim().orEmpty()
        } else {
            ""
        }
    }

    private fun isSearchQuery(rawLower: String, qLower: String): Boolean {
        val searchWords = listOf("search", "సెర్చ్", "వెతుకు", "find", "lookup")
        return searchWords.any { qLower == it || rawLower == it || rawLower == "$it bar" || rawLower == "$it box" || rawLower == "$it icon" || rawLower == "$it button" || rawLower == "$it field" }
    }

    private fun findSearchTarget(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val dm = resources.displayMetrics
        val topBandLimit = (dm.heightPixels * 0.36f).toInt()

        val topLabeled = mutableListOf<Pair<Int, AccessibilityNodeInfo>>()
        val topEditable = mutableListOf<Pair<Int, AccessibilityNodeInfo>>()
        val anywhereLabeled = mutableListOf<Pair<Int, AccessibilityNodeInfo>>()

        val stack = ArrayDeque<AccessibilityNodeInfo>()
        stack.addLast(root)
        var visited = 0

        while (stack.isNotEmpty() && visited < 750) {
            val node = stack.removeLast()
            visited++
            if (node.isVisibleToUser && !node.isPassword) {
                val r = Rect()
                node.getBoundsInScreen(r)
                if (r.width() >= 24 && r.height() >= 24) {
                    val tLow = node.text?.toString()?.trim().orEmpty().lowercase()
                    val dLow = node.contentDescription?.toString()?.trim().orEmpty().lowercase()
                    val hLow = getNodeHint(node).lowercase()
                    val idLow = node.viewIdResourceName?.substringAfterLast('/')?.lowercase().orEmpty()

                    val textLooksLikeSearch = listOf(tLow, dLow, hLow).any { s ->
                        s.contains("search") || s.contains("సెర్చ్") || s.contains("ask meta ai") ||
                            s.contains("type web address") || s.contains("search or type")
                    }
                    val idLooksLikeSearch = idLow.contains("search_bar") || idLow.contains("search_box") ||
                        idLow.contains("open_search") || idLow.contains("search_plate") ||
                        idLow.contains("search_src") || idLow.contains("menu_search") ||
                        idLow.contains("action_search") || idLow.contains("url_bar") ||
                        idLow == "search" || idLow == "search_button"

                    val isTop = r.top <= topBandLimit
                    if (textLooksLikeSearch || idLooksLikeSearch) {
                        if (isTop) {
                            topLabeled.add(r.top to node)
                        } else {
                            anywhereLabeled.add(r.top to node)
                        }
                    } else if (isTop && node.isEditable) {
                        topEditable.add(r.top to node)
                    }
                }
            }
            for (i in node.childCount - 1 downTo 0) {
                val child = node.getChild(i)
                if (child != null) stack.addLast(child)
            }
        }
        return topLabeled.minByOrNull { it.first }?.second
            ?: topEditable.minByOrNull { it.first }?.second
            ?: anywhereLabeled.minByOrNull { it.first }?.second
    }

    private fun findBestNode(root: AccessibilityNodeInfo?, query: String): AccessibilityNodeInfo? {
        if (root == null) return null
        val rawLower = query.trim().lowercase()
        val qLower = stripUiFillerWords(query)
        val qNorm = normalize(qLower)

        // Universal Search Bar detection across Phone, Messages, WhatsApp, Contacts, Settings, Chrome, YouTube, etc.
        if (isSearchQuery(rawLower, qLower)) {
            findSearchTarget(root)?.let { return it }
        }

        val wantsInputField = listOf("search", "type", "input", "box", "field", "message", "సెర్చ్").any { rawLower.contains(it) }

        val exactMatches = mutableListOf<Pair<Int, AccessibilityNodeInfo>>()
        val partialMatches = mutableListOf<Pair<Int, AccessibilityNodeInfo>>()

        val stack = ArrayDeque<AccessibilityNodeInfo>()
        stack.addLast(root)
        var visited = 0

        while (stack.isNotEmpty() && visited < 750) {
            val node = stack.removeLast()
            visited++

            val text = node.text?.toString()?.trim().orEmpty()
            val desc = node.contentDescription?.toString()?.trim().orEmpty()
            val hint = getNodeHint(node)
            val skipEditable = node.isEditable && !wantsInputField
            if (node.isVisibleToUser && !node.isPassword && !skipEditable && (text.isNotEmpty() || desc.isNotEmpty() || hint.isNotEmpty())) {
                val tLow = text.lowercase()
                val dLow = desc.lowercase()
                val hLow = hint.lowercase()
                val tNorm = normalize(tLow)
                val dNorm = normalize(dLow)
                val hNorm = normalize(hLow)
                val r = Rect()
                node.getBoundsInScreen(r)

                if (tLow == qLower || dLow == qLower || hLow == qLower ||
                    (qNorm.isNotEmpty() && (tNorm == qNorm || dNorm == qNorm || hNorm == qNorm))
                ) {
                    exactMatches.add(r.top to node)
                } else if (tLow.contains(qLower) || dLow.contains(qLower) || hLow.contains(qLower) ||
                    (qNorm.length >= 2 && (tNorm.contains(qNorm) || dNorm.contains(qNorm) || hNorm.contains(qNorm)))
                ) {
                    partialMatches.add(r.top to node)
                }
            }

            // Push children in reverse so stack pops in top-to-bottom visual order.
            for (i in node.childCount - 1 downTo 0) {
                val child = node.getChild(i)
                if (child != null) stack.addLast(child)
            }
        }
        return exactMatches.minByOrNull { it.first }?.second
            ?: partialMatches.minByOrNull { it.first }?.second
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


    private fun findActiveEditableNode(): AccessibilityNodeInfo? {
        val root = getActiveAppRoot() ?: return null
        val focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        if (focused != null && !focused.isPassword && (focused.isEditable || focused.className?.toString()?.contains("EditText", true) == true)) {
            return focused
        }
        return findEditableNode(root)
    }

    private fun readEditableText(node: AccessibilityNodeInfo): String? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && node.isShowingHintText) {
            return ""
        }
        return node.text?.toString()
    }

    private fun setNodeTextAndCursorEnd(node: AccessibilityNodeInfo, newText: String, cursorPos: Int = newText.length): Boolean {
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, newText)
        }
        val ok = node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        if (ok) {
            val safePos = cursorPos.coerceIn(0, newText.length)
            val selArgs = Bundle().apply {
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, safePos)
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, safePos)
            }
            node.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, selArgs)
        }
        return ok
    }

    private fun tapSoftKeyboardBackspace(times: Int): Boolean {
        return try {
            val allWindows = windows ?: return false
            val imeWin = allWindows.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD } ?: return false
            val imeRoot = imeWin.root ?: return false
            val hints = listOf("backspace", "delete", "del", "erase", "remove", "clear")
            var targetKey: AccessibilityNodeInfo? = null
            val stack = ArrayDeque<AccessibilityNodeInfo>()
            stack.addLast(imeRoot)
            var visited = 0
            while (stack.isNotEmpty() && visited < 180) {
                val n = stack.removeLast()
                visited++
                val desc = n.contentDescription?.toString().orEmpty().lowercase()
                val txt = n.text?.toString().orEmpty().lowercase()
                val vid = n.viewIdResourceName?.lowercase().orEmpty()
                val isMatch = hints.any { h -> desc.contains(h) || txt == h || vid.contains(h) }
                if (isMatch && (n.isClickable || n.parent?.isClickable == true)) {
                    targetKey = if (n.isClickable) n else n.parent
                    break
                }
                for (i in n.childCount - 1 downTo 0) {
                    val ch = n.getChild(i)
                    if (ch != null) stack.addLast(ch)
                }
            }
            if (targetKey == null) return false
            var anyOk = false
            repeat(times.coerceIn(1, 20)) {
                val r = Rect()
                targetKey.getBoundsInScreen(r)
                val tapped = if (r.width() > 6 && r.height() > 6) {
                    performFirmTap(r.exactCenterX(), r.exactCenterY(), 75L)
                } else {
                    targetKey.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                }
                if (tapped) anyOk = true
                if (times > 1) {
                    try { Thread.sleep(65L) } catch (_: InterruptedException) {}
                }
            }
            anyOk
        } catch (_: Exception) {
            false
        }
    }

    private fun performBackspace(count: Int = 1): Boolean {
        val node = findActiveEditableNode()
        if (node != null && !node.isPassword) {
            val current = readEditableText(node)
            if (current != null && current.isNotEmpty()) {
                val selStart = node.textSelectionStart
                val selEnd = node.textSelectionEnd
                val (newText, newCursor) = if (selStart >= 0 && selEnd > selStart && selEnd <= current.length) {
                    current.removeRange(selStart, selEnd) to selStart
                } else if (selStart > 0 && selStart <= current.length) {
                    val cutFrom = (selStart - count).coerceAtLeast(0)
                    current.removeRange(cutFrom, selStart) to cutFrom
                } else {
                    val keep = (current.length - count).coerceAtLeast(0)
                    current.substring(0, keep) to keep
                }
                if (setNodeTextAndCursorEnd(node, newText, newCursor)) {
                    return true
                }
            }
        }
        // Fallback: directly tap the Backspace key on the soft keyboard (works in WebViews / custom inputs)
        return tapSoftKeyboardBackspace(count)
    }

    private fun performDeleteWord(): Boolean {
        val node = findActiveEditableNode()
        if (node != null && !node.isPassword) {
            val current = readEditableText(node)
            if (!current.isNullOrEmpty()) {
                val trimmed = current.trimEnd()
                val lastSpace = trimmed.lastIndexOfAny(charArrayOf(' ', '\n', '\t'))
                val newText = if (lastSpace >= 0) trimmed.substring(0, lastSpace + 1) else ""
                if (setNodeTextAndCursorEnd(node, newText, newText.length)) {
                    return true
                }
            }
        }
        return tapSoftKeyboardBackspace(1)
    }

    private fun performClearText(): Boolean {
        val node = findActiveEditableNode()
        if (node != null && !node.isPassword) {
            if (setNodeTextAndCursorEnd(node, "", 0)) {
                return true
            }
        }
        return false
    }

    private fun performAppendText(extra: String, addSpaceIfNeeded: Boolean = true): Boolean {
        val node = findActiveEditableNode() ?: return false
        if (node.isPassword) return false
        val current = readEditableText(node).orEmpty()
        val combined = when {
            current.isEmpty() -> extra
            !addSpaceIfNeeded -> current + extra
            current.endsWith(" ") || current.endsWith("\n") || extra.startsWith(" ") -> current + extra
            else -> "$current $extra"
        }
        node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        return setNodeTextAndCursorEnd(node, combined, combined.length)
    }

    private fun performSelectAll(): Boolean {
        val node = findActiveEditableNode() ?: return false
        if (node.isPassword) return false
        val current = readEditableText(node).orEmpty()
        val args = Bundle().apply {
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, 0)
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, current.length)
        }
        return node.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, args)
    }

    private fun performCopyText(): Boolean {
        val node = findActiveEditableNode()
        if (node != null && !node.isPassword) {
            if (node.performAction(AccessibilityNodeInfo.ACTION_COPY)) return true
            val current = readEditableText(node).orEmpty()
            if (current.isNotEmpty()) {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("Aira", current))
                return true
            }
        }
        return false
    }

    private fun performPasteText(): Boolean {
        val node = findActiveEditableNode() ?: return false
        if (node.isPassword) return false
        node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        if (node.performAction(AccessibilityNodeInfo.ACTION_PASTE)) return true
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val clipText = cm.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString().orEmpty()
        if (clipText.isEmpty()) return false
        return performAppendText(clipText, addSpaceIfNeeded = false)
    }

    private fun performHideKeyboard(): Boolean {
        val hasIme = try {
            windows?.any { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD } == true
        } catch (_: Exception) {
            false
        }
        if (hasIme) {
            return performGlobalAction(GLOBAL_ACTION_BACK)
        }
        return false
    }

    private fun resolveTargetCenter(rawTarget: String): Pair<AccessibilityNodeInfo?, Pair<Float, Float>?> {
        val clean = rawTarget.trim()
        if (clean.isEmpty()) {
            val dm = resources.displayMetrics
            return null to (dm.widthPixels * 0.5f to dm.heightPixels * 0.48f)
        }
        val numId = Regex("^\\d+$").find(clean)?.value?.toIntOrNull()
        if (numId != null) {
            val elem = lastUiMap.firstOrNull { it.id == numId }
            if (elem != null) {
                val hit = findClickableNodeAt(getActiveAppRoot(), elem.rect.centerX(), elem.rect.centerY())
                return hit to (elem.rect.exactCenterX() to elem.rect.exactCenterY())
            }
        }
        val node = findBestNode(getActiveAppRoot(), clean) ?: return null to null
        val r = Rect()
        node.getBoundsInScreen(r)
        return node to (r.exactCenterX() to r.exactCenterY())
    }

    private fun performLongPressTarget(rawTarget: String): Pair<Boolean, String> {
        val lower = rawTarget.trim().lowercase()
        if (DANGEROUS_TAP_WORDS.any { lower.contains(it) }) {
            return false to "For safety, please press '$rawTarget' yourself."
        }
        val (node, coords) = resolveTargetCenter(rawTarget)
        if (node != null && node.isLongClickable) {
            if (node.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK)) {
                return true to "Long pressed."
            }
        }
        val pt = coords ?: return false to "Could not find '$rawTarget' to long press."
        val ok = performFirmTap(pt.first, pt.second, 680L)
        return ok to if (ok) "Long pressed." else "Long press failed."
    }

    private fun performDoubleTapTarget(rawTarget: String): Pair<Boolean, String> {
        val lower = rawTarget.trim().lowercase()
        if (DANGEROUS_TAP_WORDS.any { lower.contains(it) }) {
            return false to "For safety, please tap '$rawTarget' yourself."
        }
        val (_, coords) = resolveTargetCenter(rawTarget)
        val pt = coords ?: return false to "Could not find '$rawTarget' to double tap."
        val ok1 = performFirmTap(pt.first, pt.second, 55L)
        try { Thread.sleep(95L) } catch (_: InterruptedException) {}
        val ok2 = performFirmTap(pt.first, pt.second, 55L)
        val ok = ok1 && ok2
        return ok to if (ok) "Double tapped." else "Double tap failed."
    }

    private fun performPinchZoom(zoomIn: Boolean): Boolean {
        val dm = resources.displayMetrics
        val cx = dm.widthPixels * 0.5f
        val cy = dm.heightPixels * 0.48f
        val near = dm.widthPixels * 0.08f
        val far = dm.widthPixels * 0.30f
        val startOffset = if (zoomIn) near else far
        val endOffset = if (zoomIn) far else near

        val p1 = Path().apply {
            moveTo(cx - startOffset, cy - startOffset * 0.5f)
            lineTo(cx - endOffset, cy - endOffset * 0.5f)
        }
        val p2 = Path().apply {
            moveTo(cx + startOffset, cy + startOffset * 0.5f)
            lineTo(cx + endOffset, cy + endOffset * 0.5f)
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(p1, 0L, 280L))
            .addStroke(GestureDescription.StrokeDescription(p2, 0L, 280L))
            .build()
        mainHandler.post { dispatchGesture(gesture, null, mainHandler) }
        return true
    }

    private fun openSystemSettingsPage(rawKind: String): Boolean {
        val k = rawKind.trim().lowercase()
        val action = when {
            k.contains("wifi") || k.contains("wi-fi") || k.contains("internet") ->
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) Settings.Panel.ACTION_INTERNET_CONNECTIVITY else Settings.ACTION_WIFI_SETTINGS
            k.contains("bluetooth") -> Settings.ACTION_BLUETOOTH_SETTINGS
            k.contains("bright") || k.contains("display") || k.contains("screen") -> Settings.ACTION_DISPLAY_SETTINGS
            k.contains("sound") || k.contains("volume") || k.contains("ring") ->
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) Settings.Panel.ACTION_VOLUME else Settings.ACTION_SOUND_SETTINGS
            k.contains("battery") -> Settings.ACTION_BATTERY_SAVER_SETTINGS
            k.contains("airplane") || k.contains("flight") -> Settings.ACTION_AIRPLANE_MODE_SETTINGS
            k.contains("location") || k.contains("gps") -> Settings.ACTION_LOCATION_SOURCE_SETTINGS
            k.contains("data") || k.contains("sim") || k.contains("network") -> Settings.ACTION_DATA_ROAMING_SETTINGS
            k.contains("hotspot") || k.contains("tether") -> Settings.ACTION_WIRELESS_SETTINGS
            k.contains("app") -> Settings.ACTION_APPLICATION_SETTINGS
            else -> Settings.ACTION_SETTINGS
        }
        return try {
            val intent = Intent(action).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
            startActivity(intent)
            true
        } catch (_: Exception) {
            try {
                val fallback = Intent(Settings.ACTION_SETTINGS).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
                startActivity(fallback)
                true
            } catch (_: Exception) {
                false
            }
        }
    }

    private fun setRingerModeSafe(mode: Int): Boolean {
        return try {
            val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
            am.ringerMode = mode
            true
        } catch (_: SecurityException) {
            openSystemSettingsPage("sound")
            false
        } catch (_: Exception) {
            false
        }
    }

    private fun findEditableNode(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val stack = ArrayDeque<AccessibilityNodeInfo>()
        stack.addLast(root)
        var visited = 0
        while (stack.isNotEmpty() && visited < 250) {
            val node = stack.removeLast()
            visited++
            if (node.isEditable && !node.isPassword) return node
            for (i in node.childCount - 1 downTo 0) {
                val child = node.getChild(i)
                if (child != null) stack.addLast(child)
            }
        }
        return null
    }

    private fun clickNodeOrParent(startNode: AccessibilityNodeInfo): Boolean {
        var cur: AccessibilityNodeInfo? = startNode
        var depth = 0
        while (cur != null && depth < 8) {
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
            for (i in node.childCount - 1 downTo 0) {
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
            for (i in node.childCount - 1 downTo 0) {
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

    private fun tapIndexedElement(raw: String): Pair<Boolean, String> {
        val id = Regex("\\d+").find(raw.trim())?.value?.toIntOrNull()
            ?: return false to "Give a valid element ID from read_screen."
        val elem = lastUiMap.firstOrNull { it.id == id }
            ?: return false to "Element #$id not found. Call read_screen again."
        val low = elem.label.lowercase()
        if (DANGEROUS_TAP_WORDS.any { low.contains(it) }) {
            return false to "For safety, please tap '${elem.label}' yourself."
        }
        val cx = elem.rect.exactCenterX()
        val cy = elem.rect.exactCenterY()
        val hit = findClickableNodeAt(getActiveAppRoot(), cx.toInt(), cy.toInt())
        val ok = if (hit != null && clickNodeOrParent(hit)) {
            showPointerPulse(cx, cy)
            true
        } else {
            performTap(cx, cy)
        }
        if (ok && numbersShowing) scheduleNumberRefresh(900L)
        return ok to if (ok) "Tapped #$id (${elem.label.take(30)})." else "Could not tap #$id."
    }

    fun getScreenSignature(): String {
        return try {
            val root = getActiveAppRoot() ?: return ""
            val pkg = root.packageName?.toString().orEmpty()
            val sample = lastUiMap.take(6).joinToString(",") { it.label.take(12) }
            "$pkg:${lastUiMap.size}:$sample"
        } catch (_: Exception) {
            ""
        }
    }

    private fun performFindAndTap(rawTarget: String): Pair<Boolean, String> {
        val clean = rawTarget.trim()
        val low = clean.lowercase()
        if (DANGEROUS_TAP_WORDS.any { low.contains(it) }) {
            return false to "For safety, please tap '$clean' yourself."
        }
        for (attempt in 0..5) {
            val root = getActiveAppRoot()
            val node = findBestNode(root, clean)
            if (node != null) {
                val r = Rect()
                node.getBoundsInScreen(r)
                val ok = if (clickNodeOrParent(node)) {
                    true
                } else if (r.width() > 6 && r.height() > 6) {
                    performFirmTap(r.exactCenterX(), r.exactCenterY(), 90L)
                } else {
                    false
                }
                if (ok) return true to "Found and tapped '$clean'."
            }
            if (attempt < 5) {
                performSmartScroll("down")
                try { Thread.sleep(360L) } catch (_: InterruptedException) {}
            }
        }
        return false to "Scrolled 5 times but could not find '$clean'."
    }

    fun captureQuickScreenSnapshot(settleMs: Long = 200L, maxChars: Int = 2200): String {
        return try {
            if (settleMs > 0L) {
                try { Thread.sleep(settleMs) } catch (_: InterruptedException) {}
            }
            if (isCurrentAppBlocked()) return ""
            val txt = readScreenText(getActiveAppRoot())
            if (txt.length > maxChars) txt.take(maxChars) else txt
        } catch (_: Exception) {
            ""
        }
    }

    private fun tapNormalizedXY(target: String, longPress: Boolean): Pair<Boolean, String> {
        val parts = target.replace("(", "").replace(")", "").split(",", " ", ";").mapNotNull { it.trim().toFloatOrNull() }
        if (parts.size < 2) return false to "Invalid tap_xy coordinates: $target"
        val nx = parts[0].coerceIn(0f, 1000f)
        val ny = parts[1].coerceIn(0f, 1000f)
        val dm = resources.displayMetrics
        val px = (nx / 1000f) * dm.widthPixels.toFloat()
        val py = (ny / 1000f) * dm.heightPixels.toFloat()
        val ok = if (longPress) {
            performLongPressAt(px, py)
        } else {
            performTap(px, py)
        }
        return ok to if (ok) "Tapped ($nx,$ny)" else "Tap failed ($nx,$ny)"
    }


    private fun performLongPressAt(x: Float, y: Float): Boolean {
        val path = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 650L)
        return dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null)
    }

    fun captureSafeScreenJpeg(): ByteArray? {
        if (AiraSafety.isPhoneLocked(this) || isCurrentAppBlocked()) return null
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        val latch = CountDownLatch(1)
        var jpegBytes: ByteArray? = null
        try {
            takeScreenshot(
                Display.DEFAULT_DISPLAY,
                mainExecutor,
                object : TakeScreenshotCallback {
                    override fun onSuccess(screenshot: ScreenshotResult) {
                        try {
                            val hw = Bitmap.wrapHardwareBuffer(screenshot.hardwareBuffer, screenshot.colorSpace)
                            if (hw != null) {
                                val soft = hw.copy(Bitmap.Config.ARGB_8888, false)
                                hw.recycle()
                                if (soft != null) {
                                    val maxW = 540
                                    val scaled = if (soft.width > maxW) {
                                        val h = (soft.height * maxW) / soft.width.coerceAtLeast(1)
                                        Bitmap.createScaledBitmap(soft, maxW, h.coerceAtLeast(1), true).also {
                                            if (it !== soft) soft.recycle()
                                        }
                                    } else soft
                                    val baos = ByteArrayOutputStream()
                                    scaled.compress(Bitmap.CompressFormat.JPEG, 55, baos)
                                    scaled.recycle()
                                    jpegBytes = baos.toByteArray()
                                }
                            }
                        } catch (_: Throwable) {
                        } finally {
                            try { screenshot.hardwareBuffer.close() } catch (_: Throwable) {}
                            latch.countDown()
                        }
                    }

                    override fun onFailure(errorCode: Int) {
                        latch.countDown()
                    }
                }
            )
            latch.await(1800L, TimeUnit.MILLISECONDS)
        } catch (_: Throwable) {
            return null
        }
        return jpegBytes
    }

    private fun performTypeAndEnter(query: String): Boolean {
        val root = getActiveAppRoot() ?: return false
        var editable = findActiveEditableNode()
        if (editable == null) {
            val searchNode = findSearchTarget(root)
            if (searchNode != null) {
                if (!clickNodeOrParent(searchNode)) {
                    val r = Rect()
                    searchNode.getBoundsInScreen(r)
                    if (r.width() > 6 && r.height() > 6) {
                        performTap(r.exactCenterX(), r.exactCenterY())
                    }
                }
                try { Thread.sleep(260L) } catch (_: InterruptedException) {}
                editable = findActiveEditableNode()
            }
        }
        val typed = if (editable != null && !editable.isPassword) {
            editable.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            setNodeTextAndCursorEnd(editable, query, query.length)
        } else {
            typeIntoFocusedField(query)
        }
        if (!typed) return false
        try { Thread.sleep(90L) } catch (_: InterruptedException) {}
        pressEnterOrSearch()
        return true
    }

    private fun readScreenText(root: AccessibilityNodeInfo?): String {
        if (root == null) {
            lastUiMap = emptyList()
            return ""
        }
        val dm = resources.displayMetrics
        val screenW = dm.widthPixels
        val screenH = dm.heightPixels
        val bandPx = (28f * dm.density).toInt().coerceAtLeast(1)

        val interactiveRaw = mutableListOf<IndexedElement>()
        val usedRects = mutableListOf<Rect>()
        val passiveTexts = mutableListOf<Pair<Int, String>>()
        val seenPassive = LinkedHashSet<String>()

        val stack = ArrayDeque<AccessibilityNodeInfo>()
        stack.addLast(root)
        var visited = 0
        while (stack.isNotEmpty() && visited < 850) {
            val node = stack.removeLast()
            visited++
            if (!node.isVisibleToUser || node.isPassword) continue

            val r = Rect()
            node.getBoundsInScreen(r)
            if (r.width() < 16 || r.height() < 16 || r.bottom < 0 || r.top > screenH) {
                for (i in node.childCount - 1 downTo 0) {
                    val c = node.getChild(i)
                    if (c != null) stack.addLast(c)
                }
                continue
            }

            val isInteractive = node.isClickable || node.isEditable || node.isCheckable
            val isFullScreen = r.width() >= (screenW * 0.96f).toInt() && r.height() >= (screenH * 0.85f).toInt()

            if (isInteractive && !isFullScreen && interactiveRaw.size < 65) {
                val cx = r.centerX()
                val cy = r.centerY()
                val duplicate = usedRects.any { prev ->
                    kotlin.math.abs(prev.centerX() - cx) < 24 && kotlin.math.abs(prev.centerY() - cy) < 24
                }
                if (!duplicate) {
                    val textVal = extractNodeSummaryText(node)
                    val idHint = node.viewIdResourceName?.substringAfterLast('/')
                        ?.replace("_", " ")
                        ?.trim()
                        .orEmpty()
                    val cornerTag = buildString {
                        append(when {
                            cy < screenH * 0.22f -> "top"
                            cy > screenH * 0.80f -> "bottom"
                            else -> "mid"
                        })
                        append("-")
                        append(when {
                            cx < screenW * 0.30f -> "left"
                            cx > screenW * 0.70f -> "right"
                            else -> "center"
                        })
                    }
                    val label = when {
                        textVal.isNotEmpty() -> textVal.take(52)
                        idHint.isNotEmpty() && idHint.length <= 32 -> "[icon:$idHint]"
                        r.width() <= (screenW * 0.28f).toInt() && r.height() <= (screenH * 0.16f).toInt() -> "[icon@$cornerTag]"
                        else -> ""
                    }
                    if (label.isNotEmpty()) {
                        val kind = when {
                            node.isEditable -> "INPUT"
                            node.isCheckable -> "TOGGLE"
                            r.width() >= (screenW * 0.65f).toInt() -> "ROW"
                            else -> "BTN"
                        }
                        usedRects.add(Rect(r))
                        interactiveRaw.add(IndexedElement(0, kind, label, Rect(r)))
                    }
                }
            } else {
                val t = node.text?.toString()?.trim().orEmpty().replace(Regex("\\s+"), " ")
                if (t.length in 2..90 && seenPassive.add(t.lowercase())) {
                    passiveTexts.add(r.top to t)
                }
            }

            for (i in node.childCount - 1 downTo 0) {
                val child = node.getChild(i)
                if (child != null) stack.addLast(child)
            }
        }

        // Assign stable IDs 1..N in clean top-to-bottom, left-to-right visual order
        val sortedInteractive = interactiveRaw
            .sortedWith(compareBy<IndexedElement>({ it.rect.top / bandPx }, { it.rect.left }))
            .mapIndexed { idx, el -> el.copy(id = idx + 1) }
        lastUiMap = sortedInteractive

        val sb = StringBuilder()
        val pkg = root.packageName?.toString().orEmpty()
        if (pkg.isNotEmpty()) sb.append("APP: ").append(pkg).append("\n")
        sb.append("INTERACTIVE (tap_element id OR tap_xy x,y on 0-1000 grid):\n")
        for (el in sortedInteractive) {
            val nx = ((el.rect.centerX() * 1000L) / screenW.coerceAtLeast(1)).coerceIn(0L, 1000L)
            val ny = ((el.rect.centerY() * 1000L) / screenH.coerceAtLeast(1)).coerceIn(0L, 1000L)
            val line = "[${el.id}] ${el.kind} ($nx,$ny): ${el.label}\n"
            if (sb.length + line.length > 2150) break
            sb.append(line)
        }
        val extraTexts = passiveTexts.sortedBy { it.first }.map { it.second }.take(20)
        if (extraTexts.isNotEmpty() && sb.length < 2150) {
            sb.append("TEXT: ")
            for (txt in extraTexts) {
                if (sb.length + txt.length + 3 > 2500) break
                sb.append(txt).append(" - ")
            }
        }
        return sb.toString().trim().removeSuffix("-").trim()
    }

    private fun pressEnterOrSearch(): Boolean {
        val root = getActiveAppRoot() ?: return false
        val focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        val inputNode = if (focused != null && !focused.isPassword) focused else findEditableNode(root)
        if (inputNode != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val imeEnter = AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id
            if (inputNode.performAction(imeEnter)) {
                return true
            }
        }
        // Fallback 1: look for a visible Search / Go / Submit / Done action button on screen
        val actionKeywords = listOf("search", "go", "submit", "send", "done", "next")
        val stack = ArrayDeque<AccessibilityNodeInfo>()
        stack.addLast(root)
        var visited = 0
        var fallbackBtn: AccessibilityNodeInfo? = null
        while (stack.isNotEmpty() && visited < 500) {
            val node = stack.removeLast()
            visited++
            if (node.isVisibleToUser && !node.isPassword && !node.isEditable && node.isClickable) {
                val d = node.contentDescription?.toString()?.trim().orEmpty().lowercase()
                val t = node.text?.toString()?.trim().orEmpty().lowercase()
                if (actionKeywords.any { d == it || t == it }) {
                    fallbackBtn = node
                    break
                }
            }
            for (i in node.childCount - 1 downTo 0) {
                val child = node.getChild(i)
                if (child != null) stack.addLast(child)
            }
        }
        if (fallbackBtn != null && clickNodeOrParent(fallbackBtn)) {
            return true
        }
        // Fallback 2: tap keyboard bottom-right Enter/Search key area (works on Gboard/Xiaomi keyboards)
        val dm = resources.displayMetrics
        return performTap(dm.widthPixels * 0.90f, dm.heightPixels * 0.92f)
    }

    private fun waitForCameraReady(maxWaitMs: Long) {
        val camPkgHints = listOf(
            "camera", "opencamera", "gcamin", "camerahal",
            "miui.camera", "sec.android.app.camera", "oneplus.camera",
            "oplus.camera", "oppo.camera", "vivo.camera", "motorola.camera",
            "googlecamera", "nothing.camera", "transsion.camera", "asus.camera"
        )
        val start = System.currentTimeMillis()
        while (System.currentTimeMillis() - start < maxWaitMs) {
            val pkg = getActiveAppRoot()?.packageName?.toString().orEmpty().lowercase()
            if (camPkgHints.any { pkg.contains(it) }) {
                try { Thread.sleep(220L) } catch (_: InterruptedException) {}
                return
            }
            try { Thread.sleep(90L) } catch (_: InterruptedException) {}
        }
    }

    private fun sendMediaKey(keyCode: Int): Boolean {
        return try {
            val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
            val now = android.os.SystemClock.uptimeMillis()
            am.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0))
            am.dispatchMediaKeyEvent(KeyEvent(now, now + 10L, KeyEvent.ACTION_UP, keyCode, 0))
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun adjustSystemVolume(direction: Int) {
        try {
            val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
            am.adjustStreamVolume(AudioManager.STREAM_MUSIC, direction, AudioManager.FLAG_SHOW_UI)
        } catch (_: Exception) { }
    }

    private fun performFirmTap(x: Float, y: Float, durationMs: Long = 160L): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return false
        val path = Path().apply { moveTo(x, y) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, durationMs))
            .build()
        mainHandler.post {
            val ok = dispatchGesture(gesture, null, mainHandler)
            if (!ok) {
                AiraSafety.logActivity("FirmTap dispatch failed ($x,$y)")
            }
        }
        return true
    }

    private fun tapCameraShutter(): Boolean {
        val root = getActiveAppRoot()
        val dm = resources.displayMetrics
        val minY = (dm.heightPixels * 0.56f).toInt()
        val maxY = (dm.heightPixels * 0.96f).toInt()
        val centerMinX = (dm.widthPixels * 0.25f).toInt()
        val centerMaxX = (dm.widthPixels * 0.75f).toInt()

        var bestNode: AccessibilityNodeInfo? = null
        var bestNodeRect: Rect? = null
        var bestScore = 0
        var geoRect: Rect? = null
        var geoArea = 0L

        if (root != null) {
            val stack = ArrayDeque<AccessibilityNodeInfo>()
            stack.addLast(root)
            var visited = 0
            while (stack.isNotEmpty() && visited < 850) {
                val node = stack.removeLast()
                visited++
                if (node.isVisibleToUser && !node.isPassword) {
                    val r = Rect()
                    node.getBoundsInScreen(r)
                    if (r.top >= minY && r.bottom <= maxY && r.width() >= 48 && r.height() >= 48) {
                        val id = node.viewIdResourceName?.substringAfterLast('/')?.lowercase().orEmpty()
                        val d = node.contentDescription?.toString()?.trim().orEmpty().lowercase()
                        val t = node.text?.toString()?.trim().orEmpty().lowercase()
                        val inCenter = r.centerX() in centerMinX..centerMaxX

                        val isIdShutter = id.contains("shutter") || id.contains("capture") ||
                            id.contains("take_photo") || id.contains("photo_btn") ||
                            id.contains("normal_center_button") || id.contains("center_button") ||
                            id.contains("btn_shutter") || id.contains("iv_shutter")
                        val isDescShutter = d.contains("take photo") || d.contains("take a photo") ||
                            d.contains("take picture") || d.contains("shutter") || d.contains("capture") ||
                            d.contains("ఫోటో తీ") || d == "photo" || t == "shutter"

                        val score = when {
                            isIdShutter && inCenter -> 100
                            isDescShutter && inCenter -> 96
                            isIdShutter || isDescShutter -> 80
                            else -> 0
                        }
                        if (score > bestScore) {
                            bestScore = score
                            bestNode = node
                            bestNodeRect = r
                        }

                        // Universal geometry detector for Camera apps that strip labels/IDs (Redmi/Vivo/Oppo/etc.):
                        // The shutter button is the largest roughly-square/circle clickable view in the bottom center.
                        if (node.isClickable && r.centerX() in (dm.widthPixels * 0.34f).toInt()..(dm.widthPixels * 0.66f).toInt() &&
                            r.top >= (dm.heightPixels * 0.66f).toInt() && r.bottom <= (dm.heightPixels * 0.94f).toInt()
                        ) {
                            val ratio = r.width().toFloat() / r.height().toFloat().coerceAtLeast(1f)
                            val area = r.width().toLong() * r.height().toLong()
                            if (ratio in 0.70f..1.42f && r.width() in (52 * dm.density).toInt()..(140 * dm.density).toInt() && area > geoArea) {
                                geoArea = area
                                geoRect = r
                            }
                        }
                    }
                }
                for (i in node.childCount - 1 downTo 0) {
                    val child = node.getChild(i)
                    if (child != null) stack.addLast(child)
                }
            }
        }

        // 1. Try native click on explicit labeled shutter node first (works on strict MIUI Camera builds)
        if (bestNode != null && clickNodeOrParent(bestNode)) {
            return true
        }
        // 2. Try firm 160ms finger tap on labeled node OR largest centered round/square shutter button
        val targetRect = bestNodeRect ?: geoRect
        if (targetRect != null) {
            return performFirmTap(targetRect.exactCenterX(), targetRect.exactCenterY(), 160L)
        }
        // 3. Final universal fallback: bottom-center shutter area
        return performFirmTap(dm.widthPixels * 0.50f, dm.heightPixels * 0.84f, 160L)
    }

    private fun tapSwitchCameraButton(): Boolean {
        val root = getActiveAppRoot()
        val dm = resources.displayMetrics
        val minY = (dm.heightPixels * 0.55f).toInt()
        val maxY = (dm.heightPixels * 0.96f).toInt()
        val leftSideMax = (dm.widthPixels * 0.36f).toInt()
        val rightSideMin = (dm.widthPixels * 0.64f).toInt()

        var bestRect: Rect? = null
        var bestScore = 0
        var sideIconFallback: Rect? = null
        var sideIconScore = 0

        if (root != null) {
            val stack = ArrayDeque<AccessibilityNodeInfo>()
            stack.addLast(root)
            var visited = 0
            while (stack.isNotEmpty() && visited < 800) {
                val node = stack.removeLast()
                visited++
                if (node.isVisibleToUser && !node.isPassword) {
                    val r = Rect()
                    node.getBoundsInScreen(r)
                    if (r.width() >= 36 && r.height() >= 36 && r.top >= (dm.heightPixels * 0.05f).toInt() && r.bottom <= maxY) {
                        val id = node.viewIdResourceName?.substringAfterLast('/')?.lowercase().orEmpty()
                        val d = node.contentDescription?.toString()?.trim().orEmpty().lowercase()
                        val t = node.text?.toString()?.trim().orEmpty().lowercase()

                        // Covers Samsung, Xiaomi/Redmi/POCO, Vivo/iQOO, Oppo/Realme/OnePlus, Pixel, Motorola, Nothing, Infinix/Tecno.
                        val isIdSwitch = id.contains("camera_picker") || id.contains("camera_switch") ||
                            id.contains("switch_camera") || id.contains("switch_lens") ||
                            id.contains("facing") || id.contains("flip") ||
                            id.contains("front_back") || id.contains("btn_switch") ||
                            id.contains("iv_switch") || id.contains("toggle_camera")
                        val isDescSwitch = d.contains("switch camera") || d.contains("front camera") ||
                            d.contains("rear camera") || d.contains("back camera") || d.contains("selfie") ||
                            d.contains("flip camera") || d.contains("switch to front") || d.contains("switch to back") ||
                            d.contains("rotate camera") || d.contains("change camera") ||
                            d.contains("ఫ్రంట్") || d.contains("సెల్ఫీ") || t.contains("switch camera")

                        val score = when {
                            isIdSwitch && r.top >= minY -> 100
                            isDescSwitch && r.top >= minY -> 96
                            isIdSwitch || isDescSwitch -> 85
                            else -> 0
                        }
                        if (score > bestScore) {
                            bestScore = score
                            bestRect = r
                        }

                        // Secondary heuristic for brands whose camera icons omit labels: clickable side button in bottom shutter row
                        if (node.isClickable && r.top >= (dm.heightPixels * 0.72f).toInt() && r.bottom <= (dm.heightPixels * 0.92f).toInt()) {
                            val isSide = r.centerX() >= rightSideMin || r.centerX() <= leftSideMax
                            val notGallery = !d.contains("gallery") && !d.contains("preview") && !d.contains("thumbnail") &&
                                !id.contains("thumb") && !id.contains("gallery") && !id.contains("preview")
                            if (isSide && notGallery && r.width() in 44..(dm.widthPixels * 0.25f).toInt()) {
                                val pref = if (r.centerX() >= rightSideMin) 2 else 1
                                if (pref > sideIconScore) {
                                    sideIconScore = pref
                                    sideIconFallback = r
                                }
                            }
                        }
                    }
                }
                for (i in node.childCount - 1 downTo 0) {
                    val child = node.getChild(i)
                    if (child != null) stack.addLast(child)
                }
            }
        }
        val target = bestRect ?: sideIconFallback
        if (target != null) {
            return performTap(target.exactCenterX(), target.exactCenterY())
        }
        // Final universal fallback: bottom-right flip icon position.
        return performTap(dm.widthPixels * 0.78f, dm.heightPixels * 0.82f)
    }

    private fun openLastPhotoThumbnail(): Boolean {
        val root = getActiveAppRoot()
        val dm = resources.displayMetrics
        val minY = (dm.heightPixels * 0.68f).toInt()
        val maxY = (dm.heightPixels * 0.96f).toInt()
        if (root != null) {
            val stack = ArrayDeque<AccessibilityNodeInfo>()
            stack.addLast(root)
            var visited = 0
            while (stack.isNotEmpty() && visited < 700) {
                val node = stack.removeLast()
                visited++
                if (node.isVisibleToUser && !node.isPassword) {
                    val r = Rect()
                    node.getBoundsInScreen(r)
                    if (r.top >= minY && r.bottom <= maxY && r.width() >= 40 && r.height() >= 40) {
                        val id = node.viewIdResourceName?.substringAfterLast('/')?.lowercase().orEmpty()
                        val d = node.contentDescription?.toString()?.trim().orEmpty().lowercase()
                        val isThumbId = id.contains("thumb") || id.contains("gallery") || id.contains("preview") || id.contains("last_photo")
                        val isThumbDesc = d.contains("gallery") || d.contains("photo preview") || d.contains("view photo") || d.contains("most recent") || d.contains("review")
                        if (isThumbId || isThumbDesc) {
                            return performTap(r.exactCenterX(), r.exactCenterY())
                        }
                    }
                }
                for (i in node.childCount - 1 downTo 0) {
                    val child = node.getChild(i)
                    if (child != null) stack.addLast(child)
                }
            }
        }
        // Universal fallback: bottom-left gallery thumbnail beside shutter button across Android Camera apps.
        return performTap(dm.widthPixels * 0.22f, dm.heightPixels * 0.82f)
    }

    fun showStatusPill(statusText: String, dotColor: Int = Color.parseColor("#34D399")) {
        val wm = windowManager ?: return
        mainHandler.post {
            val existing = statusPillView
            if (existing != null && statusPillText != null) {
                statusPillText?.text = statusText
                (statusPillDot?.background as? GradientDrawable)?.setColor(dotColor)
                return@post
            }
            val density = resources.displayMetrics.density
            val row = android.widget.LinearLayout(this).apply {
                orientation = android.widget.LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding((14 * density).toInt(), (8 * density).toInt(), (10 * density).toInt(), (8 * density).toInt())
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = 24f * density
                    setColor(Color.parseColor("#E6111827"))
                    setStroke((1 * density).toInt(), Color.parseColor("#33FFFFFF"))
                }
                elevation = 8f * density
            }
            val dot = View(this).apply {
                val sz = (10 * density).toInt()
                layoutParams = android.widget.LinearLayout.LayoutParams(sz, sz).apply {
                    rightMargin = (8 * density).toInt()
                }
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(dotColor)
                }
            }
            val label = android.widget.TextView(this).apply {
                text = statusText
                setTextColor(Color.WHITE)
                textSize = 13f
                typeface = Typeface.DEFAULT_BOLD
                layoutParams = android.widget.LinearLayout.LayoutParams(
                    android.widget.LinearLayout.LayoutParams.WRAP_CONTENT,
                    android.widget.LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    rightMargin = (12 * density).toInt()
                }
            }
            val stopBtn = android.widget.TextView(this).apply {
                text = "Stop"
                setTextColor(Color.WHITE)
                textSize = 12f
                typeface = Typeface.DEFAULT_BOLD
                setPadding((12 * density).toInt(), (5 * density).toInt(), (12 * density).toInt(), (5 * density).toInt())
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = 16f * density
                    setColor(Color.parseColor("#EF4444"))
                }
                setOnClickListener {
                    hideStatusPill()
                    onStopAgentClicked?.invoke()
                }
            }
            row.addView(dot)
            row.addView(label)
            row.addView(stopBtn)

            fun buildPillParams(type: Int) = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                type,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                y = (38 * density).toInt()
            }
            var added = false
            try {
                wm.addView(row, buildPillParams(WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY))
                statusPillView = row
                statusPillText = label
                statusPillDot = dot
                added = true
            } catch (_: Exception) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && Settings.canDrawOverlays(this)) {
                    try {
                        wm.addView(row, buildPillParams(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY))
                        statusPillView = row
                        statusPillText = label
                        statusPillDot = dot
                        added = true
                    } catch (_: Exception) { }
                }
            }
            if (!added) {
                statusPillView = null
                statusPillText = null
                statusPillDot = null
            }
        }
    }

    fun hideStatusPill() {
        mainHandler.post {
            val view = statusPillView ?: return@post
            try {
                windowManager?.removeView(view)
            } catch (_: Exception) { }
            statusPillView = null
            statusPillText = null
            statusPillDot = null
        }
    }

    private fun showPointerPulse(x: Float, y: Float) {
        // Stage 26: Zero-arrow/cursor clean screen mode — keep screen completely unobstructed.
        return
        @Suppress("UNREACHABLE_CODE")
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

        @Volatile
        var onStopAgentClicked: (() -> Unit)? = null

        private val LIST_ITEM_NOUNS = listOf(
            "chat", "contact", "result", "item", "row", "person", "one", "message",
            "video", "song", "track", "link", "option", "profile", "account", "number",
            "product", "post", "reel", "short", "shorts", "photo", "image", "picture",
            "email", "mail", "app", "file", "channel", "card", "tile", "order", "movie",
            "చాట్", "కాంటాక్ట్", "రిజల్ట్", "నంబర్", "దాన్ని", "పేరు",
            "వీడియో", "పాట", "ఫోటో", "పోస్ట్", "మెయిల్", "యాప్", "ప్రొడక్ట్"
        )

        private fun isPureNumberPhrase(input: String): Boolean {
            val clean = input.trim().lowercase()
            return LIST_ITEM_NOUNS.none { clean.contains(it) }
        }

        fun parseOrdinalListIndex(input: String): Int? {
            val clean = input.trim().lowercase()
            if (clean.isEmpty()) return null
            val hasListNoun = LIST_ITEM_NOUNS.any { clean.contains(it) }
            val tokens = clean.split(Regex("[\\s,._-]+")).filter { it.isNotEmpty() }

            val ordinalMap = mapOf(
                "1st" to 1, "first" to 1, "top" to 1, "మొదటి" to 1, "ఒకటో" to 1, "ఫస్ట్" to 1,
                "2nd" to 2, "second" to 2, "రెండో" to 2, "రెండవ" to 2, "సెకండ్" to 2,
                "3rd" to 3, "third" to 3, "మూడో" to 3, "మూడవ" to 3, "థర్డ్" to 3,
                "4th" to 4, "fourth" to 4, "నాలుగో" to 4, "నాలుగవ" to 4, "ఫోర్త్" to 4,
                "5th" to 5, "fifth" to 5, "ఐదో" to 5, "ఐదవ" to 5, "ఫిఫ్త్" to 5,
                "6th" to 6, "sixth" to 6, "ఆరో" to 6,
                "7th" to 7, "seventh" to 7, "ఏడో" to 7,
                "8th" to 8, "eighth" to 8, "ఎనిమిదో" to 8,
                "9th" to 9, "ninth" to 9, "తొమ్మిదో" to 9,
                "10th" to 10, "tenth" to 10, "పదో" to 10
            )
            for (tok in tokens) {
                ordinalMap[tok]?.let { return it }
            }
            if (hasListNoun) {
                return parseSpokenNumber(clean)
            }
            return null
        }

        fun parseSpokenNumber(input: String): Int? {
            val clean = input.trim().lowercase()
            Regex("\\d+").find(clean)?.value?.toIntOrNull()?.let { num ->
                if (num in 1..30) return num
            }
            val wordMap = mapOf(
                "one" to 1, "first" to 1, "మొదటి" to 1, "ఒకటి" to 1, "ఒకటో" to 1, "okati" to 1, "ఫస్ట్" to 1,
                "two" to 2, "second" to 2, "రెండు" to 2, "రెండో" to 2, "rendu" to 2, "సెకండ్" to 2,
                "three" to 3, "third" to 3, "మూడు" to 3, "మూడో" to 3, "moodu" to 3, "థర్డ్" to 3,
                "four" to 4, "fourth" to 4, "నాలుగు" to 4, "నాలుగో" to 4, "nalugu" to 4, "ఫోర్త్" to 4,
                "five" to 5, "fifth" to 5, "ఐదు" to 5, "ఐదో" to 5, "aidu" to 5, "ఫిఫ్త్" to 5,
                "six" to 6, "sixth" to 6, "ఆరు" to 6, "aaru" to 6,
                "seven" to 7, "seventh" to 7, "ఏడు" to 7, "edu" to 7,
                "eight" to 8, "eighth" to 8, "ఎనిమిది" to 8, "enimidi" to 8,
                "nine" to 9, "ninth" to 9, "తొమ్మిది" to 9, "tommidi" to 9,
                "ten" to 10, "tenth" to 10, "పది" to 10, "padi" to 10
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
            "pay ₹", "pay rs", "pay now", "proceed to pay", "pay ", "send money", "transfer",
            "delete account", "uninstall", "factory reset", "confirm payment",
            "place order", "complete order", "confirm order", "complete payment"
        )
    }
}
