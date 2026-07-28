package com.solitare.game.automation

import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.PointF
import kotlin.math.hypot
import kotlin.math.max
import kotlin.random.Random

/**
 * Builds drag paths for Accessibility injection.
 *
 * Uses **exactly two strokes** (hold → drag+settle). Both must be added to the
 * [GestureDescription] — Android requires the original + [StrokeDescription.continueStroke]
 * result, not only the continuation.
 *
 * Hold path MUST have non-zero length. A zero-length `lineTo(sx,sy)` is collapsed by
 * Android so the hold duration never applies — Cash never picks up the card (VERIFY NO_CHANGE).
 */
object DragPathGenerator {

    data class Config(
        val startX: Float,
        val startY: Float,
        val endX: Float,
        val endY: Float,
        val holdMs: Long,
        val dragMs: Long,
        val midPauseMs: Long,
        val preDropMs: Long,
        val curveStrength: Float,
        val pathJitterPx: Float,
        val includeMidPause: Boolean
    )

    data class BuildResult(
        val holdStroke: GestureDescription.StrokeDescription,
        val dragStroke: GestureDescription.StrokeDescription,
        val totalDurationMs: Long,
        val pathPoints: List<PointF>
    ) {
        val stroke: GestureDescription.StrokeDescription get() = dragStroke
    }

    fun buildHoldAndDrag(config: Config, random: Random = Random.Default): BuildResult {
        val sx = config.startX
        val sy = config.startY
        val ex = config.endX
        val ey = config.endY
        val dist = hypot(ex - sx, ey - sy).coerceAtLeast(1f)

        val actualHoldMs = config.holdMs.coerceIn(650L, 1400L)
        val preDrop = config.preDropMs.coerceIn(120L, 250L)
        val moveMs = max(config.dragMs - preDrop, 750L).coerceAtMost(2200L)

        // ~1px crawl over the hold window — non-zero path length, still a firm press.
        val holdX = sx + 1.2f
        val holdY = sy + 0.4f
        val holdPath = Path().apply {
            moveTo(sx, sy)
            lineTo(holdX, holdY)
        }
        val holdStroke = GestureDescription.StrokeDescription(holdPath, 0, actualHoldMs, true)

        val perpX = -(ey - sy) / dist
        val perpY = (ex - sx) / dist
        val strength = config.curveStrength.coerceIn(0.01f, 0.05f)
        val midX = holdX + (ex - holdX) * 0.5f + perpX * dist * strength
        val midY = holdY + (ey - holdY) * 0.5f + perpY * dist * strength

        val dragPath = Path().apply {
            moveTo(holdX, holdY)
            quadTo(midX, midY, ex, ey)
            lineTo(ex + 0.5f, ey)
        }
        val dragStroke = holdStroke.continueStroke(dragPath, actualHoldMs, moveMs + preDrop, false)

        return BuildResult(
            holdStroke,
            dragStroke,
            actualHoldMs + moveMs + preDrop,
            listOf(PointF(sx, sy), PointF(holdX, holdY), PointF(midX, midY), PointF(ex, ey))
        )
    }

    fun buildShortDrag(
        sx: Float, sy: Float, ex: Float, ey: Float,
        holdMs: Long, dragMs: Long, preDropMs: Long, curve: Float
    ): BuildResult {
        val actualHoldMs = holdMs.coerceIn(650L, 1400L)
        val holdX = sx + 1.2f
        val holdY = sy + 0.4f
        val holdPath = Path().apply {
            moveTo(sx, sy)
            lineTo(holdX, holdY)
        }
        val holdStroke = GestureDescription.StrokeDescription(holdPath, 0, actualHoldMs, true)
        val midX = (holdX + ex) / 2f
        val midY = (holdY + ey) / 2f - hypot(ex - sx, ey - sy) * 0.03f * curve
        val moveMs = max(dragMs, 650L).coerceAtMost(1800L)
        val settle = preDropMs.coerceAtLeast(120L)
        val dragPath = Path().apply {
            moveTo(holdX, holdY)
            quadTo(midX, midY, ex, ey)
            lineTo(ex + 0.5f, ey)
        }
        val dragStroke = holdStroke.continueStroke(dragPath, actualHoldMs, moveMs + settle, false)
        return BuildResult(
            holdStroke,
            dragStroke,
            actualHoldMs + moveMs + settle,
            listOf(PointF(sx, sy), PointF(holdX, holdY), PointF(midX, midY), PointF(ex, ey))
        )
    }
}
