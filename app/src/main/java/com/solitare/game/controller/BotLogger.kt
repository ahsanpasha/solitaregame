package com.solitare.game.controller

import android.content.Context
import android.util.Log
import com.solitare.game.bridge.RecognizedBoard
import com.solitare.game.game.Move
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Session logging + analytics for bot moves, CV confidence, and failures.
 * Persists to [filesDir]/bot_logs.txt
 */
object BotLogger {

    private const val TAG = "BotLogger"
    private const val LOG_FILE = "bot_logs.txt"
    private const val MAX_BYTES = 512 * 1024

    @Volatile
    private var logFile: File? = null

    private val analytics = SessionAnalytics()
    private val timestamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)

    fun init(context: Context) {
        logFile = File(context.applicationContext.filesDir, LOG_FILE)
    }

    fun sessionStart(speed: String) {
        analytics.reset()
        append("SESSION_START speed=$speed")
    }

    fun sessionEnd(reason: String) {
        append(analytics.summaryLine())
        append("SESSION_END reason=$reason")
    }

    fun boardReady(faceUpCount: Int, avgConfidence: Float) {
        analytics.recordConfidence(avgConfidence)
        append("BOARD_READY faceUp=$faceUpCount conf=${pct(avgConfidence)}")
    }

    /** Dump every recognized slot (foundations, waste, tableau) to logcat + file. */
    fun cardsRead(recognized: RecognizedBoard) {
        val foundations = recognized.foundations.mapIndexed { i, c ->
            "F${i + 1}=${c?.labelWithConf() ?: "empty"}"
        }.joinToString(" ")
        val waste = recognized.effectiveWasteCards
            .mapIndexed { i, c -> "W${i + 1}=${c.labelWithConf()}" }
            .ifEmpty { listOf("W=empty") }
            .joinToString(" ")
        val stock = if (recognized.stockIsPresent) {
            "stock=${recognized.stockEstimateCount ?: "?"}"
        } else {
            "stock=empty"
        }
        append("CARDS $foundations | $waste | $stock")
        recognized.tableau.forEachIndexed { col, cards ->
            val stack = if (cards.isEmpty()) {
                "empty"
            } else {
                cards.joinToString(",") { it.labelWithConf() }
            }
            append("CARDS T${col + 1}=[$stack]")
        }
    }

    fun moveAttempt(index: Int, move: Move, confidence: Float) {
        analytics.recordAttempt()
        analytics.recordConfidence(confidence)
        append("MOVE #$index $move conf=${pct(confidence)}")
    }

    fun moveSuccess(index: Int, move: Move, foundationCount: Int) {
        analytics.recordSuccess()
        append("MOVE_OK #$index $move foundations=$foundationCount")
    }

    fun moveFailure(index: Int, move: Move, reason: String) {
        analytics.recordFailure()
        append("MOVE_FAIL #$index $move reason=$reason")
    }

    fun gestureRetry(attempt: Int) {
        analytics.recordRetry()
        append("GESTURE_RETRY attempt=$attempt")
    }

    fun recognitionRefresh(mismatchCount: Int, reason: String) {
        append("RECOGNITION_REFRESH mismatches=$mismatchCount reason=$reason")
    }

    fun templateValidation(valid: Boolean, message: String) {
        append("TEMPLATE_VALIDATION valid=$valid msg=$message")
    }

    fun failsafeTriggered(reason: String) {
        append("FAILSAFE $reason")
    }

    fun confidenceLow(avg: Float, threshold: Float, action: String) {
        append("CONF_LOW avg=${pct(avg)} threshold=${pct(threshold)} action=$action")
    }

    fun recognitionRetry(attempt: Int, avgConfidence: Float) {
        analytics.recordRetry()
        append("RECOGNITION_RETRY attempt=$attempt conf=${pct(avgConfidence)}")
    }

    fun calibration(auto: Boolean, confidence: Float) {
        append("CALIBRATION auto=$auto conf=${pct(confidence)}")
    }

    fun templatesLoaded(source: String, faceCount: Int, hasBack: Boolean, missing: Int) {
        append("TEMPLATES source=$source faces=$faceCount back=$hasBack missing=$missing")
    }

    fun victory(submitFound: Boolean, method: String) {
        append("VICTORY submitFound=$submitFound method=$method")
    }

    fun error(message: String) {
        append("ERROR $message")
    }

    fun gestureDrag(
        move: String,
        method: String,
        startX: Float,
        startY: Float,
        endX: Float,
        endY: Float,
        durationMs: Long,
        holdMs: Long,
        attempt: Int,
        success: Boolean,
        stackCount: Int
    ) {
        append(
            "GESTURE ${if (success) "OK" else "FAIL"} method=$method attempt=$attempt " +
                "stack=$stackCount move=$move " +
                "START=(${startX.toInt()},${startY.toInt()}) END=(${endX.toInt()},${endY.toInt()}) " +
                "dur=${durationMs}ms hold=${holdMs}ms"
        )
    }

    fun moveVerify(
        move: String,
        result: String,
        method: String,
        attempt: Int,
        startX: Float,
        startY: Float,
        endX: Float,
        endY: Float,
        durationMs: Long
    ) {
        append(
            "VERIFY ${if (result == "OK") "SUCCESS" else "FAIL"} result=$result " +
                "method=$method attempt=$attempt move=$move " +
                "START=(${startX.toInt()},${startY.toInt()}) " +
                "END=(${endX.toInt()},${endY.toInt()}) dur=${durationMs}ms"
        )
    }

    fun analytics(): SessionAnalytics = analytics

    fun logPath(context: Context): String =
        File(context.applicationContext.filesDir, LOG_FILE).absolutePath

    fun info(line: String) = append(line)

    private fun append(line: String) {
        val file = logFile ?: return
        try {
            trimIfNeeded(file)
            val ts = timestamp.format(Date())
            file.appendText("[$ts] $line\n")
            Log.d(TAG, line)
        } catch (t: Throwable) {
            Log.w(TAG, "log write failed: ${t.message}")
        }
    }

    private fun trimIfNeeded(file: File) {
        if (!file.exists() || file.length() <= MAX_BYTES) return
        val lines = file.readLines()
        file.writeText(lines.takeLast(2000).joinToString("\n") + "\n")
    }

    private fun pct(value: Float): String = "${(value * 100).toInt()}%"

    /** In-memory session metrics written at session end. */
    class SessionAnalytics {
        private val attempts = AtomicInteger(0)
        private val successes = AtomicInteger(0)
        private val failures = AtomicInteger(0)
        private val retries = AtomicInteger(0)
        private val confidenceSumMicro = AtomicLong(0)
        private val confidenceSamples = AtomicInteger(0)

        fun reset() {
            attempts.set(0)
            successes.set(0)
            failures.set(0)
            retries.set(0)
            confidenceSumMicro.set(0)
            confidenceSamples.set(0)
        }

        fun recordAttempt() = attempts.incrementAndGet()
        fun recordSuccess() = successes.incrementAndGet()
        fun recordFailure() = failures.incrementAndGet()
        fun recordRetry() = retries.incrementAndGet()

        fun recordConfidence(value: Float) {
            if (value <= 0f) return
            confidenceSamples.incrementAndGet()
            confidenceSumMicro.addAndGet((value * 1000).toLong())
        }

        fun averageConfidence(): Float {
            val n = confidenceSamples.get()
            if (n == 0) return 0f
            return confidenceSumMicro.get() / 1000f / n
        }

        fun successRate(): Float {
            val a = attempts.get()
            if (a == 0) return 0f
            return successes.get().toFloat() / a
        }

        fun summaryLine(): String {
            val a = attempts.get()
            val s = successes.get()
            val f = failures.get()
            val r = retries.get()
            val avg = averageConfidence()
            return "SESSION_SUMMARY moves=$a success=$s fail=$f retries=$r " +
                "successRate=${pct(successRate())} avgConf=${pct(avg)}"
        }
    }
}
