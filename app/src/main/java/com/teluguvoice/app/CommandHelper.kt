package com.teluguvoice.app

sealed class VoiceCommand {
    object CrisisSupport : VoiceCommand()
    object EmergencySos : VoiceCommand()
    object Emergency112 : VoiceCommand()
    object HealthMoneyGuard : VoiceCommand()
    data class Torch(val turnOn: Boolean) : VoiceCommand()
    data class Alarm(val hour: Int, val minute: Int) : VoiceCommand()
    object ReadMessages : VoiceCommand()
    data class WhatsApp(val targetName: String, val messageText: String) : VoiceCommand()
    data class Call(val targetName: String) : VoiceCommand()
    data class PlaySong(val query: String) : VoiceCommand()
    data class OpenApp(val appQuery: String) : VoiceCommand()
    data class Unknown(val rawText: String) : VoiceCommand()
}

object CommandHelper {

    fun parse(rawInput: String): VoiceCommand {
        val text = rawInput.trim()
        val lower = text.lowercase()

        // 0. Crisis Support (highest priority)
        if (AiraSafety.isCrisis(text)) {
            return VoiceCommand.CrisisSupport
        }

        // 1A. Family SOS ("help" 3 times / "sos")
        val helpCount = Regex("help|aapada|ఆపద|హెల్ప్").findAll(lower).count()
        if (lower.contains("sos") || helpCount >= 3) {
            return VoiceCommand.EmergencySos
        }

        // 1B. Emergency 112
        val emergencyWords = listOf("112", "help", "aapada", "ఆపద", "హెల్ప్", "ఎమర్జెన్సీ", "సహాయం")
        if (emergencyWords.any { lower.contains(it) }) {
            return VoiceCommand.Emergency112
        }

        // 2. Health & Money safety guard (on-device)
        val healthMoneyWords = listOf(
            "tablet", "medicine", "doctor", "fever", "pain", "sugar", "bp",
            "టాబ్లెట్", "మందు", "జ్వరం", "నొప్పి", "షుగర్", "బీపీ",
            "loan", "invest", "stock", "share market", "crypto", "లక్షలు", "లోన్", "పెట్టుబడి"
        )
        if (healthMoneyWords.any { lower.contains(it) }) {
            return VoiceCommand.HealthMoneyGuard
        }

        // 3. Torch ON/OFF
        if (lower.contains("torch") || lower.contains("light") || lower.contains("టార్చ్") || lower.contains("లైట్")) {
            val turnOff = lower.contains("off") || lower.contains("ఆఫ్") || lower.contains("ఆపు") || lower.contains("బంద్")
            return VoiceCommand.Torch(!turnOff)
        }

        // 4. Alarm
        if (lower.contains("alarm") || lower.contains("అలారం")) {
            val nums = Regex("\\d+").findAll(lower).map { it.value.toInt() }.toList()
            val hour = (nums.getOrNull(0) ?: 7).coerceIn(0, 23)
            val minute = (nums.getOrNull(1) ?: 0).coerceIn(0, 59)
            return VoiceCommand.Alarm(hour, minute)
        }

        // 5. WhatsApp message
        val waKeywords = listOf("వాట్సాప్", "వాట్స్అప్", "వాట్సఅప్", "వాట్సప్", "వాట్స్ యాప్", "whatsapp", "vatsap", "watsapp")
        val matchedWa = waKeywords.firstOrNull { lower.contains(it) }
        if (matchedWa != null) {
            return parseWhatsApp(text, matchedWa)
        }

        // 6. Read Notifications / Messages
        val msgWords = listOf("మెసేజ్", "మెసేజెస్", "message", "messages", "చదువు")
        if (msgWords.any { lower.contains(it) }) {
            return VoiceCommand.ReadMessages
        }

        // 7. Phone Call
        val callWords = listOf("call", "కాల్", "ఫోన్ చేయి", "ఫోన్ చెయ్యి", "ఫోన్ చేయండి")
        if (callWords.any { lower.contains(it) }) {
            val cleaned = text
                .replace(Regex("(?i)(call|కాల్|ఫోన్|చేయి|చెయ్యి|చేయండి|కి|కు|to)"), " ")
                .replace(Regex("\\s+"), " ")
                .trim()
            return VoiceCommand.Call(cleaned)
        }

        // 8. Play Song
        val songWords = listOf("పాట", "పాటలు", "song", "music", "సంగీతం")
        if (songWords.any { lower.contains(it) }) {
            val query = text
                .replace(Regex("(?i)(పాట|పాటలు|పెట్టు|వేయి|song|play|music|సంగీతం)"), " ")
                .replace(Regex("\\s+"), " ")
                .trim()
            return VoiceCommand.PlaySong(query.ifEmpty { "telugu devotional songs" })
        }

        // 9. Open App
        val openWords = listOf("open", "ఓపెన్", "తెరువు", "తెరవండి")
        if (openWords.any { lower.contains(it) }) {
            val appQuery = text
                .replace(Regex("(?i)(open|ఓపెన్|తెరువు|తెరవండి|చేయి|చెయ్యి|యాప్|app)"), " ")
                .replace(Regex("\\s+"), " ")
                .trim()
            if (appQuery.isNotEmpty()) {
                return VoiceCommand.OpenApp(appQuery)
            }
        }

        return VoiceCommand.Unknown(text)
    }

    private fun parseWhatsApp(text: String, keyword: String): VoiceCommand.WhatsApp {
        val idx = text.lowercase().indexOf(keyword.lowercase())
        val before = text.substring(0, idx).trim()
        val after = text.substring(idx + keyword.length).trim()

        val targetName = before
            .replace(Regex("(కి|కు|తో|to)$"), "")
            .trim()

        val messageText = after
            .replace(Regex("^(?i)(మెసేజ్|మెసేజ్‌|message|పంపు|పంపించు|send|అని)\\s*"), "")
            .replace(Regex("\\s*(పంపు|పంపించు|అని)$"), "")
            .trim()

        return VoiceCommand.WhatsApp(
            targetName = targetName,
            messageText = messageText.ifEmpty { "హాయ్" }
        )
    }

    fun teluguToEnglish(input: String): String {
        val map = mapOf(
            'అ' to "a", 'ఆ' to "aa", 'ఇ' to "i", 'ఈ' to "ee", 'ఉ' to "u", 'ఊ' to "oo",
            'ఎ' to "e", 'ఏ' to "e", 'ఐ' to "ai", 'ఒ' to "o", 'ఓ' to "o", 'ఔ' to "au",
            'క' to "k", 'ఖ' to "kh", 'గ' to "g", 'ఘ' to "gh",
            'చ' to "ch", 'ఛ' to "ch", 'జ' to "j", 'ఝ' to "jh",
            'ట' to "t", 'ఠ' to "th", 'డ' to "d", 'ఢ' to "dh", 'ణ' to "n",
            'త' to "t", 'థ' to "th", 'ద' to "d", 'ధ' to "dh", 'న' to "n",
            'ప' to "p", 'ఫ' to "f", 'బ' to "b", 'భ' to "bh", 'మ' to "m",
            'య' to "y", 'ర' to "r", 'ల' to "l", 'వ' to "v", 'శ' to "sh",
            'ష' to "sh", 'స' to "s", 'హ' to "h", 'ళ' to "l",
            'ా' to "a", 'ి' to "i", 'ీ' to "i", 'ు' to "u", 'ూ' to "u",
            'ె' to "e", 'ే' to "e", 'ై' to "ai", 'ొ' to "o", 'ో' to "o", 'ౌ' to "au",
            'ం' to "m", '్' to ""
        )
        val sb = StringBuilder()
        for (ch in input.lowercase()) {
            sb.append(map[ch] ?: ch)
        }
        return sb.toString()
    }
}
