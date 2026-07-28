package com.solitare.game.vision

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Rect
import android.util.Log
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions

/**
 * Optional ML Kit OCR fallback to locate a "Submit" button by text.
 * Runs asynchronously internally but exposes a blocking scan for bot use.
 */
class SubmitTextScanner(context: Context) {

    private val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    private val lock = Any()

    fun findSubmitButton(bitmap: Bitmap): VictoryDetector.Result? {
        return try {
            synchronized(lock) {
                var result: VictoryDetector.Result? = null
                val latch = java.util.concurrent.CountDownLatch(1)
                val image = InputImage.fromBitmap(bitmap, 0)
                recognizer.process(image)
                    .addOnSuccessListener { visionText ->
                        for (block in visionText.textBlocks) {
                            for (line in block.lines) {
                                val text = line.text.trim()
                                // Only the Cash victory CTA — never "Continue" (ads / dialogs).
                                if (text.contains("submit", ignoreCase = true)) {
                                    val box = line.boundingBox ?: continue
                                    result = VictoryDetector.Result(
                                        victoryLikely = true,
                                        submitButton = box,
                                        confidence = 0.80f,
                                        method = "ocr"
                                    )
                                    Log.d(TAG, "OCR found '$text' at $box")
                                    break
                                }
                            }
                            if (result != null) break
                        }
                        latch.countDown()
                    }
                    .addOnFailureListener {
                        Log.w(TAG, "OCR failed: ${it.message}")
                        latch.countDown()
                    }
                latch.await(2500, java.util.concurrent.TimeUnit.MILLISECONDS)
                result
            }
        } catch (t: Throwable) {
            Log.w(TAG, "OCR scan error: ${t.message}")
            null
        }
    }

    fun release() {
        recognizer.close()
    }

    companion object {
        private const val TAG = "SubmitTextScanner"
    }
}
