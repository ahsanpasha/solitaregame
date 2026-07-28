package com.solitare.game.vision

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Rect
import android.util.Log
import com.solitare.game.bridge.BoardMapper
import com.solitare.game.bridge.RecognizedBoard
import com.solitare.game.game.BoardState

/**
 * In-app vision pipeline:
 * bitmap → [BoardDetector] → per-slot [CardRecognizer] → [BoardMapper] → [BoardState]
 */
class VisionPipeline(
    @Suppress("UNUSED_PARAMETER") context: Context,
    private val detector: BoardDetector = BoardDetector(BoardLayoutProfile.demo(), autoCalibrate = false),
    private val recognizer: CardRecognizer = TemplateCardRecognizer(),
    private val mapper: BoardMapper = BoardMapper()
) {

    fun recognizeBoard(bitmap: Bitmap): RecognizedBoard {
        val regions = detector.detect(bitmap)

        val foundations = regions.foundations.map { rect ->
            if (detector.isEmptySlot(bitmap, rect)) null
            else recognizeCrop(bitmap, rect)
        }

        val waste = if (detector.isEmptySlot(bitmap, regions.waste)) {
            null
        } else {
            recognizeCrop(bitmap, regions.waste)
        }

        val stockIsPresent = detector.hasCardContent(bitmap, regions.stock)

        val tableau = regions.tableau.indices.map { col ->
            val depth = detector.estimateTableauDepth(bitmap, regions, col)
            if (depth == 0) {
                emptyList()
            } else {
                List(depth) { index ->
                    val rect = detector.cardRectInColumn(regions, col, index)
                    val isTop = index == depth - 1
                    if (isTop) {
                        recognizeCrop(bitmap, rect)
                    } else {
                        // Buried: sample exposed strip — usually face-down back
                        val strip = Rect(
                            rect.left,
                            rect.top,
                            rect.right,
                            minOf(rect.top + regions.faceOffset + 4, rect.bottom)
                        )
                        val buried = recognizeCrop(bitmap, strip)
                        if (buried.isFaceDown || !buried.isKnownFaceUp) {
                            RecognizedCard.faceDown(buried.confidence.coerceAtLeast(0.6f))
                        } else {
                            buried
                        }
                    }
                }
            }
        }

        val confidences = buildList {
            foundations.forEach { c -> c?.confidence?.let(::add) }
            waste?.confidence?.let(::add)
            tableau.flatten().forEach { add(it.confidence) }
        }
        val avg = if (confidences.isEmpty()) 0f else confidences.average().toFloat()

        val board = RecognizedBoard(
            regions = regions,
            foundations = foundations,
            waste = waste,
            stockIsPresent = stockIsPresent,
            tableau = tableau,
            averageConfidence = avg
        )
        Log.d(
            TAG,
            "Recognized faceUp=${board.faceUpCount} conf=${"%.2f".format(avg)} stock=$stockIsPresent"
        )
        return board
    }

    fun readBoardState(bitmap: Bitmap, prior: BoardState? = null): BoardState {
        val recognized = recognizeBoard(bitmap)
        return mapper.mapToBoardState(recognized, prior)
    }

    fun release() {
        (recognizer as? TemplateCardRecognizer)?.release()
    }

    private fun recognizeCrop(bitmap: Bitmap, rect: Rect): RecognizedCard {
        val left = rect.left.coerceIn(0, bitmap.width - 1)
        val top = rect.top.coerceIn(0, bitmap.height - 1)
        val width = rect.width().coerceAtLeast(1).coerceAtMost(bitmap.width - left)
        val height = rect.height().coerceAtLeast(1).coerceAtMost(bitmap.height - top)
        if (width < 8 || height < 8) return RecognizedCard.unknown()
        val crop = Bitmap.createBitmap(bitmap, left, top, width, height)
        return try {
            recognizer.recognize(crop)
        } finally {
            crop.recycle()
        }
    }

    companion object {
        private const val TAG = "VisionPipeline"
    }
}
