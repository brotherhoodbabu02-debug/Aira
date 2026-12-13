package com.teluguvoice.app

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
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
import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class GeminiLiveManager {

    private val client = OkHttpClient.Builder()
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .build()

    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile private var activeWs: WebSocket? = null
    @Volatile private var lastResumptionHandle: String? = null
    @Volatile private var isStreamingVoiceSession = false
    @Volatile private var activeToken: String? = null
    @Volatile private var activeModel: String = "models/gemini-4-live"
    @Volatile private var activeVoice: String = "Despina"
    @Volatile private var activeToolsJson: JSONArray? = null

    private var audioRecord: AudioRecord? = null
    private var audioTrack: AudioTrack? = null
    private var aec: AcousticEchoCanceler? = null
    private var ns: NoiseSuppressor? = null
    private val isRecording = AtomicBoolean(false)
    private val isAiSpeaking = AtomicBoolean(false)
    private var micThread: Thread? = null

    interface LiveVoiceListener {
        fun onConnected()
        fun onUserTranscript(text: String)
        fun onAiTranscript(text: String)
        fun onAiSpeakingState(speaking: Boolean)
        fun onToolCall(callId: String, name: String, args: JSONObject)
        fun onTurnComplete()
        fun onError(reason: String)
        fun onClosed()
    }

    private var voiceListener: LiveVoiceListener? = null

    private fun buildWsUrl(token: String): String {
        val host = "generativelanguage.googleapis.com"
        val path = "/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContentConstrained"
        return "wss:" + "//" + host + path + "?access_token=" + token
    }

    private fun createAudioTrack24k(): AudioTrack {
        val sampleRate = 24000
        val minBuf = AudioTrack.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        val bufSize = (minBuf * 2).coerceAtLeast(16384)
        return AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setBufferSizeInBytes(bufSize)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
    }

    fun startVoiceSession(
        ephemeralToken: String,
        modelName: String = "models/gemini-4-live",
        voiceName: String = "Despina",
        toolsDeclarations: JSONArray? = null,
        listener: LiveVoiceListener
    ) {
        stopVoiceSession()
        activeToken = ephemeralToken
        activeModel = modelName
        activeVoice = voiceName
        activeToolsJson = toolsDeclarations
        voiceListener = listener
        isStreamingVoiceSession = true
        connectVoiceWebSocket(ephemeralToken)
    }

    private fun connectVoiceWebSocket(token: String) {
        val req = Request.Builder().url(buildWsUrl(token)).build()
        audioTrack = createAudioTrack24k().apply { play() }

        activeWs = client.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                val setupObj = JSONObject().apply {
                    put("model", activeModel)
                    put("generationConfig", JSONObject().apply {
                        put("responseModalities", JSONArray().put("AUDIO"))
                        put("speechConfig", JSONObject().apply {
                            put("voiceConfig", JSONObject().apply {
                                put("prebuiltVoiceConfig", JSONObject().apply {
                                    put("voiceName", activeVoice)
                                })
                            })
                        })
                    })
                    put("inputAudioTranscription", JSONObject())
                    put("outputAudioTranscription", JSONObject())
                    put("contextWindowCompression", JSONObject().apply {
                        put("slidingWindow", JSONObject())
                    })
                    put("sessionResumption", JSONObject().apply {
                        if (!lastResumptionHandle.isNullOrBlank()) {
                            put("handle", lastResumptionHandle)
                        }
                    })
                    if (activeToolsJson != null && activeToolsJson!!.length() > 0) {
                        put("tools", JSONArray().put(JSONObject().apply {
                            put("functionDeclarations", activeToolsJson)
                        }))
                    }
                }
                webSocket.send(JSONObject().put("setup", setupObj).toString())
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                onMessage(webSocket, bytes.utf8())
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                try {
                    val json = JSONObject(text)

                    if (json.has("setupComplete")) {
                        startMicStreaming(webSocket)
                        mainHandler.post { voiceListener?.onConnected() }
                        return
                    }

                    json.optJSONObject("sessionResumptionUpdate")?.let { upd ->
                        if (upd.optBoolean("resumable", false)) {
                            val h = upd.optString("newHandle", "")
                            if (h.isNotBlank()) lastResumptionHandle = h
                        }
                    }

                    if (json.has("goAway") && isStreamingVoiceSession) {
                        val tok = activeToken
                        if (!tok.isNullOrBlank()) {
                            mainHandler.postDelayed({
                                if (isStreamingVoiceSession) connectVoiceWebSocket(tok)
                            }, 250)
                        }
                        return
                    }

                    // Step 3 hook: Function Calling from Live API
                    json.optJSONObject("toolCall")?.let { tc ->
                        val calls = tc.optJSONArray("functionCalls")
                        if (calls != null) {
                            for (i in 0 until calls.length()) {
                                val call = calls.getJSONObject(i)
                                val id = call.optString("id", "")
                                val name = call.optString("name", "")
                                val args = call.optJSONObject("args") ?: JSONObject()
                                mainHandler.post { voiceListener?.onToolCall(id, name, args) }
                            }
                        }
                    }

                    val sc = json.optJSONObject("serverContent") ?: return

                    // Interruption (Barge-in): User started speaking while Despina was talking
                    if (sc.optBoolean("interrupted", false)) {
                        interruptPlayback()
                    }

                    sc.optJSONObject("inputTranscription")?.optString("text", "")?.let { uTxt ->
                        if (uTxt.isNotBlank()) {
                            mainHandler.post { voiceListener?.onUserTranscript(uTxt) }
                        }
                    }

                    sc.optJSONObject("outputTranscription")?.optString("text", "")?.let { aTxt ->
                        if (aTxt.isNotBlank()) {
                            mainHandler.post { voiceListener?.onAiTranscript(aTxt) }
                        }
                    }

                    val parts = sc.optJSONObject("modelTurn")?.optJSONArray("parts")
                    if (parts != null) {
                        for (i in 0 until parts.length()) {
                            val part = parts.getJSONObject(i)
                            val inlineData = part.optJSONObject("inlineData")
                            if (inlineData != null) {
                                val b64 = inlineData.optString("data", "")
                                if (b64.isNotEmpty()) {
                                    val pcm = Base64.decode(b64, Base64.DEFAULT)
                                    if (isAiSpeaking.compareAndSet(false, true)) {
                                        mainHandler.post { voiceListener?.onAiSpeakingState(true) }
                                    }
                                    try {
                                        audioTrack?.write(pcm, 0, pcm.size)
                                    } catch (_: Throwable) {}
                                }
                            }
                        }
                    }

                    if (sc.optBoolean("turnComplete", false)) {
                        isAiSpeaking.set(false)
                        mainHandler.post {
                            voiceListener?.onAiSpeakingState(false)
                            voiceListener?.onTurnComplete()
                        }
                    }
                } catch (_: Throwable) {}
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (isStreamingVoiceSession) {
                    val msg = t.message ?: "Live connection error"
                    stopVoiceSession()
                    mainHandler.post { voiceListener?.onError(msg) }
                }
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(1000, null)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (isStreamingVoiceSession && code != 1000 && !lastResumptionHandle.isNullOrBlank()) {
                    val tok = activeToken
                    if (!tok.isNullOrBlank()) {
                        mainHandler.postDelayed({
                            if (isStreamingVoiceSession) connectVoiceWebSocket(tok)
                        }, 300)
                        return
                    }
                }
                isStreamingVoiceSession = false
                stopMicStreaming()
                mainHandler.post { voiceListener?.onClosed() }
            }
        })
    }

    @SuppressLint("MissingPermission")
    private fun startMicStreaming(ws: WebSocket) {
        stopMicStreaming()
        val sampleRate = 16000
        val minBuf = AudioRecord.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        val chunkBytes = 3200 // 100ms at 16kHz mono 16-bit
        val rec = AudioRecord(
            MediaRecorder.AudioSource.VOICE_COMMUNICATION,
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            minBuf.coerceAtLeast(chunkBytes * 4)
        )
        if (rec.state != AudioRecord.STATE_INITIALIZED) {
            mainHandler.post { voiceListener?.onError("Mic init failed") }
            return
        }

        if (AcousticEchoCanceler.isAvailable()) {
            aec = AcousticEchoCanceler.create(rec.audioSessionId)?.apply { enabled = true }
        }
        if (NoiseSuppressor.isAvailable()) {
            ns = NoiseSuppressor.create(rec.audioSessionId)?.apply { enabled = true }
        }

        audioRecord = rec
        isRecording.set(true)
        rec.startRecording()

        micThread = Thread {
            val buf = ByteArray(chunkBytes)
            while (isRecording.get() && isStreamingVoiceSession) {
                val read = rec.read(buf, 0, buf.size)
                if (read > 0) {
                    val b64 = Base64.encodeToString(buf, 0, read, Base64.NO_WRAP)
                    val msg = JSONObject().put(
                        "realtimeInput",
                        JSONObject().put(
                            "audio",
                            JSONObject()
                                .put("mimeType", "audio/pcm;rate=16000")
                                .put("data", b64)
                        )
                    )
                    try {
                        ws.send(msg.toString())
                    } catch (_: Throwable) {
                        break
                    }
                }
            }
        }.apply { start() }
    }

    fun interruptPlayback() {
        isAiSpeaking.set(false)
        try {
            audioTrack?.let { tr ->
                tr.pause()
                tr.flush()
                tr.play()
            }
        } catch (_: Throwable) {}
        mainHandler.post { voiceListener?.onAiSpeakingState(false) }
    }

    fun sendToolResponse(callId: String, name: String, resultJson: JSONObject) {
        val payload = JSONObject().put(
            "toolResponse",
            JSONObject().put(
                "functionResponses",
                JSONArray().put(
                    JSONObject()
                        .put("id", callId)
                        .put("name", name)
                        .put("response", JSONObject().put("result", resultJson))
                )
            )
        )
        activeWs?.send(payload.toString())
    }

    private fun stopMicStreaming() {
        isRecording.set(false)
        try { micThread?.interrupt() } catch (_: Throwable) {}
        micThread = null
        try { aec?.release() } catch (_: Throwable) {}
        aec = null
        try { ns?.release() } catch (_: Throwable) {}
        ns = null
        try {
            audioRecord?.stop()
            audioRecord?.release()
        } catch (_: Throwable) {}
        audioRecord = null
    }

    fun stopVoiceSession() {
        isStreamingVoiceSession = false
        isAiSpeaking.set(false)
        stopMicStreaming()
        try { activeWs?.close(1000, "User stopped") } catch (_: Throwable) {}
        activeWs = null
        try {
            audioTrack?.pause()
            audioTrack?.flush()
            audioTrack?.stop()
            audioTrack?.release()
        } catch (_: Throwable) {}
        audioTrack = null
    }

    // Stage 14 backward-compatible text-to-Live-audio helper
    fun askLive(
        ephemeralToken: String,
        userText: String,
        summary: String,
        modelName: String = "models/gemini-4-live",
        voiceName: String = "Despina",
        onFirstAudio: (Long) -> Unit,
        onComplete: (String, ByteArray) -> Unit,
        onError: (String) -> Unit
    ) {
        val startMs = System.currentTimeMillis()
        val settled = AtomicBoolean(false)
        val firstAudioSent = AtomicBoolean(false)
        val transcriptBuf = StringBuilder()
        val pcmBuf = ByteArrayOutputStream()
        val track = createAudioTrack24k().apply { play() }

        val req = Request.Builder().url(buildWsUrl(ephemeralToken)).build()
        val ws = client.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                val setupObj = JSONObject().apply {
                    put("model", modelName)
                    put("generationConfig", JSONObject().apply {
                        put("responseModalities", JSONArray().put("AUDIO"))
                        put("speechConfig", JSONObject().apply {
                            put("voiceConfig", JSONObject().apply {
                                put("prebuiltVoiceConfig", JSONObject().apply {
                                    put("voiceName", voiceName)
                                })
                            })
                        })
                    })
                    put("outputAudioTranscription", JSONObject())
                    put("contextWindowCompression", JSONObject().apply {
                        put("slidingWindow", JSONObject())
                    })
                    put("sessionResumption", JSONObject().apply {
                        if (!lastResumptionHandle.isNullOrBlank()) put("handle", lastResumptionHandle)
                    })
                }
                webSocket.send(JSONObject().put("setup", setupObj).toString())
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                onMessage(webSocket, bytes.utf8())
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                try {
                    val json = JSONObject(text)
                    if (json.has("setupComplete")) {
                        val prompt = if (summary.isNotBlank()) "Summary: $summary\nUser: $userText" else userText
                        val clientContent = JSONObject().put(
                            "clientContent",
                            JSONObject()
                                .put("turns", JSONArray().put(
                                    JSONObject()
                                        .put("role", "user")
                                        .put("parts", JSONArray().put(JSONObject().put("text", prompt)))
                                ))
                                .put("turnComplete", true)
                        )
                        webSocket.send(clientContent.toString())
                        return
                    }
                    json.optJSONObject("sessionResumptionUpdate")?.let { upd ->
                        if (upd.optBoolean("resumable", false)) {
                            val h = upd.optString("newHandle", "")
                            if (h.isNotBlank()) lastResumptionHandle = h
                        }
                    }
                    val sc = json.optJSONObject("serverContent") ?: return
                    sc.optJSONObject("outputTranscription")?.optString("text", "")?.let {
                        transcriptBuf.append(it)
                    }
                    val parts = sc.optJSONObject("modelTurn")?.optJSONArray("parts")
                    if (parts != null) {
                        for (i in 0 until parts.length()) {
                            val part = parts.getJSONObject(i)
                            part.optString("text", "").takeIf { it.isNotEmpty() }?.let {
                                if (transcriptBuf.isEmpty()) transcriptBuf.append(it)
                            }
                            val b64 = part.optJSONObject("inlineData")?.optString("data", "") ?: ""
                            if (b64.isNotEmpty()) {
                                val pcm = Base64.decode(b64, Base64.DEFAULT)
                                pcmBuf.write(pcm)
                                if (firstAudioSent.compareAndSet(false, true)) {
                                    mainHandler.post { onFirstAudio(System.currentTimeMillis() - startMs) }
                                }
                                try { track.write(pcm, 0, pcm.size) } catch (_: Throwable) {}
                            }
                        }
                    }
                    if (sc.optBoolean("turnComplete", false) && settled.compareAndSet(false, true)) {
                        webSocket.close(1000, "Done")
                        val finalTxt = transcriptBuf.toString().trim()
                        val finalPcm = pcmBuf.toByteArray()
                        mainHandler.post {
                            try { track.stop(); track.release() } catch (_: Throwable) {}
                            onComplete(finalTxt, finalPcm)
                        }
                    }
                } catch (_: Throwable) {}
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (settled.compareAndSet(false, true)) {
                    mainHandler.post {
                        try { track.stop(); track.release() } catch (_: Throwable) {}
                        onError(t.message ?: "Live WebSocket error")
                    }
                }
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(1000, null)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (settled.compareAndSet(false, true)) {
                    mainHandler.post {
                        try { track.stop(); track.release() } catch (_: Throwable) {}
                        onError("Live closed ($code)")
                    }
                }
            }
        })

        mainHandler.postDelayed({
            if (settled.compareAndSet(false, true)) {
                ws.close(1000, "Timeout")
                try { track.stop(); track.release() } catch (_: Throwable) {}
                onError("Live timeout (8.5s)")
            }
        }, 8500)
    }

    fun close() {
        stopVoiceSession()
    }
}
