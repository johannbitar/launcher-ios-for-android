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
    @Test
    fun dragIsIndependentOfTouchSampleFrequency() {
        val single = zoomAfterDrag(2f, -90f, 148f, 0.6f, 30f)
        val first = zoomAfterDrag(2f, -30f, 148f, 0.6f, 30f)
        val second = zoomAfterDrag(first, -30f, 148f, 0.6f, 30f)
        val third = zoomAfterDrag(second, -30f, 148f, 0.6f, 30f)
        assertEquals(single, third, 0.0001f)
    }

    @Test
    fun reversingAtZoomLimitRespondsImmediately() {
        val atMax = zoomAfterDrag(2f, -10000f, 148f, 0.6f, 30f)
        assertEquals(30f, atMax, 0f)
        val reversed = zoomAfterDrag(atMax, 10f, 148f, 0.6f, 30f)
        org.junit.Assert.assertTrue(reversed < atMax)
        val atMin = zoomAfterDrag(reversed, 10000f, 148f, 0.6f, 30f)
        assertEquals(0.6f, atMin, 0f)
        org.junit.Assert.assertTrue(zoomAfterDrag(atMin, -10f, 148f, 0.6f, 30f) > atMin)
    }

    @Test
    fun wheelMovesWithTheFingerAcrossTheGalaxyZoomRange() {
        val height = 96f
        val arcLength = height * ZOOM_WHEEL_RADIUS_SCALE *
            Math.toRadians(ZOOM_WHEEL_SWEEP_DEGREES.toDouble()).toFloat()
        val min = 0.57f
        val max = 10f
        val sensitivity = zoomWheelSensitivity(height, min, max)
        val halfway = zoomAfterDrag(min, -arcLength / 2, sensitivity, min, max)
        assertEquals(0.5f, zoomFraction(halfway, min, max), 0.0001f)
        assertEquals(max, zoomAfterDrag(min, -arcLength, sensitivity, min, max), 0.0001f)
    }

    @Test
    fun invalidPointerSamplesDoNotCorruptZoom() {
        assertEquals(2f, zoomAfterDrag(2f, Float.NaN, 148f, 0.6f, 30f), 0f)
        assertEquals(2f, zoomAfterDrag(2f, 10f, 0f, 0.6f, 30f), 0f)
        assertEquals(1f, zoomAfterDrag(1f, -100f, 148f, 1f, 1f), 0f)
    }
}
