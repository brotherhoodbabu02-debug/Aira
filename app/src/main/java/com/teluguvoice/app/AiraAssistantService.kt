package com.teluguvoice.app

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.service.voice.VoiceInteractionService
import android.service.voice.VoiceInteractionSession
import android.service.voice.VoiceInteractionSessionService

class AiraAssistantService : VoiceInteractionService()

class AiraAssistantSessionService : VoiceInteractionSessionService() {
    override fun onNewSession(args: Bundle?): VoiceInteractionSession {
        return AiraAssistantSession(this)
    }
}

class AiraAssistantSession(private val ctx: Context) : VoiceInteractionSession(ctx) {
    override fun onShow(args: Bundle?, showFlags: Int) {
        super.onShow(args, showFlags)
        val launchIntent = Intent(ctx, MainActivity::class.java).apply {
            action = "com.teluguvoice.app.ACTION_TRIGGER_VOICE"
            putExtra("trigger_source", "assistant_button")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        try {
            startAssistantActivity(launchIntent)
        } catch (_: Exception) {
            ctx.startActivity(launchIntent)
        }
        finish()
    }
}
