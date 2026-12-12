package com.teluguvoice.app

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL

data class ChatTurn(val isUser: Boolean, val text: String)

sealed class AiResult {
    data class Success(val reply: String, val audioBase64: String = "") : AiResult()
    data class Error(val message: String) : AiResult()
}

object AiChatHelper {
    private const val WORKER_URL = "https://telugu-voice-ai.brotherhoodbabu02.workers.dev"

    private fun buildContextualPrompt(
        question: String,
        recentTurns: List<ChatTurn>,
        kidsMode: Boolean,
        mood: UserMood
    ): String {
        val sb = StringBuilder()
        if (kidsMode) sb.append("[KIDS_MODE] ")
        sb.append("[MOOD: ${mood.name}] ")
        val tail = recentTurns.takeLast(4)
        if (tail.isNotEmpty()) {
            sb.append("Recent chat:\n")
            tail.forEach { t ->
                val who = if (t.isUser) "User" else "Aira"
                sb.append("$who: ${t.text}\n")
            }
        }
        sb.append("Current question: $question")
        return sb.toString()
    }

    suspend fun previewVoice(
        text: String,
        voiceName: String,
        mood: UserMood = UserMood.CALM
    ): AiResult = withContext(Dispatchers.IO) {
        var conn: HttpURLConnection? = null
        try {
            val url = URL(WORKER_URL)
            conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 5000
                readTimeout = 25000
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
            }

            val payload = JSONObject().apply {
                put("action", "tts_preview")
                put("text", text)
                put("voiceName", voiceName)
                put("mood", mood.name)
            }

            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { writer ->
                writer.write(payload.toString())
                writer.flush()
            }

            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { it.readText() }
            val json = JSONObject(body)

            if (code in 200..299) {
                val audio = json.optString("audioBase64", "")
                if (audio.isNotEmpty()) AiResult.Success(text, audio)
                else AiResult.Error("వాయిస్ రాలేదు.")
            } else if (code == 429) {
                AiResult.Error("ఈ రోజు Gemini వాయిస్ పరిమితి (10/day) అయిపోయింది.")
            } else {
                AiResult.Error("వాయిస్ లోడ్ కాలేదు ($code).")
            }
        } catch (e: Exception) {
            AiResult.Error("నెట్‌వర్క్ సమస్య (${e.javaClass.simpleName})")
        } finally {
            conn?.disconnect()
        }
    }

    suspend fun askGeminiStream(
        question: String,
        recentTurns: List<ChatTurn> = emptyList(),
        kidsMode: Boolean = false,
        mood: UserMood = UserMood.CALM,
        voiceName: String = "Despina",
        onFirstToken: (Long) -> Unit,
        onSentence: (String) -> Unit,
        onComplete: (String, Long) -> Unit,
        onError: (String) -> Unit
    ) {
        withContext(Dispatchers.IO) {
            val reqStartMs = System.currentTimeMillis()
            var conn: HttpURLConnection? = null
            try {
                val url = URL(WORKER_URL)
                conn = (url.openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 5000
                    readTimeout = 30000
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json")
                    setRequestProperty("Accept", "text/event-stream")
                }

                val payload = JSONObject().apply {
                    put("question", buildContextualPrompt(question, recentTurns, kidsMode, mood))
                    put("stream", true)
                    put("wantVoice", false)
                    put("mood", mood.name)
                    put("voiceName", voiceName)
                }

                OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { writer ->
                    writer.write(payload.toString())
                    writer.flush()
                }

                val code = conn.responseCode
                if (code == 429) {
                    withContext(Dispatchers.Main) {
                        onError("ప్రస్తుతం ఎక్కువ ప్రశ్నలు వచ్చాయి. కొంచెం సేపు ఆగి మళ్ళీ అడగండి.")
                    }
                    return@withContext
                }
                if (code !in 200..299) {
                    withContext(Dispatchers.Main) {
                        onError("సర్వర్ సమస్య వచ్చింది. కొంచెం సేపు ఆగి ప్రయత్నించండి.")
                    }
                    return@withContext
                }

                val sentenceBuffer = StringBuilder()
                val fullReply = StringBuilder()
                var firstTokenRecorded = false
                var firstTokenMs = 0L

                BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8)).use { reader ->
                    while (true) {
                        val line = reader.readLine() ?: break
                        if (!line.startsWith("data:")) continue
                        val jsonStr = line.removePrefix("data:").trim()
                        if (jsonStr == "[DONE]" || jsonStr.isEmpty()) continue

                        val chunkText = try {
                            val obj = JSONObject(jsonStr)
                            obj.optJSONArray("candidates")
                                ?.optJSONObject(0)
                                ?.optJSONObject("content")
                                ?.optJSONArray("parts")
                                ?.optJSONObject(0)
                                ?.optString("text", "")
                                .orEmpty()
                        } catch (_: Exception) {
                            ""
                        }

                        if (chunkText.isNotEmpty()) {
                            if (!firstTokenRecorded) {
                                firstTokenRecorded = true
                                firstTokenMs = System.currentTimeMillis() - reqStartMs
                                Log.d("AiraLatency", "AI first token: ${firstTokenMs}ms")
                                withContext(Dispatchers.Main) { onFirstToken(firstTokenMs) }
                            }
                            fullReply.append(chunkText)
                            sentenceBuffer.append(chunkText)

                            while (true) {
                                val bufStr = sentenceBuffer.toString()
                                val endIdx = findSentenceEnd(bufStr)
                                if (endIdx < 0) break
                                val sentence = bufStr.substring(0, endIdx + 1).trim()
                                sentenceBuffer.delete(0, endIdx + 1)
                                if (sentence.isNotEmpty()) {
                                    withContext(Dispatchers.Main) { onSentence(sentence) }
                                }
                            }
                        }
                    }
                }

                val remaining = sentenceBuffer.toString().trim()
                if (remaining.isNotEmpty()) {
                    withContext(Dispatchers.Main) { onSentence(remaining) }
                }

                val finalStr = fullReply.toString().trim().ifEmpty { "నాకు తెలియదు." }
                val totalMs = System.currentTimeMillis() - reqStartMs
                Log.d("AiraLatency", "AI stream complete: ${totalMs}ms")
                withContext(Dispatchers.Main) { onComplete(finalStr, firstTokenMs) }
            } catch (e: Exception) {
                Log.e("AiraLatency", "Stream error: ${e.message}")
                withContext(Dispatchers.Main) {
                    onError("నెట్‌వర్క్ సమస్య (${e.javaClass.simpleName})")
                }
            } finally {
                conn?.disconnect()
            }
        }
    }

    private fun findSentenceEnd(text: String): Int {
        if (text.length < 8) return -1
        for (i in text.indices) {
            val ch = text[i]
            if (ch == '!' || ch == '?' || ch == '।' || ch == '\n') {
                return i
            }
            if (ch == '.' && i >= 6) {
                val next = text.getOrNull(i + 1)
                if (next == null || next == ' ' || next == '\n') {
                    return i
                }
            }
        }
        return -1
    }

    suspend fun askGemini(
        question: String,
        recentTurns: List<ChatTurn> = emptyList(),
        kidsMode: Boolean = false,
        mood: UserMood = UserMood.CALM,
        wantVoice: Boolean = false,
        voiceName: String = "Despina"
    ): AiResult = withContext(Dispatchers.IO) {
        var conn: HttpURLConnection? = null
        try {
            val url = URL(WORKER_URL)
            conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 5000
                readTimeout = 30000
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
            }

            val payload = JSONObject().apply {
                put("question", buildContextualPrompt(question, recentTurns, kidsMode, mood))
                put("wantVoice", wantVoice)
                put("mood", mood.name)
                put("voiceName", voiceName)
            }

            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { writer ->
                writer.write(payload.toString())
                writer.flush()
            }

            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { it.readText() }
            val json = JSONObject(body)

            if (code in 200..299) {
                val reply = json.optString("reply", "నాకు తెలియదు.")
                val audio = json.optString("audioBase64", "")
                AiResult.Success(reply, audio)
            } else if (code == 429) {
                AiResult.Error("ప్రస్తుతం ఎక్కువ ప్రశ్నలు వచ్చాయి. కొంచెం సేపు ఆగి మళ్ళీ అడగండి.")
            } else {
                AiResult.Error("సర్వర్ సమస్య వచ్చింది. కొంచెం సేపు ఆగి ప్రయత్నించండి.")
            }
        } catch (e: Exception) {
            AiResult.Error("నెట్‌వర్క్ సమస్య (${e.javaClass.simpleName}: ${e.message})")
        } finally {
            conn?.disconnect()
        }
    }
}
