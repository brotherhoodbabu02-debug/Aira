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
    data class Success(val reply: String) : AiResult()
    data class Error(val message: String) : AiResult()
}

object AiChatHelper {
    private const val WORKER_URL = "https://telugu-voice-ai.brotherhoodbabu02.workers.dev"

    suspend fun askGemini(question: String): AiResult = withContext(Dispatchers.IO) {
        var conn: HttpURLConnection? = null
        try {
            val url = URL(WORKER_URL)
            conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 12000
                readTimeout = 15000
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            }

            val bodyJson = JSONObject().apply {
                put("question", question)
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
                if (reply.isNotEmpty()) {
                    return@withContext AiResult.Success(reply)
                }
                return@withContext AiResult.Error("నాకు దీని గురించి ఖచ్చితంగా తెలియదు.")
            }

            if (code == 429) {
                return@withContext AiResult.Error("ప్రస్తుతం ఎక్కువ ప్రశ్నలు వచ్చాయి. కొంచెం సేపు ఆగి మళ్ళీ అడగండి.")
            }

            return@withContext AiResult.Error("ఇప్పుడు సమాధానం రాలేదు. మళ్ళీ ప్రయత్నించండి.")
        } catch (e: Exception) {
            return@withContext AiResult.Error("ఇంటర్నెట్ కనెక్షన్ సరిగ్గా లేదు. దయచేసి మళ్ళీ ప్రయత్నించండి.")
        } finally {
            conn?.disconnect()
        }
    }
}
