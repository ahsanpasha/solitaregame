package com.solitare.game.capture

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View

/**
 * In-app board capture — only [com.solitare.game.ui.GameBoardView] (or any View).
 * No MediaProjection, no other-app screenshots.
 */
object BoardCapture {

    /**
     * Renders [view] into a high-resolution ARGB bitmap via [View.draw].
     * Must be called on the main thread when the view is laid out (width/height > 0).
     */
    fun captureBoard(view: View): Bitmap {
        val w = view.width
        val h = view.height
        require(w > 0 && h > 0) { "Board view not laid out yet (${w}x${h})" }
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        view.draw(canvas)
        return bitmap
    }
}
