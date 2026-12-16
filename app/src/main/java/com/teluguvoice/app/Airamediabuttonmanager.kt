package com.teluguvoice.app

import android.content.Context
import android.content.Intent
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.view.KeyEvent

object AiraMediaButtonManager {
    private var mediaSession: MediaSession? = null
    private var lastTriggerMs = 0L

    fun start(context: Context, onTrigger: (() -> Unit)? = null) {
        if (mediaSession != null) return
        val appCtx = context.applicationContext
        val session = MediaSession(appCtx, "AiraMediaButtonSession")

        @Suppress("DEPRECATION")
        session.setFlags(
            MediaSession.FLAG_HANDLES_MEDIA_BUTTONS or
                MediaSession.FLAG_HANDLES_TRANSPORT_CONTROLS
        )

        val state = PlaybackState.Builder()
            .setActions(
                PlaybackState.ACTION_PLAY or
                    PlaybackState.ACTION_PAUSE or
                    PlaybackState.ACTION_PLAY_PAUSE
            )
            .setState(PlaybackState.STATE_PAUSED, 0L, 1.0f)
            .build()
        session.setPlaybackState(state)

        session.setCallback(object : MediaSession.Callback() {
            override fun onMediaButtonEvent(mediaButtonIntent: Intent): Boolean {
                val ke: KeyEvent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    mediaButtonIntent.getParcelableExtra(Intent.EXTRA_KEY_EVENT, KeyEvent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    mediaButtonIntent.getParcelableExtra(Intent.EXTRA_KEY_EVENT)
                }
                if (ke != null && ke.action == KeyEvent.ACTION_DOWN) {
                    val code = ke.keyCode
                    if (code == KeyEvent.KEYCODE_HEADSETHOOK ||
                        code == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE ||
                        code == KeyEvent.KEYCODE_MEDIA_PLAY
                    ) {
                        triggerVoice(appCtx, onTrigger)
                        return true
                    }
                }
                return super.onMediaButtonEvent(mediaButtonIntent)
            }

            override fun onPlay() {
                triggerVoice(appCtx, onTrigger)
            }
        })

        session.isActive = true
        mediaSession = session
    }

    private fun triggerVoice(appCtx: Context, onTrigger: (() -> Unit)?) {
        val now = System.currentTimeMillis()
        if (now - lastTriggerMs < 1200L) return
        lastTriggerMs = now

        if (onTrigger != null) {
            onTrigger()
        } else {
            val intent = Intent(appCtx, MainActivity::class.java).apply {
                action = "com.teluguvoice.app.ACTION_TRIGGER_VOICE"
                putExtra("trigger_source", "media_button")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
            appCtx.startActivity(intent)
        }
    }

    fun stop() {
        try {
            mediaSession?.isActive = false
            mediaSession?.release()
        } catch (_: Exception) { }
        mediaSession = null
    }
}
