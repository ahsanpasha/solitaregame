package com.solitare.game.automation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenCoordinateMapperTest {

    @Test
    fun toScreenF_preservesSubPixelWhenScaled() {
        val screen = ScreenCoordinateMapper.DisplaySize(1080, 2400)
        val (x, y) = ScreenCoordinateMapper.toScreenF(
            x = 100.7f,
            y = 200.3f,
            frameWidth = 540,
            frameHeight = 1200,
            screen = screen
        )
        assertEquals(201.4f, x, 0.05f)
        assertEquals(400.6f, y, 0.05f)
    }

    @Test
    fun toScreenF_identityWhenSizesMatch() {
        val screen = ScreenCoordinateMapper.DisplaySize(1080, 2400)
        val (x, y) = ScreenCoordinateMapper.toScreenF(
            512.25f, 900.75f, 1080, 2400, screen
        )
        assertEquals(512.25f, x, 0.001f)
        assertEquals(900.75f, y, 0.001f)
    }

    @Test
    fun toScreen_clampsToDisplay() {
        val screen = ScreenCoordinateMapper.DisplaySize(100, 200)
        val p = ScreenCoordinateMapper.toScreen(999f, -5f, 100, 200, screen)
        assertTrue(p.x in 0..99)
        assertTrue(p.y in 0..199)
    }
}
