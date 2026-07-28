package com.solitare.game.vision

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Rect
import android.util.Log
import org.opencv.android.Utils
import org.opencv.core.Core
import org.opencv.core.Mat
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import java.io.File

/**
 * Phase 6: detect victory / submit UI on Solitaire Cash screen.
 *
 * Detection order:
 * 1. Template match against assets/ui_templates/submit.png
 * 2. Optional ML Kit OCR for "Submit" text
 * 3. Color-heuristic gold button scan (legacy fallback)
 */
class VictoryDetector(context: Context? = null) {

    data class Result(
        val victoryLikely: Boolean,
        val submitButton: Rect?,
        val confidence: Float,
        val method: String = "none"
    )

    private val appContext = context?.applicationContext
    private var submitTemplate: Mat? = null
    private var templateLoaded = false
    private val ocrScanner = appContext?.let { SubmitTextScanner(it) }

    init {
        loadSubmitTemplate()
    }

    fun detect(bitmap: Bitmap): Result {
        // Priority 1: template match (submit.png)
        templateMatch(bitmap)?.let {
            Log.d(TAG, "Submit detected via template conf=${"%.2f".format(it.confidence)}")
            return it
        }

        // Priority 2: ML Kit OCR ("Submit" only — not "Continue")
        ocrScanner?.findSubmitButton(bitmap)?.let {
            Log.d(TAG, "Submit detected via OCR conf=${"%.2f".format(it.confidence)}")
            return it
        }

        // Priority 3: color heuristic fallback
        val color = colorHeuristic(bitmap)
        if (color.victoryLikely) {
            Log.d(TAG, "Submit detected via color conf=${"%.2f".format(color.confidence)}")
        }
        return color
    }

    fun release() {
        submitTemplate?.release()
        submitTemplate = null
        ocrScanner?.release()
    }

    private fun loadSubmitTemplate() {
        if (templateLoaded) return
        templateLoaded = true
        OpenCvInitializer.ensureLoaded()
        val ctx = appContext ?: return

        // Try assets first, then filesDir
        val bmp = loadBitmapFromAssets(ctx, "$UI_ASSET_DIR/submit.png")
            ?: loadBitmapFromFiles(ctx, "submit.png")
        if (bmp == null) {
            Log.w(TAG, "No submit.png in assets/$UI_ASSET_DIR — using color/OCR fallback")
            return
        }
        val mat = Mat()
        val gray = Mat()
        Utils.bitmapToMat(bmp, mat)
        Imgproc.cvtColor(mat, gray, Imgproc.COLOR_RGBA2GRAY)
        mat.release()
        bmp.recycle()
        submitTemplate = gray
        Log.i(TAG, "Loaded submit button template ${gray.cols()}x${gray.rows()}")
    }

    private fun templateMatch(bitmap: Bitmap): Result? {
        val template = submitTemplate ?: return null
        if (template.empty()) return null

        val src = Mat()
        val gray = Mat()
        try {
            Utils.bitmapToMat(bitmap, src)
            Imgproc.cvtColor(src, gray, Imgproc.COLOR_RGBA2GRAY)

            // Search bottom 55% of screen where Submit typically appears
            val searchTop = (bitmap.height * 0.45f).toInt().coerceIn(0, gray.rows() - 1)
            val roi = gray.submat(searchTop, gray.rows(), 0, gray.cols())

            if (template.cols() > roi.cols() || template.rows() > roi.rows()) {
                roi.release()
                return null
            }

            val result = Mat()
            Imgproc.matchTemplate(roi, template, result, Imgproc.TM_CCOEFF_NORMED)
            val mm = Core.minMaxLoc(result)
            result.release()
            roi.release()

            val score = mm.maxVal.toFloat()
            if (score < TEMPLATE_ACCEPT) return null

            val matchRect = Rect(
                mm.maxLoc.x.toInt(),
                mm.maxLoc.y.toInt() + searchTop,
                (mm.maxLoc.x + template.cols()).toInt(),
                (mm.maxLoc.y + template.rows()).toInt() + searchTop
            )
            Log.d(TAG, "Submit template match score=${"%.2f".format(score)} rect=$matchRect")
            return Result(
                victoryLikely = true,
                submitButton = matchRect,
                confidence = score,
                method = "template"
            )
        } finally {
            src.release()
            gray.release()
        }
    }

    private fun colorHeuristic(bitmap: Bitmap): Result {
        val w = bitmap.width
        val h = bitmap.height
        val searchTop = (h * 0.55f).toInt()
        val searchBottom = (h * 0.92f).toInt()
        val buttonH = (h * 0.07f).toInt().coerceAtLeast(40)
        val buttonW = (w * 0.55f).toInt()

        var bestScore = 0f
        var bestRect: Rect? = null
        var y = searchTop
        while (y < searchBottom - buttonH) {
            val x = (w - buttonW) / 2
            val rect = Rect(x, y, x + buttonW, y + buttonH)
            val score = goldButtonScore(bitmap, rect)
            if (score > bestScore) {
                bestScore = score
                bestRect = rect
            }
            y += buttonH / 2
        }

        // Keep strict — gold score / coin chrome on Cash easily hits ~0.4 mid-game.
        val victory = bestScore >= 0.62f
        Log.d(TAG, "Color heuristic victory=$victory score=${"%.2f".format(bestScore)}")
        return Result(
            victoryLikely = victory,
            submitButton = if (victory) bestRect else null,
            confidence = bestScore,
            method = "color"
        )
    }

    private fun goldButtonScore(bitmap: Bitmap, rect: Rect): Float {
        var warm = 0
        var bright = 0
        var n = 0
        val stepX = maxOf(1, rect.width() / 16)
        val stepY = maxOf(1, rect.height() / 8)
        var y = rect.top.coerceIn(0, bitmap.height - 1)
        val yMax = rect.bottom.coerceAtMost(bitmap.height)
        while (y < yMax) {
            var x = rect.left.coerceIn(0, bitmap.width - 1)
            val xMax = rect.right.coerceAtMost(bitmap.width)
            while (x < xMax) {
                val c = bitmap.getPixel(x, y)
                val r = Color.red(c)
                val g = Color.green(c)
                val b = Color.blue(c)
                n++
                if (r > 180 && g > 140 && b < 120) warm++
                if (r + g + b > 480) bright++
                x += stepX
            }
            y += stepY
        }
        if (n == 0) return 0f
        return warm.toFloat() / n * 0.7f + bright.toFloat() / n * 0.3f
    }

    private fun loadBitmapFromAssets(context: Context, path: String): Bitmap? = try {
        context.assets.open(path).use { BitmapFactory.decodeStream(it) }
    } catch (_: Exception) {
        null
    }

    private fun loadBitmapFromFiles(context: Context, name: String): Bitmap? {
        val file = File(context.filesDir, "$UI_ASSET_DIR/$name")
        return if (file.isFile) BitmapFactory.decodeFile(file.absolutePath) else null
    }

    companion object {
        private const val TAG = "VictoryDetector"
        const val UI_ASSET_DIR = "ui_templates"
        const val TEMPLATE_ACCEPT = 0.80f
    }
}
