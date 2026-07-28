package com.solitare.game.vision

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import android.util.Log
import com.solitare.game.game.Rank
import com.solitare.game.game.Suit
import org.opencv.android.Utils
import org.opencv.core.Core
import org.opencv.core.Mat
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc

data class RecognizedCard(
    val rank: Rank?,
    val suit: Suit?,
    val isFaceDown: Boolean,
    val confidence: Float = 0f
) {
    val isKnownFaceUp: Boolean get() = !isFaceDown && rank != null && suit != null

    fun label(): String = when {
        isKnownFaceUp -> "${rank!!.label}${suit!!.symbol}"
        isFaceDown && confidence > 0f -> "↓"
        else -> "?"
    }

    fun labelWithConf(): String = "${label()}(${(confidence * 100).toInt()}%)"

    companion object {
        fun faceDown(confidence: Float = 0.8f) =
            RecognizedCard(null, null, isFaceDown = true, confidence = confidence)

        fun faceUp(rank: Rank, suit: Suit, confidence: Float) =
            RecognizedCard(rank, suit, isFaceDown = false, confidence = confidence)

        fun unknown() = RecognizedCard(null, null, isFaceDown = true, confidence = 0f)
    }
}

interface CardRecognizer {
    fun recognize(cardBitmap: Bitmap): RecognizedCard
}

/**
 * Production card recognizer for Solitaire Cash — uses [TemplateBank] fused
 * full-card + corner matching with red/black suit filtering.
 */
class BankCardRecognizer(private val bank: TemplateBank) : CardRecognizer {

    override fun recognize(cardBitmap: Bitmap): RecognizedCard {
        if (cardBitmap.width < 8 || cardBitmap.height < 8) return RecognizedCard.unknown()
        val match = bank.matchPatch(cardBitmap)
        logLowConfidence(match)
        return match.card
    }

    /** Recognize a short peek strip (buried tableau face) via corner-weighted match. */
    fun recognizePeek(cardBitmap: Bitmap): RecognizedCard {
        if (cardBitmap.width < 8 || cardBitmap.height < 6) return RecognizedCard.unknown()
        val match = bank.matchPeekStrip(cardBitmap)
        logLowConfidence(match)
        return match.card
    }

    private fun logLowConfidence(match: TemplateBank.PatchMatch) {
        if (match.card.isKnownFaceUp && match.card.confidence < TemplateBank.FACE_HIGH_CONF) {
            Log.d(
                TAG,
                "Low face confidence ${match.card.rank}${match.card.suit?.symbol} " +
                    "score=${"%.2f".format(match.faceScore)} margin=${"%.2f".format(match.margin)}"
            )
        }
    }

    companion object {
        private const val TAG = "BankCardRecognizer"
    }
}

/**
 * In-app demo recognizer: face-down via purple back color; face-up via corner template match.
 */
class TemplateCardRecognizer : CardRecognizer {

    private val templates = mutableListOf<FaceTemplate>()
    private val cornerW = 48
    private val cornerH = 64

    init {
        OpenCvInitializer.ensureLoaded()
        buildTemplates()
    }

    override fun recognize(cardBitmap: Bitmap): RecognizedCard {
        if (cardBitmap.width < 8 || cardBitmap.height < 8) return RecognizedCard.unknown()
        if (isMostlyFelt(cardBitmap)) return RecognizedCard.unknown()
        if (isFaceDownBack(cardBitmap)) {
            return RecognizedCard.faceDown(0.9f)
        }

        val corner = extractTopLeftCorner(cardBitmap)
        val match = matchCorner(corner)
        corner.recycle()

        return if (match != null && match.score >= FACE_ACCEPT) {
            val conf = combinedConfidence(match.score, match.margin)
            RecognizedCard.faceUp(match.rank, match.suit, conf)
        } else {
            RecognizedCard.faceDown(match?.score ?: 0.2f)
        }
    }

    fun release() {
        templates.forEach { it.mat.release() }
        templates.clear()
    }

    private data class FaceTemplate(val rank: Rank, val suit: Suit, val mat: Mat)
    private data class Match(val rank: Rank, val suit: Suit, val score: Float, val margin: Float)

    private fun matchCorner(corner: Bitmap): Match? {
        if (!OpenCvInitializer.ensureLoaded() || templates.isEmpty()) return null
        val src = Mat()
        val gray = Mat()
        return try {
            Utils.bitmapToMat(corner, src)
            Imgproc.cvtColor(src, gray, Imgproc.COLOR_RGBA2GRAY)
            Imgproc.resize(gray, gray, Size(cornerW.toDouble(), cornerH.toDouble()))

            var best: FaceTemplate? = null
            var bestScore = -1.0
            var secondScore = -1.0
            for (t in templates) {
                val result = Mat()
                Imgproc.matchTemplate(gray, t.mat, result, Imgproc.TM_CCOEFF_NORMED)
                val score = Core.minMaxLoc(result).maxVal
                result.release()
                if (score > bestScore) {
                    secondScore = bestScore
                    bestScore = score
                    best = t
                } else if (score > secondScore) {
                    secondScore = score
                }
            }
            best?.let {
                val margin = if (secondScore >= 0) (bestScore - secondScore).toFloat() else bestScore.toFloat()
                Match(it.rank, it.suit, bestScore.toFloat(), margin)
            }
        } finally {
            src.release()
            gray.release()
        }
    }

    private fun extractTopLeftCorner(card: Bitmap): Bitmap {
        val w = (card.width * 0.42f).toInt().coerceIn(16, card.width)
        val h = (card.height * 0.38f).toInt().coerceIn(16, card.height)
        return Bitmap.createBitmap(card, 0, 0, w, h)
    }

    private fun isFaceDownBack(card: Bitmap): Boolean {
        var purple = 0
        var n = 0
        val step = maxOf(1, minOf(card.width, card.height) / 12)
        var y = card.height / 5
        while (y < card.height * 4 / 5) {
            var x = card.width / 5
            while (x < card.width * 4 / 5) {
                val c = card.getPixel(x, y)
                val r = Color.red(c)
                val g = Color.green(c)
                val b = Color.blue(c)
                n++
                if (b > 90 && r > 55 && b >= g && g < r + 20 && r < 160) purple++
                x += step
            }
            y += step
        }
        return n > 0 && purple.toFloat() / n >= 0.45f
    }

    private fun isMostlyFelt(card: Bitmap): Boolean {
        var green = 0
        var n = 0
        val step = maxOf(1, minOf(card.width, card.height) / 10)
        var y = 0
        while (y < card.height) {
            var x = 0
            while (x < card.width) {
                val c = card.getPixel(x, y)
                val r = Color.red(c)
                val g = Color.green(c)
                val b = Color.blue(c)
                n++
                if (g > r + 12 && g > b + 8) green++
                x += step
            }
            y += step
        }
        return n > 0 && green.toFloat() / n > 0.70f
    }

    private fun buildTemplates() {
        for (suit in Suit.entries) {
            for (rank in Rank.entries) {
                val bmp = drawCornerTemplate(rank, suit)
                val mat = Mat()
                Utils.bitmapToMat(bmp, mat)
                val gray = Mat()
                Imgproc.cvtColor(mat, gray, Imgproc.COLOR_RGBA2GRAY)
                mat.release()
                Imgproc.resize(gray, gray, Size(cornerW.toDouble(), cornerH.toDouble()))
                templates += FaceTemplate(rank, suit, gray)
                bmp.recycle()
            }
        }
        Log.i(TAG, "Built ${templates.size} corner templates")
    }

    private fun drawCornerTemplate(rank: Rank, suit: Suit): Bitmap {
        val w = 96
        val h = 128
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(Color.WHITE)
        val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (suit.isRed) Color.parseColor("#E53935") else Color.parseColor("#212121")
            typeface = Typeface.create("sans-serif-black", Typeface.BOLD)
            textAlign = Paint.Align.LEFT
        }
        ink.textSize = w * 0.42f
        val pad = w * 0.10f
        c.drawText(rank.label, pad, pad + ink.textSize, ink)
        ink.textSize = w * 0.38f
        c.drawText(suit.symbol, pad, pad + ink.textSize * 2.15f, ink)
        return bmp
    }

    companion object {
        private const val TAG = "TemplateCardRecognizer"
        const val FACE_ACCEPT = 0.55f
    }
}

private fun combinedConfidence(rawScore: Float, margin: Float): Float {
    val marginFactor = (margin / 0.15f).coerceIn(0f, 1f)
    return (rawScore * (0.65f + 0.35f * marginFactor)).coerceIn(0f, 1f)
}
