package com.solitare.game.ui

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.solitare.game.automation.AutoPlayController
import com.solitare.game.automation.AutoPlaySpeed
import com.solitare.game.automation.HumanTiming
import com.solitare.game.game.BoardState
import com.solitare.game.game.Move
import com.solitare.game.game.SolitaireEngine
import com.solitare.game.solver.KlondikeSolver
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

data class GameUiState(
    val board: BoardState = BoardState.empty(),
    val moves: Int = 0,
    val elapsedSeconds: Int = 0,
    val score: Int = 0,
    val isAutoPlaying: Boolean = false,
    val speed: AutoPlaySpeed = AutoPlaySpeed.NORMAL,
    val isWon: Boolean = false,
    val canUndo: Boolean = false,
    val endReason: EndReason? = null
)

enum class EndReason {
    WON,
    STUCK,
    STOPPED,
    MAX_MOVES,
    VERIFY_FAILED
}

data class ScoreBreakdown(
    val baseScore: Int,
    val timeBonus: Int,
    val totalScore: Int,
    val elapsedSeconds: Int
)

sealed class BoardAnimEvent {
    data class AnimateMove(
        val move: Move,
        val resultingBoard: BoardState,
        val durationMs: Long,
        val completion: CompletableDeferred<Unit>
    ) : BoardAnimEvent()

    data object Refresh : BoardAnimEvent()
}

sealed class UiDialogEvent {
    data class YouWin(val breakdown: ScoreBreakdown) : UiDialogEvent()
    data class Stuck(val message: String) : UiDialogEvent()
}

class GameViewModel : ViewModel() {

    private val engine = SolitaireEngine()
    private val solver = KlondikeSolver(engine)
    private val timing = HumanTiming()
    private val animGate = Mutex()

    private val _uiState = MutableStateFlow(GameUiState())
    val uiState: StateFlow<GameUiState> = _uiState.asStateFlow()

    private val _animEvents = MutableSharedFlow<BoardAnimEvent>(
        extraBufferCapacity = 1,
        replay = 0
    )
    val animEvents: SharedFlow<BoardAnimEvent> = _animEvents.asSharedFlow()

    private val _dialogEvents = MutableSharedFlow<UiDialogEvent>(extraBufferCapacity = 2)
    val dialogEvents: SharedFlow<UiDialogEvent> = _dialogEvents.asSharedFlow()

    private var autoPlay: AutoPlayController? = null
    private var timerJob: Job? = null
    private val undoStack = ArrayDeque<BoardSnapshot>(64)
    private var previousFoundationCount = 0
    private var winHandled = false

    /**
     * Optional internal vision reader (GameBoardView bitmap only).
     */
    var visionBoardReader: (suspend (prior: BoardState) -> BoardState?)? = null

    /** When true, periodic CV verify runs during auto-play (still in-app only). */
    var visionEnabled: Boolean = true

    private data class BoardSnapshot(
        val board: BoardState,
        val moves: Int,
        val score: Int,
        val foundationCount: Int
    )

    init {
        newGame()
    }

    fun newGame() {
        stopAutoPlay(silent = true)
        stopTimer()
        solver.reset()
        undoStack.clear()
        previousFoundationCount = 0
        winHandled = false
        val board = engine.newGame()
        _uiState.value = GameUiState(
            board = board,
            moves = 0,
            elapsedSeconds = 0,
            score = 0,
            speed = _uiState.value.speed,
            isWon = false,
            canUndo = false,
            endReason = null
        )
        timing.speedMultiplier = _uiState.value.speed.multiplier
        _animEvents.tryEmit(BoardAnimEvent.Refresh)
        startTimer()
        log("New game dealt")
    }

    fun applyManualMove(move: Move): Boolean {
        if (_uiState.value.isAutoPlaying || _uiState.value.isWon) return false
        val current = _uiState.value
        val next = engine.apply(current.board, move) ?: return false
        pushUndo(current)
        commitBoard(next, incrementMoves = true)
        if (next.isWon()) onWon()
        return true
    }

    fun undo() {
        if (_uiState.value.isAutoPlaying || _uiState.value.isWon) return
        if (!(_uiState.value.canUndo)) return
        val snap = undoStack.removeLastOrNull() ?: return
        previousFoundationCount = snap.foundationCount
        _uiState.update {
            it.copy(
                board = snap.board,
                moves = snap.moves,
                score = snap.score,
                canUndo = undoStack.isNotEmpty(),
                isWon = false,
                endReason = null
            )
        }
        _animEvents.tryEmit(BoardAnimEvent.Refresh)
    }

    fun toggleAutoPlay() {
        if (_uiState.value.isWon) return
        if (_uiState.value.isAutoPlaying) stopAutoPlay() else startAutoPlay()
    }

    fun cycleSpeed() {
        val values = AutoPlaySpeed.entries
        val next = values[(_uiState.value.speed.ordinal + 1) % values.size]
        timing.speedMultiplier = next.multiplier
        autoPlay?.setSpeed(next)
        _uiState.update { it.copy(speed = next) }
        log("Speed → ${next.label} (x${next.multiplier})")
    }

    fun buildScoreBreakdown(): ScoreBreakdown {
        val state = _uiState.value
        val base = state.score
        val timeBonus = (3000 - state.elapsedSeconds * 8).coerceIn(0, 3000)
        return ScoreBreakdown(
            baseScore = base,
            timeBonus = timeBonus,
            totalScore = base + timeBonus,
            elapsedSeconds = state.elapsedSeconds
        )
    }

    private fun startAutoPlay() {
        if (_uiState.value.isWon) return
        solver.reset()
        val controller = AutoPlayController(
            scope = viewModelScope,
            engine = engine,
            solver = solver,
            timing = timing,
            onStateChanged = { board, countMove ->
                commitBoard(board, incrementMoves = countMove)
            },
            onMoveAnimating = { move, resulting, duration ->
                animGate.withLock {
                    val completion = CompletableDeferred<Unit>()
                    _animEvents.emit(BoardAnimEvent.AnimateMove(move, resulting, duration, completion))
                    val ok = withTimeoutOrNull(duration + 1200L) { completion.await() }
                    if (ok == null) {
                        log("Animation timeout — forcing completion")
                        if (!completion.isCompleted) completion.complete(Unit)
                    }
                }
            },
            readCurrentBoard = { _uiState.value.board },
            onFinished = { reason ->
                val end = when (reason) {
                    AutoPlayController.FinishReason.WON -> EndReason.WON
                    AutoPlayController.FinishReason.STUCK -> EndReason.STUCK
                    AutoPlayController.FinishReason.STOPPED -> EndReason.STOPPED
                    AutoPlayController.FinishReason.MAX_MOVES -> EndReason.MAX_MOVES
                    AutoPlayController.FinishReason.VERIFY_FAILED -> EndReason.VERIFY_FAILED
                }
                autoPlay = null
                _uiState.update {
                    it.copy(
                        isAutoPlaying = false,
                        endReason = end,
                        isWon = end == EndReason.WON || it.board.isWon(),
                        canUndo = false
                    )
                }
                when (end) {
                    EndReason.WON -> onWon()
                    EndReason.STUCK, EndReason.MAX_MOVES, EndReason.VERIFY_FAILED ->
                        _dialogEvents.tryEmit(
                            UiDialogEvent.Stuck(
                                when (end) {
                                    EndReason.MAX_MOVES -> "Move limit reached"
                                    EndReason.VERIFY_FAILED -> "Move verification failed"
                                    else -> "No Moves Available"
                                }
                            )
                        )
                    else -> Unit
                }
            },
            onLog = { log(it) },
            observeBoardFromVision = if (visionEnabled) {
                { prior ->
                    try {
                        visionBoardReader?.invoke(prior)
                    } catch (t: Throwable) {
                        log("Vision failed: ${t.message}")
                        null
                    }
                }
            } else {
                null
            },
            visionVerifyEnabled = visionEnabled
        )
        controller.setSpeed(_uiState.value.speed)
        autoPlay = controller
        undoStack.clear()
        _uiState.update {
            it.copy(isAutoPlaying = true, endReason = null, canUndo = false)
        }
        controller.start(_uiState.value.board)
    }

    private fun stopAutoPlay(silent: Boolean = false) {
        val running = autoPlay?.isRunning == true
        autoPlay?.stop(notify = !silent && running)
        autoPlay = null
        _uiState.update { it.copy(isAutoPlaying = false) }
    }

    private fun onWon() {
        if (winHandled) return
        winHandled = true
        stopTimer()
        stopAutoPlay(silent = true)
        _uiState.update { it.copy(isWon = true, endReason = EndReason.WON, isAutoPlaying = false) }
        // Do NOT auto-start a new game — user must choose New Game
        _dialogEvents.tryEmit(UiDialogEvent.YouWin(buildScoreBreakdown()))
    }

    private fun pushUndo(state: GameUiState) {
        undoStack.addLast(
            BoardSnapshot(
                board = state.board,
                moves = state.moves,
                score = state.score,
                foundationCount = previousFoundationCount
            )
        )
        while (undoStack.size > 80) undoStack.removeFirst()
    }

    private fun commitBoard(board: BoardState, incrementMoves: Boolean) {
        if (incrementMoves) {
            val foundations = board.foundationCount()
            val gained = (foundations - previousFoundationCount).coerceAtLeast(0) * 100
            previousFoundationCount = foundations
            _uiState.update {
                it.copy(
                    board = board,
                    moves = it.moves + 1,
                    score = it.score + gained,
                    isWon = board.isWon(),
                    canUndo = false
                )
            }
        } else {
            _uiState.update {
                it.copy(
                    board = board,
                    isWon = board.isWon(),
                    canUndo = !it.isAutoPlaying && undoStack.isNotEmpty()
                )
            }
            // Keep GameBoardView in sync on rollback / pre-verify sync
            if (itIsAutoPlaying()) {
                _animEvents.tryEmit(BoardAnimEvent.Refresh)
            }
        }
    }

    private fun itIsAutoPlaying(): Boolean = _uiState.value.isAutoPlaying

    private fun startTimer() {
        timerJob?.cancel()
        timerJob = viewModelScope.launch {
            while (isActive) {
                delay(1000)
                if (_uiState.value.isWon) break
                _uiState.update { it.copy(elapsedSeconds = it.elapsedSeconds + 1) }
            }
        }
    }

    private fun stopTimer() {
        timerJob?.cancel()
        timerJob = null
    }

    private fun log(message: String) {
        Log.d(TAG, message)
    }

    override fun onCleared() {
        stopTimer()
        autoPlay?.stop(notify = false)
        autoPlay = null
        super.onCleared()
    }

    companion object {
        private const val TAG = "GameViewModel"
    }
}
