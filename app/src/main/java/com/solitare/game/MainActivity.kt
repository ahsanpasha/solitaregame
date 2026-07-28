package com.solitare.game

import android.os.Bundle
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.animation.OvershootInterpolator
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.solitare.game.automation.AutoPlaySpeed
import com.solitare.game.capture.BoardCapture
import com.solitare.game.databinding.ActivityMainBinding
import com.solitare.game.databinding.DialogYourScoreBinding
import com.solitare.game.ui.BoardAnimEvent
import com.solitare.game.ui.GameViewModel
import com.solitare.game.ui.ScoreBreakdown
import com.solitare.game.ui.UiDialogEvent
import com.solitare.game.vision.VisionPipeline
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * In-app Klondike host. Auto-play uses an internal vision pipeline on [GameBoardView] only.
 */
class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private val viewModel: GameViewModel by viewModels()
    private var dialogShowing = false
    private var winSequenceJob: Job? = null
    private var visionPipeline: VisionPipeline? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        visionPipeline = VisionPipeline(this)
        viewModel.visionEnabled = true
        viewModel.visionBoardReader = { prior ->
            readBoardViaVision(prior)
        }

        binding.gameBoard.moveListener =
            com.solitare.game.ui.GameBoardView.MoveListener { move ->
                viewModel.applyManualMove(move)
            }

        binding.btnNew.setOnClickListener {
            cancelWinSequence()
            viewModel.newGame()
        }
        binding.btnAuto.setOnClickListener { viewModel.toggleAutoPlay() }
        binding.btnSpeed.setOnClickListener { viewModel.cycleSpeed() }
        binding.btnUndo.setOnClickListener { viewModel.undo() }

        observeUi()
    }

    override fun onDestroy() {
        viewModel.visionBoardReader = null
        visionPipeline?.release()
        visionPipeline = null
        super.onDestroy()
    }

    /**
     * Capture GameBoardView → detect regions → recognize cards → BoardState.
     * Capture runs on Main; OpenCV work on Default.
     * [prior] supplies face-down / stock identities the camera cannot read.
     */
    private suspend fun readBoardViaVision(
        prior: com.solitare.game.game.BoardState
    ): com.solitare.game.game.BoardState? {
        val pipeline = visionPipeline ?: return null
        val boardView = binding.gameBoard
        if (boardView.width <= 0 || boardView.height <= 0) return null

        val bitmap = withContext(Dispatchers.Main) {
            BoardCapture.captureBoard(boardView)
        }
        return try {
            withContext(Dispatchers.Default) {
                pipeline.readBoardState(bitmap, prior)
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Vision read failed", t)
            null
        } finally {
            bitmap.recycle()
        }
    }

    private fun observeUi() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    viewModel.uiState.collect { state ->
                        binding.timeValue.text = formatTime(state.elapsedSeconds)
                        binding.scoreValue.text = state.score.toString()
                        binding.speedLabel.text = speedShort(state.speed)

                        if (state.isAutoPlaying) {
                            binding.autoIcon.setImageResource(android.R.drawable.ic_media_pause)
                            binding.autoLabel.text = getString(R.string.auto_stop)
                            binding.autoStatusChip.text = getString(R.string.auto_on)
                            binding.autoStatusChip.setTextColor(
                                ContextCompat.getColor(this@MainActivity, R.color.status_on)
                            )
                        } else {
                            binding.autoIcon.setImageResource(android.R.drawable.ic_media_play)
                            binding.autoLabel.text = getString(R.string.nav_auto)
                            binding.autoStatusChip.text = getString(R.string.auto_off)
                            binding.autoStatusChip.setTextColor(
                                ContextCompat.getColor(this@MainActivity, R.color.status_off)
                            )
                        }

                        val undoEnabled = state.canUndo && !state.isAutoPlaying && !state.isWon
                        binding.btnUndo.alpha = if (undoEnabled) 1f else 0.45f
                        binding.btnUndo.isEnabled = undoEnabled

                        binding.gameBoard.inputEnabled = !state.isAutoPlaying && !state.isWon
                        if (!state.isAutoPlaying) {
                            binding.gameBoard.setBoard(state.board)
                        }
                    }
                }
                launch {
                    viewModel.animEvents.collect { event ->
                        when (event) {
                            is BoardAnimEvent.AnimateMove -> {
                                binding.gameBoard.animateMove(
                                    move = event.move,
                                    resulting = event.resultingBoard,
                                    durationMs = event.durationMs,
                                    onEnd = {
                                        if (!event.completion.isCompleted) {
                                            event.completion.complete(Unit)
                                        }
                                    }
                                )
                            }
                            BoardAnimEvent.Refresh -> {
                                binding.gameBoard.setBoard(viewModel.uiState.value.board)
                            }
                        }
                    }
                }
                launch {
                    viewModel.dialogEvents.collect { event ->
                        when (event) {
                            is UiDialogEvent.YouWin -> showYouWinDialog(event.breakdown)
                            is UiDialogEvent.Stuck -> {
                                if (!dialogShowing) showStuckDialog(event.message)
                            }
                        }
                    }
                }
            }
        }
    }

    private fun cancelWinSequence() {
        winSequenceJob?.cancel()
        winSequenceJob = null
        binding.clearedOverlay.visibility = View.GONE
        dialogShowing = false
    }

    private fun showBoardClearedThenScore(breakdown: ScoreBreakdown) {
        showYouWinDialog(breakdown)
    }

    private fun showYouWinDialog(breakdown: ScoreBreakdown) {
        if (dialogShowing) return
        dialogShowing = true
        binding.clearedOverlay.visibility = View.VISIBLE
        binding.clearedText.text = getString(R.string.you_win)
        binding.clearedText.scaleX = 0.4f
        binding.clearedText.scaleY = 0.4f
        binding.clearedText.alpha = 0f
        binding.clearedText.animate()
            .scaleX(1f)
            .scaleY(1f)
            .alpha(1f)
            .setDuration(650)
            .setInterpolator(OvershootInterpolator(1.4f))
            .start()

        winSequenceJob?.cancel()
        winSequenceJob = lifecycleScope.launch {
            delay(1400)
            if (!isFinishing && !isDestroyed) {
                binding.clearedOverlay.visibility = View.GONE
                showYourScoreDialog(breakdown)
            }
        }
    }

    private fun showYourScoreDialog(breakdown: ScoreBreakdown) {
        val dialogBinding = DialogYourScoreBinding.inflate(LayoutInflater.from(this))
        dialogBinding.baseScoreValue.text = breakdown.baseScore.toString()
        dialogBinding.timeBonusValue.text = breakdown.timeBonus.toString()
        dialogBinding.totalScoreValue.text = breakdown.totalScore.toString()

        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.you_win)
            .setView(dialogBinding.root)
            .setCancelable(false)
            // Do NOT auto-start a new game — user must tap New Game
            .setPositiveButton(R.string.play_again) { _, _ ->
                dialogShowing = false
                viewModel.newGame()
            }
            .setNegativeButton(R.string.dismiss) { _, _ ->
                dialogShowing = false
            }
            .show()
    }

    private fun showStuckDialog(message: String) {
        dialogShowing = true
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.stuck_title)
            .setMessage(message.ifBlank { getString(R.string.stuck_message) })
            .setPositiveButton(R.string.play_again) { _, _ ->
                dialogShowing = false
                viewModel.newGame()
            }
            .setNegativeButton(R.string.dismiss) { _, _ -> dialogShowing = false }
            .setOnDismissListener { dialogShowing = false }
            .show()
    }

    private fun formatTime(totalSeconds: Int): String {
        val m = totalSeconds / 60
        val s = totalSeconds % 60
        return getString(R.string.time_format, m, s)
    }

    private fun speedShort(speed: AutoPlaySpeed): String = when (speed) {
        AutoPlaySpeed.SLOW -> getString(R.string.speed_slow)
        AutoPlaySpeed.NORMAL -> getString(R.string.speed_normal)
        AutoPlaySpeed.FAST -> getString(R.string.speed_fast)
        AutoPlaySpeed.TURBO -> getString(R.string.speed_turbo)
    }

    companion object {
        private const val TAG = "MainActivity"
    }
}
