package com.teluguvoice.app

import android.Manifest
import android.app.SearchManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.net.Uri
import android.provider.AlarmClock
import android.provider.ContactsContract
import android.provider.MediaStore
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat

data class ContactMatch(
    val name: String,
    val phoneNumber: String
) {
    fun last4Digits(): String {
        val digits = phoneNumber.replace(Regex("[^0-9]"), "")
        return if (digits.length >= 4) digits.takeLast(4) else digits
    }
}

sealed class PendingAction(val confirmSpeech: String, val confirmDisplay: String, val needs3SecDelay: Boolean = false) {
    class Torch(val turnOn: Boolean) : PendingAction(
        confirmSpeech = if (turnOn) "టార్చ్ ఆన్ చేస్తున్నా, సరేనా?" else "టార్చ్ ఆఫ్ చేస్తున్నా, సరేనా?",
        confirmDisplay = if (turnOn) "Torch ON chestunna, sare na?" else "Torch OFF chestunna, sare na?"
    )

    class Alarm(val hour: Int, val minute: Int) : PendingAction(
        confirmSpeech = "$hour గంటల ${if (minute > 0) "$minute నిమిషాలకు" else ""} అలారం పెడుతున్నా, సరేనా?",
        confirmDisplay = "$hour:${minute.toString().padStart(2, '0')} ki alarm pedutunna, sare na?"
    )

    class OpenApp(val label: String, val packageName: String) : PendingAction(
        confirmSpeech = "$label ఓపెన్ చేస్తున్నా, సరేనా?",
        confirmDisplay = "$label open chestunna, sare na?"
    )

    class PlaySong(val query: String) : PendingAction(
        confirmSpeech = "$query పాట పెడుతున్నా, సరేనా?",
        confirmDisplay = "'$query' paata pedutunna, sare na?"
    )

    class Call(val contact: ContactMatch) : PendingAction(
        confirmSpeech = "${contact.name}, చివరి అంకెలు ${contact.last4Digits()} కి కాల్ చేస్తున్నా, సరేనా?",
        confirmDisplay = "${contact.name} (Last 4: ${contact.last4Digits()}) ki call chestunna, sare na?",
        needs3SecDelay = true
    )

    object ReadMessages : PendingAction(
        confirmSpeech = "కొత్త మెసేజ్‌లు చదవమంటారా, సరేనా?",
        confirmDisplay = "Kotha messages chaduvutunna, sare na?"
    )

    class SendWhatsApp(val contact: ContactMatch, val messageText: String) : PendingAction(
        confirmSpeech = "${contact.name}, చివరి అంకెలు ${contact.last4Digits()} కి వాట్సాప్ లో $messageText అని మెసేజ్ పంపుతున్నా, సరేనా?",
        confirmDisplay = "${contact.name} (Last 4: ${contact.last4Digits()}) ki WhatsApp lo '$messageText' ani pampala?",
        needs3SecDelay = true
    )

    object Emergency112 : PendingAction(
        confirmSpeech = "అత్యవసర సహాయం 112 కి కాల్ చేయమంటారా? సరేనా?",
        confirmDisplay = "Emergency 112 ki call cheyyala?",
        needs3SecDelay = false
    )
}

sealed class CommandResult {
    data class ConfirmAction(val action: PendingAction) : CommandResult()
    data class NeedContactsPermission(val queryName: String, val pendingWhatsAppMsg: String? = null) : CommandResult()
    object NeedNotificationPermission : CommandResult()
    data class MultipleContacts(val matches: List<ContactMatch>, val pendingWhatsAppMsg: String? = null) : CommandResult()
    data class Error(val message: String, val speakText: String) : CommandResult()
}

object CommandHelper {

    private val whatsAppKeywords = listOf(
        "whatsapp", "whats app", "వాట్సాప్", "వాట్స్అప్", "వాట్సఅప్", "వాట్సప్", "వాట్స్ యాప్"
    )

    fun hasNotificationPermission(context: Context): Boolean {
        return NotificationManagerCompat.getEnabledListenerPackages(context).contains(context.packageName)
    }

    fun isConfirmationYes(text: String): Boolean {
        val lower = text.lowercase()
        val yesWords = listOf("సరే", "అవును", "ఓకే", "చెయ్యి", "చేయి", "పెట్టు", "చదువు", "పంపు", "sare", "avunu", "yes", "ok", "okay", "cheyi", "cheyyi")
        return yesWords.any { lower.contains(it) }
    }

    fun isConfirmationNo(text: String): Boolean {
        val lower = text.lowercase()
        val noWords = listOf("వద్దు", "కాదు", "ఆపు", "క్యాన్సిల్", "vaddu", "kaadu", "no", "cancel", "stop")
        return noWords.any { lower.contains(it) }
    }

    fun processAlternatives(
        context: Context,
        alternatives: List<String>,
        hasContactsPermission: Boolean,
        kidsSafeMode: Boolean
    ): CommandResult {
        var lastError: CommandResult? = null
        for (candidate in alternatives.take(5)) {
            val res = processCommand(context, candidate, hasContactsPermission, kidsSafeMode)
            if (res !is CommandResult.Error) {
                return res
            }
            if (lastError == null) {
                lastError = res
            }
        }
        return lastError ?: CommandResult.Error(
            "Naku teliyadu. Dayachesi spastanga cheppandi.",
            "నాకు తెలియదు. దయచేసి స్పష్టంగా చెప్పండి."
        )
    }

    fun processCommand(
        context: Context,
        spokenText: String,
        hasContactsPermission: Boolean,
        kidsSafeMode: Boolean
    ): CommandResult {
        val text = spokenText.trim()
        val lower = text.lowercase()

        // Point 6: Emergency 112 Help
        if (containsAny(lower, listOf("help", "emergency", "aapada", "ఆపద", "హెల్ప్", "సహాయం", "112"))) {
            return CommandResult.ConfirmAction(PendingAction.Emergency112)
        }

        // Point 3: Health & Money guard
        val sensitiveAdviceWords = listOf(
            "doctor", "medicine", "tablet", "health", "fever", "pain",
            "డాక్టర్", "మందులు", "టాబ్లెట్", "ఆరోగ్యం", "జ్వరం", "నొప్పి",
            "money", "loan", "bank", "invest", "upi", "payment", "pay",
            "డబ్బు", "లోన్", "బ్యాంక్", "పెట్టుబడి", "పేమెంట్"
        )
        if (containsAny(lower, sensitiveAdviceWords)) {
            return CommandResult.Error(
                "Aarogyam leda dabbu vishayallo nenu salaha ivvalenu. Doctor leda family ni adagandi.",
                "ఆరోగ్యం లేదా డబ్బు విషయాల్లో నేను సలహా ఇవ్వలేను. దయచేసి డాక్టర్ లేదా కుటుంబ సభ్యులను అడగండి."
            )
        }

        // 1. Torch ON / OFF
        if (containsAny(lower, listOf("torch", "flash", "light", "టార్చ్", "లైట్", "ఫ్లాష్"))) {
            val turnOn = !containsAny(lower, listOf("off", "ఆఫ్", "ఆపు", "bandh", "బంద్"))
            return CommandResult.ConfirmAction(PendingAction.Torch(turnOn))
        }

        // 2. Set Alarm
        if (containsAny(lower, listOf("alarm", "అలారం"))) {
            return parseAlarmCommand(lower)
        }

        // 3. Send WhatsApp Message (supports all Telugu spellings of WhatsApp)
        val hasWhatsApp = containsAny(lower, whatsAppKeywords) || teluguToEnglish(lower).contains("vatsap")
        if (hasWhatsApp &&
            containsAny(lower, listOf("send", "pampu", "పంపు", "పంపించు", "పెట్టు", "చెప్పు", "cheppu", "message", "మెసేజ్"))
        ) {
            return handleWhatsAppCommand(context, text, hasContactsPermission)
        }

        // 4. Open an App
        if (containsAny(lower, listOf("open", "ఓపెన్", "తెరువు", "start"))) {
            return findAppToOpen(context, lower, kidsSafeMode)
        }

        // 5. Read New Messages
        if (containsAny(lower, listOf("message", "messages", "sms", "మెసేజ్", "మెసేజెస్", "సందేశం", "చదువు", "read"))) {
            if (!hasNotificationPermission(context)) {
                return CommandResult.NeedNotificationPermission
            }
            return CommandResult.ConfirmAction(PendingAction.ReadMessages)
        }

        // 6. Play a Song (Point 4: Block random videos in Kids Safe Mode)
        if (containsAny(lower, listOf("song", "music", "paata", "పాట", "పాటలు", "మ్యూజిక్", "play"))) {
            if (kidsSafeMode) {
                return CommandResult.Error(
                    "Kids Safe Mode ON lo undi. Random songs/videos open cheyyadam ledu.",
                    "సేఫ్ మోడ్ ఆన్ లో ఉంది. బయటి పాటలు లేదా వీడియోలు ఓపెన్ చేయడం లేదు."
                )
            }
            val songQuery = extractSongQuery(text)
            return CommandResult.ConfirmAction(PendingAction.PlaySong(songQuery))
        }

        // 7. Call a Contact
        if (containsAny(lower, listOf("call", "కాల్", "ఫోన్", "phone"))) {
            val nameQuery = extractNameForCall(text)
            if (nameQuery.isBlank()) {
                return CommandResult.Error(
                    "Naku teliyadu. Evariki call cheyalo peru cheppandi.",
                    "నాకు తెలియదు. ఎవరికి కాల్ చేయాలో పేరు చెప్పండి."
                )
            }
            if (!hasContactsPermission) {
                return CommandResult.NeedContactsPermission(nameQuery)
            }
            return searchContactForCall(context, nameQuery)
        }

        return CommandResult.Error(
            "Naku teliyadu. Torch, Alarm, Call, Open App, Message, WhatsApp, leda Help ani cheppandi.",
            "నాకు తెలియదు. మళ్ళీ స్పష్టంగా చెప్పండి."
        )
    }

    private fun handleWhatsAppCommand(context: Context, text: String, hasContactsPermission: Boolean): CommandResult {
        val (nameQuery, msgBody) = parseWhatsAppParts(text)
        if (nameQuery.isBlank() || msgBody.isBlank()) {
            return CommandResult.Error(
                "Naku teliyadu. Evariki em message pampalo spastanga cheppandi.",
                "నాకు తెలియదు. ఎవరికి ఏం మెసేజ్ పంపాలో స్పష్టంగా చెప్పండి."
            )
        }
        if (!hasContactsPermission) {
            return CommandResult.NeedContactsPermission(nameQuery, msgBody)
        }
        return searchContactForCall(context, nameQuery, pendingWhatsAppMsg = msgBody)
    }

    private fun parseWhatsAppParts(text: String): Pair<String, String> {
        val splitKeywords = listOf("పంపించు", "పంపు", "పెట్టు", "చెప్పు", "pampu", "send", "cheppu")
        var splitIndex = -1
        var matchedWordLen = 0
        val lower = text.lowercase()

        for (kw in splitKeywords) {
            val idx = lower.indexOf(kw)
            if (idx != -1 && (splitIndex == -1 || idx > splitIndex)) {
                splitIndex = idx
                matchedWordLen = kw.length
            }
        }

        if (splitIndex == -1) return Pair("", "")

        var beforePart = text.substring(0, splitIndex)
        for (wa in whatsAppKeywords) {
            beforePart = beforePart.replace(wa, " ", ignoreCase = true)
        }
        beforePart = beforePart
            .replace("మెసేజ్", " ")
            .replace("message", " ", ignoreCase = true)
            .trim()
        val nameQuery = extractNameForCall(beforePart)

        var msgBody = text.substring(splitIndex + matchedWordLen).trim()
        msgBody = msgBody
            .replace(Regex("(?i)\\b(ani|message|pampu|send)\\b"), " ")
            .replace("అని", " ")
            .replace("మెసేజ్", " ")
            .trim()

        return Pair(nameQuery, msgBody)
    }

    fun executeAction(context: Context, action: PendingAction): Pair<String, String> {
        return when (action) {
            is PendingAction.Torch -> setTorch(context, action.turnOn)
            is PendingAction.Alarm -> startAlarm(context, action.hour, action.minute)
            is PendingAction.OpenApp -> launchApp(context, action.label, action.packageName)
            is PendingAction.PlaySong -> startSong(context, action.query)
            is PendingAction.Call -> makeCall(context, action.contact)
            is PendingAction.ReadMessages -> readIncomingMessages()
            is PendingAction.SendWhatsApp -> openWhatsAppChat(context, action.contact, action.messageText)
            is PendingAction.Emergency112 -> makeEmergencyCall(context)
        }
    }

    private fun makeEmergencyCall(context: Context): Pair<String, String> {
        val uri = Uri.fromParts("tel", "112", null)
        val hasCallPerm = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.CALL_PHONE
        ) == PackageManager.PERMISSION_GRANTED
        val intent = if (hasCallPerm) Intent(Intent.ACTION_CALL, uri) else Intent(Intent.ACTION_DIAL, uri)
        context.startActivity(intent)
        return Pair("Emergency 112 ki connect chestunnanu.", "112 ఎమర్జెన్సీ కి కాల్ చేస్తున్నాను.")
    }

    private fun openWhatsAppChat(context: Context, contact: ContactMatch, messageText: String): Pair<String, String> {
        var digits = contact.phoneNumber.replace(Regex("[^0-9]"), "")
        if (digits.length == 10) {
            digits = "91$digits"
        }
        return try {
            WhatsAppPendingState.waitingForSend = true
            val url = "https://wa.me/$digits?text=${Uri.encode(messageText)}"
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
            context.startActivity(intent)
            Pair(
                "${contact.name} WhatsApp chat open chesanu. Final Send button nokkandi!",
                "మెసేజ్ టైప్ చేశాను, ఇప్పుడు సెండ్ బటన్ నొక్కండి."
            )
        } catch (e: Exception) {
            WhatsAppPendingState.waitingForSend = false
            Pair("WhatsApp open cheyadam kudaraledu.", "వాట్సాప్ ఓపెన్ చేయడం కుదరలేదు.")
        }
    }

    private fun readIncomingMessages(): Pair<String, String> {
        val msgs = MessageStore.getAndClearMessages()
        if (msgs.isEmpty()) {
            return Pair("Kotha messages emi levu.", "కొత్త మెసేజ్‌లు ఏమీ లేవు.")
        }
        val speechBuilder = StringBuilder()
        val displayBuilder = StringBuilder()
        for (m in msgs) {
            speechBuilder.append("${m.appName} లో ${m.sender} పంపిన మెసేజ్: ${m.body}. ")
            displayBuilder.append("${m.appName} (${m.sender}): ${m.body}\n")
        }
        return Pair(displayBuilder.toString().trim(), speechBuilder.toString().trim())
    }

    fun makeCall(context: Context, contact: ContactMatch, forceDialer: Boolean = false): Pair<String, String> {
        val cleanNumber = contact.phoneNumber.replace(Regex("[^0-9+]"), "")
        val uri = Uri.fromParts("tel", cleanNumber, null)
        val hasCallPerm = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.CALL_PHONE
        ) == PackageManager.PERMISSION_GRANTED

        return if (!forceDialer && hasCallPerm) {
            val intent = Intent(Intent.ACTION_CALL, uri)
            context.startActivity(intent)
            Pair("${contact.name} ki call chestunnanu.", "${contact.name} కి కాల్ చేస్తున్నాను.")
        } else {
            val intent = Intent(Intent.ACTION_DIAL, uri)
            context.startActivity(intent)
            Pair("${contact.name} number dialer lo open chesanu.", "${contact.name} నంబర్ డయలర్ లో ఓపెన్ చేశాను.")
        }
    }

    private fun containsAny(text: String, keywords: List<String>): Boolean {
        return keywords.any { text.contains(it) }
    }

    private fun setTorch(context: Context, turnOn: Boolean): Pair<String, String> {
        return try {
            val cameraManager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
            var foundFlash = false
            for (id in cameraManager.cameraIdList) {
                val hasFlash = cameraManager.getCameraCharacteristics(id)
                    .get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
                if (hasFlash) {
                    cameraManager.setTorchMode(id, turnOn)
                    foundFlash = true
                    break
                }
            }
            if (!foundFlash) {
                Pair("Ee phone lo flash light ledu.", "ఈ ఫోన్ లో ఫ్లాష్ లైట్ లేదు.")
            } else if (turnOn) {
                Pair("Torch ON chesanu.", "టార్చ్ ఆన్ చేశాను.")
            } else {
                Pair("Torch OFF chesanu.", "టార్చ్ ఆఫ్ చేశాను.")
            }
        } catch (e: Exception) {
            Pair("Torch error: ${e.message}", "టార్చ్ ఆన్ చేయడంలో సమస్య వచ్చింది.")
        }
    }

    private fun parseAlarmCommand(lower: String): CommandResult {
        val numberRegex = Regex("""(\d{1,2})(?::(\d{2}))?""")
        val match = numberRegex.find(lower)

        var hour = match?.groupValues?.get(1)?.toIntOrNull()
        val minute = match?.groupValues?.get(2)?.toIntOrNull() ?: 0

        if (hour == null) {
            hour = parseTeluguNumber(lower)
        }

        if (hour == null || hour !in 0..23 || minute !in 0..59) {
            return CommandResult.Error(
                "Enni gantalaku alarm pettalo sarigga cheppandi.",
                "ఎన్ని గంటలకు అలారం పెట్టాలో సరిగ్గా చెప్పండి."
            )
        }

        if (containsAny(lower, listOf("pm", "సాయంత్రం", "రాత్రి", "sayantram", "ratri")) && hour in 1..11) {
            hour += 12
        } else if (containsAny(lower, listOf("am", "ఉదయం", "udayam")) && hour == 12) {
            hour = 0
        }

        return CommandResult.ConfirmAction(PendingAction.Alarm(hour, minute))
    }

    private fun startAlarm(context: Context, hour: Int, minute: Int): Pair<String, String> {
        return try {
            val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
                putExtra(AlarmClock.EXTRA_HOUR, hour)
                putExtra(AlarmClock.EXTRA_MINUTES, minute)
                putExtra(AlarmClock.EXTRA_MESSAGE, "Telugu Voice Alarm")
                putExtra(AlarmClock.EXTRA_SKIP_UI, false)
            }
            context.startActivity(intent)
            val formattedMin = minute.toString().padStart(2, '0')
            Pair("$hour:$formattedMin ki Alarm screen open chesanu.", "అలారం సెట్ చేశాను.")
        } catch (e: Exception) {
            Pair("Alarm app open kaledu.", "అలారం యాప్ ఓపెన్ కాలేదు.")
        }
    }

    private fun parseTeluguNumber(text: String): Int? {
        val map = mapOf(
            "ఒకటి" to 1, "రెండు" to 2, "మూడు" to 3, "నాలుగు" to 4,
            "ఐదు" to 5, "ఆరు" to 6, "ఏడు" to 7, "ఎనిమిది" to 8,
            "తొమ్మిది" to 9, "పది" to 10, "పదకొండు" to 11, "పన్నెండు" to 12
        )
        for ((word, value) in map) {
            if (text.contains(word)) return value
        }
        return null
    }

    private fun extractNameForCall(text: String): String {
        var cleaned = text.lowercase()
        cleaned = cleaned.replace(Regex("\\b(call|phone|cheyyi|cheyi|cheyandi|chey|to)\\b"), " ")
        val teluguRemove = listOf("కాల్", "ఫోన్", "చెయ్యి", "చేయి", "చేయండి", "చెయ్", "కొట్టు")
        for (word in teluguRemove) {
            cleaned = cleaned.replace(word, " ")
        }

        val tokens = cleaned.trim().split(Regex("\\s+")).filter { it.isNotBlank() }
        val suffixes = listOf("గారికి", "గారు", "కి", "కు", "ని", "ను", "తో", "ki", "ku", "ni", "nu")
        val cleanedTokens = tokens.mapNotNull { token ->
            var t = token
            for (s in suffixes) {
                if (t.endsWith(s) && t.length > s.length + 1) {
                    t = t.removeSuffix(s)
                    break
                }
            }
            if (t in suffixes) null else t
        }
        return cleanedTokens.joinToString(" ").trim()
    }

    private fun simplifyPhonetic(s: String): String {
        return s.lowercase()
            .replace("oo", "u")
            .replace("ee", "i")
            .replace("aa", "a")
            .replace(Regex("(.)\\1+"), "$1")
    }

    private fun consonantSkeleton(word: String): String {
        return word.lowercase()
            .replace("ch", "#")
            .replace("c", "k")
            .replace("#", "c")
            .replace("ph", "f")
            .replace("bh", "b")
            .replace("dh", "d")
            .replace("th", "t")
            .replace("kh", "k")
            .replace("gh", "g")
            .replace("jh", "g")
            .replace("j", "g")
            .replace("sh", "s")
            .replace("w", "v")
            .replace("z", "s")
            .replace("m", "n")
            .replace(Regex("[aeiou]"), "")
            .replace(Regex("(.)\\1+"), "$1")
    }

    private fun editDistance(a: String, b: String): Int {
        val dp = Array(a.length + 1) { IntArray(b.length + 1) }
        for (i in 0..a.length) dp[i][0] = i
        for (j in 0..b.length) dp[0][j] = j
        for (i in 1..a.length) {
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                dp[i][j] = minOf(dp[i - 1][j] + 1, dp[i][j - 1] + 1, dp[i - 1][j - 1] + cost)
            }
        }
        return dp[a.length][b.length]
    }

    private fun matchScore(targetRaw: String, queryVariants: List<String>): Int {
        val targetLower = targetRaw.lowercase()
        val targetRoman = teluguToEnglish(targetLower)
        val targetClean = targetRoman.replace(Regex("[^a-z0-9 ]"), " ").trim().replace(Regex("\\s+"), " ")
        val targetJoined = targetClean.replace(" ", "")
        val targetSimple = simplifyPhonetic(targetClean)
        val targetWords = targetClean.split(" ").filter { it.isNotBlank() }
        val targetJoinedSkel = consonantSkeleton(targetJoined)

        var bestScore = 0
        for (variant in queryVariants) {
            val vClean = variant.lowercase().replace(Regex("[^a-z0-9 ]"), " ").trim().replace(Regex("\\s+"), " ")
            if (vClean.isBlank()) continue
            val vJoined = vClean.replace(" ", "")
            val vSimple = simplifyPhonetic(vClean)
            val vJoinedSkel = consonantSkeleton(vJoined)

            if (targetClean == vClean || targetJoined == vJoined || targetSimple == vSimple) {
                return 3
            }

            if (targetWords.any { it == vClean || simplifyPhonetic(it) == vSimple } ||
                (vJoinedSkel.length >= 3 && targetJoinedSkel == vJoinedSkel)
            ) {
                bestScore = maxOf(bestScore, 2)
                continue
            }

            if (targetLower.contains(variant.lowercase()) ||
                targetRoman.contains(vClean) ||
                targetJoined.contains(vJoined) ||
                (vSimple.length >= 2 && targetSimple.contains(vSimple))
            ) {
                bestScore = maxOf(bestScore, 1)
                continue
            }

            val vWords = vClean.split(" ").filter { it.length >= 3 }
            if (vWords.isNotEmpty() && vWords.all { vw ->
                    val vSkel = consonantSkeleton(vw)
                    vSkel.length >= 3 && targetWords.any { tw ->
                        val tSkel = consonantSkeleton(tw)
                        tSkel == vSkel || (tSkel.length >= 3 && (vSkel.contains(tSkel) || tSkel.contains(vSkel)))
                    }
                }
            ) {
                bestScore = maxOf(bestScore, 1)
                continue
            }

            if (vJoined.length >= 5 && targetJoined.length >= 5) {
                val maxDist = if (vJoined.length >= 8) 2 else 1
                if (editDistance(targetJoined, vJoined) <= maxDist) {
                    bestScore = maxOf(bestScore, 1)
                }
            }
        }
        return bestScore
    }

    fun searchContactForCall(
        context: Context,
        queryName: String,
        pendingWhatsAppMsg: String? = null
    ): CommandResult {
        val allContacts = mutableListOf<ContactMatch>()
        val seenNumbers = mutableSetOf<String>()

        val uri = ContactsContract.CommonDataKinds.Phone.CONTENT_URI
        val projection = arrayOf(
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
            ContactsContract.CommonDataKinds.Phone.NUMBER
        )

        try {
            context.contentResolver.query(uri, projection, null, null, null)?.use { cursor ->
                val nameIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
                val numIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
                while (cursor.moveToNext()) {
                    val name = cursor.getString(nameIdx) ?: continue
                    val number = cursor.getString(numIdx)?.trim() ?: continue
                    val normalizedNum = number.replace(Regex("[\\s-]"), "")
                    if (seenNumbers.add("$name|$normalizedNum")) {
                        allContacts.add(ContactMatch(name, number))
                    }
                }
            }
        } catch (e: Exception) {
            return CommandResult.Error("Contacts error: ${e.message}", "కాంటాక్ట్స్ చూడటంలో సమస్య వచ్చింది.")
        }

        val searchVariants = buildSearchVariants(queryName)
        val scoredMatches = allContacts
            .map { contact -> contact to matchScore(contact.name, searchVariants) }
            .filter { it.second > 0 }
            .sortedByDescending { it.second }

        if (scoredMatches.isEmpty()) {
            return CommandResult.Error(
                "'$queryName' ane peru tho contact dorakaledu.",
                "$queryName అనే పేరుతో కాంటాక్ట్ దొరకలేదు."
            )
        }

        val topScore = scoredMatches.first().second
        val finalMatches = if (topScore >= 2) {
            scoredMatches.filter { it.second >= 2 }.map { it.first }
        } else {
            scoredMatches.map { it.first }
        }

        return when {
            finalMatches.size == 1 -> {
                if (pendingWhatsAppMsg != null) {
                    CommandResult.ConfirmAction(PendingAction.SendWhatsApp(finalMatches[0], pendingWhatsAppMsg))
                } else {
                    CommandResult.ConfirmAction(PendingAction.Call(finalMatches[0]))
                }
            }
            else -> CommandResult.MultipleContacts(finalMatches.take(5), pendingWhatsAppMsg)
        }
    }

    private fun buildSearchVariants(query: String): List<String> {
        val variants = mutableSetOf<String>()
        val qLower = query.lowercase().trim()
        variants.add(qLower)

        val transliterated = teluguToEnglish(qLower)
        if (transliterated.isNotBlank()) {
            variants.add(transliterated)
        }

        val familyAliases = mapOf(
            "నాన్న" to listOf("nanna", "dad", "father", "nana"),
            "nanna" to listOf("నాన్న", "dad", "father"),
            "అమ్మ" to listOf("amma", "mom", "mother", "mummy"),
            "amma" to listOf("అమ్మ", "mom", "mother", "mummy"),
            "అన్న" to listOf("anna", "annayya", "brother"),
            "అక్క" to listOf("akka", "akkayya", "sister"),
            "తమ్ముడు" to listOf("thammudu", "tammudu", "brother"),
            "చెల్లి" to listOf("chelli", "sister"),
            "బాబాయ్" to listOf("babai", "uncle"),
            "మామ" to listOf("mama", "uncle")
        )
        for ((key, list) in familyAliases) {
            if (qLower.contains(key) || transliterated.contains(key)) {
                variants.addAll(list)
            }
        }

        return variants.filter { it.length >= 2 }
    }

    private fun teluguToEnglish(input: String): String {
        val vowels = mapOf(
            'అ' to "a", 'ఆ' to "a", 'ఇ' to "i", 'ఈ' to "i", 'ఉ' to "u", 'ఊ' to "u",
            'ఎ' to "e", 'ఏ' to "e", 'ఐ' to "ai", 'ఒ' to "o", 'ఓ' to "o", 'ఔ' to "au"
        )
        val vowelSigns = mapOf(
            'ా' to "a", 'ి' to "i", 'ీ' to "i", 'ు' to "u", 'ూ' to "u",
            'ె' to "e", 'ే' to "e", 'ై' to "ai", 'ొ' to "o", 'ో' to "o", 'ౌ' to "au",
            'ృ' to "ru"
        )
        val consonants = mapOf(
            'క' to "k", 'ఖ' to "kh", 'గ' to "g", 'ఘ' to "gh",
            'చ' to "ch", 'ఛ' to "ch", 'జ' to "j", 'ఝ' to "jh",
            'ట' to "t", 'ఠ' to "th", 'డ' to "d", 'ఢ' to "dh", 'ణ' to "n",
            'త' to "t", 'థ' to "th", 'ద' to "d", 'ధ' to "dh", 'న' to "n",
            'ప' to "p", 'ఫ' to "f", 'బ' to "b", 'భ' to "bh", 'మ' to "m",
            'య' to "y", 'ర' to "r", 'ల' to "l", 'వ' to "v",
            'శ' to "sh", 'ష' to "sh", 'స' to "s", 'హ' to "h", 'ళ' to "l", 'ఱ' to "r"
        )
        val virama = '్'
        val anusvara = 'ం'

        val sb = StringBuilder()
        var i = 0
        while (i < input.length) {
            val ch = input[i]
            when {
                vowels.containsKey(ch) -> sb.append(vowels[ch])
                consonants.containsKey(ch) -> {
                    sb.append(consonants[ch])
                    val next = if (i + 1 < input.length) input[i + 1] else null
                    if (next == virama) {
                        i++
                    } else if (next != null && vowelSigns.containsKey(next)) {
                        sb.append(vowelSigns[next])
                        i++
                    } else {
                        sb.append('a')
                    }
                }
                ch == anusvara -> sb.append('n')
                ch in 'a'..'z' || ch in '0'..'9' || ch == ' ' -> sb.append(ch)
            }
            i++
        }
        return sb.toString().trim()
    }

    private fun findAppToOpen(context: Context, lower: String, kidsSafeMode: Boolean): CommandResult {
        val aliases = mapOf(
            "వాట్సాప్" to "whatsapp",
            "వాట్స్అప్" to "whatsapp",
            "వాట్సఅప్" to "whatsapp",
            "యూట్యూబ్" to "youtube",
            "ఇన్‌స్టాగ్రామ్" to "instagram",
            "ఇంస్టాగ్రామ్" to "instagram",
            "ఇన్స్టాగ్రామ్" to "instagram",
            "ఫేస్‌బుక్" to "facebook",
            "ఫేస్బుక్" to "facebook",
            "టెలిగ్రామ్" to "telegram",
            "స్పాటిఫై" to "spotify",
            "క్రోమ్" to "chrome",
            "కెమెరా" to "camera",
            "సెట్టింగ్స్" to "settings",
            "మ్యాప్స్" to "maps",
            "జీమెయిల్" to "gmail",
            "ఫోన్‌పే" to "phonepe",
            "ఫోన్ పే" to "phonepe",
            "గూగుల్ పే" to "gpay",
            "పేటీఎం" to "paytm",
            "కాలిక్యులేటర్" to "calculator",
            "క్యాలిక్యులేటర్" to "calculator",
            "కాల్క్యులేటర్" to "calculator",
            "క్యాలెండర్" to "calendar",
            "కాలెండర్" to "calendar",
            "గ్యాలరీ" to "gallery",
            "ఫోటోస్" to "photos",
            "క్లాక్" to "clock",
            "గడియారం" to "clock",
            "మెసేజెస్" to "messages",
            "మెసేజ్" to "messages",
            "కాంటాక్ట్స్" to "contacts",
            "ఫైల్స్" to "files",
            "ప్లే స్టోర్" to "play store",
            "గూగుల్" to "google",
            "జెమిని" to "gemini",
            "చాట్ జిపిటి" to "chatgpt",
            "చాట్‌జీపీటీ" to "chatgpt",
            "ఫ్రీ ఫైర్" to "free fire",
            "నోట్స్" to "notes",
            "రికార్డర్" to "recorder",
            "ఎయిర్‌టెల్" to "airtel",
            "ఎయిర్టెల్" to "airtel",
            "జియో" to "jio",
            "సుడోకు" to "sudoku"
        )

        var cleaned = lower
        cleaned = cleaned.replace(Regex("\\b(open|start|cheyyi|cheyi|cheyandi|chey|app)\\b"), " ")
        val teluguRemove = listOf("ఓపెన్", "తెరువు", "చెయ్యి", "చేయి", "చేయండి", "చెయ్", "యాప్")
        for (w in teluguRemove) {
            cleaned = cleaned.replace(w, " ")
        }
        cleaned = cleaned.trim().replace(Regex("\\s+"), " ")

        for ((telugu, english) in aliases) {
            if (cleaned.contains(telugu)) {
                cleaned = english
                break
            }
        }

        val blockedInSafeMode = listOf("play store", "vending", "phonepe", "gpay", "paytm", "bhim", "tez")
        if (kidsSafeMode && blockedInSafeMode.any { cleaned.contains(it) }) {
            return CommandResult.Error(
                "Kids Safe Mode ON lo undi. Ee app open cheyyadam block chesam.",
                "సేఫ్ మోడ్ ఆన్ లో ఉంది. ఈ యాప్ ఓపెన్ చేయడం కుదరదు."
            )
        }

        val romanCleaned = teluguToEnglish(cleaned)
        val appVariants = listOf(cleaned, romanCleaned).filter { it.isNotBlank() }

        val pm = context.packageManager
        val mainIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = pm.queryIntentActivities(mainIntent, 0)

        val matchedApp = apps
            .map { app ->
                val label = app.loadLabel(pm).toString()
                val pkg = app.activityInfo.packageName
                val score = maxOf(matchScore(label, appVariants), matchScore(pkg, appVariants))
                Triple(app, label, score)
            }
            .filter { it.third > 0 }
            .maxByOrNull { it.third }

        if (matchedApp != null) {
            val pkg = matchedApp.first.activityInfo.packageName
            if (kidsSafeMode && blockedInSafeMode.any { pkg.lowercase().contains(it) }) {
                return CommandResult.Error(
                    "Kids Safe Mode ON lo undi. Ee app block chesam.",
                    "సేఫ్ మోడ్ ఆన్ లో ఉంది. ఈ యాప్ ఓపెన్ చేయడం కుదరదు."
                )
            }
            return CommandResult.ConfirmAction(PendingAction.OpenApp(matchedApp.second, pkg))
        }
        return CommandResult.Error(
            "Naku teliyadu. '$cleaned' app mee phone lo dorakaledu.",
            "నాకు తెలియదు. $cleaned యాప్ మీ ఫోన్ లో దొరకలేదు."
        )
    }

    private fun launchApp(context: Context, label: String, pkg: String): Pair<String, String> {
        val launchIntent = context.packageManager.getLaunchIntentForPackage(pkg)
        return if (launchIntent != null) {
            context.startActivity(launchIntent)
            Pair("$label open chestunnanu.", "$label ఓపెన్ చేస్తున్నాను.")
        } else {
            Pair("$label open cheyadam kudaraledu.", "$label ఓపెన్ చేయడం కుదరలేదు.")
        }
    }

    private fun extractSongQuery(text: String): String {
        var songQuery = text
        songQuery = songQuery.replace(Regex("\\b(play|song|music|paata|cheyyi|cheyi|chey)\\b", RegexOption.IGNORE_CASE), " ")
        val removeWords = listOf("పెట్టు", "పాట", "పాటలు", "మ్యూజిక్", "వేయి", "చెయ్యి", "చేయి", "చెయ్")
        for (w in removeWords) {
            songQuery = songQuery.replace(w, " ", ignoreCase = true)
        }
        songQuery = songQuery.trim()
        return songQuery.ifBlank { "Telugu songs" }
    }

    private fun startSong(context: Context, songQuery: String): Pair<String, String> {
        return try {
            val intent = Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH).apply {
                putExtra(SearchManager.QUERY, songQuery)
            }
            context.startActivity(intent)
            Pair("'$songQuery' play chestunnanu.", "$songQuery పాట పెడుతున్నాను.")
        } catch (e: Exception) {
            val ytIntent = Intent(
                Intent.ACTION_VIEW,
                Uri.parse("https://www.youtube.com/results?search_query=${Uri.encode(songQuery)}")
            )
            context.startActivity(ytIntent)
            Pair("YouTube lo '$songQuery' search chestunnanu.", "యూట్యూబ్ లో $songQuery వెతుకుతున్నాను.")
        }
    }
}
