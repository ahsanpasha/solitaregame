package com.solitare.game.game

import com.solitare.game.solver.KlondikeSolver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class SolitaireEngineTest {

    private val engine = SolitaireEngine(Random(42))

    @Test
    fun newGame_deals28TableauAnd24Stock() {
        val board = engine.newGame()
        assertEquals(7, board.tableau.size)
        assertEquals(4, board.foundations.size)
        assertEquals(28, board.tableau.sumOf { it.size })
        assertEquals(24, board.stock.size)
        assertTrue(board.waste.isEmpty())
        assertFalse(board.isWon())
        // Each column top is face-up
        board.tableau.forEach { col ->
            assertTrue(col.isNotEmpty())
            assertTrue(col.last().faceUp)
        }
    }

    @Test
    fun drawStock_movesTopToWasteFaceUp() {
        val board = engine.newGame()
        val next = engine.apply(board, Move.DrawStock)
        assertNotNull(next)
        assertEquals(1, next!!.waste.size)
        assertTrue(next.waste.last().faceUp)
        assertEquals(board.stock.size - 1, next.stock.size)
    }

    @Test
    fun recycleWaste_whenStockEmpty() {
        var state = engine.newGame()
        while (state.stock.isNotEmpty()) {
            state = engine.apply(state, Move.DrawStock)!!
        }
        assertTrue(state.stock.isEmpty())
        assertTrue(state.waste.isNotEmpty())
        val recycled = engine.apply(state, Move.DrawStock)!!
        assertTrue(recycled.waste.isEmpty())
        assertEquals(state.waste.size, recycled.stock.size)
        assertTrue(recycled.stock.all { !it.faceUp })
    }

    @Test
    fun illegalTableauMove_rejected() {
        val board = engine.newGame()
        // Moving card 0 of column 0 onto itself is illegal
        val move = Move.TableauToTableau(0, 0, 0, board.tableau[0].size)
        assertNull(engine.apply(board, move))
    }

    @Test
    fun validFaceUpRun_requiresAlternatingColors() {
        val good = listOf(
            Card(Suit.HEARTS, Rank.KING, true),
            Card(Suit.CLUBS, Rank.QUEEN, true),
            Card(Suit.DIAMONDS, Rank.JACK, true)
        )
        assertTrue(engine.isValidFaceUpRun(good))
        val bad = listOf(
            Card(Suit.HEARTS, Rank.KING, true),
            Card(Suit.DIAMONDS, Rank.QUEEN, true)
        )
        assertFalse(engine.isValidFaceUpRun(bad))
    }

    @Test
    fun aceOnEmptyFoundation_legal() {
        val ace = Card(Suit.SPADES, Rank.ACE, true)
        val state = BoardState(
            tableau = List(7) { emptyList() },
            foundations = List(4) { emptyList() },
            stock = emptyList(),
            waste = listOf(ace)
        )
        val next = engine.apply(state, Move.WasteToFoundation(0))
        assertNotNull(next)
        assertEquals(1, next!!.foundations[0].size)
    }

    @Test
    fun isWon_whenAllFoundationsFull() {
        val foundations = Suit.entries.map { suit ->
            Rank.entries.map { Card(suit, it, true) }
        }
        val won = BoardState(
            tableau = List(7) { emptyList() },
            foundations = foundations,
            stock = emptyList(),
            waste = emptyList()
        )
        assertTrue(won.isWon())
        assertEquals(52, won.foundationCount())
    }
}

class KlondikeSolverTest {

    @Test
    fun solver_returnsMoveOnFreshDeal() {
        val engine = SolitaireEngine(Random(7))
        val solver = KlondikeSolver(engine)
        val board = engine.newGame()
        assertNotNull(solver.getNextMove(board))
    }

    @Test
    fun solver_prefersFoundationWhenAceAvailable() {
        val engine = SolitaireEngine()
        val solver = KlondikeSolver(engine)
        val ace = Card(Suit.HEARTS, Rank.ACE, true)
        val state = BoardState(
            tableau = List(7) { i ->
                if (i == 0) listOf(ace) else emptyList()
            },
            foundations = List(4) { emptyList() },
            stock = emptyList(),
            waste = emptyList()
        )
        val move = solver.getNextMove(state)
        assertTrue(move is Move.TableauToFoundation)
    }

    @Test
    fun solver_returnsNullWhenWon() {
        val engine = SolitaireEngine()
        val solver = KlondikeSolver(engine)
        val foundations = Suit.entries.map { suit ->
            Rank.entries.map { Card(suit, it, true) }
        }
        val won = BoardState(
            tableau = List(7) { emptyList() },
            foundations = foundations,
            stock = emptyList(),
            waste = emptyList()
        )
        assertNull(solver.getNextMove(won))
    }

    @Test
    fun solver_detectsStuckEmptyBoardWithNoStock() {
        val engine = SolitaireEngine()
        val solver = KlondikeSolver(engine)
        // Single face-up 5 with nowhere to go and empty stock/waste
        val state = BoardState(
            tableau = listOf(
                listOf(Card(Suit.CLUBS, Rank.FIVE, true)),
                emptyList(), emptyList(), emptyList(),
                emptyList(), emptyList(), emptyList()
            ),
            foundations = List(4) { emptyList() },
            stock = emptyList(),
            waste = emptyList()
        )
        assertNull(solver.getNextMove(state))
    }

    @Test
    fun fingerprint_changesAfterDraw() {
        val engine = SolitaireEngine(Random(3))
        val a = engine.newGame()
        val b = engine.apply(a, Move.DrawStock)!!
        assertTrue(a.fingerprint() != b.fingerprint())
    }
}
