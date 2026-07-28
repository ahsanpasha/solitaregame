package com.solitare.game.capture

import android.graphics.Bitmap

data class ScreenFrame(
    val bitmap: Bitmap,
    val timestampMs: Long = System.currentTimeMillis()
)

interface FrameProvider {
    fun latestFrame(): ScreenFrame?
    fun isReady(): Boolean
}
