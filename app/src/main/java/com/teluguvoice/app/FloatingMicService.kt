package com.teluguvoice.app

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.ImageView
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import kotlin.math.abs

class FloatingMicService : Service() {

    private var windowManager: WindowManager? = null
    private var floatingView: ImageView? = null
    private var layoutParams: WindowManager.LayoutParams? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            sendBroadcast(Intent(ACTION_FLOATING_MIC_STOPPED).setPackage(packageName))
            stopSelf()
            return START_NOT_STICKY
        }

        val hasMic = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasMic) {
            stopSelf()
            return START_NOT_STICKY
        }

        ensureChannel()
        val notification = buildNotification()
        try {
            val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            } else {
                0
            }
            ServiceCompat.startForeground(this, NOTIF_ID, notification, fgsType)
        } catch (_: Exception) {
            stopSelf()
            return START_NOT_STICKY
        }

        showFloatingMicIfAllowed()
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        removeFloatingMic()
        super.onDestroy()
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java) ?: return
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                val ch = NotificationChannel(
                    CHANNEL_ID,
                    "Aira Floating Mic",
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = "WhatsApp పై చిన్న ఫ్లోటింగ్ మైక్ చూపిస్తుంది"
                    setShowBadge(false)
                }
                nm.createNotificationChannel(ch)
            }
        }
    }

    private fun buildNotification(): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            action = "com.teluguvoice.app.ACTION_TRIGGER_VOICE"
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        val openPending = PendingIntent.getActivity(
            this,
            201,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = Intent(this, FloatingMicService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPending = PendingIntent.getService(
            this,
            202,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("Aira ఫ్లోటింగ్ మైక్ ఆన్ లో ఉంది")
            .setContentText("WhatsApp లో ఉన్నప్పుడు మైక్ నొక్కి కమాండ్ చెప్పండి")
            .setOngoing(true)
            .setContentIntent(openPending)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "ఆపు", stopPending)
            .build()
    }

    private fun showFloatingMicIfAllowed() {
        if (floatingView != null) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(this)) {
            return
        }

        val wm = getSystemService(WINDOW_SERVICE) as? WindowManager ?: return
        windowManager = wm

        val density = resources.displayMetrics.density
        val sizePx = (54 * density).toInt()
        val padPx = (13 * density).toInt()

        val circleBg = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.parseColor("#7AA7C7"))
            setStroke((2 * density).toInt(), Color.WHITE)
        }

        val bubble = ImageView(this).apply {
            setImageResource(android.R.drawable.ic_btn_speak_now)
            setColorFilter(Color.WHITE)
            setPadding(padPx, padPx, padPx, padPx)
            background = circleBg
            elevation = 10f * density
            contentDescription = "Aira Mic"
        }

        val overlayType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val params = WindowManager.LayoutParams(
            sizePx,
            sizePx,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.END
            x = (16 * density).toInt()
            y = (220 * density).toInt()
        }

        var startX = 0
        var startY = 0
        var touchStartX = 0f
        var touchStartY = 0f
        var moved = false

        bubble.setOnTouchListener(object : View.OnTouchListener {
            override fun onTouch(v: View?, event: MotionEvent): Boolean {
                when (event.action) {
                    MotionEvent.ACTION_DOWN -> {
                        startX = params.x
                        startY = params.y
                        touchStartX = event.rawX
                        touchStartY = event.rawY
                        moved = false
                        return true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = (touchStartX - event.rawX).toInt()
                        val dy = (event.rawY - touchStartY).toInt()
                        if (abs(dx) > 12 || abs(dy) > 12) {
                            moved = true
                        }
                        params.x = (startX + dx).coerceAtLeast(0)
                        params.y = (startY + dy).coerceAtLeast(0)
                        try {
                            wm.updateViewLayout(bubble, params)
                        } catch (_: Exception) { }
                        return true
                    }
                    MotionEvent.ACTION_UP -> {
                        if (!moved) {
                            triggerVoiceCommand()
                        }
                        return true
                    }
                }
                return false
            }
        })

        try {
            wm.addView(bubble, params)
            floatingView = bubble
            layoutParams = params
        } catch (_: Exception) {
            floatingView = null
        }
    }

    private fun triggerVoiceCommand() {
        if (AiraSafety.isPhoneLocked(this)) {
            return
        }
        val triggerIntent = Intent(this, MainActivity::class.java).apply {
            action = "com.teluguvoice.app.ACTION_TRIGGER_VOICE"
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        try {
            startActivity(triggerIntent)
        } catch (_: Exception) { }
    }

    private fun removeFloatingMic() {
        val view = floatingView ?: return
        try {
            windowManager?.removeView(view)
        } catch (_: Exception) { }
        floatingView = null
    }

    companion object {
        private const val CHANNEL_ID = "aira_floating_mic"
        private const val NOTIF_ID = 204
        private const val ACTION_STOP = "com.teluguvoice.app.ACTION_STOP_FLOATING_MIC"
        const val ACTION_FLOATING_MIC_STOPPED = "com.teluguvoice.app.ACTION_FLOATING_MIC_STOPPED"

        fun start(context: Context) {
            val intent = Intent(context, FloatingMicService::class.java)
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            try {
                context.stopService(Intent(context, FloatingMicService::class.java))
            } catch (_: Exception) { }
        }
    }
}
