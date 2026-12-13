package com.teluguvoice.app

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.core.app.NotificationCompat
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

class WakeWordService : Service() {

    companion object {
        const val CHANNEL_ID = "aira_wake_word_channel"
        const val NOTIF_ID = 4102
        const val ACTION_START = "com.teluguvoice.app.WAKE_START"
        const val ACTION_STOP = "com.teluguvoice.app.WAKE_STOP"
        const val ACTION_PAUSE = "com.teluguvoice.app.WAKE_PAUSE"
        const val ACTION_RESUME = "com.teluguvoice.app.WAKE_RESUME"
        const val ACTION_WAKE_WORD_DETECTED = "com.teluguvoice.app.WAKE_WORD_DETECTED"
        const val ACTION_WAKE_SERVICE_STOPPED = "com.teluguvoice.app.WAKE_SERVICE_STOPPED"

        fun start(context: Context) {
            val i = Intent(context, WakeWordService::class.java).apply { action = ACTION_START }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(i)
            } else {
                context.startService(i)
            }
        }

        fun stop(context: Context) {
            val i = Intent(context, WakeWordService::class.java).apply { action = ACTION_STOP }
            context.startService(i)
        }

        fun pauseForLive(context: Context) {
            val i = Intent(context, WakeWordService::class.java).apply { action = ACTION_PAUSE }
            context.startService(i)
        }

        fun resumeAfterLive(context: Context) {
            val i = Intent(context, WakeWordService::class.java).apply { action = ACTION_RESUME }
            context.startService(i)
        }
    }

    private val handler = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private var vadRecord: AudioRecord? = null
    private var vadThread: Thread? = null
    private val vadRunning = AtomicBoolean(false)
    @Volatile private var isActive = false
    @Volatile private var isPausedForLive = false

    private val wakePhrases = listOf(
        "aira", "hey aira", "ok aira", "hi aira", "ira",
        "ఐరా", "హే ఐరా", "అయిరా", "ఓకే ఐరా", "హాయ్ ఐరా"
    )

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                isActive = false
                isPausedForLive = false
                stopSilentVad()
                destroyRecognizer()
                sendBroadcast(Intent(ACTION_WAKE_SERVICE_STOPPED).setPackage(packageName))
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_PAUSE -> {
                isPausedForLive = true
                stopSilentVad()
                destroyRecognizer()
                updateNotification("డెస్పినాతో మాట్లాడుతున్నారు...")
                return START_STICKY
            }
            ACTION_RESUME -> {
                if (isActive) {
                    isPausedForLive = false
                    updateNotification("\"హే ఐరా\" అని పిలవండి")
                    handler.postDelayed({ startSilentVad() }, 800L)
                }
                return START_STICKY
            }
            else -> {
                isActive = true
                isPausedForLive = false
                val notif = buildNotification("\"హే ఐరా\" అని పిలవండి")
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
                } else {
                    startForeground(NOTIF_ID, notif)
                }
                handler.postDelayed({ startSilentVad() }, 400L)
                return START_STICKY
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun startSilentVad() {
        if (!isActive || isPausedForLive) return
        stopSilentVad()
        destroyRecognizer()

        vadRunning.set(true)
        vadThread = Thread {
            try {
                val sampleRate = 16000
                val minBuf = AudioRecord.getMinBufferSize(
                    sampleRate,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT
                )
                val rec = AudioRecord(
                    MediaRecorder.AudioSource.MIC,
                    sampleRate,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    minBuf.coerceAtLeast(4096)
                )
                if (rec.state != AudioRecord.STATE_INITIALIZED) return@Thread
                vadRecord = rec
                rec.startRecording()

                val buf = ShortArray(1600)
                var loudFrames = 0
                while (vadRunning.get() && isActive && !isPausedForLive) {
                    val n = rec.read(buf, 0, buf.size)
                    if (n > 0) {
                        var sum = 0L
                        for (i in 0 until n) sum += abs(buf[i].toInt())
                        val avg = sum / n
                        if (avg > 1100) {
                            loudFrames++
                            if (loudFrames >= 2) {
                                stopSilentVad()
                                handler.post { startWakeListening() }
                                break
                            }
                        } else {
                            loudFrames = 0
                        }
                    }
                }
            } catch (_: Throwable) {}
        }.apply { start() }
    }

    private fun stopSilentVad() {
        vadRunning.set(false)
        try { vadThread?.interrupt() } catch (_: Throwable) {}
        vadThread = null
        try {
            vadRecord?.stop()
            vadRecord?.release()
        } catch (_: Throwable) {}
        vadRecord = null
    }

    private fun createRecognizer(): SpeechRecognizer {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            SpeechRecognizer.isOnDeviceRecognitionAvailable(this)
        ) {
            SpeechRecognizer.createOnDeviceSpeechRecognizer(this)
        } else {
            SpeechRecognizer.createSpeechRecognizer(this)
        }
    }

    private fun startWakeListening() {
        if (!isActive || isPausedForLive) return
        destroyRecognizer()

        try {
            val rec = createRecognizer()
            recognizer = rec
            rec.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {}
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {}

                override fun onPartialResults(partialResults: Bundle?) {
                    val list = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    checkMatches(list)
                }

                override fun onResults(results: Bundle?) {
                    val list = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    if (!checkMatches(list) && isActive && !isPausedForLive) {
                        handler.postDelayed({ startSilentVad() }, 500L)
                    }
                }

                override fun onError(error: Int) {
                    if (isActive && !isPausedForLive) {
                        handler.postDelayed({ startSilentVad() }, 800L)
                    }
                }

                override fun onEvent(eventType: Int, params: Bundle?) {}
            })

            val recIntent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, "te-IN")
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            }
            rec.startListening(recIntent)
        } catch (_: Throwable) {
            if (isActive && !isPausedForLive) {
                handler.postDelayed({ startSilentVad() }, 1500L)
            }
        }
    }

    private fun checkMatches(matches: ArrayList<String>?): Boolean {
        if (matches == null || isPausedForLive || !isActive) return false
        val hit = matches.any { raw ->
            val lower = raw.trim().lowercase(Locale.ROOT)
            wakePhrases.any { w -> lower.contains(w) }
        }
        if (hit) {
            isPausedForLive = true
            stopSilentVad()
            destroyRecognizer()
            updateNotification("ఐరా మేల్కొంది — డెస్పినా వస్తోంది...")
            sendBroadcast(Intent(ACTION_WAKE_WORD_DETECTED).setPackage(packageName))
            val launchIntent = Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                putExtra("from_wake_word", true)
            }
            try { startActivity(launchIntent) } catch (_: Throwable) {}
            return true
        }
        return false
    }

    private fun destroyRecognizer() {
        try { recognizer?.stopListening() } catch (_: Throwable) {}
        try { recognizer?.cancel() } catch (_: Throwable) {}
        try { recognizer?.destroy() } catch (_: Throwable) {}
        recognizer = null
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java)
            val ch = NotificationChannel(
                CHANNEL_ID,
                "Aira Wake Word",
                NotificationManager.IMPORTANCE_LOW
            )
            nm?.createNotificationChannel(ch)
        }
    }

    private fun updateNotification(subtitle: String) {
        val nm = getSystemService(NotificationManager::class.java)
        nm?.notify(NOTIF_ID, buildNotification(subtitle))
    }

    private fun buildNotification(subtitle: String): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, WakeWordService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Aira Always-Listening ON")
            .setContentText(subtitle)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setOngoing(true)
            .setContentIntent(openIntent)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "ఆపు", stopIntent)
            .build()
    }

    override fun onDestroy() {
        isActive = false
        handler.removeCallbacksAndMessages(null)
        stopSilentVad()
        destroyRecognizer()
        super.onDestroy()
    }
}
