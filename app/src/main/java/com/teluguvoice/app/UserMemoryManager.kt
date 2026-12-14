
package com.teluguvoice.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

data class UserMemoryItem(
    val id: String,
    val category: String, // "preference" or "event"
    val text: String,
    val createdAtMs: Long
)

object UserMemoryManager {
    private const val PREFS_NAME = "aira_user_memories"
    private const val KEY_ITEMS = "memory_items_json"
    private const val KEY_CONSENT_GRANTED = "memory_ai_consent_granted"
    private const val KEY_CONSENT_ASKED = "memory_ai_consent_asked"
    private const val MAX_ITEMS = 30

    fun hasConsent(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getBoolean(KEY_CONSENT_GRANTED, false)
    }

    fun wasConsentAsked(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getBoolean(KEY_CONSENT_ASKED, false)
    }

    fun setConsent(context: Context, granted: Boolean) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit()
            .putBoolean(KEY_CONSENT_GRANTED, granted)
            .putBoolean(KEY_CONSENT_ASKED, true)
            .apply()
    }

    fun getAllMemories(context: Context): List<UserMemoryItem> {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getString(KEY_ITEMS, "[]").orEmpty()
        return try {
            val arr = JSONArray(raw)
            val list = mutableListOf<UserMemoryItem>()
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val id = obj.optString("id", "")
                val cat = obj.optString("category", "preference")
                val text = obj.optString("text", "").trim()
                val ts = obj.optLong("createdAtMs", 0L)
                if (id.isNotEmpty() && text.isNotEmpty()) {
                    list.add(UserMemoryItem(id, cat, text, ts))
                }
            }
            list.sortedByDescending { it.createdAtMs }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun saveList(context: Context, items: List<UserMemoryItem>) {
        val arr = JSONArray()
        items.take(MAX_ITEMS).forEach { item ->
            arr.put(
                JSONObject().apply {
                    put("id", item.id)
                    put("category", item.category)
                    put("text", item.text)
                    put("createdAtMs", item.createdAtMs)
                }
            )
        }
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_ITEMS, arr.toString())
            .apply()
    }

    fun addMemory(context: Context, category: String, text: String): Boolean {
        val clean = text.trim().take(120)
        if (clean.length < 4) return false

        // Never store OTPs, passwords, bank/PINs, or phone numbers
        val lower = clean.lowercase()
        val sensitive = listOf("otp", "pin", "password", "cvv", "bank", "account", "upi", "aadhaar", "pan", "ఓటీపీ", "పాస్‌వర్డ్", "బ్యాంక్")
        if (sensitive.any { lower.contains(it) }) return false
        if (Regex("\\b\\d{6,}\\b").containsMatchIn(clean)) return false

        val existing = getAllMemories(context).toMutableList()
        if (existing.any { it.text.equals(clean, ignoreCase = true) }) {
            return false
        }
        val newItem = UserMemoryItem(
            id = "mem_${System.currentTimeMillis()}_${(100..999).random()}",
            category = category,
            text = clean,
            createdAtMs = System.currentTimeMillis()
        )
        existing.add(0, newItem)
        saveList(context, existing)
        return true
    }

    fun deleteMemory(context: Context, id: String) {
        val filtered = getAllMemories(context).filterNot { it.id == id }
        saveList(context, filtered)
    }

    fun forgetEverything(context: Context) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_ITEMS, "[]")
            .apply()
    }

    /**
     * Lightweight on-device detector for small preferences and upcoming events.
     * Returns true if a new memory was saved locally.
     */
    fun extractAndSaveFromUserText(context: Context, userText: String): Boolean {
        val clean = userText.trim()
        if (clean.length < 6 || clean.length > 160) return false
        val lower = clean.lowercase()

        // Skip questions or phone commands
        if (clean.endsWith("?") || lower.startsWith("what ") || lower.startsWith("how ") ||
            lower.contains("ఏంటి") || lower.contains("ఎలా") || lower.contains("చెప్పు") ||
            lower.contains("కాల్") || lower.contains("అలారం") || lower.contains("టార్చ్")
        ) {
            return false
        }

        val eventKeywords = listOf(
            "రేపు", "ఎల్లుండి", "ఈ వారంలో", "వచ్చే వారం", "పుట్టినరోజు", "పెళ్లి", "పరీక్ష", "ఇంటర్వ్యూ", "ట్రిప్", "ఫంక్షన్", "మీటింగ్",
            "tomorrow", "next week", "birthday", "exam", "interview", "wedding", "trip", "meeting", "appointment"
        )
        if (eventKeywords.any { lower.contains(it) }) {
            return addMemory(context, "event", clean)
        }

        val prefKeywords = listOf(
            "నాకు ఇష్టం", "ఇష్టపడతాను", "నా ఫేవరెట్", "ఇష్టం లేదు", "నేను టీ", "నేను కాఫీ",
            "i like", "i love", "my favorite", "my favourite", "i prefer", "i hate", "i enjoy", "i don't like"
        )
        if (prefKeywords.any { lower.contains(it) }) {
            return addMemory(context, "preference", clean)
        }

        return false
    }

    /**
     * Builds a short context string ONLY if user gave explicit consent.
     * Never sends anything if consent is false.
     */
    fun buildShortAiContext(context: Context): String {
        if (!hasConsent(context)) return ""
        val items = getAllMemories(context).take(5)
        if (items.isEmpty()) return ""
        return items.joinToString("; ") { item ->
            val tag = if (item.category == "event") "Event" else "Pref"
            "$tag: ${item.text.take(70)}"
        }.take(320)
    }
}
