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
    data class OpenWhatsAppChat(val targetName: String) : VoiceCommand()
    data class PrefillWhatsAppMessage(val messageText: String) : VoiceCommand()
    data class Call(val targetName: String) : VoiceCommand()
    data class PlaySong(val query: String) : VoiceCommand()
    data class OpenApp(val appQuery: String) : VoiceCommand()
    data class Unknown(val rawText: String) : VoiceCommand()
}

object AiraPhrases {
    fun callConfirm(name: String, last4: String): String {
        val options = listOf(
            "$name (చివరి 4 అంకెలు $last4) కి కాల్ చేయాలా? సరే అని చెప్పండి.",
            "$name నంబర్ ($last4) కి కాల్ కలపమంటారా? సరే అనండి.",
            "$name (చివరి అంకెలు $last4) కి ఫోన్ చేయాలా అండీ? సరే అని చెప్పండి.",
            "$name ($last4) కి కాల్ కనెక్ట్ చేయనా? ఓకే అయితే సరే అనండి.",
            "$name (చివరి 4 అంకెలు $last4) కి కాల్ స్టార్ట్ చేయాలా? సరే లేదా వద్దు చెప్పండి."
        )
        return options.random()
    }

    fun whatsappAskToSend(name: String, msg: String): String {
        val options = listOf(
            "$name కి '$msg' పంపనా? సరే అని చెప్పండి.",
            "$name కి '$msg' అని వాట్సాప్‌లో పంపమంటారా? సరే అనండి.",
            "$name కి '$msg' మెసేజ్ పంపేయనా? ఓకే అయితే సరే చెప్పండి.",
            "$name కి '$msg' పంపడానికి సరే అని చెప్పండి."
        )
        return options.random()
    }

    fun whatsappConfirm(name: String, last4: String, msg: String): String {
        val options = listOf(
            "$name ($last4) కి వాట్సాప్‌లో '$msg' పంపాలా? సరే అని చెప్పండి.",
            "$name (చివరి అంకెలు $last4) కి వాట్సాప్ మెసేజ్ '$msg' పంపమంటారా? సరే అనండి.",
            "$name ($last4) కి వాట్సాప్‌లో '$msg' అని పెట్టనా? ఓకే అయితే సరే చెప్పండి.",
            "$name (నంబర్ $last4) కి '$msg' వాట్సాప్ చేయాలా అండీ? సరే అని చెప్పండి."
        )
        return options.random()
    }

    fun smsConfirm(name: String, last4: String, msg: String): String {
        val options = listOf(
            "$name ($last4) కి SMS '$msg' పంపాలా? సరే అని చెప్పండి.",
            "$name (చివరి అంకెలు $last4) కి '$msg' అని SMS పంపమంటారా? సరే అనండి.",
            "$name ($last4) కి '$msg' మెసేజ్ SMS చేయనా అండీ? సరే చెప్పండి.",
            "$name (నంబర్ $last4) కి SMS '$msg' పంపడానికి సరే అని చెప్పండి."
        )
        return options.random()
    }

    fun alarmConfirm(hour: Int, minute: Int): String {
        val hhmm = "$hour:${minute.toString().padStart(2, '0')}"
        val options = listOf(
            "$hhmm కి అలారం పెట్టాలా? సరే అని చెప్పండి.",
            "$hhmm కి అలారం సెట్ చేయమంటారా అండీ? సరే అనండి.",
            "$hhmm టైం కి అలారం పెట్టనా? ఓకే అయితే సరే చెప్పండి.",
            "$hhmm కి అలారం ఫిక్స్ చేయాలా? సరే లేదా వద్దు అనండి."
        )
        return options.random()
    }

    fun actionCancelled(): String {
        val options = listOf(
            "సరే అండీ, రద్దు చేశాను.",
            "ఓకే, క్యాన్సిల్ చేశాను.",
            "సరే, చేయలేదు లెండి.",
            "పక్కన పెట్టేశాను అండీ.",
            "రద్దు చేశాను, ఇంకేమైనా కావాలా?"
        )
        return options.random()
    }

    fun actionDeclined(): String {
        val options = listOf(
            "సరే, వద్దు లెండి.",
            "ఓకే అండీ, ఆపేశాను.",
            "సరే, చేయట్లేదు.",
            "పర్లేదు అండీ, క్యాన్సిల్ చేశాను."
        )
        return options.random()
    }

    fun torchToggled(turnOn: Boolean): String {
        return if (turnOn) {
            listOf(
                "టార్చ్ ఆన్ చేశాను.",
                "ఫ్లాష్ లైట్ ఆన్ చేశాను అండీ.",
                "లైట్ వేసేశాను.",
                "టార్చ్ ఆన్ అయింది అండీ."
            ).random()
        } else {
            listOf(
                "టార్చ్ ఆఫ్ చేశాను.",
                "ఫ్లాష్ లైట్ ఆపేశాను అండీ.",
                "లైట్ ఆఫ్ చేశాను.",
                "టార్చ్ బంద్ చేశాను అండీ."
            ).random()
        }
    }

    fun callingNow(name: String): String {
        val options = listOf(
            "$name కి కాల్ చేస్తున్నాను.",
            "$name కి ఫోన్ కలుపుతున్నాను అండీ.",
            "$name కి కాల్ కనెక్ట్ చేస్తున్నాను.",
            "ఇప్పుడే $name కి కాల్ చేస్తున్నాను."
        )
        return options.random()
    }

    fun contactNotFound(target: String): String {
        val options = listOf(
            "$target నంబర్ మీ ఫోన్‌లో దొరకలేదు.",
            "$target పేరుతో కాంటాక్ట్ కనిపించలేదు అండీ.",
            "మీ కాంటాక్ట్స్‌లో $target దొరకలేదు.",
            "$target నంబర్ నాకు కనిపించట్లేదు, పేరు మళ్ళీ చెప్పండి."
        )
        return options.random()
    }

    fun askContactName(): String {
        val options = listOf(
            "ఎవరికి చేయాలో పేరు చెప్పండి అండీ.",
            "ఎవరి పేరు కావాలో మళ్ళీ చెప్పండి.",
            "కాంటాక్ట్ పేరు స్పష్టంగా చెప్పండి అండీ.",
            "ఎవరికి కాల్ చేయాలో పేరు చెప్పగలరా?"
        )
        return options.random()
    }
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

        // 4B. Open specific WhatsApp chat ("Ravi chat open cheyyi" / "రవి చాట్ ఓపెన్ చెయ్యి")
        if ((lower.contains("chat") || lower.contains("చాట్")) &&
            (lower.contains("open") || lower.contains("ఓపెన్") || lower.contains("తెరువు"))
        ) {
            val target = text
                .replace(Regex("(?i)(whatsapp|వాట్సాప్|వాట్స్అప్|chat|చాట్|open|ఓపెన్|తెరువు|చేయి|చెయ్యి|చేయండి|కి|కు)"), " ")
                .replace(Regex("\\s+"), " ")
                .trim()
            if (target.isNotEmpty()) {
                return VoiceCommand.OpenWhatsAppChat(target)
            }
        }

        // 4C. Prefill message in active chat ("Repu kaluddam ani message pettu")
        if ((lower.contains("message pettu") || lower.contains("మెసేజ్ పెట్టు") || lower.contains("మెసేజ్ టైప్") ||
            (lower.contains("ani ") && (lower.contains("pettu") || lower.contains("పెట్టు"))) ||
            (lower.contains("అని ") && lower.contains("పెట్టు"))) &&
            !lower.contains("whatsapp") && !lower.contains("వాట్సాప్")
        ) {
            val msg = text
                .replace(Regex("(?i)(అని|ani)?\\s*(మెసేజ్|message)?\\s*(పెట్టు|pettu|టైప్ చేయి|టైప్ చెయ్యి|type cheyyi)$"), "")
                .trim()
            if (msg.isNotEmpty()) {
                return VoiceCommand.PrefillWhatsAppMessage(msg)
            }
        }

        // 5. WhatsApp open vs WhatsApp message
        val waKeywords = listOf("వాట్సాప్", "వాట్స్అప్", "వాట్సఅప్", "వాట్సప్", "వాట్స్ యాప్", "వాట్స్\u200cయాప్", "whatsapp", "vatsap", "watsapp")
        val matchedWa = waKeywords.firstOrNull { lower.contains(it) }
        if (matchedWa != null) {
            val isOpenOnly = listOf("open", "ఓపెన్", "తెరువు", "తెరవండి", "launch", "స్టార్ట్").any { lower.contains(it) } &&
                listOf("పంపు", "మెసేజ్", "send", "message", "msg", "చాట్", "chat").none { lower.contains(it) }
            if (isOpenOnly) {
                return VoiceCommand.OpenApp("whatsapp")
            }
            return parseWhatsApp(text, matchedWa)
        }

        // 6. Read Notifications / Messages
        val msgWords = listOf("మెసేజ్", "మెసేజెస్", "message", "messages", "చదువు")
        if (msgWords.any { lower.contains(it) }) {
            return VoiceCommand.ReadMessages
        }

        // 7. Phone Call
        val callWords = listOf("call", "కాల్", "ఫోన్ చేయి", "ఫోన్ చెయ్యి", "ఫోన్ చేయ్", "ఫోన్ చెయ్", "ఫోన్ చెయ్యు", "ఫోన్ చేయండి", "ఫోన్ కొట్టు")
        if (callWords.any { lower.contains(it) }) {
            val cleaned = text
                .replace(Regex("(?i)(call|కాల్|ఫోన్|చేయి|చెయ్యి|చేయ్|చెయ్|చెయ్యు|చేయండి|కొట్టు|కి|కు|to)"), " ")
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
        var after = text.substring(idx + keyword.length).trim()
        after = after.replace(Regex("^(లో|lo)\\s*"), "").trim()

        var targetName = before
            .replace(Regex("(కి|కు|తో|to)$"), "")
            .trim()

        if (targetName.isEmpty()) {
            val kiMatch = Regex("^(\\S+)(?:కి|కు|తో)\\s+(.+)$").find(after)
            if (kiMatch != null) {
                targetName = kiMatch.groupValues[1].trim()
                after = kiMatch.groupValues[2].trim()
            }
        }

        val messageText = after
            .replace(Regex("^(?i)(మెసేజ్|మెసేజ్‌|message|పంపు|పంపించు|పెట్టు|send|అని)\\s*"), "")
            .replace(Regex("\\s*(అని)?\\s*(మెసేజ్|message)?\\s*(పంపు|పంపించు|పెట్టు|send|అని)$"), "")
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
