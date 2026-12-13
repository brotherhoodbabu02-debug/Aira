package com.teluguvoice.app

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper

enum class AiraEmotion {
    HAPPY,
    FUNNY,
    THINKING,
    SAD,
    SURPRISED,
    NEUTRAL;

    companion object {
        fun fromTag(tag: String?): AiraEmotion {
            return when (tag?.trim()?.lowercase()) {
                "happy" -> HAPPY
                "funny" -> FUNNY
                "thinking" -> THINKING
                "sad" -> SAD
                "surprised" -> SURPRISED
                else -> NEUTRAL
            }
        }
    }
}

object EmotionSoundPlayer {

    private const val PREFS_NAME = "aira_prefs"
    private const val KEY_ENABLED = "emotion_sounds_enabled"
    private const val KEY_VOLUME = "emotion_sounds_volume"

    private val mainHandler = Handler(Looper.getMainLooper())
    private var activePlayer: MediaPlayer? = null
    private var lastClipReplyTurn = -10
    private var currentReplyTurn = 0

    fun isEnabled(context: Context): Boolean {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_ENABLED, true)
    }

    fun setEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_ENABLED, enabled).apply()
        if (!enabled) stop()
    }

    fun getVolume(context: Context): Float {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getFloat(KEY_VOLUME, 0.85f).coerceIn(0f, 1f)
    }

    fun setVolume(context: Context, volume: Float) {
        val v = volume.coerceIn(0f, 1f)
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putFloat(KEY_VOLUME, v).apply()
        try { activePlayer?.setVolume(v, v) } catch (_: Throwable) {}
    }

    fun playThinkingHmm(context: Context) {
        if (!isEnabled(context)) return
        playRawClip(context, listOf("hmm", "emo_hmm"), onFinished = null)
    }

    fun playEmotionThenReply(
        context: Context,
        emotion: AiraEmotion,
        isPhoneCommandOrConfirm: Boolean,
        userSharedSadThing: Boolean,
        onReadyToSpeak: () -> Unit
    ) {
        currentReplyTurn++

        if (!isEnabled(context) || isPhoneCommandOrConfirm || emotion == AiraEmotion.NEUTRAL) {
            onReadyToSpeak()
            return
        }

        // Sad sound only when user actually shared something sad
        if (emotion == AiraEmotion.SAD && !userSharedSadThing) {
            onReadyToSpeak()
            return
        }

        // Do not overuse sounds: not on every reply (require at least 1 neutral/silent turn gap)
        if (currentReplyTurn - lastClipReplyTurn < 2) {
            onReadyToSpeak()
            return
        }

        val candidates = when (emotion) {
            AiraEmotion.FUNNY -> listOf("haha", "emo_haha")
            AiraEmotion.THINKING -> listOf("hmm", "emo_hmm")
            AiraEmotion.SAD -> listOf("ayyo", "emo_ayyo")
            AiraEmotion.SURPRISED -> listOf("surprise", "emo_surprise")
            AiraEmotion.HAPPY -> listOf("mm_hm", "mmhm", "emo_mm_hm")
            AiraEmotion.NEUTRAL -> emptyList()
        }

        if (candidates.isEmpty()) {
            onReadyToSpeak()
            return
        }

        val started = playRawClip(context, candidates) {
            onReadyToSpeak()
        }
        if (started) {
            lastClipReplyTurn = currentReplyTurn
        } else {
            onReadyToSpeak()
        }
    }

    private fun resolveRawResId(context: Context, names: List<String>): Int {
        for (name in names) {
            val id = context.resources.getIdentifier(name, "raw", context.packageName)
            if (id != 0) return id
        }
        return 0
    }

    private fun playRawClip(
        context: Context,
        names: List<String>,
        onFinished: (() -> Unit)?
    ): Boolean {
        val resId = resolveRawResId(context, names)
        if (resId == 0) return false

        stop()
        return try {
            val mp = MediaPlayer.create(context, resId) ?: return false
            val vol = getVolume(context)
            mp.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(1)
                    .build()
            )
            mp.setVolume(vol, vol)
            var doneCalled = false
            fun finishOnce() {
                if (!doneCalled) {
                    doneCalled = true
                    stop()
                    onFinished?.let { mainHandler.post(it) }
                }
            }
            mp.setOnCompletionListener { finishOnce() }
            mp.setOnErrorListener { _, _, _ ->
                finishOnce()
                true
            }
            activePlayer = mp
            mp.start()
            // Safety max 3.5s cap so reply never hangs
            mainHandler.postDelayed({ finishOnce() }, 3500L)
            true
        } catch (_: Throwable) {
            false
        }
    }

    fun stop() {
        mainHandler.removeCallbacksAndMessages(null)
        try {
            activePlayer?.stop()
            activePlayer?.release()
        } catch (_: Throwable) {}
        activePlayer = null
    }
}
