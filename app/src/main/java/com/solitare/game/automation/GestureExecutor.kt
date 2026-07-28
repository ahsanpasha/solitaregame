package com.solitare.game.automation

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.PointF
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.solitare.game.controller.BotAccessibilityService
import com.solitare.game.controller.BotLogger
import com.solitare.game.controller.AgentDebugLog
import com.solitare.game.controller.DebugOverlayService
import com.solitare.game.controller.GestureTrail
import com.solitare.game.controller.OverlayService
import com.solitare.game.game.Move
import com.solitare.game.vision.BoardRegions
import kotlin.coroutines.resume
import kotlin.math.hypot
import kotlin.random.Random
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.concurrent.atomic.AtomicBoolean
/**
 * Reliable press-hold → drag → drop via Accessibility [dispatchGesture].
 * Uses absolute screen coordinates, tight card-center pickup, and adaptive retries.
 */
class GestureExecutor(
    private val timing: HumanTiming = HumanTiming(),
    private val random: Random = Random.Default
) {

    /** Adaptive adjustments applied on gesture retries. */
    data class AdaptiveRetryProfile(
        val offsetScale: Float,
        val dragSlowdown: Float,
        val holdExtra: Int
    ) {
        companion object {
            fun forAttempt(attempt: Int) = AdaptiveRetryProfile(
                // Slightly different start each retry (±5px grows modestly)
                offsetScale = 1f + attempt * 0.15f,
                // Slower drag each retry
                dragSlowdown = 1f + attempt * 0.25f,
                // Longer hold each retry
                holdExtra = attempt + 1
            )
        }
    }

    data class GestureResult(
        val success: Boolean,
        val method: String,
        val startX: Float,
        val startY: Float,
        val endX: Float,
        val endY: Float,
        val durationMs: Long,
        val holdMs: Long = 0,
        val retryAttempt: Int = 0,
        val stackCount: Int = 1,
        val pathPoints: List<PointF> = emptyList(),
        val verifiedMove: Boolean? = null
    )

    fun setSpeed(speed: AutoPlaySpeed) {
        timing.speedMultiplier = speed.multiplier
    }

    /** @return true if gesture dispatch succeeded (not whether game accepted move). */
    suspend fun perform(
        move: Move,
        regions: BoardRegions,
        tableauDepths: IntArray,
        retryAttempt: Int = 0
    ): Boolean = performDetailed(move, regions, tableauDepths, retryAttempt).success

    suspend fun performDetailed(
        move: Move,
        regions: BoardRegions,
        tableauDepths: IntArray,
        retryAttempt: Int = 0,
        adaptive: AdaptiveRetryProfile = AdaptiveRetryProfile.forAttempt(retryAttempt)
    ): GestureResult {
        val service = BotAccessibilityService.instance ?: run {
            Log.w(TAG, "Accessibility not connected")
            return GestureResult(false, "none", 0f, 0f, 0f, 0f, 0, 0, retryAttempt)
        }

        val plan = buildPlan(move, regions, tableauDepths, adaptive, service, retryAttempt) ?: run {
            Log.w(TAG, "Could not resolve gesture plan for $move")
            return GestureResult(false, "none", 0f, 0f, 0f, 0f, 0, 0, retryAttempt)
        }

        logPlan(plan, move, retryAttempt)
        publishTrail(plan, emptyList(), regions)

        // Tap-only moves (stock draw)
        if (plan.useTapOnly) {
            val tapMs = if (move is Move.DrawStock) {
                timing.stockTapDurationMs()
            } else {
                timing.durationWithJitter(timing.tapDurationMs())
            }
            val ok = tap(service, plan.startX, plan.startY, tapMs)
            val result = GestureResult(
                ok, "tap", plan.startX, plan.startY, plan.startX, plan.startY,
                tapMs, 0, retryAttempt, plan.stackCount
            )
            logResult(result, move)
            return result
        }

        // Card moves must drag — Cash does not accept tap-tap as a move.
        // (Tap fallback previously fired on attempt>=3 and never moved cards.)

        val holdMs = timing.pressHoldMs(adaptive.holdExtra)
        val dist = hypot(plan.endX - plan.startX, plan.endY - plan.startY)
        val dragMs = timing.dragDurationForDistance(
            dist, regions.cardWidth.toFloat().coerceAtLeast(40f),
            adaptive.holdExtra, adaptive.dragSlowdown
        )
        val preDropMs = timing.preDropHesitationMs()

        val built = if (dist < regions.cardWidth * 0.45f) {
            DragPathGenerator.buildShortDrag(
                plan.startX, plan.startY, plan.endX, plan.endY,
                holdMs, dragMs, preDropMs, timing.curveStrength()
            )
        } else {
            DragPathGenerator.buildHoldAndDrag(
                DragPathGenerator.Config(
                    startX = plan.startX,
                    startY = plan.startY,
                    endX = plan.endX,
                    endY = plan.endY,
                    holdMs = holdMs,
                    dragMs = dragMs,
                    midPauseMs = 0L,
                    preDropMs = preDropMs,
                    curveStrength = timing.curveStrength(),
                    pathJitterPx = timing.pathJitterPx(regions.cardWidth.toFloat()),
                    includeMidPause = false
                ),
                random
            )
        }

        publishTrail(plan, built.pathPoints, regions)

        // Small settle so the previous a11y gesture (if any) fully clears.
        if (retryAttempt > 0) delay(120L)

        // Android requires BOTH the hold stroke and its continueStroke sibling.
        val ok = dispatch(
            service,
            GestureDescription.Builder()
                .addStroke(built.holdStroke)
                .addStroke(built.dragStroke)
                .build()
        )
        if (!ok) {
            Log.w(TAG, "Drag failed — trying straight two-stroke fallback")
            val fallbackOk = dispatchStraightDrag(
                service, plan.startX, plan.startY, plan.endX, plan.endY, holdMs, dragMs
            )
            val result = GestureResult(
                success = fallbackOk,
                method = if (fallbackOk) "drag_straight" else "drag",
                startX = plan.startX,
                startY = plan.startY,
                endX = plan.endX,
                endY = plan.endY,
                durationMs = built.totalDurationMs,
                holdMs = holdMs,
                retryAttempt = retryAttempt,
                stackCount = plan.stackCount,
                pathPoints = built.pathPoints
            )
            logResult(result, move)
            return result
        }
        val result = GestureResult(
            success = true,
            method = "drag",
            startX = plan.startX,
            startY = plan.startY,
            endX = plan.endX,
            endY = plan.endY,
            durationMs = built.totalDurationMs,
            holdMs = holdMs,
            retryAttempt = retryAttempt,
            stackCount = plan.stackCount,
            pathPoints = built.pathPoints
        )
        logResult(result, move)
        return result
    }

    /** Ultra-simple hold+line drag when the curved continueStroke path is rejected. */
    private suspend fun dispatchStraightDrag(
        service: AccessibilityService,
        sx: Float,
        sy: Float,
        ex: Float,
        ey: Float,
        holdMs: Long,
        dragMs: Long
    ): Boolean {
        val hold = holdMs.coerceIn(650L, 1400L)
        val move = dragMs.coerceIn(750L, 2000L)
        val holdX = sx + 1.2f
        val holdY = sy + 0.4f
        val holdPath = Path().apply {
            moveTo(sx, sy)
            lineTo(holdX, holdY)
        }
        val holdStroke = GestureDescription.StrokeDescription(holdPath, 0, hold, true)
        val dragPath = Path().apply {
            moveTo(holdX, holdY)
            lineTo(ex, ey)
        }
        val dragStroke = holdStroke.continueStroke(dragPath, hold, move, false)
        return dispatch(
            service,
            GestureDescription.Builder()
                .addStroke(holdStroke)
                .addStroke(dragStroke)
                .build()
        )
    }

    suspend fun tapScreen(x: Float, y: Float): Boolean {
        val service = BotAccessibilityService.instance ?: return false
        val screen = ScreenCoordinateMapper.displaySize(service)
        // Treat incoming coords as already screen-space (Submit / UI taps)
        val j = timing.centerJitterPx(1f)
        val px = (x + j.first).coerceIn(0f, screen.width - 1f)
        val py = (y + j.second).coerceIn(0f, screen.height - 1f)
        return tap(service, px, py, timing.durationWithJitter(timing.tapDurationMs()))
    }

    /** Recommended wait after drag before re-capturing screen. */
    fun postDragVerifyWaitMs(): Long = timing.postDragVerifyWaitMs()

    private data class GesturePlan(
        val startX: Float,
        val startY: Float,
        val endX: Float,
        val endY: Float,
        val sourceRect: Rect,
        val targetRect: Rect,
        val stackCount: Int,
        val useTapOnly: Boolean,
        val allowTapFallback: Boolean,
        val targetIsFoundation: Boolean,
        val targetIsEmpty: Boolean
    )

    private fun buildPlan(
        move: Move,
        regions: BoardRegions,
        depths: IntArray,
        adaptive: AdaptiveRetryProfile,
        service: AccessibilityService,
        retryAttempt: Int = 0
    ): GesturePlan? {
        val resolved = resolveRects(move, regions, depths) ?: return null
        val (source, target, stackCount, targetIsFoundation, targetIsEmpty) = resolved

        var (startX, startY) = grabPoint(source, stackCount, adaptive.offsetScale)
        val (endX, endY) = dropPoint(
            target, targetIsFoundation, targetIsEmpty, adaptive.offsetScale
        )

        val screen = ScreenCoordinateMapper.displaySize(service)
        val (ssx, ssy) = ScreenCoordinateMapper.toScreenF(
            startX, startY, regions.frameWidth, regions.frameHeight, screen
        )
        val (sex, sey) = ScreenCoordinateMapper.toScreenF(
            endX, endY, regions.frameWidth, regions.frameHeight, screen
        )

        // Only stock draw is a tap. Short tableau/foundation moves still drag —
        // tapping nearby piles never relocates a card in Solitaire Cash.
        val useTapOnly = move is Move.DrawStock
        val allowTapFallback = false

        return GesturePlan(
            ssx, ssy, sex, sey,
            source, target, stackCount, useTapOnly, allowTapFallback,
            targetIsFoundation, targetIsEmpty
        )
    }

    /**
     * Pickup: slightly below face-card center so we land on the visible rank/suit
     * (Cash ignores presses on the upper peek strip of buried cards).
     */
    private fun grabPoint(
        rect: Rect,
        stackCount: Int,
        retryScale: Float
    ): Pair<Float, Float> {
        val jitter = timing.centerJitterPx(retryScale)
        var x = rect.exactCenterX() + jitter.first
        // Prefer mid-lower face — more reliable pickup than upper third on Cash.
        var y = rect.top + rect.height() * 0.55f + jitter.second
        if (stackCount > 1) {
            y = rect.top + rect.height() * 0.50f + jitter.second
        }
        val insetX = rect.width() * 0.12f
        val insetY = rect.height() * 0.14f
        x = x.coerceIn(rect.left + insetX, rect.right - insetX)
        y = y.coerceIn(rect.top + insetY, rect.bottom - insetY)
        return x to y
    }

    /**
     * Drop targets tuned for Solitaire Cash hit boxes:
     * - foundation → pile center
     * - empty tableau → center of empty slot
     * - occupied tableau → face center of destination top card
     */
    private fun dropPoint(
        rect: Rect,
        isFoundation: Boolean,
        isEmpty: Boolean,
        retryScale: Float
    ): Pair<Float, Float> {
        val jitter = timing.centerJitterPx(retryScale * 0.55f)
        return when {
            isFoundation -> {
                rect.exactCenterX() + jitter.first to
                    rect.exactCenterY() + jitter.second
            }
            isEmpty -> {
                rect.exactCenterX() + jitter.first to
                    rect.exactCenterY() + jitter.second
            }
            else -> {
                rect.exactCenterX() + jitter.first to
                    rect.exactCenterY() + jitter.second
            }
        }
    }

    private suspend fun performTapFallback(
        service: AccessibilityService,
        plan: GesturePlan,
        retryAttempt: Int
    ): GestureResult {
        Log.i(TAG, "Tap-tap fallback attempt $retryAttempt")
        val holdMs = timing.pressHoldMs(retryAttempt + 1)
        val tapDur = timing.durationWithJitter(timing.tapDurationMs()).coerceAtLeast(160L)
        val ok1 = tap(service, plan.startX, plan.startY, maxOf(tapDur, holdMs / 2))
        if (!ok1) {
            return GestureResult(
                false, "tap_fallback", plan.startX, plan.startY, plan.endX, plan.endY,
                tapDur, holdMs, retryAttempt, plan.stackCount
            )
        }
        delay(timing.tapFallbackGapMs())
        val ok2 = tap(service, plan.endX, plan.endY, tapDur)
        return GestureResult(
            ok1 && ok2, "tap_fallback",
            plan.startX, plan.startY, plan.endX, plan.endY,
            tapDur * 2 + timing.tapFallbackGapMs(), holdMs, retryAttempt, plan.stackCount,
            pathPoints = listOf(PointF(plan.startX, plan.startY), PointF(plan.endX, plan.endY))
        )
    }

    private suspend fun tap(
        service: AccessibilityService,
        x: Float,
        y: Float,
        durationMs: Long
    ): Boolean {
        val path = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(path, 0, durationMs.coerceAtLeast(80L))
        return dispatch(service, GestureDescription.Builder().addStroke(stroke).build())
    }

    private suspend fun dispatch(
        service: AccessibilityService,
        gesture: GestureDescription
    ): Boolean = suspendCancellableCoroutine { cont ->
        val finished = AtomicBoolean(false)
        val main = Handler(Looper.getMainLooper())
        val callback = object : AccessibilityService.GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) {
                OverlayService.instance?.setGesturePassthrough(false)
                if (finished.compareAndSet(false, true) && cont.isActive) cont.resume(true)
            }

            override fun onCancelled(gestureDescription: GestureDescription?) {
                Log.w(TAG, "Gesture cancelled by system")
                OverlayService.instance?.setGesturePassthrough(false)
                if (finished.compareAndSet(false, true) && cont.isActive) cont.resume(false)
            }
        }
        // Many OEMs reject dispatchGesture off the main thread.
        // Temporarily make the floating overlay untouchable so stock/foundation
        // taps aren't swallowed by the bot controls window.
        OverlayService.instance?.setGesturePassthrough(true)
        main.post {
            val accepted = try {
                service.dispatchGesture(gesture, callback, main)
            } catch (t: Throwable) {
                Log.w(TAG, "dispatchGesture threw: ${t.message}")
                false
            }
            if (!accepted && finished.compareAndSet(false, true) && cont.isActive) {
                Log.w(TAG, "dispatchGesture returned false")
                OverlayService.instance?.setGesturePassthrough(false)
                cont.resume(false)
            }
        }
        cont.invokeOnCancellation {
            finished.set(true)
            OverlayService.instance?.setGesturePassthrough(false)
        }
    }

    private data class ResolvedRects(
        val source: Rect,
        val target: Rect,
        val stackCount: Int,
        val targetIsFoundation: Boolean,
        val targetIsEmpty: Boolean
    )

    private fun resolveRects(
        move: Move,
        r: BoardRegions,
        depths: IntArray
    ): ResolvedRects? {
        fun tabTop(col: Int): Rect = r.tableauTopRect(col, depths.getOrElse(col) { 1 })
        fun tabAt(col: Int, cardIndex: Int): Rect = r.tableauCardRect(col, cardIndex)
        fun isEmptyCol(col: Int): Boolean = depths.getOrElse(col) { 0 } <= 0

        return when (move) {
            is Move.DrawStock -> ResolvedRects(r.stock, r.waste, 1, false, false)
            is Move.WasteToTableau -> ResolvedRects(
                r.wasteTopRect(), tabTop(move.toColumn), 1, false, isEmptyCol(move.toColumn)
            )
            is Move.WasteToFoundation ->
                ResolvedRects(r.wasteTopRect(), r.foundations[move.toFoundation], 1, true, false)
            is Move.TableauToFoundation -> ResolvedRects(
                tabTop(move.fromColumn), r.foundations[move.toFoundation], 1, true, false
            )
            is Move.TableauToTableau -> {
                // Grab the visual top by live depth for single-card moves.
                // fromCardIndex can lag behind real cascade depth when CV undercounts.
                val fromDepth = depths.getOrElse(move.fromColumn) { 1 }.coerceAtLeast(1)
                val grabIndex = if (move.count > 1) {
                    move.fromCardIndex.coerceIn(0, fromDepth - 1)
                } else {
                    fromDepth - 1
                }
                android.util.Log.i(
                    TAG,
                    "TT grab col=${move.fromColumn} fromIdx=${move.fromCardIndex} " +
                        "depth=$fromDepth grabIndex=$grabIndex count=${move.count}"
                )
                ResolvedRects(
                    tabAt(move.fromColumn, grabIndex),
                    tabTop(move.toColumn),
                    move.count.coerceAtLeast(1),
                    false,
                    isEmptyCol(move.toColumn)
                )
            }
            is Move.FoundationToTableau -> ResolvedRects(
                r.foundations[move.fromFoundation],
                tabTop(move.toColumn),
                1,
                false,
                isEmptyCol(move.toColumn)
            )
        }
    }

    private fun publishTrail(plan: GesturePlan, points: List<PointF>, regions: BoardRegions) {
        val service = BotAccessibilityService.instance ?: return
        DebugOverlayService.publishGesture(
            service,
            GestureTrail(
                startX = plan.startX,
                startY = plan.startY,
                endX = plan.endX,
                endY = plan.endY,
                pathPoints = points.map { it.x to it.y },
                frameWidth = regions.frameWidth,
                frameHeight = regions.frameHeight,
                screenMapped = true
            )
        )
    }

    private fun logPlan(plan: GesturePlan, move: Move, attempt: Int) {
        Log.i(
            TAG,
            "Plan $move attempt=$attempt stack=${plan.stackCount} " +
                "START=(${plan.startX.toInt()},${plan.startY.toInt()}) " +
                "END=(${plan.endX.toInt()},${plan.endY.toInt()}) " +
                "src=${plan.sourceRect.flattenToString()} dst=${plan.targetRect.flattenToString()} " +
                "tapOnly=${plan.useTapOnly} foundationDrop=${plan.targetIsFoundation} " +
                "emptyDrop=${plan.targetIsEmpty}"
        )
        // #region agent log
        com.solitare.game.controller.AgentDebugLog.log(
            "HT",
            "GestureExecutor.logPlan",
            "tt_or_drag_plan",
            mapOf(
                "move" to move.toString(),
                "attempt" to attempt,
                "sx" to plan.startX,
                "sy" to plan.startY,
                "ex" to plan.endX,
                "ey" to plan.endY,
                "src" to plan.sourceRect.flattenToString(),
                "dst" to plan.targetRect.flattenToString(),
                "foundationDrop" to plan.targetIsFoundation,
                "emptyDrop" to plan.targetIsEmpty
            )
        )
        // #endregion
    }

    private fun logResult(result: GestureResult, move: Move) {
        val status = when {
            result.verifiedMove == true -> "VERIFIED_OK"
            result.verifiedMove == false -> "VERIFIED_FAIL"
            result.success -> "DISPATCH_OK"
            else -> "DISPATCH_FAIL"
        }
        Log.i(
            TAG,
            "Gesture $status method=${result.method} move=$move attempt=${result.retryAttempt} " +
                "START=(${result.startX.toInt()},${result.startY.toInt()}) " +
                "END=(${result.endX.toInt()},${result.endY.toInt()}) " +
                "dur=${result.durationMs}ms hold=${result.holdMs}ms stack=${result.stackCount}"
        )
        BotLogger.gestureDrag(
            move = move.toString(),
            method = result.method,
            startX = result.startX,
            startY = result.startY,
            endX = result.endX,
            endY = result.endY,
            durationMs = result.durationMs,
            holdMs = result.holdMs,
            attempt = result.retryAttempt,
            success = result.success,
            stackCount = result.stackCount
        )
    }

    companion object {
        private const val TAG = "GestureExecutor"
        /** Switch to tap-tap fallback starting at this 0-based attempt (attempt 3 of 4). */
        private const val TAP_FALLBACK_AFTER_ATTEMPT = 3
    }
}
