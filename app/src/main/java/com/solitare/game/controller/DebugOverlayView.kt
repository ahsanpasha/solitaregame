package com.solitare.game.controller

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import com.solitare.game.bridge.RecognizedBoard
import com.solitare.game.vision.BoardRegions
import com.solitare.game.vision.RecognizedCard

/**
 * Transparent overlay: CV boxes + gesture trail (green start, path, red end).
 */
class DebugOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private val boxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3f
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(40, 0, 255, 128)
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 28f
        setShadowLayer(4f, 1f, 1f, Color.BLACK)
    }
    private val confPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.YELLOW
        textSize = 22f
        setShadowLayer(3f, 1f, 1f, Color.BLACK)
    }
    private val pathPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 5f
        color = Color.argb(220, 255, 255, 0)
    }
    private val startPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.GREEN
    }
    private val endPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.RED
    }

    @Volatile
    private var snapshot: DebugOverlayData? = null

    @Volatile
    private var gestureOnly: GestureTrail? = null

    fun update(data: DebugOverlayData?) {
        snapshot = data
        if (data?.gesture != null) gestureOnly = data.gesture
        postInvalidate()
    }

    fun updateGestureOnly(trail: GestureTrail?) {
        gestureOnly = trail
        val cv = snapshot
        if (cv != null) {
            snapshot = cv.copy(gesture = trail)
        }
        postInvalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val data = snapshot
        val trail = data?.gesture ?: gestureOnly

        if (data != null) {
            val regions = data.regions
            val recognized = data.recognized
            val sx = if (regions.frameWidth > 0) width.toFloat() / regions.frameWidth else 1f
            val sy = if (regions.frameHeight > 0) height.toFloat() / regions.frameHeight else 1f
            val faceOffset = (regions.faceOffset * sy).toInt().coerceAtLeast(1)
            val cardH = (regions.cardHeight * sy).toInt().coerceAtLeast(1)

            fun map(r: Rect): Rect = Rect(
                (r.left * sx).toInt(),
                (r.top * sy).toInt(),
                (r.right * sx).toInt(),
                (r.bottom * sy).toInt()
            )

            drawRegion(canvas, map(regions.stock), "STOCK", null, Color.CYAN)
            drawRegion(canvas, map(regions.waste), "WASTE", recognized.waste, Color.MAGENTA)

            regions.foundations.forEachIndexed { i, rect ->
                drawRegion(canvas, map(rect), "F${i + 1}", recognized.foundations.getOrNull(i), Color.GREEN)
            }

            regions.tableau.forEachIndexed { col, baseRect ->
                val cards = recognized.tableau.getOrNull(col).orEmpty()
                val mappedBase = map(baseRect)
                if (cards.isEmpty()) {
                    drawRegion(canvas, mappedBase, "T${col + 1} ∅", null, Color.GRAY)
                } else {
                    cards.forEachIndexed { idx, card ->
                        val top = mappedBase.top + idx * faceOffset
                        val rect = Rect(mappedBase.left, top, mappedBase.right, top + cardH)
                        val label = cardLabel(card, "T${col + 1}")
                        drawRegion(canvas, rect, label, card, colorForConfidence(card.confidence))
                    }
                }
            }

            labelPaint.textSize = 32f
            canvas.drawText(
                "CV debug · fit ${(recognized.layoutFitScore * 100).toInt()}% · conf ${(recognized.averageConfidence * 100).toInt()}%",
                24f, 48f, labelPaint
            )
            labelPaint.textSize = 28f
        }

        trail?.let { drawGestureTrail(canvas, it) }
    }

    private fun drawGestureTrail(canvas: Canvas, trail: GestureTrail) {
        // Gesture points are absolute screen coords when screenMapped; overlay is full-screen
        // so map 1:1 to view (view size ≈ display). If frame-space, scale by frame.
        val (mx, my) = if (trail.screenMapped) {
            1f to 1f
        } else {
            val sx = if (trail.frameWidth > 0) width.toFloat() / trail.frameWidth else 1f
            val sy = if (trail.frameHeight > 0) height.toFloat() / trail.frameHeight else 1f
            sx to sy
        }

        val pts = trail.pathPoints
        if (pts.size >= 2) {
            for (i in 0 until pts.lastIndex) {
                val (x0, y0) = pts[i]
                val (x1, y1) = pts[i + 1]
                canvas.drawLine(x0 * mx, y0 * my, x1 * mx, y1 * my, pathPaint)
            }
        } else {
            canvas.drawLine(
                trail.startX * mx, trail.startY * my,
                trail.endX * mx, trail.endY * my,
                pathPaint
            )
        }

        val r = 14f
        canvas.drawCircle(trail.startX * mx, trail.startY * my, r, startPaint)
        canvas.drawCircle(trail.endX * mx, trail.endY * my, r, endPaint)
        labelPaint.textSize = 24f
        canvas.drawText(
            "START",
            trail.startX * mx + 16f,
            trail.startY * my - 8f,
            labelPaint.apply { color = Color.GREEN }
        )
        canvas.drawText(
            "END",
            trail.endX * mx + 16f,
            trail.endY * my - 8f,
            labelPaint.apply { color = Color.RED }
        )
        labelPaint.color = Color.WHITE
        labelPaint.textSize = 28f
    }

    private fun drawRegion(
        canvas: Canvas,
        rect: Rect,
        title: String,
        card: RecognizedCard?,
        color: Int
    ) {
        boxPaint.color = color
        val rf = RectF(rect.left.toFloat(), rect.top.toFloat(), rect.right.toFloat(), rect.bottom.toFloat())
        canvas.drawRect(rf, fillPaint.apply {
            this.color = Color.argb(35, Color.red(color), Color.green(color), Color.blue(color))
        })
        canvas.drawRect(rf, boxPaint)
        canvas.drawText(title, rect.left + 4f, rect.top + 26f, labelPaint)
        if (card != null) {
            canvas.drawText(
                "${(card.confidence * 100).toInt()}%",
                rect.left + 4f,
                rect.bottom - 6f,
                confPaint
            )
        }
    }

    private fun cardLabel(card: RecognizedCard, prefix: String): String {
        return when {
            card.isKnownFaceUp -> "$prefix ${card.rank!!.label}${card.suit!!.symbol}"
            card.isFaceDown -> "$prefix ■"
            else -> "$prefix ?"
        }
    }

    private fun colorForConfidence(conf: Float): Int = when {
        conf >= 0.85f -> Color.GREEN
        conf >= 0.55f -> Color.YELLOW
        else -> Color.RED
    }
}

data class GestureTrail(
    val startX: Float,
    val startY: Float,
    val endX: Float,
    val endY: Float,
    val pathPoints: List<Pair<Float, Float>> = emptyList(),
    val frameWidth: Int = 0,
    val frameHeight: Int = 0,
    /** True when coordinates are already absolute screen pixels. */
    val screenMapped: Boolean = true
)

data class DebugOverlayData(
    val regions: BoardRegions,
    val recognized: RecognizedBoard,
    val gesture: GestureTrail? = null
)
