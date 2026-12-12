package com.teluguvoice.app

import android.content.Context
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class UsageSummary(
    val chatRpmUsed: Int,
    val chatRpmLimit: Int,
    val chatRpdUsed: Int,
    val ttsRpdUsed: Int,
    val ttsRpdLimit: Int,
    val liveSessionsToday: Int,
    val isInFallbackMode: Boolean,
    val cooldownSecondsLeft: Int
)

object UsageQuotaManager {

    const val DEFAULT_VOICE_NAME = "Despina"
    const val DESPINA_STYLE_INSTRUCTION =
        "Speak warmly like a close, caring female friend, natural, relaxed, with small natural pauses, in Telugu."

    val AVAILABLE_VOICES = listOf(
        "Despina",
        "Kore",
        "Aoede",
        "Leda",
        "Zephyr",
        "Puck"
    )

    private const val PREFS_NAME = "aira_usage_quota_prefs"
    private const val KEY_DATE = "quota_date"
    private const val KEY_CHAT_RPD = "chat_rpd"
    private const val KEY_TTS_RPD = "tts_rpd"
    private const val KEY_LIVE_TODAY = "live_today"
    private const val KEY_SELECTED_VOICE = "selected_voice"

    // Free tier soft thresholds (switch before hitting hard 429 wall)
    private const val CHAT_RPM_LIMIT = 15
    private const val CHAT_RPM_SOFT_LIMIT = 12
    private const val TTS_RPD_LIMIT = 10
    private const val TTS_RPD_SOFT_LIMIT = 8

    private val chatWindowTimestamps = ArrayDeque<Long>()
    private var cooldownUntilMs: Long = 0L
    private var consecutive429Count: Int = 0
    private var fallbackNoticeShownForCurrentCycle: Boolean = false

    private fun todayKey(): String {
        return SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
    }

    private fun ensureTodayReset(context: Context) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val today = todayKey()
        val savedDate = prefs.getString(KEY_DATE, "")
        if (savedDate != today) {
            prefs.edit()
                .putString(KEY_DATE, today)
                .putInt(KEY_CHAT_RPD, 0)
                .putInt(KEY_TTS_RPD, 0)
                .putInt(KEY_LIVE_TODAY, 0)
                .apply()
            fallbackNoticeShownForCurrentCycle = false
        }
    }

    @Synchronized
    fun getSelectedVoice(context: Context): String {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getString(KEY_SELECTED_VOICE, DEFAULT_VOICE_NAME) ?: DEFAULT_VOICE_NAME
    }

    @Synchronized
    fun setSelectedVoice(context: Context, voiceName: String) {
        val clean = if (AVAILABLE_VOICES.contains(voiceName)) voiceName else DEFAULT_VOICE_NAME
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_SELECTED_VOICE, clean)
            .apply()
    }

    @Synchronized
    private fun pruneOldChatTimestamps(now: Long) {
        val cutoff = now - 60_000L
        while (chatWindowTimestamps.isNotEmpty() && chatWindowTimestamps.first() < cutoff) {
            chatWindowTimestamps.removeFirst()
        }
    }

    @Synchronized
    fun recordChatRequest(context: Context) {
        ensureTodayReset(context)
        val now = System.currentTimeMillis()
        pruneOldChatTimestamps(now)
        chatWindowTimestamps.addLast(now)

        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val nextRpd = prefs.getInt(KEY_CHAT_RPD, 0) + 1
        prefs.edit().putInt(KEY_CHAT_RPD, nextRpd).apply()
    }

    @Synchronized
    fun recordTtsRequest(context: Context) {
        ensureTodayReset(context)
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val nextTts = prefs.getInt(KEY_TTS_RPD, 0) + 1
        prefs.edit().putInt(KEY_TTS_RPD, nextTts).apply()
    }

    @Synchronized
    fun recordLiveSession(context: Context) {
        ensureTodayReset(context)
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val nextLive = prefs.getInt(KEY_LIVE_TODAY, 0) + 1
        prefs.edit().putInt(KEY_LIVE_TODAY, nextLive).apply()
    }

    @Synchronized
    fun report429RateLimit() {
        consecutive429Count = (consecutive429Count + 1).coerceAtMost(4)
        // Exponential backoff: 15s, 30s, 60s, 120s
        val backoffMs = (15_000L shl (consecutive429Count - 1)).coerceAtMost(120_000L)
        cooldownUntilMs = System.currentTimeMillis() + backoffMs
    }

    @Synchronized
    fun reportSuccess() {
        consecutive429Count = 0
        if (System.currentTimeMillis() >= cooldownUntilMs) {
            cooldownUntilMs = 0L
            fallbackNoticeShownForCurrentCycle = false
        }
    }

    @Synchronized
    fun isInCooldown(): Boolean {
        val now = System.currentTimeMillis()
        if (now >= cooldownUntilMs && cooldownUntilMs != 0L) {
            cooldownUntilMs = 0L
            consecutive429Count = 0
            fallbackNoticeShownForCurrentCycle = false
        }
        return now < cooldownUntilMs
    }

    @Synchronized
    fun shouldUseAndroidTtsFallback(context: Context, isLiveApiActive: Boolean): Boolean {
        ensureTodayReset(context)
        if (isInCooldown()) return true

        val now = System.currentTimeMillis()
        pruneOldChatTimestamps(now)
        if (chatWindowTimestamps.size >= CHAT_RPM_SOFT_LIMIT) {
            return true
        }

        if (!isLiveApiActive) {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val ttsUsed = prefs.getInt(KEY_TTS_RPD, 0)
            if (ttsUsed >= TTS_RPD_SOFT_LIMIT) {
                return true
            }
        }
        return false
    }

    @Synchronized
    fun consumeFallbackNoticeIfNeeded(context: Context, isLiveApiActive: Boolean): String? {
        if (!shouldUseAndroidTtsFallback(context, isLiveApiActive)) {
            fallbackNoticeShownForCurrentCycle = false
            return null
        }
        if (fallbackNoticeShownForCurrentCycle) return null
        fallbackNoticeShownForCurrentCycle = true
        return "ఇప్పుడు ఫ్రీ కోటా దగ్గరికి వచ్చింది అండి, కాసేపు నా సాఫ్ట్ వాయిస్ తో మాట్లాడుతాను. కోటా మళ్ళీ రాగానే డెస్పినా వాయిస్ కి మారిపోతాను."
    }

    @Synchronized
    fun getUsageSummary(context: Context, isLiveApiActive: Boolean): UsageSummary {
        ensureTodayReset(context)
        val now = System.currentTimeMillis()
        pruneOldChatTimestamps(now)
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val inFallback = shouldUseAndroidTtsFallback(context, isLiveApiActive)
        val secondsLeft = if (cooldownUntilMs > now) {
            ((cooldownUntilMs - now) / 1000L).toInt().coerceAtLeast(1)
        } else {
            0
        }
        return UsageSummary(
            chatRpmUsed = chatWindowTimestamps.size,
            chatRpmLimit = CHAT_RPM_LIMIT,
            chatRpdUsed = prefs.getInt(KEY_CHAT_RPD, 0),
            ttsRpdUsed = prefs.getInt(KEY_TTS_RPD, 0),
            ttsRpdLimit = TTS_RPD_LIMIT,
            liveSessionsToday = prefs.getInt(KEY_LIVE_TODAY, 0),
            isInFallbackMode = inFallback,
            cooldownSecondsLeft = secondsLeft
        )
    }

    suspend fun <T> executeWith429Backoff(
        maxRetries: Int = 2,
        isRateLimitError: (Throwable) -> Boolean,
        block: suspend () -> T
    ): T {
        var attempt = 0
        var delayMs = 1200L
        while (true) {
            try {
                val result = block()
                reportSuccess()
                return result
            } catch (t: Throwable) {
                if (!isRateLimitError(t) || attempt >= maxRetries) {
                    if (isRateLimitError(t)) {
                        report429RateLimit()
                    }
                    throw t
                }
                attempt++
                delay(delayMs)
                delayMs *= 2
            }
        }
    }
}
