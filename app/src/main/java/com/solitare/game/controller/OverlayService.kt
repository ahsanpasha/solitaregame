package com.solitare.game.controller

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.os.Build
import android.os.IBinder
import android.util.Log
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.ImageButton
import android.widget.TextView
import androidx.core.app.NotificationCompat
import com.solitare.game.R
import com.solitare.game.automation.AutoPlaySpeed

class OverlayService : Service() {

    private var windowManager: WindowManager? = null
    private var overlayView: View? = null
    private var statusView: TextView? = null
    private var nextMoveView: TextView? = null
    private var speedLabel: TextView? = null
    private var startStopBtn: ImageButton? = null
    private var speed: AutoPlaySpeed = AutoPlaySpeed.NORMAL
    private var params: WindowManager.LayoutParams? = null
    private var dragDx = 0
    private var dragDy = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
        startAsForeground()
        showOverlay()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP_SERVICE -> stopSelf()
        }
        return START_STICKY
    }

    override fun onDestroy() {
        BotSession.stop()
        removeOverlay()
        if (instance === this) instance = null
        super.onDestroy()
    }

    fun updateStatus(text: String) {
        statusView?.post { statusView?.text = text }
    }

    fun updateNextMove(text: String?) {
        nextMoveView?.post {
            nextMoveView?.text = if (text.isNullOrBlank()) {
                getString(R.string.bot_next_move_idle)
            } else {
                getString(R.string.bot_next_move, text)
            }
        }
    }

    /**
     * While enabled, overlay ignores touches so Accessibility gestures reach the game.
     * Stock sits top-right — the old overlay covered it and ate every DrawStock tap.
     */
    fun setGesturePassthrough(enabled: Boolean) {
        val v = overlayView ?: return
        val lp = params ?: return
        val wm = windowManager ?: return
        v.post {
            if (enabled) {
                lp.flags = lp.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
            } else {
                lp.flags = lp.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
            }
            try {
                wm.updateViewLayout(v, lp)
            } catch (t: Throwable) {
                Log.w(TAG, "passthrough update failed: ${t.message}")
            }
        }
    }

    fun setRunningUi(isRunning: Boolean) {
        startStopBtn?.post {
            startStopBtn?.setImageResource(
                if (isRunning) android.R.drawable.ic_media_pause
                else android.R.drawable.ic_media_play
            )
        }
    }

    private fun showOverlay() {
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        val view = LayoutInflater.from(this).inflate(R.layout.overlay_bot_controls, null)
        overlayView = view
        statusView = view.findViewById(R.id.overlayStatus)
        nextMoveView = view.findViewById(R.id.overlayNextMove)
        speedLabel = view.findViewById(R.id.overlaySpeedLabel)
        startStopBtn = view.findViewById(R.id.btnOverlayStartStop)
        val speedBtn = view.findViewById<ImageButton>(R.id.btnOverlaySpeed)
        val debugBtn = view.findViewById<ImageButton>(R.id.btnOverlayDebug)

        speedLabel?.text = speed.label
        startStopBtn?.setOnClickListener { toggleSession() }
        speedBtn.setOnClickListener {
            speed = when (speed) {
                AutoPlaySpeed.SLOW -> AutoPlaySpeed.NORMAL
                AutoPlaySpeed.NORMAL -> AutoPlaySpeed.FAST
                AutoPlaySpeed.FAST -> AutoPlaySpeed.TURBO
                AutoPlaySpeed.TURBO -> AutoPlaySpeed.SLOW
            }
            speedLabel?.text = speed.label
            BotSession.setSpeed(speed)
        }
        debugBtn.setOnClickListener {
            val on = DebugOverlayService.toggle(applicationContext)
            updateStatus(getString(if (on) R.string.debug_on else R.string.debug_off))
        }

        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }
        params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            // TOP|START with a large Y keeps math simple and clear of stock/foundations.
            gravity = Gravity.TOP or Gravity.START
            x = 16
            y = 1650
        }

        view.setOnTouchListener { _, event ->
            val lp = params ?: return@setOnTouchListener false
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    dragDx = (event.rawX - lp.x).toInt()
                    dragDy = (event.rawY - lp.y).toInt()
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    lp.x = (event.rawX - dragDx).toInt()
                    lp.y = (event.rawY - dragDy).toInt()
                    windowManager?.updateViewLayout(view, lp)
                    true
                }
                else -> false
            }
        }
        windowManager?.addView(view, params)
        Log.i(TAG, "Overlay shown")
    }

    private fun toggleSession() {
        if (BotSession.isRunning) {
            BotSession.stop()
            setRunningUi(false)
            updateStatus(getString(R.string.bot_stopped))
            updateNextMove(null)
        } else {
            setRunningUi(true)
            updateStatus(getString(R.string.bot_waiting_board))
            updateNextMove(null)
            BotSession.start(applicationContext, speed) { status, stillRunning ->
                updateStatus(status)
                setRunningUi(stillRunning)
                if (!stillRunning) updateNextMove(null)
            }
        }
    }

    private fun removeOverlay() {
        overlayView?.let { v ->
            try { windowManager?.removeView(v) } catch (_: Throwable) {}
        }
        overlayView = null
    }

    private fun startAsForeground() {
        val channelId = "overlay"
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(
                NotificationChannel(channelId, getString(R.string.overlay_channel_name), NotificationManager.IMPORTANCE_LOW)
            )
        }
        val notification = NotificationCompat.Builder(this, channelId)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(getString(R.string.overlay_notification))
            .setSmallIcon(R.drawable.ic_launcher)
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIF_ID, notification)
        }
    }

    companion object {
        private const val TAG = "OverlayService"
        private const val NOTIF_ID = 41
        const val ACTION_STOP_SERVICE = "com.solitare.game.overlay.STOP"

        @Volatile
        var instance: OverlayService? = null
            private set

        fun start(context: Context) {
            context.startForegroundService(Intent(context, OverlayService::class.java))
        }
    }
}
