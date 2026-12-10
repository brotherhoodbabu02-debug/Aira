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

        // 3. Call a Contact
        if (containsAny(lower, listOf("call", "కాల్", "ఫోన్ చేయి", "phone cheyi"))) {
            val nameQuery = extractNameForCall(text)
            if (nameQuery.isBlank()) {
                return CommandResult.Error("Evariki call cheyalo peru sarigga vinapadaledu. Malli cheppandi.")
            }
            if (!hasContactsPermission) {
                return CommandResult.NeedContactsPermission(nameQuery)
            }
            return searchContactForCall(context, nameQuery)
        }

        // 4. Play a Song
        if (containsAny(lower, listOf("song", "music", "paata", "పాట", "పాటలు", "మ్యూజిక్", "play"))) {
            return playSong(context, text)
        }

        // 5. Open an App
        if (containsAny(lower, listOf("open", "ఓపెన్", "తెరువు", "start"))) {
            return openApp(context, lower)
        }

        return CommandResult.Error("Ee command naaku ardham kaledu. Torch, Alarm, Call, Open App, leda Song ani cheppandi.")
    }

    private fun containsAny(text: String, keywords: List<String>): Boolean {
        return keywords.any { text.contains(it) }
    }

    private fun setTorch(context: Context, turnOn: Boolean): CommandResult {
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
                CommandResult.Error("Ee phone lo flash light kanipinchaledu.")
            } else if (turnOn) {
                CommandResult.Success("Torch ON chesanu.")
            } else {
                CommandResult.Success("Torch OFF chesanu.")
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
                putExtra(AlarmClock.EXTRA_SKIP_UI, false)
            }
            context.startActivity(intent)
            val formattedMin = minute.toString().padStart(2, '0')
            CommandResult.Success("$hour:$formattedMin ki Alarm screen open chesanu.")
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
        val wordsToRemove = listOf(
            "call", "cheyi", "cheyandi", "ki", "ku", "phone",
            "కాల్", "చేయి", "చేయండి", "ఫోన్", "కి", "కు", "కు "
        )
        var cleaned = text
        for (word in wordsToRemove) {
            cleaned = cleaned.replace(word, " ", ignoreCase = true)
        }
        return cleaned.trim().replace(Regex("\\s+"), " ")
    }

    fun searchContactForCall(context: Context, queryName: String): CommandResult {
        val matches = mutableListOf<ContactMatch>()
        val seenNumbers = mutableSetOf<String>()

        val uri = ContactsContract.CommonDataKinds.Phone.CONTENT_URI
        val projection = arrayOf(
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
            ContactsContract.CommonDataKinds.Phone.NUMBER
        )
        val selection = "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} LIKE ?"
        val selectionArgs = arrayOf("%$queryName%")

        try {
            context.contentResolver.query(uri, projection, selection, selectionArgs, null)?.use { cursor ->
                val nameIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
                val numIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
                while (cursor.moveToNext()) {
                    val name = cursor.getString(nameIdx) ?: continue
                    val number = cursor.getString(numIdx)?.trim() ?: continue
                    val normalized = number.replace(Regex("[\\s-]"), "")
                    if (seenNumbers.add("$name|$normalized")) {
                        matches.add(ContactMatch(name, number))
                    }
                }
            }
        } catch (e: Exception) {
            return CommandResult.Error("Contacts chudadam lo error vachindi.")
        }

        return when {
            matches.isEmpty() -> CommandResult.Error("'$queryName' ane peru tho contact dorakaledu.")
            matches.size == 1 -> CommandResult.ConfirmCall(matches[0])
            else -> CommandResult.MultipleContacts(matches.take(5))
        }
    }

    fun dialNumber(context: Context, phoneNumber: String) {
        val intent = Intent(Intent.ACTION_DIAL, Uri.parse("tel:$phoneNumber"))
        context.startActivity(intent)
    }

    private fun openApp(context: Context, lower: String): CommandResult {
        val aliases = mapOf(
            "వాట్సాప్" to "whatsapp",
            "యూట్యూబ్" to "youtube",
            "క్రోమ్" to "chrome",
            "కెమెరా" to "camera",
            "సెట్టింగ్స్" to "settings",
            "మ్యాప్స్" to "maps",
            "క్యాలిక్యులేటర్" to "calculator"
        )

        var searchText = lower
        for ((telugu, english) in aliases) {
            if (searchText.contains(telugu)) {
                searchText = english
                break
            }
        }

        val pm = context.packageManager
        val mainIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = pm.queryIntentActivities(mainIntent, 0)

        for (app in apps) {
            val label = app.loadLabel(pm).toString()
            if (searchText.contains(label.lowercase()) || label.lowercase().contains(
                    searchText.replace("open", "").replace("ఓపెన్", "").replace("cheyi", "").trim()
                )
            ) {
                val pkg = app.activityInfo.packageName
                val launchIntent = pm.getLaunchIntentForPackage(pkg)
                if (launchIntent != null) {
                    context.startActivity(launchIntent)
                    return CommandResult.Success("$label open chestunnanu.")
                }
            }
        }
        return CommandResult.Error("Aa app mee phone lo dorakaledu.")
    }

    private fun playSong(context: Context, text: String): CommandResult {
        val removeWords = listOf("play", "song", "music", "paata", "cheyi", "పెట్టు", "పాట", "పాటలు", "మ్యూజిక్", "వేయి")
        var songQuery = text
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
