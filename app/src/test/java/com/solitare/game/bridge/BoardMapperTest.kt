package com.solitare.game.bridge

import android.graphics.Rect
import com.solitare.game.game.Rank
import com.solitare.game.game.Suit
import com.solitare.game.vision.BoardRegions
import com.solitare.game.vision.RecognizedCard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BoardMapperTest {

    @Test
    fun mapToBoardState_expandsFoundationAndCounts52() {
        val regions = BoardRegions(
            tableau = List(7) { Rect() },
            foundations = List(4) { Rect() },
            stock = Rect(),
            waste = Rect(),
            cardWidth = 40,
            cardHeight = 60,
            faceOffset = 12,
            frameWidth = 400,
            frameHeight = 800
        )
        val recognized = RecognizedBoard(
            regions = regions,
            foundations = listOf(
                RecognizedCard.faceUp(Rank.TWO, Suit.HEARTS, 0.9f),
                null,
                null,
                null
            ),
            waste = RecognizedCard.faceUp(Rank.KING, Suit.SPADES, 0.85f),
            stockIsPresent = true,
            tableau = listOf(
                listOf(RecognizedCard.faceDown(), RecognizedCard.faceUp(Rank.ACE, Suit.CLUBS, 0.9f)),
                emptyList(),
                emptyList(),
                emptyList(),
                emptyList(),
                emptyList(),
                emptyList()
            ),
            averageConfidence = 0.88f
        )
        val state = BoardMapper().mapToBoardState(recognized, prior = null)
        assertEquals(2, state.foundations[0].size)
        assertEquals(Rank.ACE, state.foundations[0][0].rank)
        assertEquals(Rank.TWO, state.foundations[0][1].rank)
        assertEquals(Rank.KING, state.waste.last().rank)
        assertEquals(2, state.tableau[0].size)
        assertTrue(!state.tableau[0][0].faceUp)
        assertTrue(state.tableau[0][1].faceUp)
        val total = state.tableau.sumOf { it.size } +
            state.foundations.sumOf { it.size } +
            state.stock.size +
            state.waste.size
        assertEquals(52, total)
    }

    @Test
    fun mapToBoardState_duplicateTopsPreferHighestConf_noFakeIdentity() {
        val regions = BoardRegions(
            tableau = List(7) { Rect() },
            foundations = List(4) { Rect() },
            stock = Rect(),
            waste = Rect(),
            cardWidth = 40,
            cardHeight = 60,
            faceOffset = 12,
            frameWidth = 400,
            frameHeight = 800
        )
        val recognized = RecognizedBoard(
            regions = regions,
            foundations = listOf(null, null, null, null),
            waste = null,
            stockIsPresent = false,
            tableau = listOf(
                listOf(RecognizedCard.faceUp(Rank.ACE, Suit.CLUBS, 0.28f)),
                listOf(RecognizedCard.faceUp(Rank.ACE, Suit.CLUBS, 0.51f)),
                emptyList(), emptyList(), emptyList(), emptyList(), emptyList()
            ),
            averageConfidence = 0.4f
        )
        val state = BoardMapper().mapToBoardState(recognized, prior = null)
        // Highest-conf Ace wins; other column is not a fake face-up different card.
        assertEquals(Rank.ACE, state.tableau[1].last().rank)
        assertEquals(Suit.CLUBS, state.tableau[1].last().suit)
        assertTrue(state.tableau[1].last().faceUp)
        assertTrue(!state.tableau[0].last().faceUp)
        assertTrue(state.stock.isEmpty())
    }
}
