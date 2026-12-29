package com.teluguvoice.app

import android.os.Handler
import android.os.Looper
import android.util.Base64
import okhttp3.ConnectionPool
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import java.util.concurrent.TimeUnit
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

sealed class AiResult {
    data class Success(val text: String, val audioBase64: String = "") : AiResult()
    data class Error(val message: String, val isRateLimit: Boolean = false) : AiResult()
}

data class EmotionParsedReply(
    val emotion: String,
    val reply: String
)

data class LiveTokenResult(
    val ok: Boolean,
    val token: String = "",
    val model: String = "models/gemini-4-live",
    val voiceName: String = "Despina",
    val isRateLimit: Boolean = false,
    val error: String = ""
)

object AiraLatencyTracker {
    @Volatile var speechEndMs: Long = 0L
    @Volatile var firstActionLogged: Boolean = false
    @Volatile var firstTtsLogged: Boolean = false

    fun markSpeechEnd(wavBytes: Int) {
        speechEndMs = android.os.SystemClock.elapsedRealtime()
        firstActionLogged = false
        firstTtsLogged = false
        android.util.Log.d("AiraLatency", "1_vad_speech_end=0ms wavBytes=$wavBytes")
    }

    fun mark(stage: String, detail: String = ""): Long {
        val t0 = speechEndMs
        val delta = if (t0 > 0L) (android.os.SystemClock.elapsedRealtime() - t0).coerceAtLeast(0L) else 0L
        android.util.Log.d("AiraLatency", "$stage=+${delta}ms${if (detail.isNotEmpty()) " ($detail)" else ""}")
        return delta
    }
}

object AiChatHelper {
    private const val WORKER_URL = "https:" + "//" + "telugu-voice-ai.brotherhoodbabu02.workers.dev"
    private const val GEMINI_API_BASE = "https:" + "//" + "generativelanguage.googleapis.com/v1beta/models/"
    private const val DIRECT_TEXT_MODEL = "gemini-3.5-flash-lite"
    private const val DIRECT_TTS_MODEL = "gemini-2.5-flash-preview-tts"
    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile
    var directApiKey: String = ""

    @Volatile
    private var activeStreamCall: okhttp3.Call? = null

    fun cancelActiveStream() {
        try { activeStreamCall?.cancel() } catch (_: Throwable) { }
        activeStreamCall = null
    }

    private val turboHttp: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(16, TimeUnit.SECONDS)
            .writeTimeout(8, TimeUnit.SECONDS)
            .connectionPool(ConnectionPool(4, 5, TimeUnit.MINUTES))
            .retryOnConnectionFailure(false)
            .build()
    }

    /** Pre-warms TLS + HTTP/2 connection to Google Gemini while user is speaking (saves ~500-800ms). */
    fun warmConnection() {
        Thread {
            try {
                val pingUrl = "https:" + "//" + "generativelanguage.googleapis.com/generate_204"
                val req = Request.Builder().url(pingUrl).head().build()
                turboHttp.newCall(req).execute().use { }
            } catch (_: Throwable) { }
        }.start()
    }

    private fun activeDirectKey(): String? {
        val k = directApiKey.trim()
        return if (k.length >= 10) k else null
    }

    private fun buildDirectSystemInstruction(
        mood: String,
        isFactualOrCommand: Boolean,
        timeOfDay: String,
        memoryContext: String
    ): String {
        val sb = StringBuilder()
        sb.append("You are Aira, a fast, smart, warm personal Android voice assistant. ")
        sb.append("Respond in clear natural English by default. Switch to Telugu only if the user speaks or writes in Telugu or explicitly asks for Telugu. ")
        if (isFactualOrCommand) {
            sb.append("Keep replies brief and direct (1-2 short sentences). ")
        } else {
            sb.append("Keep replies concise, helpful, and conversational (1-3 sentences). ")
        }
        sb.append("Current tone/mood: ").append(mood).append(". ")
        if (timeOfDay.isNotBlank()) {
            sb.append("Time of day: ").append(timeOfDay).append(". ")
        }
        if (memoryContext.isNotBlank()) {
            sb.append("User context: ").append(memoryContext.take(320)).append(". ")
        }
        return sb.toString().trim()
    }

    private fun buildDirectTextPayload(
        question: String,
        mood: String,
        isFactualOrCommand: Boolean,
        timeOfDay: String,
        memoryContext: String
    ): JSONObject {
        val sysText = buildDirectSystemInstruction(mood, isFactualOrCommand, timeOfDay, memoryContext)
        return JSONObject().apply {
            put("systemInstruction", JSONObject().apply {
                put("parts", JSONArray().put(JSONObject().put("text", sysText)))
            })
            put("contents", JSONArray().put(JSONObject().apply {
                put("role", "user")
                put("parts", JSONArray().put(JSONObject().put("text", question.take(500))))
            }))
            put("generationConfig", JSONObject().apply {
                put("temperature", if (isFactualOrCommand) 0.35 else 0.7)
                put("maxOutputTokens", if (isFactualOrCommand) 220 else 360)
            })
        }
    }

    fun parseEmotionReply(raw: String): EmotionParsedReply {
        val cleaned = raw.trim()
            .removePrefix("```json")
            .removePrefix("```")
            .removeSuffix("```")
            .trim()
        if (cleaned.startsWith("{")) {
            try {
                val obj = JSONObject(cleaned)
                val em = obj.optString("emotion", "neutral").trim().lowercase()
                val rep = obj.optString("reply", "").trim()
                if (rep.isNotEmpty()) {
                    return EmotionParsedReply(emotion = em, reply = rep)
                }
            } catch (_: Exception) { }
        }
        return EmotionParsedReply(emotion = "neutral", reply = raw.trim())
    }

    fun askGeminiStream(
        question: String,
        mood: String = "CALM",
        voiceName: String = UsageQuotaManager.DEFAULT_VOICE_NAME,
        avoidOpenings: List<String> = emptyList(),
        isFactualOrCommand: Boolean = false,
        timeOfDay: String = "",
        conversationMinutes: Int = 0,
        turnCount: Int = 0,
        memoryContext: String = "",
        onFirstToken: (Long) -> Unit,
        onSentence: (String) -> Unit,
        onComplete: (String, Long) -> Unit,
        onError: (String) -> Unit,
        onRateLimit: () -> Unit = {}
    ) {
        Thread {
            var attempt = 0
            val maxRetries = 2
            var backoffMs = 1000L
            val byokKey = activeDirectKey()

            while (true) {
                var conn: HttpURLConnection? = null
                try {
                    val targetUrl = if (byokKey != null) {
                        val encKey = URLEncoder.encode(byokKey, "UTF-8")
                        GEMINI_API_BASE + DIRECT_TEXT_MODEL + ":streamGenerateContent?alt=sse&key=" + encKey
                    } else {
                        WORKER_URL
                    }

                    val url = URL(targetUrl)
                    conn = (url.openConnection() as HttpURLConnection).apply {
                        requestMethod = "POST"
                        connectTimeout = 9000
                        readTimeout = 28000
                        doOutput = true
                        setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                    }

                    val payload = if (byokKey != null) {
                        buildDirectTextPayload(
                            question = question,
                            mood = mood,
                            isFactualOrCommand = isFactualOrCommand,
                            timeOfDay = timeOfDay,
                            memoryContext = memoryContext
                        )
                    } else {
                        JSONObject().apply {
                            put("question", question.take(500))
                            put("mood", mood)
                            put("voiceName", voiceName)
                            put("isFactualOrCommand", isFactualOrCommand)
                            if (avoidOpenings.isNotEmpty()) {
                                put("avoidOpenings", JSONArray(avoidOpenings.takeLast(5)))
                            }
                            if (timeOfDay.isNotEmpty()) put("timeOfDay", timeOfDay)
                            put("conversationMinutes", conversationMinutes)
                            put("turnCount", turnCount)
                            if (memoryContext.isNotEmpty()) put("memoryContext", memoryContext.take(320))
                            put("stream", true)
                        }
                    }

                    OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { writer ->
                        writer.write(payload.toString())
                        writer.flush()
                    }

                    val code = conn.responseCode
                    if (code == 429) {
                        conn.disconnect()
                        if (attempt < maxRetries) {
                            attempt++
                            Thread.sleep(backoffMs)
                            backoffMs *= 2
                            continue
                        }
                        mainHandler.post { onRateLimit() }
                        return@Thread
                    }

                    if (code !in 200..299) {
                        mainHandler.post { onError("Server error ($code). Please try again.") }
                        return@Thread
                    }

                    val reader = BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8))
                    val fullText = StringBuilder()
                    val sentenceBuffer = StringBuilder()
                    var firstTokenReported = false
                    var firstTokenTime = 0L
                    var isJsonMode: Boolean? = null

                    var line: String?
                    while (reader.readLine().also { line = it } != null) {
                        val trimmedLine = line?.trim() ?: continue
                        if (!trimmedLine.startsWith("data:")) continue
                        val dataPart = trimmedLine.removePrefix("data:").trim()
                        if (dataPart == "[DONE]" || dataPart.isEmpty()) continue

                        val chunkText = extractTextFromSseJson(dataPart)
                        if (chunkText.isEmpty()) continue

                        if (!firstTokenReported) {
                            firstTokenReported = true
                            firstTokenTime = System.currentTimeMillis()
                            mainHandler.post { onFirstToken(firstTokenTime) }
                        }

                        fullText.append(chunkText)

                        if (isJsonMode == null) {
                            val soFar = fullText.toString().trimStart()
                            if (soFar.isNotEmpty()) {
                                isJsonMode = soFar.startsWith("{") || soFar.startsWith("```")
                            }
                        }

                        if (isJsonMode == false) {
                            sentenceBuffer.append(chunkText)
                            val buffered = sentenceBuffer.toString()
                            val splitIdx = findSentenceBreak(buffered)
                            if (splitIdx > 0) {
                                val readySentence = buffered.substring(0, splitIdx + 1).trim()
                                val remainder = buffered.substring(splitIdx + 1)
                                sentenceBuffer.clear()
                                sentenceBuffer.append(remainder)
                                if (readySentence.isNotEmpty()) {
                                    mainHandler.post { onSentence(readySentence) }
                                }
                            }
                        }
                    }
                    reader.close()

                    if (isJsonMode == false) {
                        val leftover = sentenceBuffer.toString().trim()
                        if (leftover.isNotEmpty()) {
                            mainHandler.post { onSentence(leftover) }
                        }
                    }

                    val finalStr = fullText.toString().trim()
                    val doneTime = System.currentTimeMillis()
                    UsageQuotaManager.reportSuccess()
                    mainHandler.post { onComplete(finalStr, doneTime) }
                    return@Thread
                } catch (_: Exception) {
                    mainHandler.post {
                        onError("Network is slow right now. Please try again.")
                    }
                    return@Thread
                } finally {
                    conn?.disconnect()
                }
            }
        }.start()
    }

    fun askGemini(
        question: String,
        mood: String = "CALM",
        wantVoice: Boolean = false,
        voiceName: String = UsageQuotaManager.DEFAULT_VOICE_NAME,
        avoidOpenings: List<String> = emptyList(),
        isFactualOrCommand: Boolean = false,
        timeOfDay: String = "",
        conversationMinutes: Int = 0,
        turnCount: Int = 0,
        memoryContext: String = ""
    ): AiResult {
        var conn: HttpURLConnection? = null
        val byokKey = activeDirectKey()
        return try {
            val targetUrl = if (byokKey != null) {
                val encKey = URLEncoder.encode(byokKey, "UTF-8")
                GEMINI_API_BASE + DIRECT_TEXT_MODEL + ":generateContent?key=" + encKey
            } else {
                WORKER_URL
            }

            val url = URL(targetUrl)
            conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 9000
                readTimeout = 28000
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            }

            val payload = if (byokKey != null) {
                buildDirectTextPayload(
                    question = question,
                    mood = mood,
                    isFactualOrCommand = isFactualOrCommand,
                    timeOfDay = timeOfDay,
                    memoryContext = memoryContext
                )
            } else {
                JSONObject().apply {
                    put("question", question.take(500))
                    put("mood", mood)
                    put("wantVoice", wantVoice)
                    put("voiceName", voiceName)
                    put("isFactualOrCommand", isFactualOrCommand)
                    if (avoidOpenings.isNotEmpty()) {
                        put("avoidOpenings", JSONArray(avoidOpenings.takeLast(5)))
                    }
                    if (timeOfDay.isNotEmpty()) put("timeOfDay", timeOfDay)
                    put("conversationMinutes", conversationMinutes)
                    put("turnCount", turnCount)
                    if (memoryContext.isNotEmpty()) put("memoryContext", memoryContext.take(320))
                    put("stream", false)
                }
            }

            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { writer ->
                writer.write(payload.toString())
                writer.flush()
            }

            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""

            if (code == 429) {
                return AiResult.Error("Free quota limit reached.", isRateLimit = true)
            }
            if (code !in 200..299) {
                return AiResult.Error("Server error $code")
            }

            if (byokKey != null) {
                val reply = extractTextFromSseJson(body)
                UsageQuotaManager.reportSuccess()
                return AiResult.Success(text = reply, audioBase64 = "")
            }

            val json = JSONObject(body)
            val reply = json.optString("reply", "")
            val audio = json.optString("audioBase64", "")
            val ttsStatus = json.optInt("ttsStatus", 200)
            if (ttsStatus == 429) {
                UsageQuotaManager.report429RateLimit()
            } else {
                UsageQuotaManager.reportSuccess()
            }
            AiResult.Success(text = reply, audioBase64 = audio)
        } catch (e: Exception) {
            AiResult.Error(e.message ?: "Network error")
        } finally {
            conn?.disconnect()
        }
    }


    /**
     * Streams Despina PCM audio (24kHz 16-bit mono) chunk-by-chunk over SSE so playback
     * begins immediately instead of waiting for the entire sentence to synthesize.
     */
    fun streamVoicePcm(
        text: String,
        voiceName: String = UsageQuotaManager.DEFAULT_VOICE_NAME,
        onChunk: (ByteArray) -> Unit,
        onDone: (fullPcm: ByteArray?, isRateLimit: Boolean, error: String?) -> Unit
    ) {
        val byokKey = activeDirectKey()
        if (byokKey == null) {
            onDone(null, false, "No API key")
            return
        }
        try {
            val encKey = URLEncoder.encode(byokKey, "UTF-8")
            val targetUrl = GEMINI_API_BASE + DIRECT_TTS_MODEL + ":streamGenerateContent?alt=sse&key=" + encKey
            val payload = JSONObject().apply {
                put("contents", JSONArray().put(JSONObject().apply {
                    put("parts", JSONArray().put(JSONObject().put("text", text.take(300))))
                }))
                put("generationConfig", JSONObject().apply {
                    put("responseModalities", JSONArray().put("AUDIO"))
                    put("speechConfig", JSONObject().apply {
                        put("voiceConfig", JSONObject().apply {
                            put("prebuiltVoiceConfig", JSONObject().put("voiceName", voiceName))
                        })
                    })
                })
            }
            val req = Request.Builder()
                .url(targetUrl)
                .header("Accept", "text/event-stream")
                .post(payload.toString().toRequestBody("application/json; charset=UTF-8".toMediaType()))
                .build()

            val fullOut = java.io.ByteArrayOutputStream(32768)
            turboHttp.newCall(req).execute().use { resp ->
                val code = resp.code
                if (code == 429) {
                    onDone(null, true, "Daily Gemini voice limit reached.")
                    return
                }
                if (code !in 200..299) {
                    onDone(null, false, "HTTP $code")
                    return
                }
                val reader = resp.body?.charStream()?.buffered()
                if (reader == null) {
                    onDone(null, false, "Empty stream")
                    return
                }
                var line: String?
                while (reader.readLine().also { line = it } != null) {
                    val trimmed = line?.trim().orEmpty()
                    if (!trimmed.startsWith("data:")) continue
                    val jsonStr = trimmed.removePrefix("data:").trim()
                    if (jsonStr.isEmpty() || jsonStr == "[DONE]") continue
                    val b64 = extractAudioBase64FromResponse(jsonStr)
                    if (b64.isNotEmpty()) {
                        val pcm = android.util.Base64.decode(b64, android.util.Base64.DEFAULT)
                        if (pcm.isNotEmpty()) {
                            fullOut.write(pcm)
                            onChunk(pcm)
                        }
                    }
                }
            }
            val allBytes = fullOut.toByteArray()
            if (allBytes.size > 100) {
                UsageQuotaManager.reportSuccess()
                onDone(allBytes, false, null)
            } else {
                onDone(null, false, "No audio chunks")
            }
        } catch (e: Exception) {
            onDone(null, false, e.message ?: "Stream error")
        }
    }

    fun previewVoice(
        text: String,
        voiceName: String = UsageQuotaManager.DEFAULT_VOICE_NAME,
        mood: String = "CALM"
    ): AiResult {
        val byokKey = activeDirectKey()
        return try {
            val targetUrl = if (byokKey != null) {
                val encKey = URLEncoder.encode(byokKey, "UTF-8")
                GEMINI_API_BASE + DIRECT_TTS_MODEL + ":generateContent?key=" + encKey
            } else {
                WORKER_URL
            }

            val payload = if (byokKey != null) {
                JSONObject().apply {
                    put("contents", JSONArray().put(JSONObject().apply {
                        put("parts", JSONArray().put(JSONObject().put("text", text.take(600))))
                    }))
                    put("generationConfig", JSONObject().apply {
                        put("responseModalities", JSONArray().put("AUDIO"))
                        put("speechConfig", JSONObject().apply {
                            put("voiceConfig", JSONObject().apply {
                                put("prebuiltVoiceConfig", JSONObject().put("voiceName", voiceName))
                            })
                        })
                    })
                }
            } else {
                JSONObject().apply {
                    put("action", "tts_preview")
                    put("text", text.take(600))
                    put("voiceName", voiceName)
                    put("mood", mood)
                }
            }

            val req = Request.Builder()
                .url(targetUrl)
                .post(payload.toString().toRequestBody("application/json; charset=UTF-8".toMediaType()))
                .build()

            turboHttp.newCall(req).execute().use { resp ->
                val code = resp.code
                val body = resp.body?.string() ?: ""
                if (code == 429) {
                    return AiResult.Error("Daily Gemini voice limit reached.", isRateLimit = true)
                }
                if (code !in 200..299) return AiResult.Error("HTTP $code")

                if (byokKey != null) {
                    val audio = extractAudioBase64FromResponse(body)
                    return if (audio.isNotEmpty()) {
                        UsageQuotaManager.reportSuccess()
                        AiResult.Success(text = text, audioBase64 = audio)
                    } else {
                        AiResult.Error("No audio returned from TTS")
                    }
                }

                val json = JSONObject(body)
                val audio = json.optString("audioBase64", "")
                val ttsStatus = json.optInt("status", 200)
                if (audio.isNotEmpty()) {
                    UsageQuotaManager.reportSuccess()
                    AiResult.Success(text = text, audioBase64 = audio)
                } else if (ttsStatus == 429) {
                    UsageQuotaManager.report429RateLimit()
                    AiResult.Error("Daily Gemini voice limit reached.", isRateLimit = true)
                } else {
                    AiResult.Error("TTS error ($ttsStatus)")
                }
            }
        } catch (e: Exception) {
            AiResult.Error(e.message ?: "Network error")
        }
    }

    fun fetchLiveToken(
        voiceName: String = UsageQuotaManager.DEFAULT_VOICE_NAME,
        mood: String = "CALM",
        avoidOpenings: List<String> = emptyList(),
        timeOfDay: String = "",
        conversationMinutes: Int = 0,
        turnCount: Int = 0,
        memoryContext: String = ""
    ): LiveTokenResult {
        var conn: HttpURLConnection? = null
        return try {
            val url = URL(WORKER_URL)
            conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 10000
                readTimeout = 15000
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            }

            val payload = JSONObject().apply {
                put("action", "live_token")
                put("voiceName", voiceName)
                put("mood", mood)
                if (avoidOpenings.isNotEmpty()) {
                    put("avoidOpenings", JSONArray(avoidOpenings.takeLast(5)))
                }
                if (timeOfDay.isNotEmpty()) put("timeOfDay", timeOfDay)
                put("conversationMinutes", conversationMinutes)
                put("turnCount", turnCount)
                if (memoryContext.isNotEmpty()) put("memoryContext", memoryContext.take(320))
            }

            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { writer ->
                writer.write(payload.toString())
                writer.flush()
            }

            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""

            if (code == 429) {
                return LiveTokenResult(ok = false, isRateLimit = true, error = "429")
            }
            if (code !in 200..299) {
                return LiveTokenResult(ok = false, error = "HTTP $code")
            }

            val json = JSONObject(body)
            val token = json.optString("name", "")
            if (token.isEmpty()) {
                LiveTokenResult(ok = false, error = "Empty token")
            } else {
                LiveTokenResult(
                    ok = true,
                    token = token,
                    model = json.optString("model", "models/gemini-4-live"),
                    voiceName = json.optString("voiceName", voiceName)
                )
            }
        } catch (e: Exception) {
            LiveTokenResult(ok = false, error = e.message ?: "Network error")
        } finally {
            conn?.disconnect()
        }
    }



    private const val AIRA_UNIFIED_SYSTEM =
        "You are Aira, an ultra-fast Android voice agent. Understand casual spoken Telugu, Tenglish, and English naturally. " +
        "Output ONLY compact JSON lines, NO prose/fences: {\"a\":\"ACTION\",\"t\":\"TARGET\"}. " +
        "For audio input, ALWAYS emit {\"a\":\"heard\",\"t\":\"short summary of what user said\"} first so UI displays it. " +
        "Actions: open_app, type_and_enter (1-step search), tap_element (ID), tap_xy (x,y on 0-1000 grid for any corner/icon), long_press_xy (x,y), look (request screenshot when icons/thumbnails are unclear), find_and_tap (auto-scrolls), tap_item (1/2/3), tap, type, append_text, press_enter, backspace, delete_word, clear_text, copy_text, paste_text, hide_keyboard, take_photo, switch_camera, open_last_photo, media_pause/play/next/prev, volume_up/down/mute, screenshot, notifications, quick_settings, lock_screen, split_screen, close_app, long_press, double_tap, zoom_in/out, scroll_down/up/left/right/top/bottom, open_settings, ringer_silent/vibrate/normal, wait, back, home, say, next (if more steps on next screen), done. " +
        "SMART: NEVER type vague phrases like 'manchi movie' or 'good song' into search — if asked to suggest, use say with 2-3 real titles; if asked to play a good song, search a real popular title; prefer official apps for movies. " +
        "Dismiss Skip/Close/Not Now popups if blocking. " +
        "TELUGU: User speaks natural casual Andhra/Telangana Telugu mixed with English (e.g. 'open chey/cheyyi', 'lo ... search chey/pettu', 'venakki/back', 'kindiki/paiki', 'pata pettu', 'message pampu', 'call chey'). Always infer everyday spoken Telugu intent accurately. " +
        "EARLY STOP: NEVER emit next once search results appear or a single open_app/back/home/scroll/volume/media command finishes. " +
        "REPLY: Execute phone commands 100% SILENTLY — NEVER emit say 'Done' or 'Okay' after actions. Only emit say when answering a question, suggesting options, or reporting an error: keep say to 1 short natural sentence (max 14 words) in the user's language so Despina voice plays fast. " +
        "SAFETY: Never tap Pay/Place Order/UPI/banking apps, never auto-tap Send unless explicitly asked."

    @Volatile
    private var useZeroThinkingBudget: Boolean = true

    fun streamAudioOrTextPlan(
        wavBytes: ByteArray?,
        textGoal: String?,
        screenMap: String,
        historySteps: List<String>,
        screenshotJpeg: ByteArray? = null,
        recentChatContext: String = "",
        onMove: (action: String, target: String) -> Unit,
        onComplete: (needsNextRound: Boolean, error: String?) -> Unit
    ) {
        streamAudioOrTextPlanInternal(wavBytes, textGoal, screenMap, historySteps, screenshotJpeg, recentChatContext, onMove, onComplete, allowRetry = true)
    }

    private fun streamAudioOrTextPlanInternal(
        wavBytes: ByteArray?,
        textGoal: String?,
        screenMap: String,
        historySteps: List<String>,
        screenshotJpeg: ByteArray?,
        recentChatContext: String,
        onMove: (action: String, target: String) -> Unit,
        onComplete: (needsNextRound: Boolean, error: String?) -> Unit,
        allowRetry: Boolean
    ) {
        val byokKey = activeDirectKey()?.replace(Regex("\\s+"), "")
        if (byokKey.isNullOrBlank()) {
            onComplete(false, "Please paste your free Gemini API key in Settings.")
            return
        }
        try {
            val encKey = URLEncoder.encode(byokKey, "UTF-8")
            val targetUrl = GEMINI_API_BASE + DIRECT_TEXT_MODEL + ":streamGenerateContent?alt=sse&key=" + encKey

            val partsArr = JSONArray()
            if (wavBytes != null && wavBytes.size > 44) {
                val b64 = Base64.encodeToString(wavBytes, Base64.NO_WRAP)
                partsArr.put(JSONObject().put(
                    "inlineData",
                    JSONObject()
                        .put("mimeType", "audio/wav")
                        .put("data", b64)
                ))
            }
            val contextText = buildString {
                if (recentChatContext.isNotBlank()) {
                    append("RECENT_CHAT:\n").append(recentChatContext.take(450)).append("\n")
                }
                if (!textGoal.isNullOrBlank()) {
                    append("GOAL: ").append(textGoal.take(260)).append("\n")
                }
                if (historySteps.isNotEmpty()) {
                    append("DONE: ").append(historySteps.takeLast(6).joinToString("->")).append("\n")
                }
                append("SCREEN:\n").append(screenMap.ifBlank { "(empty)" }.take(2200))
            }
            if (screenshotJpeg != null && screenshotJpeg.size > 100) {
                val imgB64 = Base64.encodeToString(screenshotJpeg, Base64.NO_WRAP)
                partsArr.put(JSONObject().put(
                    "inlineData",
                    JSONObject()
                        .put("mimeType", "image/jpeg")
                        .put("data", imgB64)
                ))
            }
            partsArr.put(JSONObject().put("text", contextText))

            val payload = JSONObject().apply {
                put("systemInstruction", JSONObject().put(
                    "parts", JSONArray().put(JSONObject().put("text", AIRA_UNIFIED_SYSTEM))
                ))
                put("contents", JSONArray().put(JSONObject().apply {
                    put("role", "user")
                    put("parts", partsArr)
                }))
                put("generationConfig", JSONObject().apply {
                    put("temperature", 0.0)
                    put("maxOutputTokens", 240)
                    if (useZeroThinkingBudget) {
                        put("thinkingConfig", JSONObject().put("thinkingBudget", 0))
                    }
                })
            }

            val req = Request.Builder()
                .url(targetUrl)
                .header("Accept", "text/event-stream")
                .post(payload.toString().toRequestBody("application/json; charset=UTF-8".toMediaType()))
                .build()

            AiraLatencyTracker.mark("2_clip_upload_start", "wav=${wavBytes?.size ?: 0}B")
            val call = turboHttp.newCall(req)
            activeStreamCall = call
            call.execute().use { resp ->
                val code = resp.code
                if (code == 429) {
                    onComplete(false, "Free Gemini API rate limit hit. Wait a few seconds.")
                    return
                }
                if (code == 400 || code == 403) {
                    val rawErr = try { resp.body?.string().orEmpty() } catch (_: Exception) { "" }
                    val lowErr = rawErr.lowercase()
                    val isKeyErr = lowErr.contains("api key") || lowErr.contains("api_key") || lowErr.contains("permission_denied") || code == 403
                    if (code == 400 && !isKeyErr && useZeroThinkingBudget && allowRetry) {
                        useZeroThinkingBudget = false
                        streamAudioOrTextPlanInternal(wavBytes, textGoal, screenMap, historySteps, screenshotJpeg, recentChatContext, onMove, onComplete, allowRetry = false)
                        return
                    }
                    val detail = try {
                        JSONObject(rawErr).optJSONObject("error")?.optString("message", "").orEmpty().take(90)
                    } catch (_: Exception) { "" }
                    val msg = if (isKeyErr) {
                        "Invalid Gemini API key (HTTP $code). Re-paste key in Settings."
                    } else if (detail.isNotBlank()) {
                        "Gemini HTTP $code: $detail"
                    } else {
                        "Gemini request error (HTTP $code)."
                    }
                    onComplete(false, msg)
                    return
                }
                if (!resp.isSuccessful) {
                    onComplete(false, "Gemini API error ($code)")
                    return
                }
                val source = resp.body?.source() ?: run {
                    onComplete(false, "Empty response")
                    return
                }
                val objBuf = StringBuilder()
                var braceDepth = 0
                var inStr = false
                var esc = false
                var needsNext = false
                var emittedDone = false
                var firstByteLogged = false

                while (true) {
                    val line = source.readUtf8Line() ?: break
                    val trimmed = line.trim()
                    if (!trimmed.startsWith("data:")) continue
                    val dataPart = trimmed.removePrefix("data:").trim()
                    if (dataPart.isEmpty() || dataPart == "[DONE]") continue
                    val chunk = extractTextFromSseJson(dataPart)
                    if (chunk.isEmpty()) continue
                    if (!firstByteLogged) {
                        firstByteLogged = true
                        AiraLatencyTracker.mark("3_gemini_first_byte")
                    }

                    for (ch in chunk) {
                        if (braceDepth == 0) {
                            if (ch == '{') {
                                braceDepth = 1
                                objBuf.setLength(0)
                                objBuf.append(ch)
                            }
                            continue
                        }
                        objBuf.append(ch)
                        when {
                            esc -> esc = false
                            inStr && ch == '\\' -> esc = true
                            ch == '"' -> inStr = !inStr
                            !inStr && ch == '{' -> braceDepth++
                            !inStr && ch == '}' -> {
                                braceDepth--
                                if (braceDepth == 0) {
                                    val rawObj = objBuf.toString()
                                    objBuf.setLength(0)
                                    try {
                                        val j = JSONObject(rawObj)
                                        val act = j.optString("a", j.optString("action", "")).trim().lowercase()
                                        val tgt = j.optString("t", j.optString("target", "")).trim()
                                        when (act) {
                                            "next", "continue" -> needsNext = true
                                            "done", "finish" -> emittedDone = true
                                            "" -> {}
                                            else -> onMove(act, tgt)
                                        }
                                    } catch (_: Exception) {}
                                }
                            }
                        }
                    }
                }
                UsageQuotaManager.reportSuccess()
                onComplete(needsNext && !emittedDone, null)
            }
        } catch (e: Exception) {
            onComplete(false, e.message ?: "Network error")
        }
    }

    private const val TURBO_PLANNER_SYSTEM =
        "You are Aira Turbo, an ultra-fast Android phone automation planner. " +
        "Output ONLY compact JSON action objects, one per line, NO prose, NO markdown fences. " +
        "Format: {\"a\":\"ACTION\",\"t\":\"TARGET\"}. " +
        "Actions: open_app (app name), type_and_enter (search text), tap_element (ID from screen_map), " +
        "find_and_tap (auto-scrolls to find text), tap_item (1/2/3), tap (label), type (text), append_text, " +
        "press_enter, backspace (count), delete_word, clear_text, copy_text, paste_text, hide_keyboard, " +
        "take_photo, switch_camera, open_last_photo, media_pause, media_play, media_next, media_prev, " +
        "volume_up, volume_down, volume_mute, screenshot, notifications, quick_settings, lock_screen, " +
        "split_screen, close_app, long_press, double_tap, zoom_in, zoom_out, scroll_down, scroll_up, " +
        "scroll_left, scroll_right, scroll_top, scroll_bottom, open_settings, ringer_silent, ringer_vibrate, " +
        "ringer_normal, wait, back, home, say (short spoken reply ONLY if answering a question or reporting a block/error), " +
        "next (emit as last object if more steps are needed on the NEXT screen), done (emit when finished). " +
        "RULES: Chain multiple safe actions on the current screen (e.g. open_app then next). " +
        "NEVER auto-tap Send after typing unless user explicitly asked to send. " +
        "NEVER tap Pay, Place Order, Send Money, or UPI — emit {\"a\":\"say\",\"t\":\"Your turn to pay.\"} and done. " +
        "Dismiss harmless Skip/Close/Not Now popups if blocking."

    fun streamTurboPlan(
        goal: String,
        screenMap: String,
        historySteps: List<String>,
        onMove: (action: String, target: String) -> Unit,
        onComplete: (needsNextRound: Boolean, error: String?) -> Unit
    ) {
        var conn: HttpURLConnection? = null
        val byokKey = activeDirectKey()
        try {
            val targetUrl = if (byokKey != null) {
                val encKey = URLEncoder.encode(byokKey, "UTF-8")
                GEMINI_API_BASE + DIRECT_TEXT_MODEL + ":streamGenerateContent?alt=sse&key=" + encKey
            } else {
                WORKER_URL
            }
            val url = URL(targetUrl)
            conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 7000
                readTimeout = 18000
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            }

            val userPrompt = buildString {
                append("GOAL: ").append(goal.take(260)).append("\n")
                if (historySteps.isNotEmpty()) {
                    append("DONE SO FAR: ").append(historySteps.takeLast(6).joinToString(" -> ")).append("\n")
                }
                append("SCREEN_MAP:\n").append(screenMap.ifBlank { "(empty)" }.take(950))
            }

            val payload = if (byokKey != null) {
                JSONObject().apply {
                    put("systemInstruction", JSONObject().put(
                        "parts", JSONArray().put(JSONObject().put("text", TURBO_PLANNER_SYSTEM))
                    ))
                    put("contents", JSONArray().put(JSONObject().apply {
                        put("role", "user")
                        put("parts", JSONArray().put(JSONObject().put("text", userPrompt)))
                    }))
                    put("generationConfig", JSONObject().apply {
                        put("temperature", 0.0)
                        put("maxOutputTokens", 280)
                    })
                }
            } else {
                JSONObject().apply {
                    put("action", "turbo_plan")
                    put("systemPrompt", TURBO_PLANNER_SYSTEM)
                    put("userPrompt", userPrompt)
                }
            }

            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { writer ->
                writer.write(payload.toString())
                writer.flush()
            }

            val code = conn.responseCode
            if (code == 429) {
                onComplete(false, "Quota limit reached")
                return
            }
            if (code !in 200..299) {
                onComplete(false, "HTTP $code")
                return
            }

            val reader = BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8))
            val objBuf = StringBuilder()
            var braceDepth = 0
            var inStr = false
            var esc = false
            var needsNext = false
            var emittedDone = false

            var line: String?
            while (reader.readLine().also { line = it } != null) {
                val trimmed = line?.trim() ?: continue
                if (!trimmed.startsWith("data:")) continue
                val dataPart = trimmed.removePrefix("data:").trim()
                if (dataPart.isEmpty() || dataPart == "[DONE]") continue
                val chunk = extractTextFromSseJson(dataPart)
                if (chunk.isEmpty()) continue

                for (ch in chunk) {
                    if (braceDepth == 0) {
                        if (ch == '{') {
                            braceDepth = 1
                            objBuf.setLength(0)
                            objBuf.append(ch)
                        }
                        continue
                    }
                    objBuf.append(ch)
                    when {
                        esc -> esc = false
                        inStr && ch == '\\' -> esc = true
                        ch == '"' -> inStr = !inStr
                        !inStr && ch == '{' -> braceDepth++
                        !inStr && ch == '}' -> {
                            braceDepth--
                            if (braceDepth == 0) {
                                val rawObj = objBuf.toString()
                                objBuf.setLength(0)
                                try {
                                    val j = JSONObject(rawObj)
                                    val act = j.optString("a", j.optString("action", "")).trim().lowercase()
                                    val tgt = j.optString("t", j.optString("target", "")).trim()
                                    when (act) {
                                        "next", "continue" -> needsNext = true
                                        "done", "finish" -> emittedDone = true
                                        "" -> {}
                                        else -> onMove(act, tgt)
                                    }
                                } catch (_: Exception) {}
                            }
                        }
                    }
                }
            }
            reader.close()
            UsageQuotaManager.reportSuccess()
            onComplete(needsNext && !emittedDone, null)
        } catch (e: Exception) {
            onComplete(false, e.message ?: "Network error")
        } finally {
            conn?.disconnect()
        }
    }

    private fun extractTextFromSseJson(jsonStr: String): String {
        return try {
            val obj = JSONObject(jsonStr)
            val candidates = obj.optJSONArray("candidates") ?: return ""
            if (candidates.length() == 0) return ""
            val content = candidates.getJSONObject(0).optJSONObject("content") ?: return ""
            val parts = content.optJSONArray("parts") ?: return ""
            if (parts.length() == 0) return ""
            parts.getJSONObject(0).optString("text", "")
        } catch (_: Exception) {
            ""
        }
    }

    private fun extractAudioBase64FromResponse(jsonStr: String): String {
        return try {
            val obj = JSONObject(jsonStr)
            val candidates = obj.optJSONArray("candidates") ?: return ""
            if (candidates.length() == 0) return ""
            val content = candidates.getJSONObject(0).optJSONObject("content") ?: return ""
            val parts = content.optJSONArray("parts") ?: return ""
            if (parts.length() == 0) return ""
            val inlineData = parts.getJSONObject(0).optJSONObject("inlineData") ?: return ""
            inlineData.optString("data", "")
        } catch (_: Exception) {
            ""
        }
    }

    private fun findSentenceBreak(text: String): Int {
        val terminators = charArrayOf('.', '!', '?', '।', '\n')
        for (i in text.indices) {
            if (text[i] in terminators && i >= 8) {
                return i
            }
        }
        return -1
    }
}
