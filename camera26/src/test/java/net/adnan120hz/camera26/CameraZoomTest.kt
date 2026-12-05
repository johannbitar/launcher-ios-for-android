package net.adnan120hz.camera26

import org.junit.Assert.assertEquals
import org.junit.Test

class CameraZoomTest {
    @Test
    fun clampsTicksToTheActiveLensRange() {
        assertEquals(0f, zoomFraction(0.4f, 0.6f, 30f), 0.0001f)
        assertEquals(1f, zoomFraction(40f, 0.6f, 30f), 0.0001f)
    }

    @Test
    fun equalMultipliersMoveTheWheelByEqualDistances() {
        val a = zoomFraction(2f, 1f, 8f)
        val b = zoomFraction(4f, 1f, 8f)
        val c = zoomFraction(8f, 1f, 8f)
        assertEquals(a, b - a, 0.0001f)
        assertEquals(a, c - b, 0.0001f)
    }

    @Test
    fun fixedLensProducesAValidWheelPosition() {
        assertEquals(0f, zoomFraction(1f, 1f, 1f), 0f)
    }
}
