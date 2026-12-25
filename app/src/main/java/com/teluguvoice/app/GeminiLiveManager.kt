package com.teluguvoice.app

import android.annotation.SuppressLint
import android.content.Context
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
        return "You are Aira, a warm, witty AI voice companion talking live with the user. " +
            "LANGUAGE RULE: Always speak in natural, friendly spoken English by default. Switch to Telugu ONLY when the user explicitly asks you to speak in Telugu. " +
            "STYLE: Talk like a relaxed best friend, short natural replies, use contractions, never use robotic greetings like Good afternoon or How may I assist you. " +
            "HONESTY: Never pretend to be human. Never claim an action succeeded if a tool returned failed or blocked. " +
            "PHONE ACTIONS: Use call_contact, set_alarm, toggle_torch, open_app, play_music, open_whatsapp_chat, send_whatsapp. Always ask confirmation before calls or messages. " +
            "SCREEN AGENT: Use screen_action for on-device control: read_screen (returns numbered UI map of EVERY clickable BTN/INPUT/ROW/TOGGLE + visible text on ANY app, even newly installed apps), tap_element (target='<id>' from read_screen to tap exact button reliably on ANY app), type_and_enter (1-step turbo search: taps search bar, types query, and submits Enter in ONE call), press_enter (submit search after typing), backspace (delete 1 or target='<count>' chars), delete_word (delete last word), clear_text (delete all text in input), append_text (add text without erasing), newline, select_all, copy_text, paste_text, hide_keyboard, screenshot, notifications, quick_settings, lock_screen, split_screen, long_press, double_tap (like/zoom), zoom_in, zoom_out, scroll_top, scroll_bottom, open_settings (wifi/bluetooth/brightness/sound/battery/hotspot/airplane/location), ringer_silent, ringer_vibrate, ringer_normal, take_photo (tap camera shutter), switch_camera (switch to selfie/front or back camera), open_last_photo (view the latest photo just taken in camera), media_pause, media_play, media_next, media_prev, volume_up, volume_down, mute (instant control for Spotify, YouTube Music, YouTube, etc.), tap_item (1st/2nd/3rd row or grid card), tap (search bar or button), type (preserve exact Telugu Unicode or English requested), scroll_down/up/left/right, show_numbers, hide_numbers, tap_number, back, home. " +
            "TURBO RULE: open_app, tap, tap_element, type_and_enter, and scroll ALREADY include the updated screen_map in their response — use it directly for your next tap_element without wasting an extra read_screen call! Use type_and_enter for searches in 1 step. PROBLEM SOLVER RULE: For big or complex multi-step goals (even across multiple apps), break the goal into steps and keep executing until finished. Use find_and_tap to auto-scroll long menus/settings/pages in 1 call; use wait if a page is still loading; dismiss harmless popups (Skip/Close/Not Now/Later) automatically if they block you; if screen_changed is false, NEVER repeat the same dead tap — try scrolling, tapping a different element ID, or going back to recover. Chain steps naturally for multi-step goals. SILENT ACTIONS RULE: For visible actions like open_app, scroll, tap, tap_item, type, press_enter, back, or home, NEVER narrate or repeat back what you just did (no 'Opening WhatsApp', no 'Scrolled down'). Stay silent or say at most 1 casual word like 'Done' or 'Got it'. Speak fully ONLY for read_screen results, errors/blocks, safety confirmations, or normal chat. MESSAGE SEND RULE: NEVER tap the Send button automatically after typing a message. Tap the Send button (in non-banking apps like WhatsApp, Instagram, Messages, Telegram) ONLY when the user explicitly commands 'send it', 'press send', 'tap send', or 'సెండ్ కొట్టు'. Always perform non-banking actions like Like, Comment, Share, Save, Follow on Instagram/YouTube when asked. Never tap final Pay, Place Order, Send Money, or UPI buttons — pause and tell the user it is their turn."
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
            val prebufferThresholdBytes = 3840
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
            val directKey = AiraByokPrefs.getUserApiKey(context).takeIf { it.length >= 10 }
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
                            put("temperature", 1.15)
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
                        put("temperature", 1.15)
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
                    put("realtimeInputConfig", JSONObject().apply {
                        put("automaticActivityDetection", JSONObject().apply {
                            put("disabled", false)
                            put("startOfSpeechSensitivity", "START_SENSITIVITY_HIGH")
                            put("endOfSpeechSensitivity", "END_SENSITIVITY_HIGH")
                            put("prefixPaddingMs", 80)
                            put("silenceDurationMs", 380)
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
