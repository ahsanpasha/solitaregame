package com.solitare.game.vision

import com.solitare.game.bridge.RecognizedBoard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ConfidenceGateTest {

    private fun sampleBoard(avgConf: Float, faceConf: Float): RecognizedBoard {
        val card = RecognizedCard.faceUp(
            com.solitare.game.game.Rank.ACE,
            com.solitare.game.game.Suit.CLUBS,
            faceConf
        )
        return RecognizedBoard(
            regions = BoardRegions(
                tableau = List(7) { android.graphics.Rect() },
                foundations = List(4) { android.graphics.Rect() },
                stock = android.graphics.Rect(),
                waste = android.graphics.Rect(),
                cardWidth = 40,
                cardHeight = 60,
                faceOffset = 12,
                frameWidth = 400,
                frameHeight = 800
            ),
            foundations = listOf(card, null, null, null),
            waste = null,
            stockIsPresent = true,
            tableau = List(7) { if (it == 0) listOf(card) else emptyList() },
            averageConfidence = avgConf
        )
    }

    @Test
    fun proceed_whenConfidenceHigh() {
        val board = sampleBoard(avgConf = 0.90f, faceConf = 0.92f)
        val d = ConfidenceGate.evaluate(board, usingRealAssets = true)
        assertEquals(ConfidenceGate.Action.PROCEED, d.action)
    }

    @Test
    fun retry_whenAverageLow_andBoardEmpty() {
        // Empty tableau → dealt-board bypass does not apply; low avg should RETRY.
        val board = sampleBoard(avgConf = 0.20f, faceConf = 0.90f).copy(
            tableau = List(7) { emptyList() },
            layoutFitScore = 0.10f,
            stockIsPresent = false
        )
        val d = ConfidenceGate.evaluate(board, usingRealAssets = true)
        assertEquals(ConfidenceGate.Action.RETRY, d.action)
    }

    @Test
    fun proceed_whenDealtBoardEvenIfConfidenceLow() {
        val card = RecognizedCard.faceDown(0.3f)
        val board = sampleBoard(avgConf = 0.31f, faceConf = 0.31f).copy(
            tableau = List(7) { listOf(card) },
            layoutFitScore = 0.25f,
            stockIsPresent = true,
            averageConfidence = 0.31f
        )
        val d = ConfidenceGate.evaluate(board, usingRealAssets = true)
        assertEquals(ConfidenceGate.Action.PROCEED, d.action)
    }

    @Test
    fun synthetic_usesLowerThreshold() {
        val board = sampleBoard(avgConf = 0.70f, faceConf = 0.60f)
        val d = ConfidenceGate.evaluate(board, usingRealAssets = false)
        assertTrue(d.action == ConfidenceGate.Action.PROCEED || d.action == ConfidenceGate.Action.SKIP_MOVE)
    }
}
