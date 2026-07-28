package com.solitare.game.controller

import android.accessibilityservice.AccessibilityService
import android.graphics.Bitmap
import android.os.Build
import android.util.Log
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import com.solitare.game.capture.FrameProvider
import com.solitare.game.capture.ScreenFrame
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine

class BotAccessibilityService : AccessibilityService(), FrameProvider {

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        Log.i(TAG, "Accessibility connected")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit
    override fun onInterrupt() = Unit

    override fun onDestroy() {
        if (instance === this) instance = null
        super.onDestroy()
    }

    override fun isReady(): Boolean = true

    override fun latestFrame(): ScreenFrame? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        return takeScreenshotBlocking()?.let { ScreenFrame(it) }
    }

    suspend fun captureScreenshot(): Bitmap? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        return suspendCancellableCoroutine { cont ->
            takeScreenshot(
                Display.DEFAULT_DISPLAY,
                mainExecutor,
                object : TakeScreenshotCallback {
                    override fun onSuccess(screenshot: ScreenshotResult) {
                        try {
                            val hw = screenshot.hardwareBuffer
                            val bmp = Bitmap.wrapHardwareBuffer(hw, screenshot.colorSpace)
                            hw.close()
                            val copy = bmp?.copy(Bitmap.Config.ARGB_8888, false)
                            bmp?.recycle()
                            if (cont.isActive) cont.resume(copy) else copy?.recycle()
                        } catch (t: Throwable) {
                            Log.w(TAG, "screenshot convert failed", t)
                            if (cont.isActive) cont.resume(null)
                        }
                    }

                    override fun onFailure(errorCode: Int) {
                        Log.w(TAG, "screenshot failure=$errorCode")
                        if (cont.isActive) cont.resume(null)
                    }
                }
            )
        }
    }

    private fun takeScreenshotBlocking(): Bitmap? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        val latch = CountDownLatch(1)
        val ref = AtomicReference<Bitmap?>()
        takeScreenshot(
            Display.DEFAULT_DISPLAY,
            mainExecutor,
            object : TakeScreenshotCallback {
                override fun onSuccess(screenshot: ScreenshotResult) {
                    try {
                        val hw = screenshot.hardwareBuffer
                        val bmp = Bitmap.wrapHardwareBuffer(hw, screenshot.colorSpace)
                        hw.close()
                        ref.set(bmp?.copy(Bitmap.Config.ARGB_8888, false))
                        bmp?.recycle()
                    } catch (t: Throwable) {
                        Log.w(TAG, "blocking screenshot failed", t)
                    } finally {
                        latch.countDown()
                    }
                }

                override fun onFailure(errorCode: Int) {
                    latch.countDown()
                }
            }
        )
        latch.await(2, TimeUnit.SECONDS)
        return ref.get()
    }

    companion object {
        private const val TAG = "BotAccessibilityService"

        @Volatile
        var instance: BotAccessibilityService? = null
            private set

        fun isEnabled(): Boolean = instance != null
    }
}
