
package com.teluguvoice.app

import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL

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

object AiChatHelper {
    private const val WORKER_URL = "https:" + "//" + "telugu-voice-ai.brotherhoodbabu02.workers.dev"
    private val mainHandler = Handler(Looper.getMainLooper())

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
            var backoffMs = 1200L

            while (true) {
                var conn: HttpURLConnection? = null
                try {
                    val url = URL(WORKER_URL)
                    conn = (url.openConnection() as HttpURLConnection).apply {
                        requestMethod = "POST"
                        connectTimeout = 10000
                        readTimeout = 30000
                        doOutput = true
                        setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                    }

                    val payload = JSONObject().apply {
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
                        mainHandler.post { onError("సర్వర్ సమస్య ($code). మళ్ళీ ప్రయత్నించండి.") }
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
                } catch (e: Exception) {
                    mainHandler.post {
                        onError("నెట్‌వర్క్ ఆలస్యం అవుతోంది. దయచేసి మళ్ళీ ప్రయత్నించండి.")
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
        return try {
            val url = URL(WORKER_URL)
            conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 10000
                readTimeout = 30000
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            }

            val payload = JSONObject().apply {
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

            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { writer ->
                writer.write(payload.toString())
                writer.flush()
            }

            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""

            if (code == 429) {
                return AiResult.Error("ఫ్రీ కోటా పరిమితికి చేరింది.", isRateLimit = true)
            }
            if (code !in 200..299) {
                return AiResult.Error("Server error $code")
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

    fun previewVoice(
        text: String,
        voiceName: String = UsageQuotaManager.DEFAULT_VOICE_NAME,
        mood: String = "CALM"
    ): AiResult {
        var conn: HttpURLConnection? = null
        return try {
            val url = URL(WORKER_URL)
            conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 10000
                readTimeout = 20000
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            }

            val payload = JSONObject().apply {
                put("action", "tts_preview")
                put("text", text.take(600))
                put("voiceName", voiceName)
                put("mood", mood)
            }

            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { writer ->
                writer.write(payload.toString())
                writer.flush()
            }

            val code = conn.responseCode
            val body = conn.inputStream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            if (code == 429) {
                return AiResult.Error("ఈ రోజు Gemini వాయిస్ పరిమితి (10/day) అయిపోయింది.", isRateLimit = true)
            }
            if (code !in 200..299) return AiResult.Error("HTTP $code")

            val json = JSONObject(body)
            val audio = json.optString("audioBase64", "")
            val ttsStatus = json.optInt("status", 200)
            if (audio.isNotEmpty()) {
                UsageQuotaManager.reportSuccess()
                AiResult.Success(text = text, audioBase64 = audio)
            } else if (ttsStatus == 429) {
                UsageQuotaManager.report429RateLimit()
                AiResult.Error("ఈ రోజు Gemini వాయిస్ పరిమితి (10/day) అయిపోయింది.", isRateLimit = true)
            } else {
                AiResult.Error("TTS error ($ttsStatus)")
            }
        } catch (e: Exception) {
            AiResult.Error(e.message ?: "Network error")
        } finally {
            conn?.disconnect()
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
