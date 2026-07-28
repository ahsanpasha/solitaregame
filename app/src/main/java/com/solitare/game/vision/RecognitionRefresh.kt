package com.solitare.game.vision

import com.solitare.game.bridge.RecognizedBoard
import com.solitare.game.game.BoardState
import com.solitare.game.game.Card

/**
 * Pre-move recognition refresh — compares expected visible cards with fresh CV.
 */
object RecognitionRefresh {

    data class Result(
        val consistent: Boolean,
        val mismatchReason: String?,
        val visibleMismatchCount: Int
    )

    /**
     * Check whether fresh [recognized] matches key visible cards in [expected] state.
     * When [layoutFitScore] is low, mismatches are ignored (boxes still misaligned).
     */
    fun check(
        recognized: RecognizedBoard,
        expected: BoardState,
        layoutFitScore: Float = recognized.layoutFitScore
    ): Result {
        if (layoutFitScore in 0.01f..0.27f) {
            return Result(true, null, 0)
        }
        var mismatches = 0
        val reasons = mutableListOf<String>()

        expected.foundations.forEachIndexed { i, pile ->
            val top = pile.lastOrNull() ?: return@forEachIndexed
            val seen = recognized.foundations.getOrNull(i)
            if (!cardMatches(seen, top)) {
                mismatches++
                reasons += "foundation[$i]"
            }
        }

        val wasteTop = expected.waste.lastOrNull()
        if (wasteTop != null && wasteTop.faceUp) {
            val seen = recognized.effectiveWasteCards.lastOrNull()
                ?: recognized.waste
            if (!cardMatches(seen, wasteTop)) {
                mismatches++
                reasons += "waste"
            }
        }

        expected.tableau.forEachIndexed { col, pile ->
            val top = pile.lastOrNull() ?: return@forEachIndexed
            if (!top.faceUp) return@forEachIndexed
            val visionCol = recognized.tableau.getOrNull(col).orEmpty()
            val seen = visionCol.lastOrNull()
            if (!cardMatches(seen, top)) {
                mismatches++
                reasons += "tableau[$col]"
            }
        }

        return if (mismatches == 0) {
            Result(true, null, 0)
        } else {
            Result(
                consistent = false,
                mismatchReason = reasons.take(4).joinToString(", "),
                visibleMismatchCount = mismatches
            )
        }
    }

    private fun cardMatches(seen: RecognizedCard?, expected: Card): Boolean {
        if (seen == null) return expected.rank.value <= 2 // empty slot tolerance
        if (seen.isFaceDown && !expected.faceUp) return true
        if (!seen.isKnownFaceUp || !expected.faceUp) return true // can't compare hidden
        return seen.rank == expected.rank && seen.suit == expected.suit
    }
}
