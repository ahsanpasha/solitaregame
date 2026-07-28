package com.solitare.game.vision

import com.solitare.game.bridge.RecognizedBoard

/**
 * Global CV confidence safety — prevents acting on unreliable board recognition.
 */
object ConfidenceGate {

    /** Minimum average confidence across visible cards before proceeding. */
    const val MIN_AVERAGE_CONFIDENCE = 0.32f

    /** Minimum confidence for individual face-up card identifications (bundled assets). */
    const val MIN_FACE_UP_CONFIDENCE = 0.42f

    /** When using synthetic templates, accept lower scores (logged as warning). */
    const val SYNTHETIC_FACE_THRESHOLD = 0.34f

    /** Minimum average confidence — below this triggers auto-pause (production). */
    const val AUTO_PAUSE_THRESHOLD = 0.38f

    const val MAX_RECOGNITION_RETRIES = 3

    enum class Action { PROCEED, RETRY, SKIP_MOVE, PAUSE }

    data class Decision(
        val action: Action,
        val reason: String,
        val averageConfidence: Float,
        val lowConfidenceFaceCount: Int
    )

    /**
     * Evaluate whether recognition is trustworthy enough to plan a move.
     *
     * @param usingRealAssets true when templates were loaded from assets (not synthetics).
     * @param layoutFit how well CV boxes align with on-screen cards (0–1).
     */
    fun evaluate(
        recognized: RecognizedBoard,
        usingRealAssets: Boolean,
        layoutFit: Float = recognized.layoutFitScore
    ): Decision {
        val avg = recognized.averageConfidence
        val faceThreshold = if (usingRealAssets) MIN_FACE_UP_CONFIDENCE else SYNTHETIC_FACE_THRESHOLD
        val lowFaces = countLowConfidenceFaceUps(recognized, faceThreshold)
        val dealtColumns = recognized.tableau.count { it.isNotEmpty() }

        // Layout locked on cards — proceed even with moderate template confidence.
        val layoutOk = layoutFit >= 0.22f && (recognized.faceUpCount >= 2 || dealtColumns >= 5)
        val goodLayout = layoutFit >= 0.28f && (recognized.faceUpCount >= 2 || dealtColumns >= 6)
        val moderateCv = avg >= 0.12f

        // Clearly dealt Klondike board — play even when face templates mismatch Cash art.
        if (dealtColumns >= 5 && recognized.stockIsPresent && (layoutFit >= 0.20f || avg >= 0.15f)) {
            return Decision(
                Action.PROCEED,
                "Dealt board cols=$dealtColumns fit=${fmt(layoutFit)} — proceeding",
                avg,
                lowFaces
            )
        }

        if (goodLayout) {
            return Decision(
                Action.PROCEED,
                "Layout fit ${fmt(layoutFit)} — proceeding",
                avg,
                lowFaces
            )
        }

        if (avg < MIN_AVERAGE_CONFIDENCE) {
            if (layoutOk && moderateCv) {
                return Decision(
                    Action.PROCEED,
                    "Layout fit ${fmt(layoutFit)} OK — proceeding with moderate CV ${fmt(avg)}",
                    avg,
                    lowFaces
                )
            }
            return Decision(
                Action.RETRY,
                "Average confidence ${fmt(avg)} below ${fmt(MIN_AVERAGE_CONFIDENCE)}",
                avg,
                lowFaces
            )
        }

        if (usingRealAssets && avg < AUTO_PAUSE_THRESHOLD) {
            if (layoutOk && moderateCv) {
                return Decision(
                    Action.PROCEED,
                    "Layout fit ${fmt(layoutFit)} OK — skipping auto-pause at ${fmt(avg)}",
                    avg,
                    lowFaces
                )
            }
            return Decision(
                Action.PAUSE,
                "Average confidence ${fmt(avg)} below auto-pause ${fmt(AUTO_PAUSE_THRESHOLD)}",
                avg,
                lowFaces
            )
        }

        if (usingRealAssets && lowFaces > 0) {
            if (goodLayout || dealtColumns >= 5) {
                return Decision(
                    Action.PROCEED,
                    "Layout fit ${fmt(layoutFit)} — ignoring low face confidence",
                    avg,
                    lowFaces
                )
            }
            val faceUpTotal = recognized.faceUpCount.coerceAtLeast(1)
            val ratio = lowFaces.toFloat() / faceUpTotal
            if (ratio >= 0.35f) {
                return Decision(
                    Action.RETRY,
                    "$lowFaces/$faceUpTotal face-up cards below ${fmt(faceThreshold)}",
                    avg,
                    lowFaces
                )
            }
            if (ratio >= 0.15f) {
                return Decision(
                    Action.SKIP_MOVE,
                    "Some low-confidence cards — waiting for clearer frame",
                    avg,
                    lowFaces
                )
            }
        }

        return Decision(Action.PROCEED, "Confidence OK", avg, lowFaces)
    }

    fun countLowConfidenceFaceUps(
        recognized: RecognizedBoard,
        threshold: Float = MIN_FACE_UP_CONFIDENCE
    ): Int {
        var count = 0
        recognized.foundations.forEach { card ->
            if (card?.isKnownFaceUp == true && card.confidence < threshold) count++
        }
        if (recognized.waste?.isKnownFaceUp == true && recognized.waste.confidence < threshold) {
            count++
        }
        recognized.tableau.forEach { col ->
            col.forEach { card ->
                if (card.isKnownFaceUp && card.confidence < threshold) count++
            }
        }
        return count
    }

    private fun fmt(v: Float) = "${(v * 100).toInt()}%"
}
