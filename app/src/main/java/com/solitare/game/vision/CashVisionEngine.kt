package com.solitare.game.vision

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Rect
import android.util.Log
import com.solitare.game.bridge.BoardMapper
import com.solitare.game.bridge.RecognizedBoard
import com.solitare.game.controller.DebugOverlayData
import com.solitare.game.controller.DebugOverlayHolder
import com.solitare.game.controller.DebugOverlayService
import com.solitare.game.game.BoardState

/**
 * Full-screen Solitaire Cash recognition: board-ready → cards → BoardState.
 */
class CashVisionEngine(
    context: Context,
    profile: BoardLayoutProfile = BoardLayoutProfile.solitaireCash()
) {
    private val detector = BoardDetector(profile, autoCalibrate = false)
    private val bank = TemplateBank(context.applicationContext)
    private val recognizer = BankCardRecognizer(bank)
    private val mapper = BoardMapper()
    private var loaded = false

    data class Snapshot(
        val ready: BoardReadyResult,
        val recognized: RecognizedBoard?,
        val boardState: BoardState?,
        val tableauDepths: IntArray,
        val confidenceDecision: ConfidenceGate.Decision? = null
    )

    val usingRealTemplates: Boolean get() = bank.usingRealAssets

    fun clearLayoutLocks() {
        detector.clearTableauLock()
    }

    fun ensureTemplates(): Boolean {
        if (!OpenCvInitializer.ensureLoaded()) return false
        if (!loaded) {
            bank.reload()
            loaded = true
        }
        return bank.isReady
    }

    fun reloadTemplates(): Int {
        loaded = true
        return bank.reload()
    }

    fun templatesReady(): Boolean = bank.isReady

    fun validateTemplates(): Boolean {
        ensureTemplates()
        return bank.validateTemplates()
    }

    fun validateTemplatesDetailed(): TemplateBank.TemplateValidation {
        ensureTemplates()
        return bank.validateTemplatesDetailed()
    }

    fun publishDebugOverlay(context: Context, recognized: RecognizedBoard?) {
        if (recognized == null) return
        DebugOverlayService.publish(
            context,
            DebugOverlayData(
                regions = recognized.regions,
                recognized = recognized,
                gesture = DebugOverlayHolder.gesture
            )
        )
    }

    fun analyze(bitmap: Bitmap, prior: BoardState? = null): Snapshot {
        ensureTemplates()
        val ready = detector.evaluateReady(bitmap)
        Log.i(TAG, "Vision: boardReady=${ready.boardReady}")
        val cal = detector.lastCalibration
        // Always run recognition when layout exists — needed for debug overlay + soft-ready play.
        val recognized = recognizeBoard(bitmap, ready.regions, cal)
        Log.i(TAG, "Vision: recognition finished")
        Log.i(TAG, "Vision: averageConfidence=${recognized.averageConfidence}")
        Log.i(TAG, "Vision: layoutFit=${recognized.layoutFitScore}")
        if (ready.boardReady) {
            logAllCards(recognized)
        }
        if (!ready.boardReady) {
            return Snapshot(ready, recognized, null, IntArray(7) { recognized.tableau[it].size })
        }
        val decision = ConfidenceGate.evaluate(recognized, bank.usingRealAssets)
        Log.i(TAG, "Vision: confidence decision=$decision")
        val state = mapper.mapToBoardState(recognized, prior)
        Log.i(TAG, "Vision: boardState=$state")
        val depths = IntArray(7) { recognized.tableau[it].size }
        return Snapshot(ready, recognized, state, depths, decision)
    }

    /** Re-run recognition with fresh frame; used when confidence is low. */
    fun retryRecognition(bitmap: Bitmap, prior: BoardState?): Snapshot = analyze(bitmap, prior)

    fun release() = bank.release()

    private fun recognizeBoard(
        bitmap: Bitmap,
        regions: BoardRegions,
        cal: AutoBoardCalibrator.Result?
    ): RecognizedBoard {
        val foundations = regions.foundations.map { rect ->
            if (detector.isEmptySlot(bitmap, rect)) null else matchCrop(bitmap, rect)
        }
        val wasteCards = detectWasteCards(bitmap, regions)
        val waste = wasteCards.lastOrNull()
        val stockPresent = detector.hasCardContent(bitmap, regions.stock)
        val stockEstimate = if (stockPresent) estimateStockCount(bitmap, regions) else 0

        val tableau = regions.tableau.indices.map { col ->
            var depth = detector.estimateTableauDepth(bitmap, regions, col)
            if (depth == 0) emptyList()
            else {
                // Trim trailing empty/unknown slots — overestimated depth puts the
                // "top" crop in felt (?(0%)) and consumes the whole deck as placeholders.
                while (depth > 1) {
                    val rect = detector.cardRectInColumn(regions, col, depth - 1)
                    if (detector.hasCardContent(bitmap, rect)) break
                    depth--
                }
                List(depth) { index ->
                    val rect = detector.cardRectInColumn(regions, col, index)
                    val isTop = index == depth - 1
                    if (isTop) matchCrop(bitmap, rect)
                    else {
                        val stripH = (regions.faceOffset + regions.cardHeight * 0.12f)
                            .toInt()
                            .coerceAtLeast(regions.faceOffset + 4)
                        val strip = Rect(
                            rect.left, rect.top, rect.right,
                            minOf(rect.top + stripH, rect.bottom)
                        )
                        val buried = matchPeekCrop(bitmap, strip)
                        if (buried.isKnownFaceUp && buried.confidence >= 0.50f) {
                            buried
                        } else {
                            RecognizedCard.faceDown(buried.confidence.coerceAtLeast(0.55f))
                        }
                    }
                }
            }
        }

        val confs = buildList {
            // Weight playable tops — buried face-downs dilute average and cause false stalls.
            foundations.forEach { card ->
                if (card != null && card.isKnownFaceUp) add(card.confidence)
            }
            wasteCards.lastOrNull()?.let { add(it.confidence) }
                ?: waste?.let { add(it.confidence) }
            tableau.forEach { col ->
                col.lastOrNull()?.let { add(it.confidence) }
            }
        }
        val layoutFit = detector.layoutFitScore(bitmap, regions)
        return RecognizedBoard(
            regions = regions,
            foundations = foundations,
            waste = waste,
            wasteCards = wasteCards,
            stockIsPresent = stockPresent,
            stockEstimateCount = stockEstimate,
            tableau = tableau,
            averageConfidence = if (confs.isEmpty()) 0f else confs.average().toFloat(),
            calibrationUsedAuto = cal?.usedAutoDetect == true,
            calibrationConfidence = cal?.confidence ?: 0f,
            layoutFitScore = layoutFit
        )
    }

    /**
     * Scan waste pile for up to 3 fanned visible cards (Solitaire Cash fans left).
     */
    private fun detectWasteCards(bitmap: Bitmap, regions: BoardRegions): List<RecognizedCard> {
        // Don't bail only on felt ratio — Cash waste can sit slightly off the profile box.
        val hasContent = detector.hasCardContent(bitmap, regions.waste)
        val cards = mutableListOf<RecognizedCard>()
        val fanStep = regions.wasteFanStep()
        // Also try one column left (common Cash fan toward foundations).
        val searchRects = buildList {
            add(regions.waste)
            val shift = (regions.cardWidth * 0.55f).toInt()
            add(
                Rect(
                    (regions.waste.left - shift).coerceAtLeast(0),
                    regions.waste.top,
                    (regions.waste.right - shift).coerceAtLeast(8),
                    regions.waste.bottom
                )
            )
        }
        for ((idx, base) in searchRects.withIndex()) {
            if (!detector.hasCardContent(bitmap, base) && idx > 0) continue
            for (i in 0 until MAX_VISIBLE_WASTE) {
                val offset = i * fanStep
                val left = (base.left - offset).coerceAtLeast(0)
                val right = (base.right - offset).coerceAtLeast(left + 8)
                val rect = Rect(left, base.top, right, base.bottom)
                if (rect.width() < 8) break
                val match = matchCrop(bitmap, rect)
                if (match.isKnownFaceUp || match.isFaceDown) {
                    if (cards.isNotEmpty() && cards.last().rank == match.rank &&
                        cards.last().suit == match.suit &&
                        cards.last().isFaceDown == match.isFaceDown
                    ) {
                        break
                    }
                    cards.add(0, match)
                } else if (i == 0 && (hasContent || match.confidence > 0.25f)) {
                    cards.add(match)
                } else {
                    break
                }
            }
            if (cards.isNotEmpty()) break
        }
        return cards.ifEmpty {
            if (hasContent) listOf(matchCrop(bitmap, regions.waste)) else emptyList()
        }
    }

    /**
     * Estimate stock pile depth via horizontal edge layers in the stock rect.
     */
    private fun estimateStockCount(bitmap: Bitmap, regions: BoardRegions): Int? {
        val r = regions.stock
        if (r.width() < 8 || r.height() < 8) return null
        var layers = 0
        var lastEdge = false
        val step = maxOf(2, r.height() / 20)
        var y = r.top + r.height() / 4
        while (y < r.bottom - step) {
            var variance = 0
            var n = 0
            var x = r.left + r.width() / 5
            while (x < r.right - r.width() / 5) {
                val c1 = bitmap.getPixel(x, y)
                val c2 = bitmap.getPixel(x, y + step)
                variance += kotlin.math.abs(
                    (c1 and 0xFF) + ((c1 shr 8) and 0xFF) + ((c1 shr 16) and 0xFF) -
                        ((c2 and 0xFF) + ((c2 shr 8) and 0xFF) + ((c2 shr 16) and 0xFF))
                )
                n++
                x += maxOf(2, r.width() / 12)
            }
            val edge = n > 0 && variance / n > 18
            if (edge && !lastEdge) layers++
            lastEdge = edge
            y += step
        }
        return when {
            layers >= 2 -> layers.coerceIn(1, 24)
            detector.hasCardContent(bitmap, r) -> null
            else -> 0
        }
    }

    private fun matchCrop(bitmap: Bitmap, rect: Rect): RecognizedCard {
        val crop = cropBitmap(bitmap, rect) ?: return RecognizedCard.unknown()
        return try {
            recognizer.recognize(crop)
        } finally {
            crop.recycle()
        }
    }

    private fun matchPeekCrop(bitmap: Bitmap, rect: Rect): RecognizedCard {
        val crop = cropBitmap(bitmap, rect) ?: return RecognizedCard.unknown()
        return try {
            recognizer.recognizePeek(crop)
        } finally {
            crop.recycle()
        }
    }

    private fun cropBitmap(bitmap: Bitmap, rect: Rect): Bitmap? {
        val left = rect.left.coerceIn(0, bitmap.width - 1)
        val top = rect.top.coerceIn(0, bitmap.height - 1)
        val w = rect.width().coerceAtLeast(1).coerceAtMost(bitmap.width - left)
        val h = rect.height().coerceAtLeast(1).coerceAtMost(bitmap.height - top)
        if (w < 8 || h < 6) return null
        return Bitmap.createBitmap(bitmap, left, top, w, h)
    }

    private fun logAllCards(recognized: RecognizedBoard) {
        Log.i(TAG, "=== Cards read ===")
        recognized.foundations.forEachIndexed { i, card ->
            Log.i(TAG, "  F${i + 1}: ${card?.labelWithConf() ?: "empty"}")
        }
        val waste = recognized.effectiveWasteCards
        if (waste.isEmpty()) {
            Log.i(TAG, "  Waste: empty")
        } else {
            waste.forEachIndexed { i, card ->
                Log.i(TAG, "  Waste[$i]: ${card.labelWithConf()}")
            }
        }
        Log.i(
            TAG,
            "  Stock: ${if (recognized.stockIsPresent) "present (~${recognized.stockEstimateCount ?: "?"})" else "empty"}"
        )
        recognized.tableau.forEachIndexed { col, cards ->
            val stack = if (cards.isEmpty()) {
                "empty"
            } else {
                cards.joinToString(" ") { it.labelWithConf() }
            }
            Log.i(TAG, "  T${col + 1}: $stack")
        }
        Log.i(TAG, "=== End cards (${recognized.faceUpCount} face-up) ===")
    }

    companion object {
        private const val TAG = "CashVisionEngine"
        private const val MAX_VISIBLE_WASTE = 3
    }
}
