package com.solitare.game

import android.app.Application
import android.util.Log
import com.solitare.game.vision.OpenCvInitializer

class SolitaireApp : Application() {
    override fun onCreate() {
        super.onCreate()
        val ok = OpenCvInitializer.ensureLoaded()
        Log.i(TAG, "OpenCV loaded=$ok")
    }

    companion object {
        private const val TAG = "SolitaireApp"
    }
}
