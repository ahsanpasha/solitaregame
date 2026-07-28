package com.solitare.game.vision

import android.graphics.Rect
import com.solitare.game.bridge.RecognizedBoard
import com.solitare.game.game.BoardState
import com.solitare.game.game.Card
import com.solitare.game.game.Rank
import com.solitare.game.game.Suit
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RecognitionRefreshTest {

    @Test
    fun consistent_whenVisionMatchesExpected() {
        val expected = BoardState(
            tableau = listOf(
                listOf(Card(Suit.HEARTS, Rank.ACE, faceUp = true))
            ) + List(6) { emptyList() },
            foundations = List(4) { emptyList() },
            stock = emptyList(),
            waste = emptyList()
        )
        val recognized = RecognizedBoard(
            regions = BoardRegions(
                List(7) { Rect() },
                List(4) { Rect() },
                Rect(),
                Rect(),
                40, 60, 12, 400, 800
            ),
            foundations = List(4) { null },
            waste = null,
            stockIsPresent = false,
            tableau = listOf(
                listOf(RecognizedCard.faceUp(Rank.ACE, Suit.HEARTS, 0.9f))
            ) + List(6) { emptyList() },
            averageConfidence = 0.9f
        )
        assertTrue(RecognitionRefresh.check(recognized, expected).consistent)
    }

    @Test
    fun mismatch_whenTopCardDiffers() {
        val expected = BoardState(
            tableau = listOf(
                listOf(Card(Suit.HEARTS, Rank.KING, faceUp = true))
            ) + List(6) { emptyList() },
            foundations = List(4) { emptyList() },
            stock = emptyList(),
            waste = emptyList()
        )
        val recognized = RecognizedBoard(
            regions = BoardRegions(
                List(7) { android.graphics.Rect() },
                List(4) { android.graphics.Rect() },
                android.graphics.Rect(),
                android.graphics.Rect(),
                40, 60, 12, 400, 800
            ),
            foundations = List(4) { null },
            waste = null,
            stockIsPresent = false,
            tableau = listOf(
                listOf(RecognizedCard.faceUp(Rank.ACE, Suit.HEARTS, 0.9f))
            ) + List(6) { emptyList() },
            averageConfidence = 0.9f
        )
        assertFalse(RecognitionRefresh.check(recognized, expected).consistent)
    }
}
