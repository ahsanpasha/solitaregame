package com.solitare.game.vision

import android.graphics.Rect
import com.solitare.game.bridge.RecognizedBoard
import com.solitare.game.game.Rank
import com.solitare.game.game.Suit
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConfidenceGatePauseTest {

    @Test
    fun autoPause_whenBelowThresholdWithRealAssets() {
        val board = RecognizedBoard(
            regions = BoardRegions(
                List(7) { Rect() },
                List(4) { Rect() },
                Rect(),
                Rect(),
                40, 60, 12, 400, 800
            ),
            foundations = listOf(
                RecognizedCard.faceUp(
                    Rank.ACE,
                    Suit.CLUBS,
                    0.58f
                ),
                null, null, null
            ),
            waste = null,
            stockIsPresent = true,
            tableau = List(7) { emptyList() },
            averageConfidence = 0.58f
        )
        val d = ConfidenceGate.evaluate(board, usingRealAssets = true)
        assertTrue(d.action == ConfidenceGate.Action.PAUSE)
    }

    @Test
    fun proceed_whenAbovePauseThreshold() {
        val board = RecognizedBoard(
            regions = BoardRegions(
                List(7) { android.graphics.Rect() },
                List(4) { android.graphics.Rect() },
                android.graphics.Rect(),
                android.graphics.Rect(),
                40, 60, 12, 400, 800
            ),
            foundations = listOf(
                RecognizedCard.faceUp(
                    com.solitare.game.game.Rank.ACE,
                    com.solitare.game.game.Suit.CLUBS,
                    0.92f
                ),
                null, null, null
            ),
            waste = null,
            stockIsPresent = true,
            tableau = List(7) { emptyList() },
            averageConfidence = 0.88f
        )
        val d = ConfidenceGate.evaluate(board, usingRealAssets = true)
        assertTrue(d.action == ConfidenceGate.Action.PROCEED)
    }
}
