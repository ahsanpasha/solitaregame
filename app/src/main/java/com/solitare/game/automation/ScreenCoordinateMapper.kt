package com.solitare.game.automation

import android.content.Context
import android.graphics.Point
import android.os.Build
import android.util.DisplayMetrics
import android.view.WindowManager

/**
 * Maps vision/frame pixel coordinates to absolute screen coordinates for
 * [android.accessibilityservice.AccessibilityService.dispatchGesture].
 *
 * MediaProjection frames are typically widthPixels×heightPixels; on some devices
 * the gesture space matches the real display size (including cutout).
 */
object ScreenCoordinateMapper {

    data class DisplaySize(val width: Int, val height: Int)

    fun displaySize(context: Context): DisplaySize {
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = wm.currentWindowMetrics.bounds
            DisplaySize(bounds.width(), bounds.height())
        } else {
            val metrics = DisplayMetrics()
            @Suppress("DEPRECATION")
            wm.defaultDisplay.getRealMetrics(metrics)
            DisplaySize(metrics.widthPixels, metrics.heightPixels)
        }
    }

    /**
     * Scale a point from capture/frame space into absolute screen pixels.
     * Identity when frame size already matches the display.
     */
    fun toScreen(
        x: Float,
        y: Float,
        frameWidth: Int,
        frameHeight: Int,
        screen: DisplaySize
    ): Point {
        val (sx, sy) = toScreenF(x, y, frameWidth, frameHeight, screen)
        return Point(sx.toInt(), sy.toInt())
    }

    /**
     * Float-precision frame → screen mapping for Accessibility gestures.
     * Preserves sub-pixel accuracy (critical for tight card hit targets).
     */
    fun toScreenF(
        x: Float,
        y: Float,
        frameWidth: Int,
        frameHeight: Int,
        screen: DisplaySize
    ): Pair<Float, Float> {
        if (frameWidth <= 0 || frameHeight <= 0) {
            return x to y
        }
        val sx = if (frameWidth == screen.width) {
            x
        } else {
            x * screen.width.toFloat() / frameWidth
        }
        val sy = if (frameHeight == screen.height) {
            y
        } else {
            y * screen.height.toFloat() / frameHeight
        }
        return sx.coerceIn(0f, (screen.width - 1).toFloat()) to
            sy.coerceIn(0f, (screen.height - 1).toFloat())
    }
}
