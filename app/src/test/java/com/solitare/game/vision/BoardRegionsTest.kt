package com.solitare.game.vision

import android.graphics.Rect
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * JVM unit tests cannot rely on [Rect] geometry (Android stubs).
 * Geometry helpers are validated via compile + device runs; here we cover
 * pure arithmetic helpers.
 */
class BoardRegionsTest {

    private fun regions(cardW: Int = 100): BoardRegions = BoardRegions(
        tableau = List(7) { Rect() },
        foundations = List(4) { Rect() },
        stock = Rect(),
        waste = Rect(),
        cardWidth = cardW,
        cardHeight = 140,
        faceOffset = 28,
        frameWidth = 1080,
        frameHeight = 2400
    )

    @Test
    fun wasteFanStep_scalesWithCardWidth() {
        assertEquals(30, regions(100).wasteFanStep())
        assertEquals(24, regions(80).wasteFanStep())
        assertEquals(8, regions(10).wasteFanStep())
    }

    @Test
    fun wasteTopRect_isCallable() {
        val r = regions()
        // Android Rect stubs don't implement equals(); just ensure the helper runs.
        r.wasteTopRect(fanCount = 1)
        r.wasteTopRect(fanCount = 3)
    }
}
