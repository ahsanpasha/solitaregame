package com.solitare.game.solver

import com.solitare.game.game.Move
import com.solitare.game.game.Rank
import com.solitare.game.game.Suit
import com.solitare.game.game.BoardState
import com.solitare.game.game.Card
import com.solitare.game.game.SolitaireEngine
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class KlondikeSolverAdvancedTest {

    private val engine = SolitaireEngine()

    @Test
    fun foundationToTableau_isGeneratedWhenUseful() {
        // ♥3 on tableau; foundation top ♠2 can legally drop onto it (black on red, rank-1).
        val board = BoardState(
            tableau = listOf(
                listOf(Card(Suit.HEARTS, Rank.THREE, faceUp = true)),
                emptyList(),
                emptyList(),
                emptyList(),
                emptyList(),
                emptyList(),
                emptyList()
            ),
            foundations = listOf(
                listOf(
                    Card(Suit.SPADES, Rank.ACE, faceUp = true),
                    Card(Suit.SPADES, Rank.TWO, faceUp = true)
                ),
                emptyList(),
                emptyList(),
                emptyList()
            ),
            stock = emptyList(),
            waste = emptyList()
        )
        val solver = KlondikeSolver(engine)
        val move = solver.getNextMove(board)
        assertNotNull(move)
        assertTrue(move is Move.FoundationToTableau)
        val ft = move as Move.FoundationToTableau
        assertTrue(ft.fromFoundation == 0 && ft.toColumn == 0)
    }

    @Test
    fun bfsSearch_findsProgressMove() {
        val board = engine.newGame()
        val solver = KlondikeSolver(engine)
        val move = solver.searchBestMove(board, maxDepth = 3)
        // Fresh deal should have some legal move within depth 3
        assertNotNull(move)
    }
}
