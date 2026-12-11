package com.teluguvoice.app

import android.app.KeyguardManager
import android.content.Context
import android.media.AudioManager
import androidx.compose.runtime.mutableStateListOf
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class UserMood { CALM, HAPPY, SAD, LONELY }

sealed class AiraAlert {
    data class ScamWarning(val sender: String) : AiraAlert()
    object OtpCallWarning : AiraAlert()
    data class DebitAlert(val amountText: String) : AiraAlert()
}

object AiraSafety {
    private const val PREFS_NAME = "aira_safety_prefs"
    private const val KEY_SOS_NUMBERS = "sos_numbers"

    private val _alerts = MutableSharedFlow<AiraAlert>(extraBufferCapacity = 10)
    val alerts = _alerts.asSharedFlow()

    val activityHistory = mutableStateListOf<String>()

    fun logActivity(actionText: String) {
        val time = SimpleDateFormat("hh:mm a", Locale.getDefault()).format(Date())
        activityHistory.add(0, "$time — $actionText")
        if (activityHistory.size > 25) {
            activityHistory.removeAt(activityHistory.lastIndex)
        }
    }

    fun clearHistory() {
        activityHistory.clear()
    }

    fun saveSosNumbers(context: Context, numbersCsv: String) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putString(KEY_SOS_NUMBERS, numbersCsv.trim()).apply()
    }

    fun getSosNumbers(context: Context): List<String> {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getString(KEY_SOS_NUMBERS, "").orEmpty()
        return raw.split(",")
            .map { it.trim() }
            .filter { it.length >= 6 }
            .take(3)
    }

    fun isPhoneLocked(context: Context): Boolean {
        val km = context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
        return km?.isKeyguardLocked == true
    }

    fun isOnPhoneCall(context: Context): Boolean {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        val mode = am?.mode ?: AudioManager.MODE_NORMAL
        return mode == AudioManager.MODE_IN_CALL || mode == AudioManager.MODE_IN_COMMUNICATION
    }

    fun isCrisis(text: String): Boolean {
        val lower = text.lowercase()
        val crisisWords = listOf(
            "చనిపోవాలని", "బతకాలని లేదు", "ఆత్మహత్య", "సూసైడ్",
            "suicide", "want to die", "kill myself", "end my life"
        )
        return crisisWords.any { lower.contains(it) }
    }

    fun detectMood(text: String): UserMood {
        val lower = text.lowercase()
        val lonelyWords = listOf("ఒంటరి", "ఎవరూ లేరు", "lonely", "alone", "ontari")
        if (lonelyWords.any { lower.contains(it) }) return UserMood.LONELY

        val sadWords = listOf("బాధ", "ఏడుపు", "కష్టం", "బెంగ", "టెన్షన్", "కోపం", "sad", "upset", "angry", "worried", "badha")
        if (sadWords.any { lower.contains(it) }) return UserMood.SAD

        val happyWords = listOf("సంతోషం", "బాగుంది", "సూపర్", "హ్యాపీ", "happy", "great", "good", "super")
        if (happyWords.any { lower.contains(it) }) return UserMood.HAPPY

        return UserMood.CALM
    }

    fun buildIncomingCallAnnouncement(title: String, text: String): String? {
        val combined = "$title $text".lowercase()
        val isIncoming = combined.contains("incoming") ||
            combined.contains("ringing") ||
            combined.contains("కాల్ వస్తోంది") ||
            title.isNotEmpty()
        if (!isIncoming || title.isEmpty()) return null

        val digitsCount = title.count { it.isDigit() }
        val isUnknownNumber = digitsCount >= 7 || title.lowercase().contains("unknown")
        return if (isUnknownNumber) {
            logActivity("తెలియని నంబర్ కాల్ హెచ్చరిక")
            "తెలియని నంబర్ నుండి కాల్ వస్తోంది, జాగ్రత్త."
        } else {
            logActivity("$title నుండి కాల్ వచ్చింది")
            "$title నుండి కాల్ వస్తోంది."
        }
    }

    private val scamKeywords = listOf(
        "kyc", "lottery", "won", "prize", "reward", "jackpot",
        "pan update", "aadhaar update", "account blocked", "account suspended",
        "sim block", "electricity bill", "power cut", "click here",
        "bit.ly", "tinyurl", "apk", "లాటరీ", "కేవైసీ", "బహుమతి"
    )

    private val otpKeywords = listOf(
        "otp", "one time password", "verification code", "ఓటీపీ"
    )

    private val debitKeywords = listOf(
        "debited", "spent", "withdrawn", "sent rs", "paid rs", "upi", "a/c"
    )

    fun inspectNotification(context: Context, title: String, text: String): String? {
        val combined = "$title $text"
        val lower = combined.lowercase()

        if (otpKeywords.any { lower.contains(it) }) {
            if (isOnPhoneCall(context)) {
                _alerts.tryEmit(AiraAlert.OtpCallWarning)
                logActivity("కాల్ మధ్యలో OTP హెచ్చరిక ఇచ్చాను")
                return "జాగ్రత్త! కాల్ మధ్యలో ఓటీపీ వచ్చింది. ఓటీపీ ఎవ్వరికీ చెప్పకండి, బ్యాంకు ఎన్నడూ అడగదు."
            }
            return null
        }

        val hasUnknownLink = lower.contains("http://") || lower.contains("bit.ly") || lower.contains("tinyurl")
        if (scamKeywords.any { lower.contains(it) } || (hasUnknownLink && (lower.contains("bank") || lower.contains("update") || lower.contains("free")))) {
            val sender = title.ifEmpty { "తెలియని నంబర్" }
            _alerts.tryEmit(AiraAlert.ScamWarning(sender))
            logActivity("మోసం మెసేజ్ హెచ్చరిక ($sender)")
            return "జాగ్రత్త! ఇది మోసం మెసేజ్ లాగా ఉంది. ఇందులో ఉన్న లింక్ ఓపెన్ చేయకండి."
        }

        if (debitKeywords.any { lower.contains(it) } && (lower.contains("debited") || lower.contains("spent") || lower.contains("withdrawn") || lower.contains("paid"))) {
            val amountMatch = Regex("(?:rs\\.?|inr|₹)\\s*([\\d,]+(?:\\.\\d{1,2})?)", RegexOption.IGNORE_CASE)
                .find(combined)
            val amount = amountMatch?.groupValues?.getOrNull(1)?.let { "₹$it" } ?: "కొంత డబ్బు"
            _alerts.tryEmit(AiraAlert.DebitAlert(amount))
            logActivity("డబ్బు కట్ అలర్ట్ ($amount)")
            return "మీ అకౌంట్ నుండి $amount కట్ అయ్యాయి. మీరే చేశారా?"
        }

        return null
    }
}
