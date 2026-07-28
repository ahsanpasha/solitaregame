package com.solitare.game.automation

import android.util.Log
import com.solitare.game.game.BoardState
import com.solitare.game.game.Move
import com.solitare.game.game.SolitaireEngine
import com.solitare.game.solver.KlondikeSolver
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Core auto-play feedback loop (in-app only):
 *
 * 1. Read BoardState
 * 2. Compute next move
 * 3. Animate move (GameBoardView)
 * 4. Update state
 * 5. Wait (HumanTiming)
 * 6. Verify state change
 * 7. Repeat
 *
 * Optional [observeBoardFromVision] for internal CV verification (same app surface only).
 */
class AutoPlayController(
    private val scope: CoroutineScope,
    private val engine: SolitaireEngine,
    private val solver: KlondikeSolver,
    private val timing: HumanTiming = HumanTiming(),
    private val onStateChanged: (board: BoardState, countMove: Boolean) -> Unit,
    /** Suspend until UI animation fully finished (serialized via [animMutex]). */
    private val onMoveAnimating: suspend (Move, BoardState, Long) -> Unit,
    /** Current committed board after UI update. */
    private val readCurrentBoard: () -> BoardState,
    private val onFinished: (FinishReason) -> Unit,
    private val onLog: (String) -> Unit = {},
    private val observeBoardFromVision: (suspend (BoardState) -> BoardState?)? = null,
    private val visionVerifyEnabled: Boolean = false
) {
    enum class FinishReason { WON, STUCK, STOPPED, MAX_MOVES, VERIFY_FAILED }

    private var job: Job? = null
    private var finishedOnce = false
    private val animMutex = Mutex()

    val isRunning: Boolean get() = job?.isActive == true

    fun setSpeed(speed: AutoPlaySpeed) {
        timing.speedMultiplier = speed.multiplier
    }

    fun start(initial: BoardState) {
        if (isRunning) return
        finishedOnce = false
        solver.reset()
        Log.d(TAG, "Auto-play START")
        onLog("Auto-play started")
        job = scope.launch {
            var state = initial
            var moves = 0
            val visitedStates = mutableSetOf<String>()
            try {
                while (isActive) {
                    if (state.isWon()) {
                        finish(FinishReason.WON, "You Win")
                        return@launch
                    }

                    val fp = state.fingerprint()
                    if (!visitedStates.add(fp)) {
                        finish(FinishReason.STUCK, "No Moves Available")
                        return@launch
                    }

                    delay(timing.thinkMs())
                    timing.maybeMicroPauseMs().takeIf { it > 0 }?.let { delay(it) }

                    val move = solver.getNextMove(state)
                    if (move == null) {
                        finish(FinishReason.STUCK, "No Moves Available")
                        return@launch
                    }

                    val expected = engine.apply(state, move)
                    if (expected == null) {
                        finish(FinishReason.STUCK, "No Moves Available")
                        return@launch
                    }

                    val applied = executeWithRetry(state, move, expected)
                    if (applied == null) {
                        // Rollback UI to last good state
                        onStateChanged(state,  false)
                        finish(FinishReason.VERIFY_FAILED, "Move verification failed")
                        return@launch
                    }

                    state = applied
                    solver.markVisited(state)
                    onStateChanged(state,   true)
                    moves++

                    if (state.isWon()) {
                        finish(FinishReason.WON, "You Win")
                        return@launch
                    }
                    if (moves >= MAX_MOVES) {
                        finish(FinishReason.MAX_MOVES, "Move limit reached")
                        return@launch
                    }

                    // Optional CV verify (throttled) — never blocks other apps
                    if (visionVerifyEnabled && moves % VISION_EVERY == 0) {
                        runCatching {
                            observeBoardFromVision?.invoke(state)
                        }.onFailure { onLog("Vision verify skipped: ${it.message}") }
                    }

                    delay(timing.betweenMovesMs())
                }
            } catch (e: CancellationException) {
                Log.d(TAG, "Auto-play cancelled")
                throw e
            }
        }
    }

    /**
     * Animate → commit → verify. Retries up to [MAX_RETRIES] on no-change / mismatch.
     */
    private suspend fun executeWithRetry(
        before: BoardState,
        move: Move,
        expected: BoardState
    ): BoardState? {
        repeat(MAX_RETRIES + 1) { attempt ->
            val baseDuration = when (move) {
                is Move.DrawStock -> timing.tapDurationMs()
                else -> timing.dragDurationMs()
            }
            val duration = timing.durationWithJitter(baseDuration)

            Log.d(TAG, "Move attempt ${attempt + 1} → $move (${duration}ms)")
            onLog("Move #${attempt + 1}: $move")

            // Ensure no overlapping animations
            animMutex.withLock {
                onMoveAnimating(move, expected, duration)
            }

            // Sync board for verify (do not count retries as moves)
            onStateChanged(expected,  false)

            val after = readCurrentBoard()
            val result = MoveVerifier.verify(before, expected, after, move, engine)
            when (result) {
                MoveVerifier.Result.OK -> {
                    if (!MoveVerifier.isStructurallyValid(after)) {
                        onLog("Verify: structural invalid — retry")
                    } else {
                        return after
                    }
                }
                MoveVerifier.Result.NO_CHANGE -> onLog("Verify: no change — retry")
                MoveVerifier.Result.INVALID -> onLog("Verify: invalid — retry")
                MoveVerifier.Result.MISMATCH -> {
                    onLog("Verify: mismatch — rollback & retry")
                    onStateChanged(before,   false)
                }
            }
            delay(timing.betweenMovesMs() / 2)
        }
        return null
    }

    fun stop(notify: Boolean = true) {
        Log.d(TAG, "Auto-play STOP")
        job?.cancel()
        job = null
        if (notify) finish(FinishReason.STOPPED, "Auto-play stopped")
    }

    private fun finish(reason: FinishReason, message: String) {
        if (finishedOnce) return
        finishedOnce = true
        onLog(message)
        onFinished(reason)
    }

    companion object {
        private const val TAG = "AutoPlayController"
        private const val MAX_RETRIES = 2
        private const val MAX_MOVES = 450
        private const val VISION_EVERY = 10
    }
}
