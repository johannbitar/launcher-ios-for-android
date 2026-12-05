package net.adnan120hz.camera26

import org.junit.Assert.*
import org.junit.Test

class ShutterGestureTest {
    @Test fun tapEndsWithoutRecording() {
        val touch = ShutterGesture(70f, 8f)
        assertEquals(ShutterGesture.Action.TAP, touch.move(0f, 0f, 0f, false, false, false))
        assertFalse(touch.beginHold())
    }

    @Test fun verticalDragZoomsAndReleaseEndsHold() {
        val touch = ShutterGesture(70f, 8f)
        assertTrue(touch.beginHold())
        assertEquals(ShutterGesture.Action.ZOOM, touch.move(3f, -60f, -30f, false, true, false))
        assertEquals(ShutterGesture.Action.NONE, touch.move(3f, -60f, 0f, false, false, false))
        assertFalse(touch.locked)
        assertFalse(touch.active)
    }

    @Test fun horizontalSlideArmsLockAndOnlyReleaseCommits() {
        val touch = ShutterGesture(70f, 8f)
        touch.beginHold()
        touch.move(83f, 3f, 3f, false, true, false)
        assertTrue(touch.lockArmed)
        assertFalse(touch.locked)
        assertEquals(ShutterGesture.Action.LOCK, touch.move(83f, 3f, 0f, false, false, false))
        assertTrue(touch.locked)
    }

    @Test fun pinchDoesNotCancelOrLockTheShutterPointer() {
        val touch = ShutterGesture(70f, 8f)
        touch.beginHold()
        assertEquals(ShutterGesture.Action.NONE, touch.move(90f, -40f, -15f, true, true, false))
        assertTrue(touch.active)
        assertFalse(touch.lockArmed)
        assertEquals(ShutterGesture.Action.ZOOM, touch.move(12f, -55f, -15f, false, true, false))
    }

    @Test fun cancellationCannotLockOrTakeAPhoto() {
        val touch = ShutterGesture(70f, 8f)
        touch.beginHold()
        touch.move(83f, 0f, 0f, false, true, false)
        assertEquals(ShutterGesture.Action.NONE, touch.move(83f, 0f, 0f, false, true, true))
        assertFalse(touch.active)
        assertFalse(touch.locked)
    }

    @Test fun earlyDragCannotTurnIntoATapOrHold() {
        val touch = ShutterGesture(70f, 8f)
        touch.move(18f, 0f, 0f, false, true, false)
        assertFalse(touch.beginHold())
        assertEquals(ShutterGesture.Action.NONE, touch.move(0f, 0f, 0f, false, false, false))
    }
}
