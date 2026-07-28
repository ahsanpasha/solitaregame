package com.solitare.game.automation

import com.solitare.game.game.BoardState
import com.solitare.game.game.Move
import com.solitare.game.game.SolitaireEngine

/**
 * Post-move verification for the auto-play feedback loop.
 */
object MoveVerifier {

    enum class Result {
        OK,
        NO_CHANGE,
        INVALID,
        MISMATCH
    }

    /**
     * @param before state before the move
     * @param expected engine.apply(before, move) result
     * @param after state observed after animation (UI / vision)
     */
    fun verify(
        before: BoardState,
        expected: BoardState,
        after: BoardState,
        move: Move,
        engine: SolitaireEngine
    ): Result {
        if (after.fingerprint() == before.fingerprint()) return Result.NO_CHANGE

        // Must match the legal apply result
        if (after.fingerprint() == expected.fingerprint()) return Result.OK

        // Vision path: compare only face-up / visible cards — hidden placeholders shuffle between frames.
        val vision = verifyVisible(before, expected, after, move, engine)
        if (vision != Result.MISMATCH) return vision

        // Soft check: move still legal from before and produces after
        val applied = engine.apply(before, move) ?: return Result.INVALID
        if (applied.fingerprint() != after.fingerprint()) return Result.MISMATCH

        return Result.OK
    }

    /** Lenient verify for screen-capture CV (ignores hidden card placeholder identities). */
    fun verifyVisible(
        before: BoardState,
        expected: BoardState,
        after: BoardState,
        move: Move,
        engine: SolitaireEngine
    ): Result {
        if (after.visibleFingerprint() == before.visibleFingerprint()) return Result.NO_CHANGE
        if (after.visibleFingerprint() == expected.visibleFingerprint()) return Result.OK

        val applied = engine.apply(before, move) ?: return Result.INVALID
        if (after.visibleFingerprint() == applied.visibleFingerprint()) return Result.OK

        // DrawStock: stock size estimates churn; accept when waste top actually changed.
        if (move is Move.DrawStock && wasteTopChanged(before, after)) {
            return Result.OK
        }

        // Foundation moves: accept real foundation progress even if hidden IDs drift.
        val fBefore = before.foundationCount()
        val fAfter = after.foundationCount()
        val fExpected = expected.foundationCount()
        if (fAfter == fExpected && fAfter > fBefore) {
            return Result.OK
        }

        // Board changed on screen — only accept if the physical pile sizes match our expected state.
        if (isStructurallyValid(after) && hasSamePileSizes(after, expected)) {
            return Result.OK
        }
        // #region agent log
        com.solitare.game.controller.AgentDebugLog.log(
            "HC",
            "MoveVerifier.verifyVisible",
            "mismatch_detail",
            mapOf(
                "move" to move.toString(),
                "structural" to isStructurallyValid(after),
                "sameSizes" to hasSamePileSizes(after, expected),
                "stock" to "${before.stock.size}->${after.stock.size}(exp ${expected.stock.size})",
                "waste" to "${before.waste.size}->${after.waste.size}(exp ${expected.waste.size})",
                "fSizes" to (0 until 4).joinToString(",") {
                    "${before.foundations[it].size}->${after.foundations[it].size}(exp ${expected.foundations[it].size})"
                },
                "tSizes" to (0 until 7).joinToString(",") {
                    "${before.tableau[it].size}->${after.tableau[it].size}(exp ${expected.tableau[it].size})"
                },
                "fCount" to "$fBefore->$fAfter(exp $fExpected)",
                "wasteTopChanged" to wasteTopChanged(before, after)
            )
        )
        // #endregion
        return Result.MISMATCH
    }

    private fun wasteTopChanged(before: BoardState, after: BoardState): Boolean {
        val b = before.waste.lastOrNull()?.takeIf { it.faceUp }?.id
        val a = after.waste.lastOrNull()?.takeIf { it.faceUp }?.id
        // Include recycle (waste cleared) and normal draw (waste top changes).
        if (a != b) return true
        // Recycle also moves pile sizes even if both tops read empty/unknown.
        return before.waste.size != after.waste.size ||
            (before.stock.isEmpty() && after.stock.isNotEmpty() && before.waste.isNotEmpty())
    }

    private fun hasSamePileSizes(a: BoardState, b: BoardState): Boolean {
        if (a.stock.size != b.stock.size) return false
        if (a.waste.size != b.waste.size) return false
        for (i in 0 until 4) {
            if (a.foundations[i].size != b.foundations[i].size) return false
        }
        for (i in 0 until 7) {
            if (a.tableau[i].size != b.tableau[i].size) return false
        }
        return true
    }

    /** Structural sanity: 52 cards, 7 tableau, 4 foundations. */
    fun isStructurallyValid(state: BoardState): Boolean {
        if (state.tableau.size != 7 || state.foundations.size != 4) return false
        val total = state.tableau.sumOf { it.size } +
            state.foundations.sumOf { it.size } +
            state.stock.size +
            state.waste.size
        return total == 52
    }
}
