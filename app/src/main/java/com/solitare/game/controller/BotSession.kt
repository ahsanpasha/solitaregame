package com.solitare.game.controller

import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import com.solitare.game.automation.AutoPlaySpeed
import com.solitare.game.automation.GestureExecutor
import com.solitare.game.automation.HumanTiming
import com.solitare.game.automation.MoveVerifier
import com.solitare.game.capture.ScreenCaptureService
import com.solitare.game.game.BoardState
import com.solitare.game.game.Move
import com.solitare.game.game.SolitaireEngine
import com.solitare.game.solver.KlondikeSolver
import com.solitare.game.vision.CashVisionEngine
import com.solitare.game.vision.ConfidenceGate
import com.solitare.game.vision.VictoryDetector
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * External Solitaire Cash automation loop:
 * capture → board-ready → recognize → confidence check → solve → gesture → verify → …
 * On win: detect Submit → tap → stop (never starts a new game).
 */
object BotSession {

    enum class FinishReason {
        WON_SUBMITTED, STUCK, STOPPED, VERIFY_FAILED, MAX_MOVES, NO_FRAME,
        LOW_CONFIDENCE, FAILSAFE, TEMPLATES_INVALID
    }

    @Volatile
    var isRunning: Boolean = false
        private set

    @Volatile
    var lastStatus: String = "Idle"
        private set

    private var job: Job? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val timing = HumanTiming()
    private val gestures = GestureExecutor(timing)
    private val engine = SolitaireEngine()
    private val solver = KlondikeSolver(engine)
    /** Moves that verified NO_CHANGE/MISMATCH this session — do not retry. */
    private val failedMoveKeys = mutableSetOf<String>()

    fun setSpeed(speed: AutoPlaySpeed) {
        timing.speedMultiplier = speed.multiplier
        gestures.setSpeed(speed)
    }

    fun start(context: Context, speed: AutoPlaySpeed, onStatus: (String, Boolean) -> Unit) {
        if (isRunning) return
        isRunning = true
        setSpeed(speed)
        solver.reset()
        failedMoveKeys.clear()
        job = scope.launch {
            val appCtx = context.applicationContext
            BotLogger.init(appCtx)
            // #region agent log
            AgentDebugLog.init(appCtx.filesDir)
            AgentDebugLog.log(
                "H0",
                "BotSession.start",
                "session_start",
                mapOf("speed" to speed.label)
            )
            // #endregion
            BotLogger.sessionStart(speed.label)
            val vision = CashVisionEngine(appCtx)
            vision.clearLayoutLocks()
            val victoryDetector = VictoryDetector(appCtx)
            try {
                if (!vision.ensureTemplates()) {
                    BotLogger.error("Templates incomplete")
                    finish(FinishReason.TEMPLATES_INVALID, "Templates incomplete", onStatus)
                    return@launch
                }
                val hasCapture = ScreenCaptureService.frameProvider()?.isReady() == true
                if (grabFrame() == null) {
                    finish(
                        FinishReason.NO_FRAME,
                        "No screen capture — open bot setup, tap step 3 (screen capture), then retry",
                        onStatus
                    )
                    return@launch
                }
                if (!hasCapture) {
                    onStatus("Tip: grant screen capture (setup step 3) for best detection", true)
                }
                val templateValidation = vision.validateTemplatesDetailed()
                BotLogger.templateValidation(templateValidation.valid, templateValidation.message)
                if (!templateValidation.valid) {
                    finish(
                        FinishReason.TEMPLATES_INVALID,
                        "Missing templates — ${templateValidation.message}",
                        onStatus
                    )
                    return@launch
                }
                if (!templateValidation.productionReady) {
                    onStatus("Warning: synthetic templates — add real PNGs", true)
                    BotLogger.error(templateValidation.message)
                }
                BotLogger.templatesLoaded(
                    if (vision.usingRealTemplates) "assets" else "synthetic",
                    if (vision.usingRealTemplates) 52 else 0,
                    vision.templatesReady(),
                    if (vision.usingRealTemplates) 0 else 52
                )
                onStatus("Waiting for board…", true)
                lastStatus = "Waiting for board…"

                var state: BoardState? = null
                var regions = vision.analyze(
                    grabFrame() ?: run {
                        finish(FinishReason.NO_FRAME, "No screen frame", onStatus)
                        return@launch
                    },
                    null
                ).ready.regions
                var depths = IntArray(7)
                var moves = 0
                var consecutiveFailures = 0
                val visited = mutableSetOf<String>()
                var waitAttempts = 0
                var exploreDraws = 0
                var lastRecognized: com.solitare.game.bridge.RecognizedBoard? = null

                // Phase 1: wait until board ready (soft lock after a few confidence retries)
                while (isActive && isRunning) {
                    val frame = grabFrame()
                    if (frame == null) {
                        onStatus("No frame — enable capture/a11y", true)
                        delay(700)
                        continue
                    }
                    val snap = withContext(Dispatchers.Default) { vision.analyze(frame, state) }
                    frame.recycle()
                    snap.recognized?.let { vision.publishDebugOverlay(appCtx, it) }

                    val r = snap.ready
                    if (!r.boardReady) {
                        waitAttempts = 0
                        val msg =
                            "Waiting… cols=${r.tableauColumnsVisible}/7 " +
                                "stock=${if (r.stockVisible) "OK" else "no"} " +
                                "found=${r.foundationsPresent}/4 " +
                                "fit=${(r.confidence * 100).toInt()}%"
                        lastStatus = msg
                        onStatus(msg, true)
                        delay(400)
                        continue
                    }

                    waitAttempts++
                    val decision = snap.confidenceDecision
                    val avg = snap.recognized?.averageConfidence ?: 0f
                    val faceUps = snap.recognized?.faceUpCount ?: 0
                    val layoutFit = snap.recognized?.layoutFitScore ?: 0f
                    // Never stall forever: once geometry is ready, lock after a few frames
                    // even if template match is weak (bundled art ≠ live Cash skin).
                    val forceLock = snap.boardState != null && (
                        waitAttempts >= 3 ||
                            (layoutFit >= 0.22f && waitAttempts >= 2) ||
                            (faceUps >= 2 && layoutFit >= 0.20f && waitAttempts >= 1)
                        )
                    if (decision?.action == ConfidenceGate.Action.RETRY && !forceLock) {
                        BotLogger.recognitionRetry(waitAttempts, avg)
                        onStatus(
                            "Board seen · conf=${(avg * 100).toInt()}% — refining… ($waitAttempts)",
                            true
                        )
                        delay(280)
                        continue
                    }
                    if (forceLock && decision?.action == ConfidenceGate.Action.RETRY) {
                        BotLogger.confidenceLow(avg, ConfidenceGate.MIN_AVERAGE_CONFIDENCE, "force_lock")
                        Log.i(
                            "BotSession",
                            "FORCE_LOCK attempts=$waitAttempts faceUp=$faceUps " +
                                "fit=${(layoutFit * 100).toInt()}% conf=${(avg * 100).toInt()}%"
                        )
                    }

                    state = snap.boardState
                    if (state == null) {
                        onStatus("Board geometry OK — mapping failed, retry…", true)
                        delay(400)
                        continue
                    }
                    val knownFaces = snap.recognized?.faceUpCount ?: 0
                    if (knownFaces == 0) {
                        BotLogger.confidenceLow(avg, ConfidenceGate.MIN_AVERAGE_CONFIDENCE, "no_face_up")
                        onStatus(
                            "Board locked but 0 face-ups read (conf=${(avg * 100).toInt()}%) — retrying…",
                            true
                        )
                        delay(450)
                        continue
                    }
                    regions = snap.ready.regions
                    depths = snap.tableauDepths
                    snap.recognized?.let { rec ->
                        BotLogger.boardReady(rec.faceUpCount, rec.averageConfidence)
                        BotLogger.calibration(rec.calibrationUsedAuto, rec.calibrationConfidence)
                        BotLogger.cardsRead(rec)
                        lastRecognized = rec
                    }
                    onStatus(
                        "Board ready · fit=${((snap.recognized?.layoutFitScore ?: 0f) * 100).toInt()}% · " +
                            "face-up=${snap.recognized?.faceUpCount ?: 0} · " +
                            "conf=${((snap.recognized?.averageConfidence ?: 0f) * 100).toInt()}%",
                        true
                    )
                    break
                }

                if (state == null) {
                    finish(FinishReason.STOPPED, "Stopped before board ready", onStatus)
                    return@launch
                }

                // Phases 3–6: solve → gesture → verify loop
                while (isActive && isRunning) {
                    var current = state!!

                    // Only submit after the solver board is actually won.
                    // At move 0, also require Submit UI — initial CV can hallucinate full foundations.
                    if (current.isWon()) {
                        val confirmedUi = moves > 0 || victoryUiPresent(victoryDetector)
                        if (confirmedUi) {
                            handleVictorySubmit(victoryDetector, onStatus)
                            return@launch
                        }
                        onStatus("Ignoring false win at start — playing…", true)
                    }

                    // Failed draws used to re-enter with the same fingerprint and false-trigger stuck.

                    // Pre-move: confidence check + smart recognition refresh
                    var lastAvgConf = 0f
                    var refreshFrame = grabFrame()
                    if (refreshFrame != null) {
                        val refreshSnap = withContext(Dispatchers.Default) {
                            vision.analyze(refreshFrame, current)
                        }
                        refreshFrame.recycle()
                        refreshSnap.recognized?.let { vision.publishDebugOverlay(appCtx, it) }
                        lastAvgConf = refreshSnap.recognized?.averageConfidence ?: 0f

                        val layoutFit = refreshSnap.recognized?.layoutFitScore ?: 0f
                        val decision = refreshSnap.confidenceDecision
                        if (decision != null && layoutFit < 0.30f) {
                            when (decision.action) {
                                ConfidenceGate.Action.RETRY -> {
                                    BotLogger.confidenceLow(
                                        decision.averageConfidence,
                                        ConfidenceGate.MIN_AVERAGE_CONFIDENCE,
                                        "retry"
                                    )
                                    var retried = false
                                    repeat(ConfidenceGate.MAX_RECOGNITION_RETRIES) { attempt ->
                                        delay(350)
                                        val retryFrame = grabFrame() ?: return@repeat
                                        val retrySnap = withContext(Dispatchers.Default) {
                                            vision.retryRecognition(retryFrame, current)
                                        }
                                        retryFrame.recycle()
                                        BotLogger.recognitionRetry(attempt + 2, decision.averageConfidence)
                                        if (retrySnap.confidenceDecision?.action != ConfidenceGate.Action.RETRY &&
                                            retrySnap.boardState != null
                                        ) {
                                            state = retrySnap.boardState
                                            regions = retrySnap.ready.regions
                                            depths = retrySnap.tableauDepths
                                            current = state!!
                                            retried = true
                                            return@repeat
                                        }
                                    }
                                    if (!retried) {
                                        onStatus("Low CV confidence — pausing", true)
                                        delay(800)
                                        continue
                                    }
                                }
                                ConfidenceGate.Action.PAUSE -> {
                                    val layoutOk = (refreshSnap.recognized?.layoutFitScore ?: 0f) >= 0.32f
                                    if (layoutOk && decision.averageConfidence >= 0.28f) {
                                        /* layout OK — continue */
                                    } else {
                                    BotLogger.confidenceLow(
                                        decision.averageConfidence,
                                        ConfidenceGate.AUTO_PAUSE_THRESHOLD,
                                        "auto_pause"
                                    )
                                    onStatus(
                                        "CV pause conf=${(decision.averageConfidence * 100).toInt()}% — waiting…",
                                        true
                                    )
                                    delay(900)
                                    continue
                                    }
                                }
                                ConfidenceGate.Action.SKIP_MOVE -> {
                                    BotLogger.confidenceLow(
                                        decision.averageConfidence,
                                        ConfidenceGate.MIN_FACE_UP_CONFIDENCE,
                                        "skip"
                                    )
                                    onStatus("Uncertain cards — waiting…", true)
                                    delay(600)
                                    continue
                                }
                                ConfidenceGate.Action.PROCEED -> { /* continue below */ }
                            }
                        }

                        // Always adopt the latest CV board — do not block on card mismatch.
                        val recognized = refreshSnap.recognized
                        if (recognized != null && refreshSnap.boardState != null) {
                            BotLogger.cardsRead(recognized)
                            logPlayableBoard(refreshSnap.boardState!!)
                            lastRecognized = recognized
                            state = refreshSnap.boardState
                            current = state!!
                            regions = refreshSnap.ready.regions
                            depths = refreshSnap.tableauDepths
                        }
                    }

                    delay(timing.thinkMs())
                    timing.maybeMicroPauseMs().takeIf { it > 0 }?.let { delay(it) }

                    val move = chooseMove(current, lastRecognized, exploreDraws)
                    if (move is Move.DrawStock) exploreDraws++
                    else if (move != null && move !is Move.DrawStock) exploreDraws = 0

                    if (move == null) {
                        OverlayService.instance?.updateNextMove(null)
                        finish(FinishReason.STUCK, "No Moves Available", onStatus)
                        return@launch
                    }

                    val hint = move.formatHint()
                    OverlayService.instance?.updateNextMove(hint)
                    onStatus("Next: $hint", true)

                    val expected = engine.apply(current, move)
                    if (expected == null) {
                        OverlayService.instance?.updateNextMove(null)
                        finish(FinishReason.STUCK, "Illegal move", onStatus)
                        return@launch
                    }

                    BotLogger.moveAttempt(moves + 1, move, lastAvgConf)

                    val applied = executeWithRetry(
                        current, move, expected, regions, depths, vision, appCtx, onStatus
                    )
                    if (applied == null) {
                        consecutiveFailures++
                        // Only blacklist card-to-card moves. DrawStock taps often
                        // verify-flake while the game did change — never block drawing.
                        if (move !is Move.DrawStock) {
                            failedMoveKeys.add(move.toString())
                            // #region agent log
                            AgentDebugLog.log(
                                "HB",
                                "BotSession.moveFail",
                                "blacklist_move",
                                mapOf(
                                    "move" to move.toString(),
                                    "failedCount" to failedMoveKeys.size
                                )
                            )
                            // #endregion
                        }
                        BotLogger.moveFailure(moves + 1, move, "verify failed ($consecutiveFailures)")
                        if (consecutiveFailures >= MAX_CONSECUTIVE_FAILURES) {
                            BotLogger.failsafeTriggered("$consecutiveFailures consecutive failures")
                            finish(FinishReason.FAILSAFE, "Too many failed moves — stopped", onStatus)
                            return@launch
                        }
                        // Re-recognize live board and skip this move
                        val resyncFrame = grabFrame()
                        if (resyncFrame != null) {
                            val resync = withContext(Dispatchers.Default) {
                                vision.analyze(resyncFrame, current)
                            }
                            resyncFrame.recycle()
                            resync.boardState?.let {
                                state = it
                                regions = resync.ready.regions
                                depths = resync.tableauDepths
                            }
                        }
                        onStatus("Move failed — re-synced, skipping", true)
                        delay(timing.betweenMovesMs())
                        continue
                    }

                    consecutiveFailures = 0
                    state = applied.first
                    regions = applied.second
                    depths = applied.third
                    val visibleFp = state!!.visibleFingerprint()
                    if (!visited.add(visibleFp) && moves > 2) {
                        BotLogger.failsafeTriggered("loop detected")
                        finish(FinishReason.STUCK, "Loop detected — stuck", onStatus)
                        return@launch
                    }
                    solver.markVisited(state!!)
                    moves++
                    BotLogger.moveSuccess(moves, move, state!!.foundationCount())
                    lastStatus = "Move #$moves OK · F=${state!!.foundationCount()}"
                    onStatus(lastStatus, true)
                    OverlayService.instance?.updateNextMove(null)

                    if (state!!.isWon()) {
                        handleVictorySubmit(victoryDetector, onStatus)
                        return@launch
                    }
                    if (moves >= 450) {
                        finish(FinishReason.MAX_MOVES, "Move limit", onStatus)
                        return@launch
                    }
                    delay(timing.betweenMovesMs())
                }
            } catch (t: Throwable) {
                Log.e(TAG, "BotSession error", t)
                BotLogger.error(t.message ?: "unknown")
                finish(FinishReason.STOPPED, "Error: ${t.message}", onStatus)
            } finally {
                vision.release()
                victoryDetector.release()
            }
        }
    }

    fun stop() {
        isRunning = false
        job?.cancel()
        job = null
        BotLogger.sessionEnd("user_stop")
    }

    private suspend fun handleVictorySubmit(
        victoryDetector: VictoryDetector,
        onStatus: (String, Boolean) -> Unit
    ) {
        onStatus("Victory — looking for Submit…", true)
        repeat(6) {
            val frame = grabFrame() ?: return@repeat
            val vic = victoryDetector.detect(frame)
            frame.recycle()
            val btn = vic.submitButton
            if (btn != null) {
                BotLogger.victory(true, vic.method)
                gestures.tapScreen(btn.exactCenterX(), btn.exactCenterY())
                delay(timing.betweenMovesMs())
                finish(FinishReason.WON_SUBMITTED, "Submit tapped — stopped", onStatus)
                return
            }
            delay(400)
        }
        val f = grabFrame()
        if (f != null) {
            gestures.tapScreen(f.width / 2f, f.height * 0.78f)
            f.recycle()
            BotLogger.victory(false, "fallback_tap")
            delay(timing.betweenMovesMs())
        }
        finish(FinishReason.WON_SUBMITTED, "Win — Submit attempted, stopped", onStatus)
    }

    /** True only when Submit UI is actually on screen (not gold chrome / ads). */
    private suspend fun victoryUiPresent(victoryDetector: VictoryDetector): Boolean {
        val frame = grabFrame() ?: return false
        return try {
            val vic = victoryDetector.detect(frame)
            vic.submitButton != null &&
                vic.confidence >= 0.75f &&
                vic.method != "color" // color alone is too weak at game start
        } finally {
            frame.recycle()
        }
    }

    private suspend fun executeWithRetry(
        before: BoardState,
        move: Move,
        expected: BoardState,
        regions: com.solitare.game.vision.BoardRegions,
        depths: IntArray,
        vision: CashVisionEngine,
        appCtx: Context,
        onStatus: (String, Boolean) -> Unit
    ): Triple<BoardState, com.solitare.game.vision.BoardRegions, IntArray>? {
        repeat(MAX_RETRIES + 1) { attempt ->
            if (attempt > 0) BotLogger.gestureRetry(attempt)
            Log.i(TAG, "Executing move $move (attempt $attempt)")
            Log.i(TAG, "Depths for columns: ${depths.joinToString()}")
            // #region agent log
            val col0 = regions.tableau.firstOrNull()
            AgentDebugLog.log(
                "HB",
                "BotSession.execute",
                "pre_gesture",
                mapOf(
                    "move" to move.toString(),
                    "attempt" to attempt,
                    "depths" to depths.joinToString(),
                    "tableauTopY" to (col0?.top ?: -1),
                    "col0" to (col0?.let { "${it.left},${it.top},${it.right},${it.bottom}" } ?: "null"),
                    "holdFloorMs" to 650,
                    "gestureExpect" to if (move is Move.DrawStock) "tap" else "drag_nonzero_hold"
                )
            )
            // #endregion
            val adaptive = GestureExecutor.AdaptiveRetryProfile.forAttempt(attempt)
            val gestureResult = gestures.performDetailed(
                move, regions, depths, retryAttempt = attempt, adaptive = adaptive
            )
            if (!gestureResult.success) {
                onStatus("Gesture dispatch failed — retry", true)
                delay(timing.betweenMovesMs() / 2)
                return@repeat
            }
            delay(gestures.postDragVerifyWaitMs())

            val frame = grabFrame()
            if (frame == null) {
                delay(300)
                return@repeat
            }
            val snap = withContext(Dispatchers.Default) { vision.analyze(frame, expected) }
            frame.recycle()
            snap.recognized?.let { vision.publishDebugOverlay(appCtx, it) }

            val after = snap.boardState
            if (after == null || !snap.ready.boardReady) {
                onStatus("Re-sync: board not ready — retry", true)
                delay(timing.betweenMovesMs() / 2)
                return@repeat
            }

            Log.i(TAG, "Verify: before.visibleFingerprint=${before.visibleFingerprint()}")
            Log.i(TAG, "Verify: expected.visibleFingerprint=${expected.visibleFingerprint()}")
            Log.i(TAG, "Verify: after.visibleFingerprint=${after.visibleFingerprint()}")

            // #region agent log
            val fBefore = before.foundationCount()
            val fAfter = after.foundationCount()
            val fExpected = expected.foundationCount()
            val foundationOk = fAfter == fExpected && fAfter != fBefore
            val stockDelta = after.stock.size - before.stock.size
            AgentDebugLog.log(
                "HC",
                "BotSession.verify",
                "verify_visible",
                mapOf(
                    "move" to move.toString(),
                    "attempt" to attempt,
                    "result" to "pending",
                    "fBefore" to fBefore,
                    "fAfter" to fAfter,
                    "fExpected" to fExpected,
                    "foundationProgress" to foundationOk,
                    "stockBefore" to before.stock.size,
                    "stockAfter" to after.stock.size,
                    "stockDelta" to stockDelta,
                    "beforeVis" to before.visibleFingerprint(),
                    "expectedVis" to expected.visibleFingerprint(),
                    "afterVis" to after.visibleFingerprint(),
                    "gesture" to gestureResult.method,
                    "sx" to gestureResult.startX,
                    "sy" to gestureResult.startY,
                    "ex" to gestureResult.endX,
                    "ey" to gestureResult.endY
                )
            )
            // #endregion

            val result = MoveVerifier.verifyVisible(before, expected, after, move, engine)
            Log.i(TAG, "Verification result: $result")
            // #region agent log
            AgentDebugLog.log(
                "HC",
                "BotSession.verifyResult",
                "verify_result",
                mapOf(
                    "move" to move.toString(),
                    "result" to result.name,
                    "foundationProgress" to foundationOk,
                    "wouldAcceptIfFoundationOnly" to (foundationOk || fAfter == fExpected)
                )
            )
            // #endregion
            BotLogger.moveVerify(
                move = move.toString(),
                result = result.name,
                method = gestureResult.method,
                attempt = attempt,
                startX = gestureResult.startX,
                startY = gestureResult.startY,
                endX = gestureResult.endX,
                endY = gestureResult.endY,
                durationMs = gestureResult.durationMs
            )
            when (result) {
                MoveVerifier.Result.OK ->
                    return Triple(after, snap.ready.regions, snap.tableauDepths)
                MoveVerifier.Result.NO_CHANGE -> {
                    onStatus("Retrying move…", true)
                }
                MoveVerifier.Result.MISMATCH, MoveVerifier.Result.INVALID -> {
                    // Do not treat unrelated CV churn as a successful move.
                    onStatus("Move verify failed — retry", true)
                }
            }
            delay(timing.betweenMovesMs() / 2)
        }
        return null
    }

    private fun logPlayableBoard(board: BoardState) {
        val tops = board.tableau.mapIndexed { i, col ->
            val top = col.lastOrNull()
            "T${i + 1}=${top?.let { if (it.faceUp) it.toString() else "↓" } ?: "empty"}"
        }.joinToString(" ")
        val waste = board.waste.lastOrNull()?.let { if (it.faceUp) it.toString() else "↓" } ?: "empty"
        Log.i(
            TAG,
            "PLAYABLE F=${board.foundationCount()} W=$waste stock=${board.stock.size} | $tops"
        )
        BotLogger.info(
            "PLAYABLE F=${board.foundationCount()} W=$waste stock=${board.stock.size} | $tops"
        )
    }

    /**
     * Strategy: draw while CV waste is empty / few tops known, then play solver moves.
     * Never stop after a single draw when the waste pile still isn't visible to CV.
     */
    private fun chooseMove(
        board: BoardState,
        recognized: com.solitare.game.bridge.RecognizedBoard?,
        exploreDraws: Int
    ): Move? {
        val minConf = com.solitare.game.bridge.BoardMapper.MIN_PLAYABLE_CONF
        val unknownTops = recognized?.tableau?.count { col ->
            col.isNotEmpty() && (!col.last().isKnownFaceUp || col.last().confidence < minConf)
        } ?: board.tableau.count { it.isNotEmpty() && !it.last().faceUp }

        val playableTops = recognized?.tableau?.count { col ->
            col.isNotEmpty() && col.last().isKnownFaceUp && col.last().confidence >= minConf
        } ?: board.tableau.count { it.isNotEmpty() && it.last().faceUp }

        val cvWasteEmpty = recognized?.effectiveWasteCards.isNullOrEmpty()
        val stockHasCards = board.stock.isNotEmpty() &&
            (recognized == null || recognized.stockIsPresent)
        val maxExplore = 8

        Log.i(
            TAG,
            "chooseMove stock=${board.stock.size} waste=${board.waste.size} " +
                "cvWasteEmpty=$cvWasteEmpty playableTops=$playableTops unknownTops=$unknownTops " +
                "explore=$exploreDraws"
        )

        // #region agent log
        val cvTops = recognized?.tableau?.mapIndexed { i, col ->
            val t = col.lastOrNull()
            "T${i + 1}=${t?.labelWithConf() ?: "empty"}"
        }?.joinToString(" ") ?: "no_cv"
        val boardTops = board.tableau.mapIndexed { i, col ->
            val t = col.lastOrNull()
            "T${i + 1}=${t?.let { if (it.faceUp) it.toString() else "↓" } ?: "empty"}"
        }.joinToString(" ")
        // #endregion

        // Phase 1 — draw only while waste isn't visible and we lack playable tops.
        if (stockHasCards && exploreDraws < maxExplore) {
            val needDraw = cvWasteEmpty && (playableTops < 2 || unknownTops >= 2)
            if (needDraw && engine.apply(board, Move.DrawStock) != null) {
                Log.i(TAG, "Explore draw #$exploreDraws (cvWasteEmpty=$cvWasteEmpty playable=$playableTops)")
                // #region agent log
                AgentDebugLog.log(
                    "HD",
                    "BotSession.chooseMove",
                    "chose_draw",
                    mapOf(
                        "reason" to "explore",
                        "needDraw" to needDraw,
                        "cvTops" to cvTops,
                        "boardTops" to boardTops,
                        "explore" to exploreDraws
                    )
                )
                // #endregion
                return Move.DrawStock
            }
        }

        val move = solver.getNextMove(board)

        // Empty stock + non-empty waste → recycle (tap empty stock pile). Do NOT
        // treat that as the old "phantom stock" reject.
        val canRecycle = !stockHasCards &&
            board.waste.isNotEmpty() &&
            engine.apply(board, Move.DrawStock) != null

        if (move != null && move.toString() in failedMoveKeys) {
            Log.i(TAG, "Skip blacklisted move $move")
            // #region agent log
            AgentDebugLog.log(
                "HB",
                "BotSession.chooseMove",
                "skip_blacklisted",
                mapOf("move" to move.toString())
            )
            // #endregion
            if (stockHasCards && exploreDraws < maxExplore &&
                engine.apply(board, Move.DrawStock) != null
            ) {
                return Move.DrawStock
            }
            if (canRecycle) return Move.DrawStock
            return null
        }

        if (move is Move.DrawStock && !stockHasCards) {
            if (canRecycle) {
                Log.i(TAG, "Recycle waste → stock (CV stock empty, waste=${board.waste.size})")
                // #region agent log
                AgentDebugLog.log(
                    "HD",
                    "BotSession.chooseMove",
                    "chose_draw",
                    mapOf(
                        "reason" to "recycle_waste",
                        "wasteSize" to board.waste.size,
                        "boardTops" to boardTops
                    )
                )
                // #endregion
                return Move.DrawStock
            }
            Log.i(TAG, "Reject DrawStock — CV stock empty and nothing to recycle")
            // #region agent log
            AgentDebugLog.log(
                "HD",
                "BotSession.chooseMove",
                "reject_draw",
                mapOf("reason" to "stock_absent", "boardTops" to boardTops)
            )
            // #endregion
            return null
        }

        if (move is Move.TableauToFoundation && recognized != null) {
            val top = recognized.tableau.getOrNull(move.fromColumn)?.lastOrNull()
            val boardTop = board.tableau.getOrNull(move.fromColumn)?.lastOrNull()
            val identityMatch = top != null && boardTop != null && top.isKnownFaceUp &&
                boardTop.faceUp && top.rank == boardTop.rank && top.suit == boardTop.suit
            // Playable floor is MIN_PLAYABLE_CONF (0.28). Old 0.45 gate blocked real
            // builds like 3♣(38%) after A♣/2♣ and forced endless DrawStock instead of drag.
            val weak = !identityMatch || (top?.confidence ?: 0f) < minConf
            // #region agent log
            AgentDebugLog.log(
                "HA",
                "BotSession.chooseMove",
                "foundation_candidate",
                mapOf(
                    "move" to move.toString(),
                    "cvTop" to (top?.labelWithConf() ?: "null"),
                    "boardTop" to (boardTop?.toString() ?: "null"),
                    "identityMatch" to identityMatch,
                    "weak" to weak,
                    "minConf" to minConf,
                    "cvConf" to (top?.confidence ?: -1f)
                )
            )
            // #endregion
            if (weak) {
                Log.i(TAG, "Skip weak/mismatched foundation source (cv=${top?.labelWithConf()} board=$boardTop)")
                if (stockHasCards && exploreDraws < maxExplore &&
                    engine.apply(board, Move.DrawStock) != null
                ) {
                    return Move.DrawStock
                }
                if (canRecycle) return Move.DrawStock
                return null
            }
        }

        if (move is Move.TableauToTableau && recognized != null) {
            val top = recognized.tableau.getOrNull(move.fromColumn)?.lastOrNull()
            val boardTop = board.tableau.getOrNull(move.fromColumn)?.lastOrNull()
            val dest = recognized.tableau.getOrNull(move.toColumn)?.lastOrNull()
            val destEmpty = board.tableau.getOrNull(move.toColumn).isNullOrEmpty()
            val identityMatch = top != null && boardTop != null && top.isKnownFaceUp &&
                boardTop.faceUp && top.rank == boardTop.rank && top.suit == boardTop.suit
            // Asymmetric gate: high-confidence source can target slightly weaker dest
            // (8♣@96% → 9♥@39% was skipped at 0.40 and never dragged).
            val ttMinSource = 0.40f
            val ttMinDest = if ((top?.confidence ?: 0f) >= 0.70f) 0.34f else 0.40f
            val destOk = destEmpty ||
                (dest != null && dest.isKnownFaceUp && dest.confidence >= ttMinDest)
            val sourceOk = top != null && top.isKnownFaceUp && top.confidence >= ttMinSource
            // #region agent log
            AgentDebugLog.log(
                "HA",
                "BotSession.chooseMove",
                "tableau_candidate",
                mapOf(
                    "move" to move.toString(),
                    "cvTop" to (top?.labelWithConf() ?: "null"),
                    "boardTop" to (boardTop?.toString() ?: "null"),
                    "cvDest" to (dest?.labelWithConf() ?: if (destEmpty) "empty" else "null"),
                    "identityMatch" to identityMatch,
                    "destOk" to destOk,
                    "sourceOk" to sourceOk,
                    "ttMinDest" to ttMinDest,
                    "ttMinSource" to ttMinSource
                )
            )
            // #endregion
            if (!identityMatch || !destOk || !sourceOk) {
                Log.i(
                    TAG,
                    "Skip tableau move (match=$identityMatch destOk=$destOk sourceOk=$sourceOk " +
                        "cv=${top?.labelWithConf()} dest=${dest?.labelWithConf()})"
                )
                if (stockHasCards && exploreDraws < maxExplore &&
                    engine.apply(board, Move.DrawStock) != null
                ) {
                    return Move.DrawStock
                }
                if (canRecycle) return Move.DrawStock
                return null
            }
        }

        // Last resort: draw if stock has cards, or recycle if stock empty + waste.
        if (move == null && exploreDraws < maxExplore &&
            engine.apply(board, Move.DrawStock) != null
        ) {
            if (stockHasCards || canRecycle) {
                Log.i(
                    TAG,
                    "Solver empty — ${if (stockHasCards) "draw" else "recycle"} " +
                        "(explore=$exploreDraws)"
                )
                // #region agent log
                AgentDebugLog.log(
                    "HD",
                    "BotSession.chooseMove",
                    "chose_draw",
                    mapOf(
                        "reason" to if (stockHasCards) "solver_null" else "recycle_waste",
                        "explore" to exploreDraws,
                        "boardTops" to boardTops
                    )
                )
                // #endregion
                return Move.DrawStock
            }
        }

        // #region agent log
        AgentDebugLog.log(
            "HD",
            "BotSession.chooseMove",
            "chose_move",
            mapOf(
                "move" to (move?.toString() ?: "null"),
                "cvTops" to cvTops,
                "boardTops" to boardTops,
                "playableTops" to playableTops,
                "methodHint" to if (move is Move.DrawStock) "tap" else "drag"
            )
        )
        // #endregion
        return move
    }

    private fun finish(reason: FinishReason, message: String, onStatus: (String, Boolean) -> Unit) {
        isRunning = false
        lastStatus = message
        OverlayService.instance?.updateNextMove(null)
        onStatus(message, false)
        OverlayService.instance?.setRunningUi(false)
        BotLogger.sessionEnd("$reason: $message")
        Log.i(TAG, "Finished $reason: $message")
    }

    private suspend fun grabFrame(): Bitmap? {
        ScreenCaptureService.frameProvider()?.latestFrame()?.let { return it.bitmap }
        val a11y = BotAccessibilityService.instance ?: return null
        a11y.captureScreenshot()?.let { return it }
        return a11y.latestFrame()?.bitmap
    }

    private const val TAG = "BotSession"
    /** 4 attempts (0..3): longer hold/slower drag each time; tap-tap on last. */
    private const val MAX_RETRIES = 3
    private const val MAX_CONSECUTIVE_FAILURES = 10
}
