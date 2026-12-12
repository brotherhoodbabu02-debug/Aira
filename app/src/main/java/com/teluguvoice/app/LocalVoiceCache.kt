package com.teluguvoice.app

import android.content.Context
import android.util.Base64
import java.io.File

object LocalVoiceCache {

    private val PHRASE_FILE_MAP = mapOf(
        "సరే అండీ" to "sare_andi.pcm",
        "సరే అండీ." to "sare_andi.pcm",
        "అయ్యింది అండీ" to "ayyindi_andi.pcm",
        "అయ్యింది అండీ." to "ayyindi_andi.pcm",
        "మళ్ళీ చెప్పండి" to "malli_cheppandi.pcm",
        "మళ్ళీ చెప్పండి." to "malli_cheppandi.pcm",
        "తప్పకుండా అండీ" to "tappakunda_andi.pcm",
        "తప్పకుండా అండీ." to "tappakunda_andi.pcm",
        "రద్దు చేశాను." to "raddu_chesanu.pcm",
        "రద్దు చేశాను" to "raddu_chesanu.pcm",
        "సరే, వద్దు." to "sare_vaddu.pcm",
        "సరే, వద్దు" to "sare_vaddu.pcm",
        "టార్చ్ ఆన్ చేశాను." to "torch_on.pcm",
        "టార్చ్ ఆఫ్ చేశాను." to "torch_off.pcm",
        "అలారం సెట్ చేస్తున్నాను." to "alarm_set.pcm",
        "కొత్త మెసేజ్‌లు ఏమీ లేవు." to "no_msgs.pcm",
        "కిడ్స్ సేఫ్ మోడ్ ఆఫ్ చేశాను." to "kids_off.pcm",
        "కిడ్స్ సేఫ్ మోడ్ ఆన్ చేశాను. ఇప్పుడు పిల్లల కోసం సురక్షితంగా ఉంటుంది." to "kids_on.pcm",
        "వాట్సాప్ ఓపెన్ చేస్తున్నాను. Send నొక్కండి." to "whatsapp_open.pcm",
        "SMS యాప్ ఓపెన్ చేస్తున్నాను. Send నొక్కండి." to "sms_open.pcm"
    )

    private fun cacheDir(context: Context): File {
        val dir = File(context.filesDir, "voice_cache")
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    private fun normalize(text: String): String {
        return text.trim().replace(Regex("\\s+"), " ")
    }

    fun getCachedPcmBytes(context: Context, text: String): ByteArray? {
        val fileName = PHRASE_FILE_MAP[normalize(text)] ?: return null
        val file = File(cacheDir(context), fileName)
        if (!file.exists() || file.length() < 200L) return null
        return try {
            file.readBytes()
        } catch (_: Exception) {
            null
        }
    }

    fun savePcmBytes(context: Context, text: String, pcmBytes: ByteArray) {
        val fileName = PHRASE_FILE_MAP[normalize(text)] ?: return
        if (pcmBytes.size < 200) return
        try {
            File(cacheDir(context), fileName).writeBytes(pcmBytes)
        } catch (_: Exception) { }
    }

    fun warmOneMissingPhraseInBackground(context: Context, voiceName: String) {
        if (UsageQuotaManager.shouldUseAndroidTtsFallback(context, isLiveApiActive = false)) return
        Thread {
            try {
                val distinctEntries = PHRASE_FILE_MAP.entries
                    .distinctBy { it.value }
                val missing = distinctEntries.firstOrNull { entry ->
                    val f = File(cacheDir(context), entry.value)
                    !f.exists() || f.length() < 200L
                } ?: return@Thread

                UsageQuotaManager.recordTtsRequest(context)
                val res = AiChatHelper.previewVoice(missing.key, voiceName)
                if (res is AiResult.Success && res.audioBase64.isNotEmpty()) {
                    val bytes = Base64.decode(res.audioBase64, Base64.DEFAULT)
                    savePcmBytes(context, missing.key, bytes)
                } else if (res is AiResult.Error && res.isRateLimit) {
                    UsageQuotaManager.report429RateLimit()
                }
            } catch (_: Exception) { }
        }.start()
    }
}
