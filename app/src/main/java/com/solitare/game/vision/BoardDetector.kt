package com.solitare.game.vision

import android.graphics.Bitmap
import android.graphics.Color
import android.util.Log
import android.graphics.Rect
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

data class BoardRegions(
    val tableau: List<Rect>,
    val foundations: List<Rect>,
    val stock: Rect,
    val waste: Rect,
    val cardWidth: Int,
    val cardHeight: Int,
    val faceOffset: Int,
    val frameWidth: Int,
    val frameHeight: Int
) {
    /** Rect of the card at [index] in tableau column (0 = top of column). */
    fun tableauCardRect(column: Int, index: Int): Rect {
        val base = tableau[column]
        val top = base.top + index * faceOffset
        return Rect(base.left, top, base.right, top + cardHeight)
    }

    /** Topmost card (or empty slot) rect for a tableau column given live depth. */
    fun tableauTopRect(column: Int, depth: Int): Rect {
        if (depth <= 0) {
            val base = tableau[column]
            return Rect(base.left, base.top, base.right, base.top + cardHeight)
        }
        return tableauCardRect(column, depth - 1)
    }

    /**
     * Top waste card rect. Cash fans waste to the left; [fanCount] is how many
     * visible cards were detected (1 = only top card at [waste]).
     */
    fun wasteTopRect(fanCount: Int = 1): Rect {
        if (fanCount <= 1) return Rect(waste)
        // Top card sits at the rightmost position (regions.waste).
        return Rect(waste)
    }

    /** Fan step used when scanning leftward waste cards. */
    fun wasteFanStep(): Int = (cardWidth * 0.30f).toInt().coerceAtLeast(8)
}

data class BoardReadyResult(
    val regions: BoardRegions,
    val boardReady: Boolean,
    val tableauColumnsVisible: Int,
    val stockVisible: Boolean,
    val foundationsPresent: Int,
    val confidence: Float,
    val columnScores: FloatArray
)

/**
 * Board detector for in-app demo and Solitaire Cash.
 * Uses fixed-ratio [BoardLayoutProfile] plus per-column pixel scan to lock tableau row Y.
 */
class BoardDetector(
    private val profile: BoardLayoutProfile = BoardLayoutProfile.solitaireCash(),
    private val autoCalibrate: Boolean = false
) {

    private val calibrator = AutoBoardCalibrator(profile)

    /** Sticky tableau-row lock so mid-stack peaks cannot yank boxes every frame. */
    @Volatile
    private var lockedTableauY: Float? = null

    fun clearTableauLock() {
        lockedTableauY = null
    }

    fun detect(bitmap: Bitmap): BoardRegions {
        if (autoCalibrate) {
            return calibrator.calibrate(bitmap).regions
        }
        return detectFixed(bitmap)
    }

    /** Last calibration metadata (for logging). */
    var lastCalibration: AutoBoardCalibrator.Result? = null
        private set

    private fun detectFixed(bitmap: Bitmap): BoardRegions = detectFixed(bitmap, profile)

    private fun detectFixed(bitmap: Bitmap, p: BoardLayoutProfile): BoardRegions {
        val w = bitmap.width
        val h = bitmap.height
        require(w > 0 && h > 0)

        val side = w * p.sideInsetFraction
        val usableW = (w - side * 2f).coerceAtLeast(1f)
        val topInset = h * p.topInsetFraction
        val usableH = (h - topInset - h * p.bottomInsetFraction).coerceAtLeast(1f)
        val gapX = usableW * p.gapXFraction
        val gapY = usableH * p.gapYFraction
        val cardW = (usableW - gapX * 8f) / 7f
        val cardH = cardW * p.cardAspect
        val faceOffset = (cardH * p.faceOffsetFractionOfCardH)
            .coerceAtMost((usableH * 0.50f) / 13f)
            .coerceAtLeast(cardH * 0.14f)
            .coerceAtMost(cardH * 0.26f)
        val topY = topInset + gapY
        val estimatedTabY = topY + cardH + cardH * p.tableauGapFractionOfCardH

        fun colRect(col: Int, y: Float): Rect {
            val x = side + gapX + col * (cardW + gapX)
            return Rect(x.toInt(), y.toInt(), (x + cardW).toInt(), (y + cardH).toInt())
        }

        val foundations = p.foundationColumns.map { colRect(it, topY) }
        val waste = colRect(p.wasteColumn, topY)
        val stock = colRect(p.stockColumn, topY)

        val columnXs = (0 until 7).map { col ->
            val x = side + gapX + col * (cardW + gapX)
            Rect(x.toInt(), 0, (x + cardW).toInt(), 1)
        }

        val foundationBottom = (topY + cardH).toInt()
        val tabY = detectTableauRowY(
            bitmap = bitmap,
            columnRects = columnXs,
            foundationBottom = foundationBottom,
            cardH = cardH,
            estimatedTabY = estimatedTabY
        )

        val tableau = (0 until 7).map { col ->
            val x = side + gapX + col * (cardW + gapX)
            Rect(x.toInt(), tabY.toInt(), (x + cardW).toInt(), (tabY + cardH).toInt())
        }

        return BoardRegions(
            tableau = tableau,
            foundations = foundations,
            stock = stock,
            waste = waste,
            cardWidth = cardW.toInt().coerceAtLeast(1),
            cardHeight = cardH.toInt().coerceAtLeast(1),
            faceOffset = faceOffset.toInt().coerceAtLeast(1),
            frameWidth = w,
            frameHeight = h
        )
    }

    /**
     * Find the shared tableau row Y by grid-searching around the profile estimate.
     * Prefers the **topmost** strong multi-column card band (true column tops), not a
     * lower mid-stack peak that can score higher on tall cascades.
     */
    fun detectTableauRowY(
        bitmap: Bitmap,
        columnRects: List<Rect>,
        foundationBottom: Int,
        cardH: Float,
        estimatedTabY: Float
    ): Float {
        if (columnRects.isEmpty()) return estimatedTabY

        val cardHInt = cardH.toInt().coerceAtLeast(12)
        val yMin = (foundationBottom + cardH * 0.35f).toInt()
        val yMax = min(
            bitmap.height - cardHInt - 4,
            max(
                (estimatedTabY + cardH * 2.4f).toInt(),
                (foundationBottom + cardH * 3.0f).toInt()
            )
        ).coerceAtLeast(yMin + 8)
        val step = max(2, (cardH * 0.035f).toInt())

        data class Candidate(val y: Int, val score: Float, val cardHits: Int)

        val strong = mutableListOf<Candidate>()
        var bestY = estimatedTabY
        var bestScore = -1f

        var y = yMin
        while (y <= yMax) {
            var colSum = 0f
            var cardHits = 0
            for (col in columnRects) {
                val s = scoreCardTopAt(bitmap, col.left, col.right, y, cardHInt)
                colSum += s
                if (s >= 0.22f) cardHits++
            }
            val gap = y - foundationBottom
            val gapFactor = when {
                gap < cardH * 0.40f -> 0.12f
                gap < cardH * 0.55f -> 0.45f
                gap > cardH * 3.2f -> 0.40f
                gap > cardH * 2.6f -> 0.70f
                else -> 1f
            }
            val hitFactor = when {
                cardHits >= 6 -> 1.25f
                cardHits >= 5 -> 1.15f
                cardHits >= 3 -> 1f
                cardHits >= 1 -> 0.65f
                else -> 0.25f
            }
            // Bias toward the profile estimate so mid-stack bands don't steal the lock.
            val dist = abs(y - estimatedTabY) / cardH
            val nearFactor = when {
                dist <= 0.35f -> 1.20f
                dist <= 0.70f -> 1.05f
                dist <= 1.20f -> 0.90f
                dist <= 1.80f -> 0.70f
                else -> 0.45f
            }
            val total = (colSum / columnRects.size) * gapFactor * hitFactor * nearFactor
            if (cardHits >= 5 && total >= 0.12f) {
                strong += Candidate(y, total, cardHits)
            }
            if (total > bestScore) {
                bestScore = total
                bestY = y.toFloat()
            }
            y += step
        }

        // Among strong multi-column hits, take the topmost band (true column tops).
        val topStrong = strong.minByOrNull { it.y }
        val selected = when {
            topStrong != null -> topStrong.y.toFloat()
            // No clear 5+ column band — trust the geometric estimate, not a weak mid-stack peak.
            else -> estimatedTabY
        }

        // Sticky lock: once we see a solid band near estimate, keep it.
        if (topStrong != null && abs(topStrong.y - estimatedTabY) < cardH * 0.8f) {
            lockedTableauY = topStrong.y.toFloat()
        }
        val finalY = lockedTableauY?.takeIf { abs(it - estimatedTabY) < cardH * 1.2f } ?: selected

        Log.i(TAG, "========== TABLEAU Y ==========")
        Log.i(TAG, "Estimated : $estimatedTabY")
        Log.i(TAG, "Selected  : $finalY")
        Log.i(TAG, "BestScore : $bestScore")
        Log.i(TAG, "StrongBands: ${strong.size}")

        return finalY
    }

    private fun scoreCardTopAt(
        bitmap: Bitmap,
        left: Int,
        right: Int,
        y: Int,
        cardH: Int
    ): Float {
        val inset = max(2, (right - left) / 8)
        val stripLeft = left + inset
        val stripRight = right - inset
        val stripH = 10

        val aboveStrip = Rect(stripLeft, max(0, y - stripH), stripRight, y)
        val belowStrip = Rect(stripLeft, y, stripRight, min(y + stripH, bitmap.height))

        val aboveFelt = feltRatio(bitmap, aboveStrip)
        val belowFelt = feltRatio(bitmap, belowStrip)

        val aboveCard = pilePresenceScore(bitmap, aboveStrip)
        val belowCard = pilePresenceScore(bitmap, belowStrip)

        val transition = (aboveFelt - belowFelt).coerceAtLeast(0f)
        return transition * belowCard
    }

    /** Score a thin horizontal strip for card face or card back (not empty slot). */
    private fun columnStripScore(bitmap: Bitmap, strip: Rect): Float {
        val felt = feltRatio(bitmap, strip)
        if (felt >= 0.80f) return 0f
        return pilePresenceScore(bitmap, strip)
    }

    fun detectWithMeta(bitmap: Bitmap): AutoBoardCalibrator.Result {
        val candidates = mutableListOf<AutoBoardCalibrator.Result>()

        // Prefer measured Cash profiles. Auto contour lock often snaps to mid-stack
        // faces (~Y=1150) and breaks stock/foundation targeting.
        for (p in BoardLayoutProfile.cashCandidates()) {
            val regions = detectFixed(bitmap, p)
            val score = layoutFitScore(bitmap, regions)
            candidates += AutoBoardCalibrator.Result(regions, score, usedAutoDetect = false)
        }

        val auto = calibrator.calibrate(bitmap)
        if (auto.usedAutoDetect) {
            // Only accept auto if it clearly beats the best profile AND tableau Y is plausible.
            val tabY = auto.regions.tableau.firstOrNull()?.top ?: Int.MAX_VALUE
            val foundBottom = auto.regions.foundations.firstOrNull()?.bottom ?: 0
            val gapOk = tabY - foundBottom in (auto.regions.cardHeight / 2)..(auto.regions.cardHeight * 3)
            val bestProfile = candidates.maxOfOrNull { it.confidence } ?: 0f
            if (gapOk && auto.confidence > bestProfile + 0.08f) {
                candidates += auto
            } else {
                Log.i(
                    TAG,
                    "Rejecting auto layout (conf=${auto.confidence} tabY=$tabY gapOk=$gapOk bestProfile=$bestProfile)"
                )
            }
        }

        val best = candidates.maxByOrNull { scoredLayout(bitmap, it.regions) }
            ?: AutoBoardCalibrator.Result(detectFixed(bitmap), 0.2f, usedAutoDetect = false)
        lastCalibration = best

        Log.i(TAG, "========== CALIBRATION ==========")
        Log.i(TAG, "Used Auto      : ${best.usedAutoDetect}")
        Log.i(TAG, "Confidence     : ${best.confidence}")
        Log.i(TAG, "Frame          : ${bitmap.width}x${bitmap.height}")

        return best
    }

    /** Prefer layouts whose tableau tops sit near ~40% of frame (Cash portrait). */
    private fun scoredLayout(bitmap: Bitmap, regions: BoardRegions): Float {
        var score = layoutFitScore(bitmap, regions)
        val tabY = regions.tableau.firstOrNull()?.top ?: return score
        val expected = bitmap.height * 0.398f // ~955 on 2400
        val err = abs(tabY - expected) / regions.cardHeight.coerceAtLeast(1).toFloat()
        score *= when {
            err <= 0.35f -> 1.15f
            err <= 0.70f -> 1.0f
            err <= 1.20f -> 0.75f
            else -> 0.45f
        }
        // Empty first column at mid-stack Y is a classic false lock.
        val col0 = columnTopFitScore(bitmap, regions.tableau[0])
        if (col0 < 0.15f && tabY > bitmap.height * 0.45f) score *= 0.55f
        return score
    }

    /** How well region boxes sit on actual card content (0–1). */
    fun layoutFitScore(bitmap: Bitmap, regions: BoardRegions): Float {
        var sum = 0f
        for (i in 0 until 7) {
            sum += columnTopFitScore(bitmap, regions.tableau[i])
        }
        sum += pilePresenceScore(bitmap, regions.stock)
        sum += max(pilePresenceScore(bitmap, regions.waste), emptySlotScore(bitmap, regions.waste))
        for (f in regions.foundations) {
            sum += max(pilePresenceScore(bitmap, f), emptySlotScore(bitmap, f))
        }

        var score = (sum / 13f).coerceIn(0f, 1f)

        // Penalise tableau row sitting on the foundation row or too far below estimate.
        val foundationBottom = regions.foundations.firstOrNull()?.bottom ?: 0
        val tableauTop = regions.tableau.firstOrNull()?.top ?: 0
        val gap = tableauTop - foundationBottom
        val minGap = regions.cardHeight * 0.35f
        val maxGap = regions.cardHeight * 3.2f
        when {
            gap < minGap -> score *= 0.25f
            gap > maxGap -> score *= 0.70f
        }
        return score
    }

    /** Does the top edge of a tableau column land on card / slot content? */
    private fun columnTopFitScore(bitmap: Bitmap, colRect: Rect): Float {
        val stripH = max(8, (colRect.height() * 0.22f).toInt())
        val strip = Rect(
            colRect.left + colRect.width() / 8,
            colRect.top,
            colRect.right - colRect.width() / 8,
            min(colRect.top + stripH, bitmap.height - 1)
        )
        return columnStripScore(bitmap, strip).coerceIn(0f, 1f)
    }

    /** Phase 1: board fully dealt / visible. Softened for real Cash devices. */
    fun evaluateReady(bitmap: Bitmap): BoardReadyResult {
        val cal = detectWithMeta(bitmap)
        val regions = cal.regions
        val scores = FloatArray(7)
        var visible = 0
        for (i in 0 until 7) {
            scores[i] = columnTopFitScore(bitmap, regions.tableau[i])
            val r = regions.tableau[i]
            Log.i(
                TAG,
                "COL[$i] rect=(${r.left},${r.top},${r.right},${r.bottom}) " +
                "score=${scores[i]}"
            )
            if (scores[i] >= COLUMN_THRESHOLD) visible++
        }
        val stockScore = pilePresenceScore(bitmap, regions.stock)
        val wasteScore = max(
            pilePresenceScore(bitmap, regions.waste),
            emptySlotScore(bitmap, regions.waste)
        )
        val stockVisible = stockScore >= COLUMN_THRESHOLD || isEmptySlot(bitmap, regions.stock)
        var foundations = 0
        for (f in regions.foundations) {
            val s = max(pilePresenceScore(bitmap, f), emptySlotScore(bitmap, f))
            if (s >= EMPTY_OR_CARD) foundations++
        }
        val fit = layoutFitScore(bitmap, regions)
        val hardReady = visible >= 7 && stockVisible && foundations >= 4
        val softReady = visible >= 5 && stockVisible && foundations >= 2 && fit >= 0.28f
        val ready = hardReady || softReady
        val conf = (
            scores.average().toFloat() * 0.50f +
                stockScore * 0.20f +
                wasteScore * 0.10f +
                (foundations / 4f) * 0.20f
            ).coerceIn(0f, 1f)
            
        Log.i(TAG, "========== BOARD READY ==========")
        Log.i(TAG, "Visible Columns : $visible/7")
        Log.i(TAG, "Stock Visible   : $stockVisible")
        Log.i(TAG, "Foundations     : $foundations/4")
        Log.i(TAG, "Layout Fit      : $fit")
        Log.i(TAG, "Confidence      : $conf")
        Log.i(TAG, "Hard Ready      : $hardReady")
        Log.i(TAG, "Soft Ready      : $softReady")
        Log.i(TAG, "Board Ready     : $ready")
        
        return BoardReadyResult(regions, ready, visible, stockVisible, foundations, conf, scores)
    }

    /**
     * Estimate cascade depth from contiguous card content height.
     *
     * Klondike columns are `(depth-1)` peek strips of [faceOffset] plus one full
     * face-up card of [cardHeight]. Slot-by-slot probing overcounted into felt
     * (deal columns ballooned to 8–10 with ?(0%) tops) — keep height-based math.
     */
    fun estimateTableauDepth(bitmap: Bitmap, regions: BoardRegions, column: Int): Int {
        val base = regions.tableau[column]
        val cardH = regions.cardHeight.coerceAtLeast(12)
        val face = regions.faceOffset.coerceIn(8, (cardH * 0.28f).toInt().coerceAtLeast(8))
        if (!hasCardContent(bitmap, Rect(base.left, base.top, base.right, base.top + cardH / 3))) {
            if (scoreCardTopAt(bitmap, base.left, base.right, base.top, cardH) < 0.12f) {
                Log.i(TAG, "Depth column=$column depth=0")
                return 0
            }
        }

        val screenLimit = (bitmap.height * 0.88f).toInt()
        val probeH = max(6, face / 2)
        val step = max(3, face / 3)
        var contentBottom = base.top
        var y = base.top
        var miss = 0
        while (y + probeH < screenLimit && y < bitmap.height - 2) {
            val strip = Rect(
                base.left + base.width() / 6,
                y,
                base.right - base.width() / 6,
                min(y + probeH, bitmap.height)
            )
            val felt = feltRatio(bitmap, strip)
            val presence = pilePresenceScore(bitmap, strip)
            val onCard = felt < 0.55f && presence >= 0.28f
            if (onCard) {
                contentBottom = y + probeH
                miss = 0
            } else {
                miss++
                if (miss >= 3 && contentBottom > base.top) break
            }
            y += step
        }

        val contentHeight = (contentBottom - base.top).coerceAtLeast(0)
        val depth = when {
            contentHeight < cardH * 0.40f -> 1
            contentHeight <= cardH * 1.08f -> 1
            else -> {
                val peekSpan = (contentHeight - cardH).coerceAtLeast(0)
                // Slight upward bias near boundaries without felt false-positives.
                (1 + ((peekSpan + face * 0.40f) / face).toInt()).coerceIn(1, 13)
            }
        }

        Log.i(
            TAG,
            "Depth column=$column depth=$depth contentH=$contentHeight cardH=$cardH face=$face"
        )
        return depth
    }

    fun cardRectInColumn(regions: BoardRegions, column: Int, index: Int): Rect {
        val base = regions.tableau[column]
        val top = base.top + index * regions.faceOffset
        return Rect(base.left, top, base.right, top + regions.cardHeight)
    }

    fun hasCardContent(bitmap: Bitmap, rect: Rect): Boolean {
        val ratio = feltRatio(bitmap, rect)
        return ratio < 0.78f && ratio >= 0f
    }

    fun feltRatio(bitmap: Bitmap, rect: Rect): Float {
        val r = clamp(bitmap, rect) ?: return 1f
        var felt = 0
        var n = 0
        val stepX = max(1, r.width() / 10)
        val stepY = max(1, r.height() / 12)
        var y = r.top
        while (y < r.bottom) {
            var x = r.left
            while (x < r.right) {
                n++
                if (isFelt(bitmap.getPixel(x, y))) felt++
                x += stepX
            }
            y += stepY
        }
        return if (n == 0) 1f else felt.toFloat() / n
    }

    fun isEmptySlot(bitmap: Bitmap, rect: Rect): Boolean = !hasCardContent(bitmap, rect)

    fun pilePresenceScore(bitmap: Bitmap, rect: Rect): Float {
        val r = clamp(bitmap, rect) ?: return 0f
        var edge = 0
        var nonFelt = 0
        var backish = 0
        var samples = 0
        val stepX = max(1, r.width() / 12)
        val stepY = max(1, r.height() / 16)
        var y = r.top
        while (y < r.bottom) {
            var x = r.left
            while (x < r.right) {
                val c = bitmap.getPixel(x, y)
                samples++
                if (!isFelt(c)) nonFelt++
                if (isCardBack(c)) backish++
                if (x + stepX < r.right) {
                    val n = bitmap.getPixel(x + stepX, y)
                    if (colorDist(c, n) > 45) edge++
                }
                x += stepX
            }
            y += stepY
        }
        if (samples == 0) return 0f
        return (
            nonFelt.toFloat() / samples * 0.55f +
                (edge.toFloat() / (samples * 1.5f)).coerceAtMost(1f) * 0.30f +
                backish.toFloat() / samples * 0.15f
            ).coerceIn(0f, 1f)
    }

    private fun emptySlotScore(bitmap: Bitmap, rect: Rect): Float {
        val r = clamp(bitmap, rect) ?: return 0f
        var felt = 0
        var n = 0
        val step = max(1, min(r.width(), r.height()) / 10)
        var y = r.top
        while (y < r.bottom) {
            var x = r.left
            while (x < r.right) {
                n++
                if (isFelt(bitmap.getPixel(x, y))) felt++
                x += step
            }
            y += step
        }
        if (n == 0) return 0f
        val ratio = felt.toFloat() / n
        return if (ratio in 0.55f..0.95f) 0.65f else ratio * 0.4f
    }

    private fun isFelt(color: Int): Boolean {
        val r = Color.red(color)
        val g = Color.green(color)
        val b = Color.blue(color)
        val greenDominant = g > r + 4 && g > b + 3
        val greenRange = g in 10..230
        val notTooBright = r + g + b < 560
        return greenDominant && greenRange && notTooBright
    }

    private fun isCardBack(color: Int): Boolean {
        val r = Color.red(color)
        val g = Color.green(color)
        val b = Color.blue(color)
        return (b > 70 && r > 45 && b >= g - 10 && g < r + 40) ||
            (r in 60..160 && b in 80..200 && g < r + 30 && b > g)
    }

    private fun colorDist(a: Int, b: Int): Int =
        abs(Color.red(a) - Color.red(b)) +
            abs(Color.green(a) - Color.green(b)) +
            abs(Color.blue(a) - Color.blue(b))

    private fun clamp(bitmap: Bitmap, rect: Rect): Rect? {
        val left = rect.left.coerceIn(0, bitmap.width - 1)
        val top = rect.top.coerceIn(0, bitmap.height - 1)
        val right = rect.right.coerceIn(left + 1, bitmap.width)
        val bottom = rect.bottom.coerceIn(top + 1, bitmap.height)
        if (right - left < 4 || bottom - top < 4) return null
        return Rect(left, top, right, bottom)
    }

    companion object {
        private const val TAG = "BoardDetector"
        private const val COLUMN_THRESHOLD = 0.16f
        private const val EMPTY_OR_CARD = 0.14f
    }
}
