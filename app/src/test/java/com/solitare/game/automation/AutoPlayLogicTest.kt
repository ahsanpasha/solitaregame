package com.solitare.game.automation

import com.solitare.game.game.Move
import com.solitare.game.game.SolitaireEngine
import com.solitare.game.game.Suit
import com.solitare.game.solver.KlondikeSolver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoPlayLogicTest {

    private val engine = SolitaireEngine()

    @Test
    fun verifier_detectsNoChange() {
        val board = engine.newGame()
        val move = Move.DrawStock
        val expected = engine.apply(board, move)!!
        val result = MoveVerifier.verify(board, expected, board, move, engine)
        assertEquals(MoveVerifier.Result.NO_CHANGE, result)
    }

    @Test
    fun verifier_acceptsExpected() {
        val board = engine.newGame()
        val move = Move.DrawStock
        val expected = engine.apply(board, move)!!
        val result = MoveVerifier.verify(board, expected, expected, move, engine)
        assertEquals(MoveVerifier.Result.OK, result)
    }

    @Test
    fun verifyVisible_acceptsWhenOnlyHiddenCardsDiffer() {
        val board = engine.newGame()
        val move = Move.DrawStock
        val expected = engine.apply(board, move)!!
        // Hidden tableau placeholders differ; visible tops unchanged.
        val mutatedTableau = expected.tableau.map { col ->
            col.map { c ->
                if (!c.faceUp) c.copy(suit = Suit.entries[(c.suit.ordinal + 1) % 4]) else c
            }
        }
        val reshuffled = expected.copy(tableau = mutatedTableau)
        assertTrue(expected.fingerprint() != reshuffled.fingerprint())
        assertEquals(expected.visibleFingerprint(), reshuffled.visibleFingerprint())
        val result = MoveVerifier.verifyVisible(board, expected, reshuffled, move, engine)
        assertEquals(MoveVerifier.Result.OK, result)
    }

    @Test
    fun solver_stopsOnRepeatedVisit() {
        val solver = KlondikeSolver(engine)
        val board = engine.newGame()
        solver.markVisited(board)
        assertNull(solver.getNextMove(board))
    }

    @Test
    fun solver_returnsMoveOnFreshDeal() {
        val solver = KlondikeSolver(engine)
        val board = engine.newGame()
        val move = solver.getNextMove(board)
        assertNotNull(move)
    }

    @Test
    fun humanTiming_betweenMovesPositive() {
        val timing = HumanTiming(speedMultiplier = 1f)
        repeat(20) {
            val d = timing.betweenMovesMs()
            assertTrue("delay=$d", d in 70L..900L)
        }
    }

    @Test
    fun dragDuration_scalesWithDistance() {
        val timing = HumanTiming(speedMultiplier = 1f)
        val short = timing.dragDurationForDistance(80f, 100f)
        val long = timing.dragDurationForDistance(500f, 100f)
        assertTrue("short=$short long=$long", long >= short)
        assertTrue("short=$short", short in 520L..1600L)
    }

    @Test
    fun pressHold_inHumanRange() {
        val timing = HumanTiming(speedMultiplier = 1f)
        repeat(10) {
            val h = timing.pressHoldMs()
            assertTrue("hold=$h", h in 280L..550L)
        }
    }

    @Test
    fun turbo_isFasterThanSlow() {
        val slow = HumanTiming(speedMultiplier = AutoPlaySpeed.SLOW.multiplier)
        val turbo = HumanTiming(speedMultiplier = AutoPlaySpeed.TURBO.multiplier)
        val slowDelay = (1..15).map { slow.betweenMovesMs() }.average()
        val turboDelay = (1..15).map { turbo.betweenMovesMs() }.average()
        assertTrue(turboDelay < slowDelay)
    }

    @Test
    fun centerJitter_withinFivePx() {
        val timing = HumanTiming(speedMultiplier = 1f)
        repeat(30) {
            val (jx, jy) = timing.centerJitterPx(1f)
            assertTrue("jx=$jx", jx in -5.01f..5.01f)
            assertTrue("jy=$jy", jy in -5.01f..5.01f)
        }
    }

    @Test
    fun postDragWait_inVerifyRange() {
        val timing = HumanTiming(speedMultiplier = 1f)
        repeat(10) {
            val w = timing.postDragVerifyWaitMs()
            assertTrue("wait=$w", w in 380L..700L)
        }
    }
}
