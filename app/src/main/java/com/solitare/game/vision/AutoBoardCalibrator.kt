package com.solitare.game.vision

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.util.Log
import org.opencv.android.Utils
import org.opencv.core.Core
import org.opencv.core.Mat
import org.opencv.core.MatOfPoint
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Dynamically detects Solitaire board layout via OpenCV edge/contour analysis.
 * Falls back to [BoardLayoutProfile] fixed ratios when auto-detection confidence is low.
 */
class AutoBoardCalibrator(
    private val fallbackProfile: BoardLayoutProfile = BoardLayoutProfile.solitaireCash()
) {

    data class Result(
        val regions: BoardRegions,
        val confidence: Float,
        val usedAutoDetect: Boolean
    )

    /**
     * Attempt auto-calibration; returns fixed-layout fallback on failure.
     */
    fun calibrate(bitmap: Bitmap): Result {
        if (calibrating) {
            // Re-entrancy guard — prevents StackOverflowError ("stack size …KB").
            val fallback = BoardDetector(fallbackProfile, autoCalibrate = false).detect(bitmap)
            return Result(fallback, 0.2f, usedAutoDetect = false)
        }
        calibrating = true
        try {
            OpenCvInitializer.ensureLoaded()
            val auto = tryAutoDetect(bitmap)
            if (auto != null && auto.confidence >= MIN_AUTO_CONFIDENCE) {
                Log.i(TAG, "Auto-calibrated board conf=${"%.2f".format(auto.confidence)}")
                return auto
            }
            // Must disable autoCalibrate — otherwise detect() calls calibrate() again.
            val fallback = BoardDetector(fallbackProfile, autoCalibrate = false).detect(bitmap)
            Log.d(TAG, "Using fixed layout fallback (auto conf=${auto?.confidence ?: 0f})")
            return Result(fallback, auto?.confidence ?: 0.25f, usedAutoDetect = false)
        } finally {
            calibrating = false
        }
    }

    @Volatile
    private var calibrating = false

    private fun tryAutoDetect(bitmap: Bitmap): Result? {
        val w = bitmap.width
        val h = bitmap.height
        if (w < 200 || h < 300) return null

        val feltBounds = detectFeltBounds(bitmap) ?: return null
        val src = Mat()
        val gray = Mat()
        val edges = Mat()
        val blurred = Mat()
        try {
            Utils.bitmapToMat(bitmap, src)
            Imgproc.cvtColor(src, gray, Imgproc.COLOR_RGBA2GRAY)
            Imgproc.GaussianBlur(gray, blurred, Size(3.0, 3.0), 0.0)
            Imgproc.Canny(blurred, edges, 50.0, 150.0)

            // Mask to felt region
            val mask = Mat.zeros(edges.size(), edges.type())
            val feltRect = feltBounds
            Imgproc.rectangle(
                mask,
                org.opencv.core.Point(feltRect.left.toDouble(), feltRect.top.toDouble()),
                org.opencv.core.Point(feltRect.right.toDouble(), feltRect.bottom.toDouble()),
                Scalar(255.0),
                -1
            )
            Core.bitwise_and(edges, mask, edges)
            mask.release()

            val contours = mutableListOf<MatOfPoint>()
            val hierarchy = Mat()
            Imgproc.findContours(
                edges, contours, hierarchy,
                Imgproc.RETR_EXTERNAL, Imgproc.CHAIN_APPROX_SIMPLE
            )
            hierarchy.release()

            // Filter card-like rectangles by aspect ratio
            val cardRects = contours.mapNotNull { contour ->
                val rect = Imgproc.boundingRect(contour)
                contour.release()
                if (rect.width < w * 0.04 || rect.height < h * 0.03) return@mapNotNull null
                val aspect = rect.height.toFloat() / rect.width.coerceAtLeast(1)
                if (aspect !in 1.15f..1.85f) return@mapNotNull null
                Rect(rect.x, rect.y, rect.x + rect.width, rect.y + rect.height)
            }

            if (cardRects.size < 5) return null

            // Cluster Y positions into top row (foundations/stock) vs tableau row

            val sortedByY = cardRects.sortedBy { it.centerY() }
            val yValues: List<Float> = sortedByY.map { it.centerY().toFloat() }

            val yGap = findLargestYGaps(yValues)
            val splitY = if (yGap != null) (yGap.first + yGap.second) / 2f else feltBounds.top + feltBounds.height() * 0.35f
            val topRow = cardRects.filter { it.centerY() < splitY }
            val tableauRow = cardRects.filter { it.centerY() >= splitY }

            // Find 7 column centers from tableau detections (or all rects if sparse)
            val columnCenters = clusterColumnCenters(
                if (tableauRow.size >= 5) tableauRow else cardRects,
                expectedColumns = 7
            ) ?: return null

            if (columnCenters.size < 7) return null

            val cardW = estimateCardWidth(columnCenters, cardRects, w)
            val cardH = (cardW * fallbackProfile.cardAspect).toInt()

            fun colRect(col: Int, top: Float): Rect {
                val cx = columnCenters[col]
                val left = (cx - cardW / 2f).toInt()
                return Rect(left, top.toInt(), (left + cardW).toInt(), (top + cardH).toInt())
            }

            // Top row Y from detected cards or felt-relative default
            val topY = if (topRow.isNotEmpty()) {
                topRow.map { it.top }.average().toFloat()
            } else {
                feltBounds.top + feltBounds.height() * 0.06f
            }

            val expectedTabY = topY + cardH + cardH * fallbackProfile.tableauGapFractionOfCardH

            val foundations = fallbackProfile.foundationColumns.map { colRect(it, topY) }
            val waste = colRect(fallbackProfile.wasteColumn, topY)
            val stock = colRect(fallbackProfile.stockColumn, topY)

            val columnXs = (0 until 7).map { col ->
                val cx = columnCenters[col]
                val left = (cx - cardW / 2f).toInt()
                Rect(left, 0, (left + cardW).toInt(), 1)
            }
            val detector = BoardDetector(fallbackProfile, autoCalibrate = false)
            val tabY = detector.detectTableauRowY(
                bitmap = bitmap,
                columnRects = columnXs,
                foundationBottom = (topY + cardH).toInt(),
                cardH = cardH.toFloat(),
                estimatedTabY = expectedTabY
            )

            val faceOffset = estimateFaceOffset(
                columnCenters = columnCenters,
                cardRects = if (tableauRow.size >= 5) tableauRow else cardRects,
                cardW = cardW,
                cardH = cardH,
                feltH = feltBounds.height()
            ).coerceIn(
                (cardH * 0.14f).toInt(),
                (cardH * 0.26f).toInt().coerceAtLeast(10)
            )

            val tableau = (0 until 7).map { colRect(it, tabY) }

            val regions = BoardRegions(
                tableau = tableau,
                foundations = foundations,
                stock = stock,
                waste = waste,
                cardWidth = cardW.toInt().coerceAtLeast(1),
                cardHeight = cardH.coerceAtLeast(1),
                faceOffset = faceOffset,
                frameWidth = w,
                frameHeight = h
            )

            val conf = scoreCalibration(regions, cardRects, feltBounds, bitmap, detector)
            return Result(regions, conf, usedAutoDetect = true)
        } finally {
            src.release()
            gray.release()
            edges.release()
            blurred.release()
        }
    }

    /** Scan image for largest contiguous green felt region. */
    private fun detectFeltBounds(bitmap: Bitmap): Rect? {
        var minX = bitmap.width
        var minY = bitmap.height
        var maxX = 0
        var maxY = 0
        var feltCount = 0
        val step = max(2, min(bitmap.width, bitmap.height) / 80)
        var y = 0
        while (y < bitmap.height) {
            var x = 0
            while (x < bitmap.width) {
                if (isFelt(bitmap.getPixel(x, y))) {
                    feltCount++
                    minX = min(minX, x)
                    minY = min(minY, y)
                    maxX = max(maxX, x)
                    maxY = max(maxY, y)
                }
                x += step
            }
            y += step
        }
        if (feltCount < 50) return null
        val pad = step * 2
        return Rect(
            (minX - pad).coerceAtLeast(0),
            (minY - pad).coerceAtLeast(0),
            (maxX + pad).coerceAtMost(bitmap.width),
            (maxY + pad).coerceAtMost(bitmap.height)
        )
    }

    private fun clusterColumnCenters(rects: List<Rect>, expectedColumns: Int): FloatArray? {
        if (rects.isEmpty()) return null
        val centers = rects.map { it.exactCenterX() }.sorted()
        if (centers.size >= expectedColumns) {
            // Evenly pick 7 from clustered x-centers
            val grouped = mutableListOf<Float>()
            var cluster = mutableListOf(centers.first())
            val mergeDist = (centers.last() - centers.first()) / (expectedColumns * 2.5f)
            for (i in 1 until centers.size) {
                if (centers[i] - cluster.last() < mergeDist) {
                    cluster.add(centers[i])
                } else {
                    grouped.add(cluster.average().toFloat())
                    cluster = mutableListOf(centers[i])
                }
            }
            grouped.add(cluster.average().toFloat())
            if (grouped.size >= expectedColumns) {
                return evenlySpacedSeven(grouped, expectedColumns)
            }
        }
        // Synthesize 7 evenly spaced columns across felt width
        val left = centers.first()
        val right = centers.last()
        val spacing = (right - left) / (expectedColumns - 1)
        return FloatArray(expectedColumns) { i -> left + i * spacing }
    }

    private fun evenlySpacedSeven(grouped: List<Float>, count: Int): FloatArray {
        if (grouped.size == count) return grouped.toFloatArray()
        val sorted = grouped.sorted()
        val left = sorted.first()
        val right = sorted.last()
        val spacing = (right - left) / (count - 1)
        return FloatArray(count) { i -> left + i * spacing }
    }

    /**
     * Prefer measured vertical spacing between stacked cards in the same column.
     * Falls back to profile fraction when stacks are too short to measure.
     */
    private fun estimateFaceOffset(
        columnCenters: FloatArray,
        cardRects: List<Rect>,
        cardW: Float,
        cardH: Int,
        feltH: Int
    ): Int {
        val gaps = mutableListOf<Float>()
        for (cx in columnCenters) {
            val near = cardRects
                .filter { abs(it.exactCenterX() - cx) < cardW * 0.75f }
                .sortedBy { it.top }
            for (i in 0 until near.lastIndex) {
                val gap = (near[i + 1].top - near[i].top).toFloat()
                if (gap in cardH * 0.12f..cardH * 0.55f) gaps.add(gap)
            }
        }
        val fromStacks = if (gaps.isNotEmpty()) {
            gaps.sorted()[gaps.size / 2]
        } else {
            cardH * fallbackProfile.faceOffsetFractionOfCardH
        }
        val cap = (feltH * 0.48f / 14f)
        return min(fromStacks, cap).toInt().coerceAtLeast(8)
    }

    private fun estimateCardWidth(centers: FloatArray, rects: List<Rect>, frameW: Int): Float {
        val fromRects = rects.map { it.width().toFloat() }.sorted()
        val medianW = if (fromRects.isNotEmpty()) {
            fromRects[fromRects.size / 2]
        } else {
            frameW / 8f
        }
        val fromSpacing = if (centers.size >= 2) {
            (centers[1] - centers[0]) * 0.88f
        } else {
            medianW
        }
        return medianW.coerceIn(fromSpacing * 0.75f, fromSpacing * 1.05f)
            .coerceIn(frameW * 0.08f, frameW * 0.18f)
    }

    private fun findLargestYGaps(yValues: List<Float>): Pair<Float, Float>? {
        if (yValues.size < 3) return null
        var bestGap = 0f
        var bestPair: Pair<Float, Float>? = null
        for (i in 0 until yValues.lastIndex) {
            val gap = yValues[i + 1] - yValues[i]
            if (gap > bestGap) {
                bestGap = gap
                bestPair = yValues[i] to yValues[i + 1]
            }
        }
        return bestPair
    }

    private fun scoreCalibration(
        regions: BoardRegions,
        detected: List<Rect>,
        felt: Rect,
        bitmap: Bitmap,
        detector: BoardDetector
    ): Float {
        var score = detector.layoutFitScore(bitmap, regions) * 0.65f
        if (detected.size >= 10) score += 0.12f
        if (detected.size >= 20) score += 0.08f
        val boardArea = felt.width() * felt.height()
        val cardArea = regions.cardWidth * regions.cardHeight * 7
        if (cardArea.toFloat() / boardArea in 0.05f..0.45f) score += 0.10f
        return score.coerceIn(0f, 1f)
    }

    private fun isFelt(color: Int): Boolean {
        val r = Color.red(color)
        val g = Color.green(color)
        val b = Color.blue(color)
        val greenDominant = g > r + 6 && g > b + 4
        return greenDominant && g in 28..230 && (r + g + b) < 560
    }

    companion object {
        private const val TAG = "AutoBoardCalibrator"
        private const val MIN_AUTO_CONFIDENCE = 0.50f
    }
}

private fun Rect.centerY(): Float = (this.top + this.bottom) / 2f