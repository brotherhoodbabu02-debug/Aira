package com.teluguvoice.app

import android.app.SearchManager
import android.content.Context
import android.content.Intent
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.net.Uri
import android.provider.AlarmClock
import android.provider.ContactsContract
import android.provider.MediaStore

data class ContactMatch(
    val name: String,
    val phoneNumber: String
)

sealed class CommandResult {
    data class Success(val message: String) : CommandResult()
    data class NeedContactsPermission(val queryName: String) : CommandResult()
    data class ConfirmCall(val contact: ContactMatch) : CommandResult()
    data class MultipleContacts(val matches: List<ContactMatch>) : CommandResult()
    data class Error(val message: String) : CommandResult()
}

object CommandHelper {

    private data class AppEntry(val label: String, val pkg: String)

    // Cached once, so commands do not re-scan apps / contacts / camera every time.
    @Volatile private var appCache: List<AppEntry> = emptyList()
    @Volatile private var contactCache: List<ContactMatch> = emptyList()
    @Volatile private var torchId: String? = null
    @Volatile private var torchChecked = false

    /** Run once on a background thread (and again after Contacts permission is granted). */
    fun warmUp(context: Context, loadContacts: Boolean) {
        try { appCache = loadApps(context) } catch (e: Exception) {}
        if (loadContacts) {
            try { contactCache = loadContactsFromPhone(context) } catch (e: Exception) {}
        }
        try { resolveTorchId(context) } catch (e: Exception) {}
    }

    private fun loadApps(context: Context): List<AppEntry> {
        val pm = context.packageManager
        val mainIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return pm.queryIntentActivities(mainIntent, 0).map {
            AppEntry(it.loadLabel(pm).toString(), it.activityInfo.packageName)
        }
    }

    private fun loadContactsFromPhone(context: Context): List<ContactMatch> {
        val all = mutableListOf<ContactMatch>()
        val seen = mutableSetOf<String>()
        val uri = ContactsContract.CommonDataKinds.Phone.CONTENT_URI
        val projection = arrayOf(
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
            ContactsContract.CommonDataKinds.Phone.NUMBER
        )
        context.contentResolver.query(uri, projection, null, null, null)?.use { cursor ->
            val nameIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
            val numIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
            while (cursor.moveToNext()) {
                val name = cursor.getString(nameIdx) ?: continue
                val number = cursor.getString(numIdx)?.trim() ?: continue
                val normalizedNum = number.replace(Regex("[\\s-]"), "")
                if (seen.add("$name|$normalizedNum")) {
                    all.add(ContactMatch(name, number))
                }
            }
        }
        return all
    }

    private fun resolveTorchId(context: Context): String? {
        if (torchChecked) return torchId
        val cm = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        for (id in cm.cameraIdList) {
            val hasFlash = cm.getCameraCharacteristics(id)
                .get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            if (hasFlash) { torchId = id; break }
        }
        torchChecked = true
        return torchId
    }

    /**
     * True only for harmless, unambiguous commands that may run while the user is still
     * finishing the sentence (torch with explicit on/off, or opening an app with an exact name).
     * Calls, alarms and messages are never started early.
     */
    fun isFastSafe(spoken: String): Boolean {
        val lower = spoken.trim().lowercase()
        if (lower.isBlank()) return false
        if (containsAny(lower, listOf("torch", "flash", "light", "టార్చ్", "లైట్", "ఫ్లాష్"))) {
            return Regex("\\b(on|off)\\b").containsMatchIn(lower) ||
                containsAny(lower, listOf("ఆన్", "ఆఫ్", "ఆపు", "bandh", "బంద్"))
        }
        if (containsAny(lower, listOf("alarm", "అలారం"))) return false
        if (containsAny(lower, listOf("open", "ఓపెన్", "తెరువు", "start"))) {
            val best = bestApp(appVariants(lower))
            return best != null && best.second >= 2
        }
        return false
    }

    fun processCommand(context: Context, spokenText: String, hasContactsPermission: Boolean): CommandResult {
        val text = spokenText.trim()
        val lower = text.lowercase()

        // 1. Torch ON / OFF
        if (containsAny(lower, listOf("torch", "flash", "light", "టార్చ్", "లైట్", "ఫ్లాష్"))) {
            return if (containsAny(lower, listOf("off", "ఆఫ్", "ఆపు", "bandh", "బంద్"))) {
                setTorch(context, false)
            } else {
                setTorch(context, true)
            }
        }

        // 2. Set Alarm
        if (containsAny(lower, listOf("alarm", "అలారం"))) {
            return setAlarmFromText(context, lower)
        }

        // 3. Open an App (check BEFORE Call so "Calculator" doesn't match "కాల్")
        if (containsAny(lower, listOf("open", "ఓపెన్", "తెరువు", "start"))) {
            return openApp(context, lower)
        }

        // 4. Play a Song
        if (containsAny(lower, listOf("song", "music", "paata", "పాట", "పాటలు", "మ్యూజిక్", "play"))) {
            return playSong(context, text)
        }

        // 5. Call a Contact
        if (containsAny(lower, listOf("call", "కాల్", "ఫోన్", "phone"))) {
            val nameQuery = extractNameForCall(text)
            if (nameQuery.isBlank()) {
                return CommandResult.Error("Evariki call cheyalo peru sarigga vinapadaledu. Malli cheppandi.")
            }
            if (!hasContactsPermission) {
                return CommandResult.NeedContactsPermission(nameQuery)
            }
            return searchContactForCall(context, nameQuery)
        }

        return CommandResult.Error("Ee command naaku ardham kaledu. Torch, Alarm, Call, Open App, leda Song ani cheppandi.")
    }

    private fun containsAny(text: String, keywords: List<String>): Boolean {
        return keywords.any { text.contains(it) }
    }

    private fun setTorch(context: Context, turnOn: Boolean): CommandResult {
        return try {
            val cameraManager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
            val id = resolveTorchId(context)
            if (id == null) {
                CommandResult.Error("Ee phone lo flash light kanipinchaledu.")
            } else {
                cameraManager.setTorchMode(id, turnOn)
                if (turnOn) CommandResult.Success("Torch ON chesanu.")
                else CommandResult.Success("Torch OFF chesanu.")
            }
        } catch (e: Exception) {
            CommandResult.Error("Torch marchadam lo error vachindi: ${e.message}")
        }
    }

    private fun setAlarmFromText(context: Context, lower: String): CommandResult {
        val numberRegex = Regex("""(\d{1,2})(?::(\d{2}))?""")
        val match = numberRegex.find(lower)

        var hour = match?.groupValues?.get(1)?.toIntOrNull()
        val minute = match?.groupValues?.get(2)?.toIntOrNull() ?: 0

        if (hour == null) {
            hour = parseTeluguNumber(lower)
        }

        if (hour == null || hour !in 0..23 || minute !in 0..59) {
            return CommandResult.Error("Enni gantalaku alarm pettalo sarigga cheppandi (udaharana: 6 ki alarm pettu).")
        }

        if (containsAny(lower, listOf("pm", "సాయంత్రం", "రాత్రి", "sayantram", "ratri")) && hour in 1..11) {
            hour += 12
        } else if (containsAny(lower, listOf("am", "ఉదయం", "udayam")) && hour == 12) {
            hour = 0
        }

        return try {
            val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
                putExtra(AlarmClock.EXTRA_HOUR, hour)
                putExtra(AlarmClock.EXTRA_MINUTES, minute)
                putExtra(AlarmClock.EXTRA_MESSAGE, "Telugu Voice Alarm")
                putExtra(AlarmClock.EXTRA_SKIP_UI, true)
            }
            context.startActivity(intent)
            val formattedMin = minute.toString().padStart(2, '0')
            CommandResult.Success("$hour:$formattedMin ki alarm pettanu.")
        } catch (e: Exception) {
            CommandResult.Error("Alarm app open cheyadam kudaraledu.")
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
            .replace("jh", "j")
            .replace("sh", "s")
            .replace("w", "v")
            .replace("z", "s")
            .replace("m", "n")
            .replace(Regex("[aeiou]"), "")
            .replace(Regex("(.)\\1+"), "$1")
    }

    private fun matchScore(targetRaw: String, queryVariants: List<String>): Int {
        val targetLower = targetRaw.lowercase()
        val targetRoman = teluguToEnglish(targetLower)
        val targetClean = targetRoman.replace(Regex("[^a-z0-9 ]"), " ").trim().replace(Regex("\\s+"), " ")
        val targetSimple = simplifyPhonetic(targetClean)
        val targetWords = targetClean.split(" ").filter { it.isNotBlank() }

        var bestScore = 0
        for (variant in queryVariants) {
            val vClean = variant.lowercase().trim()
            val vSimple = simplifyPhonetic(vClean)

            // 3 = Exact whole name match (e.g., "Nanna ❤️" -> "nanna" == "nanna")
            if (targetClean == vClean || targetSimple == vSimple) {
                return 3
            }

            // 2 = Exact whole word match (e.g., "Nanna Jio" contains word "nanna", not "pedananna")
            if (targetWords.any { it == vClean || simplifyPhonetic(it) == vSimple }) {
                bestScore = maxOf(bestScore, 2)
                continue
            }

            // 1 = Substring or consonant skeleton match
            if (targetLower.contains(vClean) ||
                targetRoman.contains(vClean) ||
                (vSimple.length >= 2 && targetSimple.contains(vSimple))
            ) {
                bestScore = maxOf(bestScore, 1)
                continue
            }

            val vWords = vClean.split(Regex("[^a-z0-9]+")).filter { it.length >= 3 }
            if (vWords.isNotEmpty() && vWords.all { vw ->
                    val vSkel = consonantSkeleton(vw)
                    vSkel.length >= 3 && targetWords.any { tw ->
                        val tSkel = consonantSkeleton(tw)
                        tSkel == vSkel || (tSkel.length >= 3 && (vSkel.contains(tSkel) || tSkel.contains(vSkel)))
                    }
                }
            ) {
                bestScore = maxOf(bestScore, 1)
            }
        }
        return bestScore
    }

    fun searchContactForCall(context: Context, queryName: String): CommandResult {
        val allContacts: List<ContactMatch> = try {
            contactCache.ifEmpty { loadContactsFromPhone(context).also { contactCache = it } }
        } catch (e: Exception) {
            return CommandResult.Error("Contacts chudadam lo error: ${e.message}")
        }

        val searchVariants = buildSearchVariants(queryName)
        val scoredMatches = allContacts
            .map { contact -> contact to matchScore(contact.name, searchVariants) }
            .filter { it.second > 0 }
            .sortedByDescending { it.second }

        if (scoredMatches.isEmpty()) {
            return CommandResult.Error(
                "'$queryName' dorakaledu (Contacts: ${allContacts.size}, Tried: ${searchVariants.joinToString("/")})"
            )
        }

        // If there are exact/whole-word matches (score >= 2), ignore weak substring matches like "Pedananna"
        val topScore = scoredMatches.first().second
        val finalMatches = if (topScore >= 2) {
            scoredMatches.filter { it.second >= 2 }.map { it.first }
        } else {
            scoredMatches.map { it.first }
        }

        return when {
            finalMatches.size == 1 -> CommandResult.ConfirmCall(finalMatches[0])
            else -> CommandResult.MultipleContacts(finalMatches.take(5))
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

    fun dialNumber(context: Context, phoneNumber: String) {
        val intent = Intent(Intent.ACTION_DIAL, Uri.parse("tel:$phoneNumber"))
        context.startActivity(intent)
    }

    private val appAliases = mapOf(
        "వాట్సాప్" to "whatsapp",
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
        "పేటీఎం" to "paytm",
        "క్యాలిక్యులేటర్" to "calculator",
        "కాల్క్యులేటర్" to "calculator",
        "సుడోకు" to "sudoku"
    )

    private fun appVariants(lower: String): List<String> {
        var cleaned = lower
        cleaned = cleaned.replace(Regex("\\b(open|start|cheyyi|cheyi|cheyandi|chey|app)\\b"), " ")
        val teluguRemove = listOf("ఓపెన్", "తెరువు", "చెయ్యి", "చేయి", "చేయండి", "చెయ్", "యాప్")
        for (w in teluguRemove) {
            cleaned = cleaned.replace(w, " ")
        }
        cleaned = cleaned.trim().replace(Regex("\\s+"), " ")

        for ((telugu, english) in appAliases) {
            if (cleaned.contains(telugu)) {
                cleaned = english
                break
            }
        }
        val romanCleaned = teluguToEnglish(cleaned)
        return listOf(cleaned, romanCleaned).filter { it.isNotBlank() }
    }

    private fun bestApp(variants: List<String>): Pair<AppEntry, Int>? {
        if (variants.isEmpty()) return null
        return appCache
            .map { app -> app to maxOf(matchScore(app.label, variants), matchScore(app.pkg, variants)) }
            .filter { it.second > 0 }
            .maxByOrNull { it.second }
    }

    private fun openApp(context: Context, lower: String): CommandResult {
        if (appCache.isEmpty()) {
            try { appCache = loadApps(context) } catch (e: Exception) {}
        }
        val variants = appVariants(lower)
        val best = bestApp(variants)
        if (best != null) {
            val launchIntent = context.packageManager.getLaunchIntentForPackage(best.first.pkg)
            if (launchIntent != null) {
                context.startActivity(launchIntent)
                return CommandResult.Success("${best.first.label} open chestunnanu.")
            }
        }
        return CommandResult.Error("'${variants.firstOrNull() ?: ""}' dorakaledu (Apps found: ${appCache.size})")
    }

    private fun playSong(context: Context, text: String): CommandResult {
        var songQuery = text
        songQuery = songQuery.replace(Regex("\\b(play|song|music|paata|cheyyi|cheyi|chey)\\b", RegexOption.IGNORE_CASE), " ")
        val removeWords = listOf("పెట్టు", "పాట", "పాటలు", "మ్యూజిక్", "వేయి", "చెయ్యి", "చేయి", "చెయ్")
        for (w in removeWords) {
            songQuery = songQuery.replace(w, " ", ignoreCase = true)
        }
        songQuery = songQuery.trim()
        if (songQuery.isBlank()) {
            songQuery = "Telugu songs"
        }

        return try {
            val intent = Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH).apply {
                putExtra(SearchManager.QUERY, songQuery)
            }
            context.startActivity(intent)
            CommandResult.Success("'$songQuery' play chestunnanu.")
        } catch (e: Exception) {
            val ytIntent = Intent(
                Intent.ACTION_VIEW,
                Uri.parse("https://www.youtube.com/results?search_query=${Uri.encode(songQuery)}")
            )
            context.startActivity(ytIntent)
            CommandResult.Success("YouTube lo '$songQuery' search chestunnanu.")
        }
    }
}
