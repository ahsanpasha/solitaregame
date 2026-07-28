package com.solitare.game.controller

import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.os.Build
import android.os.IBinder
import android.util.Log
import android.view.Gravity
import android.view.WindowManager

/** Latest CV snapshot for debug overlay rendering. */
object DebugOverlayHolder {
    @Volatile
    var latest: DebugOverlayData? = null

    @Volatile
    var gesture: GestureTrail? = null
}

/**
 * Full-screen transparent overlay for CV debug visualization.
 * Toggle from floating controls — does not intercept touches.
 */
class DebugOverlayService : Service() {

    private var windowManager: WindowManager? = null
    private var debugView: DebugOverlayView? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_HIDE -> hideOverlay()
            ACTION_SHOW -> showOverlay()
            ACTION_UPDATE -> refreshFromHolder()
        }
        return START_STICKY
    }

    override fun onDestroy() {
        hideOverlay()
        if (instance === this) instance = null
        super.onDestroy()
    }

    private fun refreshFromHolder() {
        val cv = DebugOverlayHolder.latest
        val gesture = DebugOverlayHolder.gesture
        val merged = when {
            cv != null -> cv.copy(gesture = gesture ?: cv.gesture)
            gesture != null -> null // need regions — still push gesture-only via view helper
            else -> null
        }
        if (merged != null) {
            debugView?.update(merged)
        } else if (gesture != null) {
            debugView?.updateGestureOnly(gesture)
        }
    }

    private fun showOverlay() {
        if (debugView != null) {
            refreshFromHolder()
            return
        }
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        val view = DebugOverlayView(this)
        debugView = view
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or Gravity.START }
        windowManager?.addView(view, params)
        isEnabled = true
        refreshFromHolder()
        Log.i(TAG, "Debug overlay shown")
    }

    private fun hideOverlay() {
        debugView?.let { v ->
            try { windowManager?.removeView(v) } catch (_: Throwable) {}
        }
        debugView = null
        isEnabled = false
        stopSelf()
        Log.i(TAG, "Debug overlay hidden")
    }

    companion object {
        private const val TAG = "DebugOverlayService"
        const val ACTION_SHOW = "com.solitare.game.debug.SHOW"
        const val ACTION_HIDE = "com.solitare.game.debug.HIDE"
        const val ACTION_UPDATE = "com.solitare.game.debug.UPDATE"

        @Volatile
        var isEnabled: Boolean = false
            private set

        @Volatile
        var instance: DebugOverlayService? = null
            private set

        fun show(context: Context) {
            context.startService(Intent(context, DebugOverlayService::class.java).setAction(ACTION_SHOW))
        }

        fun hide(context: Context) {
            context.startService(Intent(context, DebugOverlayService::class.java).setAction(ACTION_HIDE))
        }

        fun toggle(context: Context): Boolean {
            return if (isEnabled) {
                hide(context)
                false
            } else {
                show(context)
                true
            }
        }

        fun publish(context: Context, data: DebugOverlayData?) {
            DebugOverlayHolder.latest = data
            if (!isEnabled) return
            context.startService(
                Intent(context, DebugOverlayService::class.java).setAction(ACTION_UPDATE)
            )
        }

        /** Publish gesture trail (green start / yellow path / red end) for alignment debug. */
        fun publishGesture(context: Context, trail: GestureTrail?) {
            DebugOverlayHolder.gesture = trail
            if (!isEnabled) return
            context.startService(
                Intent(context, DebugOverlayService::class.java).setAction(ACTION_UPDATE)
            )
        }
    }
}
