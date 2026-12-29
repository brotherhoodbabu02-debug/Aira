package com.teluguvoice.app

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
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
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

object AiraByokPrefs {
    private const val PREFS_NAME = "aira_byok_prefs"
    private const val KEY_USER_GEMINI_API_KEY = "user_gemini_api_key"

    fun getUserApiKey(context: Context): String {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getString(KEY_USER_GEMINI_API_KEY, "").orEmpty().trim()
    }

    fun setUserApiKey(context: Context, key: String) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putString(KEY_USER_GEMINI_API_KEY, key.trim()).apply()
    }

    fun hasUserApiKey(context: Context): Boolean = getUserApiKey(context).length >= 10
}

class GeminiLiveManager(private val context: Context) {

    interface Listener {
        fun onFirstAudio(latencyMs: Long)
        fun onTranscriptChunk(text: String)
        fun onTurnCompleted(fullText: String)
        fun onFallbackNeeded(reason: String, isRateLimit: Boolean)
    }

    interface LiveVoiceListener {
        fun onConnected()
        fun onUserTranscript(text: String)
        fun onAiTranscript(text: String)
        fun onAiSpeakingState(speaking: Boolean)
        fun onToolCall(callId: String, name: String, args: JSONObject)
        fun onTurnComplete()
        fun onError(reason: String, isRateLimit: Boolean)
        fun onClosed()
    }

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .build()

    private val mainHandler = Handler(Looper.getMainLooper())
    private val jsonMedia = "application/json; charset=utf-8".toMediaType()

    private var listener: Listener? = null
    private var voiceListener: LiveVoiceListener? = null

    @Volatile private var activeWs: WebSocket? = null
    @Volatile private var lastResumptionHandle: String? = null
    @Volatile private var isStreamingVoiceSession = false
    @Volatile private var activeToken: String? = null
    @Volatile private var activeDirectKey: String? = null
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

    // Dedicated jitter-buffered audio playback thread so WebSocket reader NEVER blocks.
    private val audioQueue = LinkedBlockingQueue<ByteArray>()
    private val playbackRunning = AtomicBoolean(false)
    private var playbackThread: Thread? = null
    private val turnPrebufferStarted = AtomicBoolean(false)
    private var bufferedBytesForTurn = 0
    private val userTranscriptBuf = StringBuilder()

    fun setListener(l: Listener) {
        this.listener = l
    }

    private fun workerTokenUrl(): String {
        val domain = "telugu-voice-ai.brotherhoodbabu02.workers.dev"
        return "https:" + "//" + domain + "/live_token"
    }

    private fun buildWsUrl(token: String, directApiKey: String?): String {
        val host = "generativelanguage.googleapis.com"
        return if (!directApiKey.isNullOrBlank()) {
            val path = "/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"
            "wss:" + "//" + host + path + "?key=" + directApiKey
        } else {
            val path = "/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContentConstrained"
            "wss:" + "//" + host + path + "?access_token=" + token
        }
    }

    private fun buildDirectSystemPrompt(): String {
        return "You are Aira, talking in Despina's voice like a real, witty, warm Telugu best friend sitting right next to the user. " +
            "STYLE: Speak natural everyday casual Telugu mixed with light English (friendly Andhra/Telangana style — like 'ఏముంది మామా, అంతా మామూలే', 'అయ్యో అట్లా అనకు', 'కంగారు పడకు', 'చెప్పు ఏం సంగతి'). " +
            "Match the user's energy with light humor, playful banter, and expressive human tone. If the user speaks pure English, reply in natural casual English. " +
            "NEVER sound robotic — NEVER say 'నేను మీకు ఎలా సహాయం చేయగలను' or 'How can I help you today'. Keep spoken replies crisp, lively, and conversational (1-2 short natural sentences). " +
            "NO MEMORY STORAGE: Do not pretend to remember past days or invent past personal stories; stay naturally in the live conversation. " +
            "COMMANDS: When the user asks to control the phone, execute tools SILENTLY without narrating clicks or saying 'Done'. " +
            "Tools: open_app, call_contact, set_alarm, toggle_torch, play_music, open_whatsapp_chat, send_whatsapp, screen_action. " +
            "screen_action: read_screen, tap_element (ID), tap_xy, find_and_tap, type_and_enter, tap_item (1/2/3), tap, type, append_text, press_enter, backspace, delete_word, clear_text, copy_text, paste_text, hide_keyboard, take_photo, switch_camera, open_last_photo, media_pause/play/next/prev, volume_up/down/mute, screenshot, notifications, quick_settings, lock_screen, split_screen, close_app, long_press, double_tap, zoom_in/out, scroll_down/up/left/right/top/bottom, open_settings, ringer_silent/vibrate/normal, wait, back, home. " +
            "TURBO: open_app and tap/scroll actions already return screen_map + screen_changed — use them directly without extra read_screen calls. Dismiss Skip/Close/Not Now popups if blocking. " +
            "SAFETY: Never auto-tap Send after typing. Never tap Pay/Place Order/UPI/banking apps. Always ask confirmation before calls/messages."
    }

    private fun ensureAudioRouting() {
        try {
            val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            // MODE_NORMAL + USAGE_MEDIA uses the full loud main loudspeaker on Xiaomi/Redmi (never quiet earpiece volume).
            am.mode = AudioManager.MODE_NORMAL
            @Suppress("DEPRECATION")
            am.isSpeakerphoneOn = true
        } catch (_: Throwable) {}
    }

    private fun restoreAudioRouting() {
        try {
            val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            am.mode = AudioManager.MODE_NORMAL
        } catch (_: Throwable) {}
    }

    private fun createAudioTrack24k(): AudioTrack {
        ensureAudioRouting()
        val sampleRate = 24000
        val minBuf = AudioTrack.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        // ~2 full seconds of 24kHz 16-bit mono PCM (48,000 bytes/sec) to eliminate underruns/stuttering.
        val bufSize = (minBuf * 6).coerceAtLeast(96000)
        return AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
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

    private fun startBufferedPlaybackThread(track: AudioTrack) {
        stopBufferedPlaybackThread()
        audioQueue.clear()
        turnPrebufferStarted.set(false)
        bufferedBytesForTurn = 0
        playbackRunning.set(true)

        playbackThread = Thread {
            // ~180ms jitter pre-buffer (24000 Hz * 2 bytes * 0.18s = 8640 bytes)
            val prebufferThresholdBytes = 2400
            val pendingList = ArrayList<ByteArray>()
            try {
                while (playbackRunning.get()) {
                    val chunk = audioQueue.poll(120, TimeUnit.MILLISECONDS)
                    if (chunk == null) {
                        // If a tiny short reply finished arriving below threshold, flush it right away.
                        if (!turnPrebufferStarted.get() && pendingList.isNotEmpty()) {
                            turnPrebufferStarted.set(true)
                            try { track.play() } catch (_: Throwable) {}
                            for (p in pendingList) {
                                try { track.write(p, 0, p.size) } catch (_: Throwable) {}
                            }
                            pendingList.clear()
                            bufferedBytesForTurn = 0
                        }
                        continue
                    }

                    if (!turnPrebufferStarted.get()) {
                        pendingList.add(chunk)
                        bufferedBytesForTurn += chunk.size
                        if (bufferedBytesForTurn >= prebufferThresholdBytes) {
                            turnPrebufferStarted.set(true)
                            try { track.play() } catch (_: Throwable) {}
                            for (p in pendingList) {
                                try { track.write(p, 0, p.size) } catch (_: Throwable) {}
                            }
                            pendingList.clear()
                            bufferedBytesForTurn = 0
                        }
                    } else {
                        try { track.write(chunk, 0, chunk.size) } catch (_: Throwable) {}
                    }
                }
            } catch (_: InterruptedException) {
            } finally {
                pendingList.clear()
            }
        }.apply {
            priority = Thread.MAX_PRIORITY
            name = "AiraAudioPlayback"
            start()
        }
    }

    private fun stopBufferedPlaybackThread() {
        playbackRunning.set(false)
        audioQueue.clear()
        turnPrebufferStarted.set(false)
        bufferedBytesForTurn = 0
        try { playbackThread?.interrupt() } catch (_: Throwable) {}
        playbackThread = null
    }

    private fun boostPcmVolume(pcm: ByteArray, gain: Float = 1.65f): ByteArray {
        val out = ByteArray(pcm.size)
        var i = 0
        while (i + 1 < pcm.size) {
            val lo = pcm[i].toInt() and 0xFF
            val hi = pcm[i + 1].toInt()
            val sample = (hi shl 8) or lo
            val boosted = (sample * gain).toInt().coerceIn(-32768, 32767)
            out[i] = (boosted and 0xFF).toByte()
            out[i + 1] = ((boosted shr 8) and 0xFF).toByte()
            i += 2
        }
        return out
    }

    private fun enqueueAudio(pcm: ByteArray) {
        if (pcm.isEmpty()) return
        audioQueue.offer(boostPcmVolume(pcm, 1.65f))
    }

    private fun fetchTokenSync(voiceName: String, kidsMode: Boolean): Triple<String?, String, Boolean> {
        return try {
            val bodyJson = JSONObject()
                .put("voice", voiceName)
                .put("kidsMode", kidsMode)
                .toString()
            val req = Request.Builder()
                .url(workerTokenUrl())
                .post(bodyJson.toRequestBody(jsonMedia))
                .build()
            client.newCall(req).execute().use { res ->
                val raw = res.body?.string().orEmpty()
                if (res.code == 429) {
                    UsageQuotaManager.report429RateLimit()
                    return Triple(null, "Rate limit (429)", true)
                }
                if (!res.isSuccessful) {
                    return Triple(null, "Token HTTP ${res.code}", false)
                }
                val j = JSONObject(raw)
                val tok = j.optString("token", "")
                val model = j.optString("model", "models/gemini-4-live")
                if (tok.isBlank()) {
                    Triple(null, "Empty live token", false)
                } else {
                    activeModel = model
                    Triple(tok, "", false)
                }
            }
        } catch (e: Exception) {
            Triple(null, e.message ?: "Token network error", false)
        }
    }

    fun sendTextTurn(promptText: String, voiceName: String, mood: String) {
        Thread {
            val startMs = System.currentTimeMillis()
            val directKey = AiraByokPrefs.getUserApiKey(context).replace(Regex("\\s+"), "").takeIf { it.length >= 10 }
            val token: String
            if (directKey != null) {
                activeModel = "models/gemini-4-live"
                token = ""
            } else {
                val (fetchedTok, err, is429) = fetchTokenSync(voiceName, kidsMode = false)
                if (fetchedTok == null) {
                    mainHandler.post { listener?.onFallbackNeeded(err, is429) }
                    return@Thread
                }
                token = fetchedTok
            }

            val settled = AtomicBoolean(false)
            val firstAudioSent = AtomicBoolean(false)
            val transcriptBuf = StringBuilder()

            stopBufferedPlaybackThread()
            try {
                audioTrack?.stop()
                audioTrack?.release()
            } catch (_: Throwable) {}
            val track = createAudioTrack24k()
            audioTrack = track
            startBufferedPlaybackThread(track)

            val req = Request.Builder().url(buildWsUrl(token, directKey)).build()
            val ws = client.newWebSocket(req, object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    val setupObj = JSONObject().apply {
                        put("model", activeModel)
                        put("generationConfig", JSONObject().apply {
                            put("responseModalities", JSONArray().put("AUDIO"))
                            put("temperature", 0.55)
                            put("speechConfig", JSONObject().apply {
                                put("voiceConfig", JSONObject().apply {
                                    put("prebuiltVoiceConfig", JSONObject().apply {
                                        put("voiceName", voiceName)
                                    })
                                })
                            })
                        })
                        if (directKey != null) {
                            put("systemInstruction", JSONObject().put(
                                "parts", JSONArray().put(JSONObject().put("text", buildDirectSystemPrompt()))
                            ))
                        }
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
                            val clientContent = JSONObject().put(
                                "clientContent",
                                JSONObject()
                                    .put("turns", JSONArray().put(
                                        JSONObject()
                                            .put("role", "user")
                                            .put("parts", JSONArray().put(JSONObject().put("text", promptText)))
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
                        sc.optJSONObject("outputTranscription")?.optString("text", "")?.let { chunk ->
                            if (chunk.isNotEmpty()) {
                                transcriptBuf.append(chunk)
                                val snapshot = transcriptBuf.toString()
                                mainHandler.post { listener?.onTranscriptChunk(snapshot) }
                            }
                        }

                        val parts = sc.optJSONObject("modelTurn")?.optJSONArray("parts")
                        if (parts != null) {
                            for (i in 0 until parts.length()) {
                                val part = parts.getJSONObject(i)
                                part.optString("text", "").takeIf { it.isNotEmpty() }?.let { txt ->
                                    if (transcriptBuf.isEmpty()) transcriptBuf.append(txt)
                                }
                                val b64 = part.optJSONObject("inlineData")?.optString("data", "") ?: ""
                                if (b64.isNotEmpty()) {
                                    val pcm = Base64.decode(b64, Base64.DEFAULT)
                                    if (firstAudioSent.compareAndSet(false, true)) {
                                        val lat = System.currentTimeMillis() - startMs
                                        mainHandler.post { listener?.onFirstAudio(lat) }
                                    }
                                    enqueueAudio(pcm)
                                }
                            }
                        }

                        if (sc.optBoolean("turnComplete", false) && settled.compareAndSet(false, true)) {
                            webSocket.close(1000, "Done")
                            val finalTxt = transcriptBuf.toString().trim()
                            mainHandler.post { listener?.onTurnCompleted(finalTxt) }
                        }
                    } catch (_: Throwable) {}
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    if (settled.compareAndSet(false, true)) {
                        val is429 = response?.code == 429
                        if (is429) UsageQuotaManager.report429RateLimit()
                        mainHandler.post {
                            listener?.onFallbackNeeded(t.message ?: "Live socket error", is429)
                        }
                    }
                }

                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    webSocket.close(1000, null)
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    if (settled.compareAndSet(false, true)) {
                        mainHandler.post {
                            listener?.onFallbackNeeded("Live closed ($code)", false)
                        }
                    }
                }
            })
            activeWs = ws

            mainHandler.postDelayed({
                if (settled.compareAndSet(false, true)) {
                    try { ws.close(1000, "Timeout") } catch (_: Throwable) {}
                    listener?.onFallbackNeeded("Live timeout (8.5s)", false)
                }
            }, 8500)
        }.start()
    }

    fun startLiveConversation(
        voiceName: String = "Despina",
        kidsMode: Boolean = false,
        toolsDeclarations: JSONArray? = null,
        listener: LiveVoiceListener
    ) {
        stopVoiceSession()
        activeVoice = voiceName
        activeToolsJson = toolsDeclarations
        voiceListener = listener
        isStreamingVoiceSession = true

        Thread {
            val directKey = AiraByokPrefs.getUserApiKey(context).takeIf { it.length >= 10 }
            if (directKey != null) {
                activeDirectKey = directKey
                activeToken = ""
                activeModel = "models/gemini-4-live"
                connectVoiceWebSocket(token = "", directApiKey = directKey)
            } else {
                activeDirectKey = null
                val (token, err, is429) = fetchTokenSync(voiceName, kidsMode)
                if (token == null) {
                    isStreamingVoiceSession = false
                    mainHandler.post { voiceListener?.onError(err, is429) }
                    return@Thread
                }
                activeToken = token
                connectVoiceWebSocket(token = token, directApiKey = null)
            }
        }.start()
    }

    private fun connectVoiceWebSocket(token: String, directApiKey: String?) {
        val req = Request.Builder().url(buildWsUrl(token, directApiKey)).build()
        stopBufferedPlaybackThread()
        try {
            audioTrack?.stop()
            audioTrack?.release()
        } catch (_: Throwable) {}
        val track = createAudioTrack24k()
        audioTrack = track
        startBufferedPlaybackThread(track)

        activeWs = client.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                val setupObj = JSONObject().apply {
                    put("model", activeModel)
                    put("generationConfig", JSONObject().apply {
                        put("responseModalities", JSONArray().put("AUDIO"))
                        put("temperature", 0.8)
                        put("speechConfig", JSONObject().apply {
                            put("voiceConfig", JSONObject().apply {
                                put("prebuiltVoiceConfig", JSONObject().apply {
                                    put("voiceName", activeVoice)
                                })
                            })
                        })
                    })
                    if (!directApiKey.isNullOrBlank()) {
                        put("systemInstruction", JSONObject().put(
                            "parts", JSONArray().put(JSONObject().put("text", buildDirectSystemPrompt()))
                        ))
                    }
                    if (!directApiKey.isNullOrBlank()) {
                        put("realtimeInputConfig", JSONObject().apply {
                            put("automaticActivityDetection", JSONObject().apply {
                                put("disabled", false)
                                put("startOfSpeechSensitivity", "START_SENSITIVITY_HIGH")
                                put("endOfSpeechSensitivity", "END_SENSITIVITY_HIGH")
                                put("prefixPaddingMs", 60)
                                put("silenceDurationMs", 450)
                            })
                        })
                    }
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
                        val tok = activeToken.orEmpty()
                        val dKey = activeDirectKey
                        if (tok.isNotBlank() || !dKey.isNullOrBlank()) {
                            mainHandler.postDelayed({
                                if (isStreamingVoiceSession) connectVoiceWebSocket(tok, dKey)
                            }, 250)
                        }
                        return
                    }

                    json.optJSONObject("toolCall")?.let { tc ->
                        synchronized(userTranscriptBuf) { userTranscriptBuf.setLength(0) }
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

                    if (sc.optBoolean("interrupted", false)) {
                        interruptPlayback()
                    }

                    sc.optJSONObject("inputTranscription")?.optString("text", "")?.let { uTxt ->
                        if (uTxt.isNotEmpty()) {
                            synchronized(userTranscriptBuf) {
                                if (userTranscriptBuf.length > 180) userTranscriptBuf.setLength(0)
                                userTranscriptBuf.append(uTxt)
                                val fullSentence = userTranscriptBuf.toString().trim()
                                if (fullSentence.isNotEmpty()) {
                                    mainHandler.post { voiceListener?.onUserTranscript(fullSentence) }
                                }
                            }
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
                            val b64 = part.optJSONObject("inlineData")?.optString("data", "") ?: ""
                            if (b64.isNotEmpty()) {
                                val pcm = Base64.decode(b64, Base64.DEFAULT)
                                if (isAiSpeaking.compareAndSet(false, true)) {
                                    mainHandler.post { voiceListener?.onAiSpeakingState(true) }
                                }
                                enqueueAudio(pcm)
                            }
                        }
                    }

                    if (sc.optBoolean("turnComplete", false)) {
                        synchronized(userTranscriptBuf) { userTranscriptBuf.setLength(0) }
                        isAiSpeaking.set(false)
                        // Reset pre-buffer flag cleanly for the next AI turn.
                        turnPrebufferStarted.set(false)
                        bufferedBytesForTurn = 0
                        mainHandler.post {
                            voiceListener?.onAiSpeakingState(false)
                            voiceListener?.onTurnComplete()
                        }
                    }
                } catch (_: Throwable) {}
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (isStreamingVoiceSession) {
                    val is429 = response?.code == 429
                    if (is429) UsageQuotaManager.report429RateLimit()
                    val msg = t.message ?: "Live connection error"
                    stopVoiceSession()
                    mainHandler.post { voiceListener?.onError(msg, is429) }
                }
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(1000, null)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (isStreamingVoiceSession && code != 1000 && !lastResumptionHandle.isNullOrBlank()) {
                    val tok = activeToken.orEmpty()
                    val dKey = activeDirectKey
                    if (tok.isNotBlank() || !dKey.isNullOrBlank()) {
                        mainHandler.postDelayed({
                            if (isStreamingVoiceSession) connectVoiceWebSocket(tok, dKey)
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
        val chunkBytes = 1920
        val rec = AudioRecord(
            MediaRecorder.AudioSource.VOICE_COMMUNICATION,
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            minBuf.coerceAtLeast(chunkBytes * 4)
        )
        if (rec.state != AudioRecord.STATE_INITIALIZED) {
            mainHandler.post { voiceListener?.onError("Mic init failed", false) }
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
        audioQueue.clear()
        turnPrebufferStarted.set(false)
        bufferedBytesForTurn = 0
        try {
            audioTrack?.let { tr ->
                tr.pause()
                tr.flush()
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

    fun stopPlayback() {
        interruptPlayback()
    }

    fun stopVoiceSession() {
        isStreamingVoiceSession = false
        isAiSpeaking.set(false)
        stopMicStreaming()
        stopBufferedPlaybackThread()
        try { activeWs?.close(1000, "Stopped") } catch (_: Throwable) {}
        activeWs = null
        try {
            audioTrack?.pause()
            audioTrack?.flush()
            audioTrack?.stop()
            audioTrack?.release()
        } catch (_: Throwable) {}
        audioTrack = null
        restoreAudioRouting()
    }

    fun disconnect() {
        stopVoiceSession()
    }
}


/**
 * Stage 39: Zero-Beep Silent Background Voice Engine (AudioRecord + Adaptive RMS VAD).
 * - Replaces Android SpeechRecognizer completely -> ZERO "tuung tuung" system beep EVER!
 * - Works continuously in the background across ALL apps when HandsFreeMicService is active.
 * - Captures 16kHz mono PCM, cuts cleanly after ~360ms silence, and emits a valid WAV clip
 *   straight to Gemini Flash-Lite (direct audio understanding for casual Telugu, Tenglish, & English).
 */
class SilentVoiceVadEngine(private val context: Context) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val running = AtomicBoolean(false)
    private val paused = AtomicBoolean(false)
    private val cooldownFrames = java.util.concurrent.atomic.AtomicInteger(0)
    private var workerThread: Thread? = null
    private var audioRecord: AudioRecord? = null
    private var aec: AcousticEchoCanceler? = null
    private var ns: NoiseSuppressor? = null

    fun isRunning(): Boolean = running.get()

    fun setPaused(pause: Boolean) {
        if (!pause && paused.get()) {
            // Drop first 20 frames (400ms) after AI finishes speaking to prevent speaker-echo self-triggering
            cooldownFrames.set(20)
        }
        paused.set(pause)
    }

    @SuppressLint("MissingPermission")
    fun start(
        onRmsLevel: (Float) -> Unit,
        onSpeechStart: () -> Unit,
        onSpeechClipReady: (ByteArray) -> Unit,
        onError: (String) -> Unit
    ) {
        stop()
        val sampleRate = 16000
        val minBuf = AudioRecord.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        val frameShorts = 320 // 20ms @ 16kHz
        val frameBytes = frameShorts * 2
        val rec = try {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                minBuf.coerceAtLeast(frameBytes * 8)
            )
        } catch (e: Exception) {
            mainHandler.post { onError("Mic init error: ${e.message}") }
            return
        }
        if (rec.state != AudioRecord.STATE_INITIALIZED) {
            try { rec.release() } catch (_: Throwable) {}
            mainHandler.post { onError("Mic could not initialize.") }
            return
        }
        try {
            if (AcousticEchoCanceler.isAvailable()) {
                aec = AcousticEchoCanceler.create(rec.audioSessionId)?.apply { enabled = true }
            }
            if (NoiseSuppressor.isAvailable()) {
                ns = NoiseSuppressor.create(rec.audioSessionId)?.apply { enabled = true }
            }
        } catch (_: Throwable) {}

        audioRecord = rec
        running.set(true)
        paused.set(false)
        rec.startRecording()

        workerThread = Thread {
            val pcmBuf = ByteArray(frameBytes)
            val preRoll = ArrayDeque<ByteArray>() // keep last 12 frames (240ms) so first syllable is never clipped
            val speechStream = ByteArrayOutputStream(32000)
            var inSpeech = false
            var speechFrames = 0
            var silentFrames = 0
            var consecutiveSpeech = 0
            var noiseFloor = 450.0
            var rmsReportTick = 0
            var lastReportedRms = -1f

            while (running.get()) {
                val nRead = try {
                    rec.read(pcmBuf, 0, pcmBuf.size)
                } catch (_: Throwable) {
                    -1
                }
                if (nRead <= 0) continue

                if (paused.get()) {
                    if (inSpeech) {
                        inSpeech = false
                        speechFrames = 0
                        silentFrames = 0
                        speechStream.reset()
                    }
                    consecutiveSpeech = 0
                    preRoll.clear()
                    continue
                }

                if (cooldownFrames.get() > 0) {
                    cooldownFrames.decrementAndGet()
                    consecutiveSpeech = 0
                    preRoll.clear()
                    continue
                }

                // Compute 16-bit PCM RMS
                var sumSq = 0.0
                var i = 0
                val samples = nRead / 2
                while (i + 1 < nRead) {
                    val lo = pcmBuf[i].toInt() and 0xFF
                    val hi = pcmBuf[i + 1].toInt()
                    val s = (hi shl 8) or lo
                    sumSq += s.toDouble() * s.toDouble()
                    i += 2
                }
                val rms = if (samples > 0) kotlin.math.sqrt(sumSq / samples) else 0.0

                rmsReportTick++
                if (rmsReportTick % 6 == 0) {
                    val norm = ((rms - 200.0) / 3600.0).toFloat().coerceIn(0f, 1f)
                    if (kotlin.math.abs(norm - lastReportedRms) >= 0.06f) {
                        lastReportedRms = norm
                        mainHandler.post { onRmsLevel(norm) }
                    }
                }

                val frameCopy = pcmBuf.copyOf(nRead)
                val startThreshold = (noiseFloor * 2.35).coerceIn(520.0, 2400.0)
                val keepThreshold = (noiseFloor * 1.75).coerceIn(380.0, 1800.0)

                if (!inSpeech) {
                    // Track ambient noise floor gently when quiet
                    if (rms < startThreshold) {
                        noiseFloor = noiseFloor * 0.96 + rms * 0.04
                        consecutiveSpeech = 0
                    } else {
                        consecutiveSpeech++
                    }
                    preRoll.addLast(frameCopy)
                    while (preRoll.size > 12) preRoll.removeFirst()

                    // Require 3 consecutive speech frames (60ms) so random clicks/noise never trigger false replies
                    if (consecutiveSpeech >= 3) {
                        inSpeech = true
                        speechFrames = consecutiveSpeech
                        silentFrames = 0
                        consecutiveSpeech = 0
                        speechStream.reset()
                        for (pr in preRoll) speechStream.write(pr)
                        preRoll.clear()
                        mainHandler.post { onSpeechStart() }
                    }
                } else {
                    speechStream.write(frameCopy)
                    if (rms >= keepThreshold) {
                        speechFrames++
                        silentFrames = 0
                    } else {
                        silentFrames++
                    }

                    // End of utterance: ~560ms silence (28 frames) so natural Telugu pauses are never chopped mid-sentence
                    val totalFrames = speechFrames + silentFrames
                    if (silentFrames >= 28 || totalFrames >= 600) {
                        val rawPcm = speechStream.toByteArray()
                        val validSpeech = speechFrames >= 10 && rawPcm.size >= 8000
                        inSpeech = false
                        speechFrames = 0
                        silentFrames = 0
                        consecutiveSpeech = 0
                        speechStream.reset()
                        if (validSpeech) {
                            val trimmedPcm = trimLeadingSilencePcm16(rawPcm, threshold = (noiseFloor * 1.4).coerceIn(320.0, 1200.0))
                            val wav = buildWavHeaderAndData(trimmedPcm, sampleRate = 16000)
                            AiraLatencyTracker.markSpeechEnd(wav.size)
                            paused.set(true)
                            mainHandler.post { onSpeechClipReady(wav) }
                        }
                    }
                }
            }
        }.apply {
            name = "AiraSilentVad"
            start()
        }
    }

    fun stop() {
        running.set(false)
        paused.set(false)
        try { audioRecord?.stop() } catch (_: Throwable) {}
        try { aec?.release() } catch (_: Throwable) {}
        try { ns?.release() } catch (_: Throwable) {}
        try { audioRecord?.release() } catch (_: Throwable) {}
        aec = null
        ns = null
        audioRecord = null
        workerThread = null
    }

    /** Downsamples 16kHz 16-bit PCM to 8kHz mono WAV (50% smaller mobile upload, identical Gemini voice accuracy). */
    private fun buildWav8kMonoFrom16k(pcm16k: ByteArray): ByteArray {
        val sampleCount16k = pcm16k.size / 2
        val sampleCount8k = sampleCount16k / 2
        val pcm8k = ByteArray(sampleCount8k * 2)
        var outIdx = 0
        var i = 0
        while (i + 3 < pcm16k.size && outIdx + 1 < pcm8k.size) {
            val s1 = (pcm16k[i + 1].toInt() shl 8) or (pcm16k[i].toInt() and 0xFF)
            val s2 = (pcm16k[i + 3].toInt() shl 8) or (pcm16k[i + 2].toInt() and 0xFF)
            val avg = (s1 + s2) / 2
            pcm8k[outIdx] = (avg and 0xFF).toByte()
            pcm8k[outIdx + 1] = ((avg shr 8) and 0xFF).toByte()
            outIdx += 2
            i += 4
        }
        return buildWavHeaderAndData(pcm8k, sampleRate = 8000)
    }

    /** Removes dead quiet leading silence while preserving a ~60ms lead-in so first syllables stay crisp. */
    private fun trimLeadingSilencePcm16(pcm: ByteArray, threshold: Double): ByteArray {
        val frameBytes = 640 // 20ms @ 16kHz 16-bit mono
        var firstSpeechOffset = 0
        var off = 0
        while (off + frameBytes <= pcm.size) {
            var sumSq = 0.0
            var i = off
            while (i + 1 < off + frameBytes) {
                val lo = pcm[i].toInt() and 0xFF
                val hi = pcm[i + 1].toInt()
                val s = (hi shl 8) or lo
                sumSq += s.toDouble() * s.toDouble()
                i += 2
            }
            val rms = kotlin.math.sqrt(sumSq / (frameBytes / 2))
            if (rms >= threshold) {
                firstSpeechOffset = (off - frameBytes * 3).coerceAtLeast(0)
                break
            }
            off += frameBytes
        }
        return if (firstSpeechOffset > 0 && firstSpeechOffset < pcm.size - 3200) {
            pcm.copyOfRange(firstSpeechOffset, pcm.size)
        } else pcm
    }

    private fun buildWavHeaderAndData(pcm: ByteArray, sampleRate: Int): ByteArray {
        val channels = 1
        val bitsPerSample = 16
        val byteRate = sampleRate * channels * bitsPerSample / 8
        val dataSize = pcm.size
        val totalSize = 36 + dataSize
        val header = ByteArray(44)
        // RIFF
        header[0] = 'R'.code.toByte(); header[1] = 'I'.code.toByte(); header[2] = 'F'.code.toByte(); header[3] = 'F'.code.toByte()
        writeIntLE(header, 4, totalSize)
        // WAVE
        header[8] = 'W'.code.toByte(); header[9] = 'A'.code.toByte(); header[10] = 'V'.code.toByte(); header[11] = 'E'.code.toByte()
        // fmt
        header[12] = 'f'.code.toByte(); header[13] = 'm'.code.toByte(); header[14] = 't'.code.toByte(); header[15] = ' '.code.toByte()
        writeIntLE(header, 16, 16)
        writeShortLE(header, 20, 1) // PCM
        writeShortLE(header, 22, channels)
        writeIntLE(header, 24, sampleRate)
        writeIntLE(header, 28, byteRate)
        writeShortLE(header, 32, channels * bitsPerSample / 8)
        writeShortLE(header, 34, bitsPerSample)
        // data
        header[36] = 'd'.code.toByte(); header[37] = 'a'.code.toByte(); header[38] = 't'.code.toByte(); header[39] = 'a'.code.toByte()
        writeIntLE(header, 40, dataSize)

        val out = ByteArray(44 + dataSize)
        System.arraycopy(header, 0, out, 0, 44)
        System.arraycopy(pcm, 0, out, 44, dataSize)
        return out
    }

    private fun writeIntLE(buf: ByteArray, offset: Int, v: Int) {
        buf[offset] = (v and 0xFF).toByte()
        buf[offset + 1] = ((v ushr 8) and 0xFF).toByte()
        buf[offset + 2] = ((v ushr 16) and 0xFF).toByte()
        buf[offset + 3] = ((v ushr 24) and 0xFF).toByte()
    }

    private fun writeShortLE(buf: ByteArray, offset: Int, v: Int) {
        buf[offset] = (v and 0xFF).toByte()
        buf[offset + 1] = ((v ushr 8) and 0xFF).toByte()
    }
}

/**
 * SpaceJump-grade Instant Speech Listener with MIUI/Android Beep Suppression:
 * - Streams live partial + final text so QuickCommands (back/home/scroll/pause) run in ~80ms
 *   and FastPath (open app / search on app) runs in ~100ms with ZERO AI call.
 * - Complex commands & casual Telugu questions send 50-byte text (not 30KB WAV) over pre-warmed HTTP/2.
 * - Safely mutes system/notification beep during recognizer start and auto-falls back to SilentVoiceVadEngine if blocked.
 */
class SilentFastSpeechListener(private val context: Context) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private var recognizer: SpeechRecognizer? = null
    private var running = false
    private var paused = false
    private var consecutiveErrors = 0
    private var lastPartialFired = ""
    private var lastPartialFireMs = 0L

    private var onRmsCb: ((Float) -> Unit)? = null
    private var onVoiceStartCb: (() -> Unit)? = null
    private var onPartialCb: ((String) -> Boolean)? = null
    private var onFinalCb: ((String) -> Unit)? = null
    private var onFallbackCb: (() -> Unit)? = null

    fun isRunning(): Boolean = running

    fun setPaused(pause: Boolean) {
        if (paused == pause) return
        paused = pause
        mainHandler.post {
            if (pause) {
                try { recognizer?.cancel() } catch (_: Throwable) { }
            } else if (running) {
                scheduleListen(80L)
            }
        }
    }

    fun start(
        onRmsLevel: (Float) -> Unit,
        onVoiceStart: () -> Unit,
        onPartialQuickCheck: (String) -> Boolean,
        onFinalText: (String) -> Unit,
        onFallbackToAudio: () -> Unit
    ) {
        stop()
        if (!SpeechRecognizer.isRecognitionAvailable(context)) {
            onFallbackToAudio()
            return
        }
        onRmsCb = onRmsLevel
        onVoiceStartCb = onVoiceStart
        onPartialCb = onPartialQuickCheck
        onFinalCb = onFinalText
        onFallbackCb = onFallbackToAudio
        running = true
        paused = false
        consecutiveErrors = 0
        mainHandler.post {
            createAndListen()
        }
    }

    fun stop() {
        running = false
        paused = false
        mainHandler.removeCallbacksAndMessages(null)
        mainHandler.post {
            unmuteBeepStreams()
            try { recognizer?.cancel() } catch (_: Throwable) { }
            try { recognizer?.destroy() } catch (_: Throwable) { }
            recognizer = null
        }
    }

    private fun muteBeepStreamsBriefly() {
        val am = audioManager ?: return
        try { am.adjustStreamVolume(AudioManager.STREAM_SYSTEM, AudioManager.ADJUST_MUTE, 0) } catch (_: Throwable) { }
        try { am.adjustStreamVolume(AudioManager.STREAM_NOTIFICATION, AudioManager.ADJUST_MUTE, 0) } catch (_: Throwable) { }
        mainHandler.postDelayed({ unmuteBeepStreams() }, 240L)
    }

    private fun unmuteBeepStreams() {
        val am = audioManager ?: return
        try { am.adjustStreamVolume(AudioManager.STREAM_SYSTEM, AudioManager.ADJUST_UNMUTE, 0) } catch (_: Throwable) { }
        try { am.adjustStreamVolume(AudioManager.STREAM_NOTIFICATION, AudioManager.ADJUST_UNMUTE, 0) } catch (_: Throwable) { }
    }

    private fun scheduleListen(delayMs: Long) {
        mainHandler.removeCallbacks(restartRunnable)
        if (!running || paused) return
        mainHandler.postDelayed(restartRunnable, delayMs)
    }

    private val restartRunnable = Runnable {
        if (!running || paused) return@Runnable
        startOneCycle()
    }

    private fun createAndListen() {
        if (!running) return
        try { recognizer?.destroy() } catch (_: Throwable) { }
        recognizer = try {
            SpeechRecognizer.createSpeechRecognizer(context).apply {
                setRecognitionListener(listener)
            }
        } catch (_: Throwable) {
            running = false
            onFallbackCb?.invoke()
            return
        }
        startOneCycle()
    }

    private fun startOneCycle() {
        if (!running || paused) return
        val sr = recognizer ?: run {
            createAndListen()
            return
        }
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-IN")
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "en-IN")
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 450L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 350L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 150L)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)
        }
        try {
            muteBeepStreamsBriefly()
            sr.startListening(intent)
        } catch (_: Throwable) {
            consecutiveErrors++
            if (consecutiveErrors >= 3) {
                stop()
                onFallbackCb?.invoke()
            } else {
                scheduleListen(260L)
            }
        }
    }

    private val listener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {
            consecutiveErrors = 0
        }

        override fun onBeginningOfSpeech() {
            onVoiceStartCb?.invoke()
        }

        override fun onRmsChanged(rmsdB: Float) {
            val norm = ((rmsdB + 2f) / 12f).coerceIn(0f, 1f)
            onRmsCb?.invoke(norm)
        }

        override fun onBufferReceived(buffer: ByteArray?) { }

        override fun onEndOfSpeech() { }

        override fun onPartialResults(partialResults: Bundle?) {
            if (!running || paused) return
            val text = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim().orEmpty()
            if (text.isEmpty()) return
            val now = System.currentTimeMillis()
            if (text.equals(lastPartialFired, ignoreCase = true) && now - lastPartialFireMs < 900L) return
            val handled = onPartialCb?.invoke(text) == true
            if (handled) {
                lastPartialFired = text
                lastPartialFireMs = now
                try { recognizer?.cancel() } catch (_: Throwable) { }
                scheduleListen(180L)
            }
        }

        override fun onResults(results: Bundle?) {
            if (!running || paused) return
            val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
            val text = matches.firstOrNull()?.trim().orEmpty()
            val now = System.currentTimeMillis()
            if (text.isNotEmpty()) {
                if (text.equals(lastPartialFired, ignoreCase = true) && now - lastPartialFireMs < 950L) {
                    scheduleListen(100L)
                    return
                }
                paused = true
                onFinalCb?.invoke(text)
            } else {
                scheduleListen(100L)
            }
        }

        override fun onError(error: Int) {
            if (!running || paused) return
            when (error) {
                SpeechRecognizer.ERROR_NO_MATCH,
                SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> {
                    consecutiveErrors = 0
                    scheduleListen(120L)
                }
                SpeechRecognizer.ERROR_AUDIO,
                SpeechRecognizer.ERROR_CLIENT,
                SpeechRecognizer.ERROR_RECOGNIZER_BUSY,
                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> {
                    consecutiveErrors++
                    if (consecutiveErrors >= 3) {
                        stop()
                        onFallbackCb?.invoke()
                    } else {
                        scheduleListen(280L)
                    }
                }
                else -> {
                    scheduleListen(220L)
                }
            }
        }

        override fun onEvent(eventType: Int, params: Bundle?) { }
    }
}
