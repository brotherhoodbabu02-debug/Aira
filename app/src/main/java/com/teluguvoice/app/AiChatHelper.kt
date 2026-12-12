package com.teluguvoice.app

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL

sealed class AiResult {
    data class Success(val reply: String, val audioBase64: String = "") : AiResult()
    data class Error(val message: String) : AiResult()
}

data class ChatTurn(val isUser: Boolean, val text: String)

object AiChatHelper {
    private const val WORKER_URL = "https://telugu-voice-ai.brotherhoodbabu02.workers.dev"

    suspend fun askGemini(
        question: String,
        recentTurns: List<ChatTurn> = emptyList(),
        kidsMode: Boolean = false,
        mood: UserMood = UserMood.CALM,
        wantVoice: Boolean = true
    ): AiResult = withContext(Dispatchers.IO) {
        var conn: HttpURLConnection? = null
        try {
            val tags = buildString {
                if (kidsMode) append("[KIDS_MODE] ")
                append("[MOOD: ${mood.name}] ")
            }
            val contextPrompt = if (recentTurns.isNotEmpty()) {
                val lastFew = recentTurns.takeLast(4).joinToString("\n") {
                    if (it.isUser) "User: ${it.text}" else "Aira: ${it.text}"
                }
                "${tags}Previous conversation:\n$lastFew\n\nCurrent question: $question"
            } else {
                "$tags$question"
            }

            val url = URL(WORKER_URL)
            conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 25000
                readTimeout = 30000
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            }

            val bodyJson = JSONObject().apply {
                put("question", contextPrompt.take(480))
                put("wantVoice", wantVoice)
                put("mood", mood.name)
            }.toString()

            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { writer ->
                writer.write(bodyJson)
                writer.flush()
            }

            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val responseText = if (stream != null) {
                BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { it.readText() }
            } else {
                ""
            }

            if (code in 200..299) {
                val json = JSONObject(responseText)
                val reply = json.optString("reply", "").trim()
                val audioBase64 = json.optString("audioBase64", "").trim()
                if (reply.isNotEmpty()) {
                    return@withContext AiResult.Success(reply, audioBase64)
                }
                return@withContext AiResult.Error("నాకు తెలియదు.")
            }

            if (code == 429) {
                return@withContext AiResult.Error("ప్రస్తుతం ఎక్కువ ప్రశ్నలు వచ్చాయి. కొంచెం సేపు ఆగి మళ్ళీ అడగండి.")
            }

            return@withContext AiResult.Error("సమాధానం రాలేదు (Code $code).")
        } catch (e: Exception) {
            return@withContext AiResult.Error("నెట్‌వర్క్ సమస్య (${e.javaClass.simpleName}: ${e.message})")
        } finally {
            conn?.disconnect()
        }
    }
}
