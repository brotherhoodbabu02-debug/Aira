package com.teluguvoice.app

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Handler
import android.os.Looper
import android.util.Base64
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

class GeminiLiveManager(private val context: Context) {

    interface Listener {
        fun onFirstAudio(latencyMs: Long)
        fun onTranscriptChunk(text: String)
        fun onTurnCompleted(fullText: String)
        fun onFallbackNeeded(reason: String, isRateLimit: Boolean)
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .build()

    private var webSocket: WebSocket? = null
    private var isSetupComplete = false
    private var isConnecting = false
    private var currentVoice = UsageQuotaManager.DEFAULT_VOICE_NAME
    private var sessionResumptionHandle: String? = null

    private var pendingTurnText: String? = null
    private var isTurnActive = false
    private var turnStartMs: Long = 0L
    private var firstAudioSent = false
    private val transcriptBuilder = StringBuilder()

    private var audioTrack: AudioTrack? = null
    private var listener: Listener? = null

    private val timeoutRunnable = Runnable {
        if (isTurnActive && !firstAudioSent) {
            isTurnActive = false
            pendingTurnText = null
            disconnect()
            listener?.onFallbackNeeded("Live timeout (8s)", false)
        }
    }

    fun setListener(l: Listener) {
        listener = l
    }

    private fun startTimeout() {
        mainHandler.removeCallbacks(timeoutRunnable)
        mainHandler.postDelayed(timeoutRunnable, 8000L)
    }

    private fun cancelTimeout() {
        mainHandler.removeCallbacks(timeoutRunnable)
    }

    fun sendTextTurn(
        promptText: String,
        voiceName: String,
        mood: String
    ) {
        if (currentVoice != voiceName) {
            currentVoice = voiceName
            sessionResumptionHandle = null
            disconnect()
        }

        turnStartMs = System.currentTimeMillis()
        firstAudioSent = false
        isTurnActive = true
        transcriptBuilder.clear()
        pendingTurnText = promptText
        startTimeout()

        if (webSocket != null && isSetupComplete) {
            dispatchClientTurn(promptText)
        } else if (!isConnecting) {
            connect(voiceName, mood)
        }
    }

    private fun connect(voiceName: String, mood: String) {
        isConnecting = true
        isSetupComplete = false

        Thread {
            val tokenRes = AiChatHelper.fetchLiveToken(voiceName = voiceName, mood = mood)
            if (!tokenRes.ok || tokenRes.token.isEmpty()) {
                isConnecting = false
                if (tokenRes.isRateLimit) {
                    UsageQuotaManager.report429RateLimit()
                }
                triggerFallbackIfActive("Token: ${tokenRes.error}", tokenRes.isRateLimit)
                return@Thread
            }

            UsageQuotaManager.recordLiveSession(context)
            val wsUrl = "wss:" + "//" +
                "generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1alpha." +
                "GenerativeService.BidiGenerateContentConstrained?access_token=" + tokenRes.token

            val request = Request.Builder().url(wsUrl).build()
            webSocket = client.newWebSocket(request, object : WebSocketListener() {
                override fun onOpen(ws: WebSocket, response: Response) {
                    val setupObj = JSONObject().apply {
                        put("model", tokenRes.model)
                        put("generationConfig", JSONObject().apply {
                            put("responseModalities", JSONArray().put("AUDIO"))
                            put("speechConfig", JSONObject().apply {
                                put("voiceConfig", JSONObject().apply {
                                    put("prebuiltVoiceConfig", JSONObject().apply {
                                        put("voiceName", tokenRes.voiceName)
                                    })
                                })
                            })
                        })
                        put("contextWindowCompression", JSONObject().apply {
                            put("slidingWindow", JSONObject())
                        })
                        put("sessionResumption", JSONObject().apply {
                            val handle = sessionResumptionHandle
                            if (!handle.isNullOrEmpty()) {
                                put("handle", handle)
                            }
                        })
                    }
                    val root = JSONObject().put("setup", setupObj)
                    ws.send(root.toString())
                }

                override fun onMessage(ws: WebSocket, text: String) {
                    handleServerJson(text, voiceName, mood)
                }

                override fun onMessage(ws: WebSocket, bytes: ByteString) {
                    handleServerJson(bytes.utf8(), voiceName, mood)
                }

                override fun onClosing(ws: WebSocket, code: Int, reason: String) {
                    isConnecting = false
                    isSetupComplete = false
                    webSocket = null
                    triggerFallbackIfActive("Live closed $code: $reason", code == 429)
                }

                override fun onClosed(ws: WebSocket, code: Int, reason: String) {
                    isConnecting = false
                    isSetupComplete = false
                    webSocket = null
                    triggerFallbackIfActive("Live closed $code: $reason", code == 429)
                }

                override fun onFailure(ws: WebSocket, t: Throwable, response: Response?) {
                    isConnecting = false
                    isSetupComplete = false
                    webSocket = null
                    val httpCode = response?.code ?: 0
                    val is429 = httpCode == 429 || (t.message?.contains("429") == true)
                    if (is429) {
                        UsageQuotaManager.report429RateLimit()
                    }
                    triggerFallbackIfActive(t.message ?: "Live error ($httpCode)", is429)
                }
            })
        }.start()
    }

    private fun triggerFallbackIfActive(reason: String, isRateLimit: Boolean) {
        cancelTimeout()
        if (isTurnActive) {
            isTurnActive = false
            pendingTurnText = null
            mainHandler.post {
                listener?.onFallbackNeeded(reason, isRateLimit)
            }
        }
    }

    private fun handleServerJson(raw: String, voiceName: String, mood: String) {
        try {
            val json = JSONObject(raw)

            if (json.has("setupComplete")) {
                isConnecting = false
                isSetupComplete = true
                UsageQuotaManager.reportSuccess()
                val textToSend = pendingTurnText
                if (!textToSend.isNullOrEmpty()) {
                    dispatchClientTurn(textToSend)
                }
                return
            }

            if (json.has("sessionResumptionUpdate")) {
                val upd = json.getJSONObject("sessionResumptionUpdate")
                val resumable = upd.optBoolean("resumable", false)
                val newHandle = upd.optString("newHandle", "")
                if (resumable && newHandle.isNotEmpty()) {
                    sessionResumptionHandle = newHandle
                }
            }

            if (json.has("goAway")) {
                webSocket?.close(1000, "goAway_refresh")
                webSocket = null
                isSetupComplete = false
                isConnecting = false
                if (!sessionResumptionHandle.isNullOrEmpty()) {
                    connect(voiceName, mood)
                }
            }

            if (json.has("serverContent")) {
                val sc = json.getJSONObject("serverContent")

                if (sc.has("outputTranscription")) {
                    val tChunk = sc.getJSONObject("outputTranscription").optString("text", "")
                    if (tChunk.isNotEmpty()) {
                        transcriptBuilder.append(tChunk)
                        val partial = transcriptBuilder.toString().trim()
                        mainHandler.post { listener?.onTranscriptChunk(partial) }
                    }
                }

                if (sc.has("modelTurn")) {
                    val mt = sc.getJSONObject("modelTurn")
                    val parts = mt.optJSONArray("parts")
                    if (parts != null) {
                        for (i in 0 until parts.length()) {
                            val part = parts.getJSONObject(i)
                            if (part.has("inlineData")) {
                                val inline = part.getJSONObject("inlineData")
                                val b64 = inline.optString("data", "")
                                if (b64.isNotEmpty()) {
                                    playPcmChunk(Base64.decode(b64, Base64.DEFAULT))
                                }
                            }
                            if (part.has("text")) {
                                val txt = part.optString("text", "")
                                if (txt.isNotEmpty() && transcriptBuilder.isEmpty()) {
                                    transcriptBuilder.append(txt)
                                }
                            }
                        }
                    }
                }

                if (sc.optBoolean("turnComplete", false)) {
                    cancelTimeout()
                    isTurnActive = false
                    pendingTurnText = null
                    val finalTxt = transcriptBuilder.toString().trim()
                    mainHandler.post { listener?.onTurnCompleted(finalTxt) }
                }
            }
        } catch (_: Exception) { }
    }

    private fun dispatchClientTurn(text: String) {
        pendingTurnText = null
        ensureAudioTrack()
        val msg = JSONObject().put(
            "clientContent",
            JSONObject().apply {
                put("turns", JSONArray().apply {
                    put(JSONObject().apply {
                        put("role", "user")
                        put("parts", JSONArray().apply {
                            put(JSONObject().put("text", text))
                        })
                    })
                })
                put("turnComplete", true)
            }
        )
        webSocket?.send(msg.toString())
    }

    @Synchronized
    private fun ensureAudioTrack() {
        if (audioTrack != null) return
        val minBuf = AudioTrack.getMinBufferSize(
            24000,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(8192)

        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANT)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(24000)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setBufferSizeInBytes(minBuf * 2)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
        track.play()
        audioTrack = track
    }

    @Synchronized
    private fun playPcmChunk(pcmBytes: ByteArray) {
        if (pcmBytes.isEmpty()) return
        ensureAudioTrack()
        if (!firstAudioSent) {
            firstAudioSent = true
            cancelTimeout()
            val lat = (System.currentTimeMillis() - turnStartMs).coerceAtLeast(0L)
            mainHandler.post { listener?.onFirstAudio(lat) }
        }
        try {
            audioTrack?.write(pcmBytes, 0, pcmBytes.size)
        } catch (_: Exception) { }
    }

    @Synchronized
    fun stopPlayback() {
        try {
            audioTrack?.pause()
            audioTrack?.flush()
            audioTrack?.stop()
            audioTrack?.release()
        } catch (_: Exception) { }
        audioTrack = null
    }

    fun disconnect() {
        cancelTimeout()
        isTurnActive = false
        stopPlayback()
        isConnecting = false
        isSetupComplete = false
        pendingTurnText = null
        try {
            webSocket?.close(1000, "user_close")
        } catch (_: Exception) { }
        webSocket = null
    }
}
