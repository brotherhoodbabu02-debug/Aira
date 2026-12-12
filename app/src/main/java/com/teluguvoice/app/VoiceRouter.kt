package com.teluguvoice.app

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

enum class AllowedCommand(
    val commandId: String,
    val requiresConfirmation: Boolean,
    val requiresContact: Boolean,
    val teluguLabel: String
) {
    TORCH_ON("torch_on", requiresConfirmation = false, requiresContact = false, teluguLabel = "టార్చ్ ఆన్"),
    TORCH_OFF("torch_off", requiresConfirmation = false, requiresContact = false, teluguLabel = "టార్చ్ ఆఫ్"),
    SET_ALARM("set_alarm", requiresConfirmation = true, requiresContact = false, teluguLabel = "అలారం సెట్"),
    CALL_CONTACT("call_contact", requiresConfirmation = true, requiresContact = true, teluguLabel = "ఫోన్ కాల్"),
    SEND_WHATSAPP("send_whatsapp", requiresConfirmation = true, requiresContact = true, teluguLabel = "వాట్సాప్ మెసేజ్"),
    SEND_SMS("send_sms", requiresConfirmation = true, requiresContact = true, teluguLabel = "ఎస్ఎంఎస్ మెసేజ్"),
    READ_NOTIFICATIONS("read_notifications", requiresConfirmation = false, requiresContact = false, teluguLabel = "మెసేజ్లు చదవడం"),
    OPEN_SOS("open_sos", requiresConfirmation = true, requiresContact = false, teluguLabel = "ఎమర్జెన్సీ SOS"),
    KIDS_MODE_ON("kids_mode_on", requiresConfirmation = false, requiresContact = false, teluguLabel = "కిడ్స్ మోడ్ ఆన్"),
    KIDS_MODE_OFF("kids_mode_off", requiresConfirmation = true, requiresContact = false, teluguLabel = "కిడ్స్ మోడ్ ఆఫ్"),
    NONE("none", requiresConfirmation = false, requiresContact = false, teluguLabel = "");

    companion object {
        fun fromId(id: String?): AllowedCommand {
            val clean = id?.trim()?.lowercase(Locale.ROOT) ?: return NONE
            return entries.firstOrNull { it.commandId == clean } ?: NONE
        }
    }
}

enum class CommandSource {
    LOCAL_OFFLINE,
    AI_STRUCTURED
}

data class ParsedCommand(
    val command: AllowedCommand,
    val contactName: String = "",
    val message: String = "",
    val hour: Int = -1,
    val minute: Int = 0,
    val source: CommandSource
)

sealed class RouteResult {
    data class LocalCommands(val commands: List<ParsedCommand>) : RouteResult()
    data class NeedsAi(val userSentence: String) : RouteResult()
    data class OfflineChatUnavailable(val politeTeluguReply: String) : RouteResult()
}

sealed class AiParsedResult {
    data class ActionCommands(val commands: List<ParsedCommand>, val spokenIntro: String = "") : AiParsedResult()
    data class ChatReply(val replyText: String) : AiParsedResult()
}

class LocalConversationContext {
    var lastContactName: String = ""
        private set
    var lastTopicSummary: String = ""
        private set
    private var lastUpdatedMs: Long = 0L

    private val recentTurns = mutableListOf<Pair<String, String>>()
    private val contextExpiryMs = 5 * 60 * 1000L

    fun updateContact(name: String) {
        val clean = name.trim()
        if (clean.isNotEmpty() && !VoiceRouter.isPronounReference(clean)) {
            lastContactName = clean
            lastUpdatedMs = System.currentTimeMillis()
        }
    }

    fun addTurn(userText: String, assistantReply: String) {
        val now = System.currentTimeMillis()
        if (now - lastUpdatedMs > contextExpiryMs) {
            recentTurns.clear()
        }
        recentTurns.add(userText.take(160) to assistantReply.take(200))
        if (recentTurns.size > 4) {
            recentTurns.removeAt(0)
        }
        lastTopicSummary = userText.take(120)
        lastUpdatedMs = now
    }

    fun resolveContactOrLast(candidate: String): String {
        val now = System.currentTimeMillis()
        val validLast = if (now - lastUpdatedMs <= contextExpiryMs) lastContactName else ""
        val clean = candidate.trim()
        return when {
            clean.isEmpty() -> validLast
            VoiceRouter.isPronounReference(clean) -> validLast
            else -> clean
        }
    }

    fun clear() {
        lastContactName = ""
        lastTopicSummary = ""
        lastUpdatedMs = 0L
        recentTurns.clear()
    }
}

object VoiceRouter {

    private val pronounKeywords = listOf(
        "అతనికి", "అతని", "ఆమెకు", "ఆమె", "వాళ్ళకి", "వారికి", "మళ్ళీ",
        "ataniki", "athaniki", "aameku", "ameku", "vallaki", "variki", "malli",
        "him", "her", "them", "same person"
    )

    fun isPronounReference(text: String): Boolean {
        val lower = text.trim().lowercase(Locale.ROOT)
        if (lower.isEmpty()) return false
        return pronounKeywords.any { lower == it || lower.contains(it) }
    }

    fun routeUserSpeech(
        rawSpeech: String,
        isOnline: Boolean,
        context: LocalConversationContext
    ): RouteResult {
        val clean = rawSpeech.trim()
        if (clean.isEmpty()) {
            return RouteResult.NeedsAi("")
        }

        val parts = splitIntoSubRequests(clean)
        val matchedCommands = mutableListOf<ParsedCommand>()

        for (part in parts) {
            val localCmd = matchLocalCommand(part, context)
            if (localCmd != null) {
                matchedCommands.add(localCmd)
            } else {
                matchedCommands.clear()
                break
            }
        }

        if (matchedCommands.isNotEmpty()) {
            return RouteResult.LocalCommands(matchedCommands.take(2))
        }

        if (!isOnline) {
            return RouteResult.OfflineChatUnavailable(
                "ప్రస్తుతం ఇంటర్నెట్ లేదు అండీ. టార్చ్, అలారం, కాల్ లాంటి ఫోన్ పనులు ఆఫ్‌లైన్‌లో చేయగలను, కానీ AI చాట్ కోసం ఇంటర్నెట్ కావాలి."
            )
        }

        return RouteResult.NeedsAi(clean)
    }

    fun splitIntoSubRequests(sentence: String): List<String> {
        val separators = listOf(
            " మరియు ", " తర్వాత ", " అలాగే ", " చేసి ",
            " and then ", " then ", " and ", ","
        )
        var parts = listOf(sentence.trim())
        for (sep in separators) {
            val next = mutableListOf<String>()
            for (p in parts) {
                val split = p.split(sep, ignoreCase = true)
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                next.addAll(split)
            }
            parts = next
            if (parts.size >= 2) break
        }
        return parts.take(2)
    }

    private fun matchLocalCommand(
        text: String,
        context: LocalConversationContext
    ): ParsedCommand? {
        val lower = text.lowercase(Locale.ROOT)

        // 0. Kids / Child Safe Mode by Voice
        val hasKidsWord = lower.contains("kids mode") || lower.contains("child mode") ||
            lower.contains("safe mode") || lower.contains("కిడ్స్ మోడ్") ||
            lower.contains("చైల్డ్ మోడ్") || lower.contains("సేఫ్ మోడ్") ||
            lower.contains("పిల్లల మోడ్")
        if (hasKidsWord) {
            return if (lower.contains("off") || lower.contains("ఆఫ్") ||
                lower.contains("బంద్") || lower.contains("ఆపు") || lower.contains("తీసేయి")
            ) {
                ParsedCommand(AllowedCommand.KIDS_MODE_OFF, source = CommandSource.LOCAL_OFFLINE)
            } else {
                ParsedCommand(AllowedCommand.KIDS_MODE_ON, source = CommandSource.LOCAL_OFFLINE)
            }
        }

        // 1. SOS Emergency
        if (lower.contains("sos") || lower.contains("emergency") ||
            lower.contains("ఎమర్జెన్సీ") || lower.contains("కాపాడు") || lower.contains("112")
        ) {
            return ParsedCommand(AllowedCommand.OPEN_SOS, source = CommandSource.LOCAL_OFFLINE)
        }

        // 2. Torch ON / OFF
        val hasLightWord = lower.contains("torch") || lower.contains("flash") ||
            lower.contains("light") || lower.contains("టార్చ్") ||
            lower.contains("ఫ్లాష్") || lower.contains("లైట్")
        if (hasLightWord) {
            if (lower.contains("off") || lower.contains("ఆఫ్") ||
                lower.contains("ఆర్పు") || lower.contains("బంద్") || lower.contains("aapu")
            ) {
                return ParsedCommand(AllowedCommand.TORCH_OFF, source = CommandSource.LOCAL_OFFLINE)
            }
            if (lower.contains("on") || lower.contains("ఆన్") ||
                lower.contains("వేయి") || lower.contains("వెలిగించు") || lower.contains("veyi")
            ) {
                return ParsedCommand(AllowedCommand.TORCH_ON, source = CommandSource.LOCAL_OFFLINE)
            }
        }

        // 3. Read Notifications
        val wantsRead = lower.contains("చదువు") || lower.contains("chaduvu") || lower.contains("read")
        val hasNotifWord = lower.contains("notification") || lower.contains("నోటిఫికేషన్") ||
            lower.contains("మెసేజ్") || lower.contains("message")
        if (wantsRead && hasNotifWord) {
            return ParsedCommand(AllowedCommand.READ_NOTIFICATIONS, source = CommandSource.LOCAL_OFFLINE)
        }

        // 4. Set Alarm
        if (lower.contains("alarm") || lower.contains("అలారం")) {
            val (hour, minute) = extractTime(lower)
            if (hour in 0..23) {
                return ParsedCommand(
                    command = AllowedCommand.SET_ALARM,
                    hour = hour,
                    minute = minute,
                    source = CommandSource.LOCAL_OFFLINE
                )
            }
        }

        // 5. WhatsApp Message
        if (lower.contains("whatsapp") || lower.contains("వాట్సాప్")) {
            val rawContact = extractTargetName(
                text,
                listOf("whatsapp", "వాట్సాప్", "మెసేజ్", "message", "పంపు", "pampu", "send", "చెయ్", "chey", "పెట్టు", "pettu")
            )
            val resolvedContact = context.resolveContactOrLast(rawContact)
            if (resolvedContact.isNotEmpty()) {
                context.updateContact(resolvedContact)
            }
            return ParsedCommand(
                command = AllowedCommand.SEND_WHATSAPP,
                contactName = resolvedContact,
                source = CommandSource.LOCAL_OFFLINE
            )
        }

        // 6. SMS Message
        if (lower.contains("sms") || lower.contains("ఎస్ఎంఎస్") ||
            ((lower.contains("మెసేజ్") || lower.contains("message")) &&
                (lower.contains("పంపు") || lower.contains("pampu") || lower.contains("send")))
        ) {
            val rawContact = extractTargetName(
                text,
                listOf("sms", "ఎస్ఎంఎస్", "మెసేజ్", "message", "పంపు", "pampu", "send", "చెయ్", "chey")
            )
            val resolvedContact = context.resolveContactOrLast(rawContact)
            if (resolvedContact.isNotEmpty()) {
                context.updateContact(resolvedContact)
            }
            return ParsedCommand(
                command = AllowedCommand.SEND_SMS,
                contactName = resolvedContact,
                source = CommandSource.LOCAL_OFFLINE
            )
        }

        // 7. Phone Call
        if (lower.contains("call") || lower.contains("ఫోన్") || lower.contains("కాల్") || lower.contains("phone chey")) {
            val rawContact = extractTargetName(
                text,
                listOf("call", "phone", "ఫోన్", "కాల్", "చెయ్", "చేయి", "chey", "cheyyi", "kottu", "కొట్టు")
            )
            val resolvedContact = context.resolveContactOrLast(rawContact)
            if (resolvedContact.isNotEmpty()) {
                context.updateContact(resolvedContact)
            }
            return ParsedCommand(
                command = AllowedCommand.CALL_CONTACT,
                contactName = resolvedContact,
                source = CommandSource.LOCAL_OFFLINE
            )
        }

        return null
    }

    fun parseAndValidateAiResponse(
        rawAiText: String,
        fromDirectUserVoice: Boolean,
        context: LocalConversationContext
    ): AiParsedResult {
        val trimmed = rawAiText.trim()
        if (!fromDirectUserVoice) {
            return AiParsedResult.ChatReply(stripJsonFence(trimmed))
        }

        val jsonStr = extractJsonBlock(trimmed) ?: return AiParsedResult.ChatReply(trimmed)

        return try {
            val obj = JSONObject(jsonStr)
            val type = obj.optString("type", "").lowercase(Locale.ROOT)
            val spokenIntro = obj.optString("reply", "").trim()

            if (type == "action" || obj.has("actions") || obj.has("command")) {
                val actionsList = mutableListOf<ParsedCommand>()

                if (obj.has("actions")) {
                    val arr: JSONArray = obj.optJSONArray("actions") ?: JSONArray()
                    for (i in 0 until minOf(arr.length(), 2)) {
                        val item = arr.optJSONObject(i) ?: continue
                        parseSingleJsonCommand(item, context)?.let { actionsList.add(it) }
                    }
                } else {
                    parseSingleJsonCommand(obj, context)?.let { actionsList.add(it) }
                }

                if (actionsList.isNotEmpty()) {
                    AiParsedResult.ActionCommands(actionsList, spokenIntro)
                } else {
                    AiParsedResult.ChatReply(
                        spokenIntro.ifEmpty { "క్షమించండి, ఆ పని చేయడానికి నాకు అనుమతి లేదు." }
                    )
                }
            } else {
                val reply = obj.optString("reply", trimmed).trim()
                AiParsedResult.ChatReply(reply.ifEmpty { trimmed })
            }
        } catch (_: Exception) {
            AiParsedResult.ChatReply(trimmed)
        }
    }

    private fun parseSingleJsonCommand(
        obj: JSONObject,
        context: LocalConversationContext
    ): ParsedCommand? {
        val cmdId = obj.optString("command", "")
        val allowed = AllowedCommand.fromId(cmdId)
        if (allowed == AllowedCommand.NONE) return null

        val params = obj.optJSONObject("params") ?: obj
        val rawContact = params.optString("contact_name", params.optString("contact", "")).trim()
        val resolvedContact = if (allowed.requiresContact) {
            val r = context.resolveContactOrLast(rawContact)
            if (r.isNotEmpty()) context.updateContact(r)
            r
        } else {
            ""
        }

        val message = params.optString("message", "").trim()
        val hour = params.optInt("hour", -1)
        val minute = params.optInt("minute", 0).coerceIn(0, 59)

        return ParsedCommand(
            command = allowed,
            contactName = resolvedContact,
            message = message,
            hour = hour,
            minute = minute,
            source = CommandSource.AI_STRUCTURED
        )
    }

    private fun extractJsonBlock(text: String): String? {
        val start = text.indexOf('{')
        val end = text.lastIndexOf('}')
        if (start >= 0 && end > start) {
            return text.substring(start, end + 1)
        }
        return null
    }

    private fun stripJsonFence(text: String): String {
        return text.replace("```json", "").replace("```", "").trim()
    }

    private fun extractTargetName(sentence: String, keywordsToRemove: List<String>): String {
        var result = sentence
        for (kw in keywordsToRemove) {
            result = result.replace(Regex("(?i)\\b${Regex.escape(kw)}\\b"), " ")
                .replace(kw, " ", ignoreCase = true)
        }
        result = result.replace(Regex("\\s+"), " ").trim()
        val suffixes = listOf("కి", "కు", "ki", "ku")
        for (suf in suffixes) {
            if (result.endsWith(suf) && result.length > suf.length + 1) {
                result = result.dropLast(suf.length).trim()
                break
            }
        }
        return result
    }

    private fun extractTime(lower: String): Pair<Int, Int> {
        val colonMatch = Regex("(\\d{1,2})[:.](\\d{2})").find(lower)
        var hour = -1
        var minute = 0

        if (colonMatch != null) {
            hour = colonMatch.groupValues[1].toIntOrNull() ?: -1
            minute = colonMatch.groupValues[2].toIntOrNull() ?: 0
        } else {
            val numMatch = Regex("(\\d{1,2})").find(lower)
            hour = numMatch?.groupValues?.get(1)?.toIntOrNull() ?: -1
        }

        if (hour !in 0..23) return -1 to 0

        val isPm = lower.contains("pm") || lower.contains("సాయంత్రం") ||
            lower.contains("రాత్రి") || lower.contains("మధ్యాహ్నం")
        val isAm = lower.contains("am") || lower.contains("ఉదయం")

        if (isPm && hour in 1..11) hour += 12
        if (isAm && hour == 12) hour = 0

        return hour to minute.coerceIn(0, 59)
    }
}
