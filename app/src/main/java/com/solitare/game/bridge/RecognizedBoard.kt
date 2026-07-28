package com.solitare.game.bridge

import com.solitare.game.vision.BoardRegions
import com.solitare.game.vision.RecognizedCard

/**
 * Full-board recognition result before mapping into engine [com.solitare.game.game.BoardState].
 */
data class RecognizedBoard(
    val regions: BoardRegions,
    val foundations: List<RecognizedCard?>,
    /** Top waste card (legacy single-card field). */
    val waste: RecognizedCard?,
    /** Up to 3 visually detected waste cards (left-to-right / bottom-to-top order). */
    val wasteCards: List<RecognizedCard> = emptyList(),
    val stockIsPresent: Boolean,
    /** Estimated stock pile size from stack-height heuristic (null = unknown). */
    val stockEstimateCount: Int? = null,
    val tableau: List<List<RecognizedCard>>,
    val averageConfidence: Float,
    val calibrationUsedAuto: Boolean = false,
    val calibrationConfidence: Float = 0f,
    /** How well tableau/foundation boxes align with on-screen cards (0–1). */
    val layoutFitScore: Float = 0f
) {
    val faceUpCount: Int
        get() = foundations.count { it?.isKnownFaceUp == true } +
            wasteCards.count { it.isKnownFaceUp } +
            (if (wasteCards.isEmpty() && waste?.isKnownFaceUp == true) 1 else 0) +
            tableau.sumOf { col -> col.count { it.isKnownFaceUp } }

    val effectiveWasteCards: List<RecognizedCard>
        get() {
            val raw = when {
                wasteCards.isNotEmpty() -> wasteCards
                waste != null -> listOf(waste)
                else -> emptyList()
            }
            // Drop ghost waste from empty slots (felt noise → ↓@10–20%).
            return raw.filter { card ->
                when {
                    card.isKnownFaceUp && card.confidence >= 0.28f -> true
                    card.isFaceDown && card.confidence >= 0.45f -> true
                    else -> false
                }
            }
        }
}
