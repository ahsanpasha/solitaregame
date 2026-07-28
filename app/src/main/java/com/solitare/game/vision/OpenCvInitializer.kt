package com.solitare.game.vision

import android.util.Log
import org.opencv.android.OpenCVLoader

object OpenCvInitializer {
    @Volatile
    private var loaded = false

    fun ensureLoaded(): Boolean {
        if (loaded) return true
        synchronized(this) {
            if (loaded) return true
            loaded = try {
                OpenCVLoader.initLocal().also {
                    Log.i(TAG, if (it) "initLocal OK" else "initLocal FAILED")
                }
            } catch (t: Throwable) {
                Log.e(TAG, "OpenCV init error", t)
                false
            }
            return loaded
        }
    }

    fun isLoaded(): Boolean = loaded

    private const val TAG = "OpenCvInitializer"
}
