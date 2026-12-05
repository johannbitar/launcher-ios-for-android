package net.adnan120hz.camera26

import kotlin.math.abs

/** Tracks the shutter pointer outside the button and through a second-finger pinch. */
internal class ShutterGesture(private val lockDistance: Float, private val slop: Float) {
    enum class Action { NONE, TAP, BEGIN_HOLD_AND_ZOOM, ZOOM, LOCK }

    var active = true
        private set
    var started = false
        private set
    var locked = false
        private set
    var lockArmed = false
        private set

    private var canTap = true
    private var pinchOffsetX = 0f
    private var pinchOffsetY = 0f

    fun beginHold(): Boolean {
        if (!active || started) return false
        started = true
        return true
    }

    fun move(
        x: Float, y: Float, deltaY: Float, multi: Boolean,
        pressed: Boolean, cancelled: Boolean, canDragToRecord: Boolean = false
    ): Action {
        if (!active) return Action.NONE
        if (cancelled) {
            active = false
            return Action.NONE
        }
        if (multi) {
            pinchOffsetX = x
            pinchOffsetY = y
            canTap = false
            lockArmed = false
        }

        val horizontalDrag = x - pinchOffsetX
        val verticalDrag = y - pinchOffsetY
        if (!started && !multi && (abs(horizontalDrag) > slop || abs(verticalDrag) > slop)) {
            canTap = false
            val upwardDrag = verticalDrag < -slop && -verticalDrag > abs(horizontalDrag)
            if (canDragToRecord && upwardDrag && pressed && beginHold()) {
                return Action.BEGIN_HOLD_AND_ZOOM
            }
            // An early upward slide can continue into a hold. Other directions dismiss the button.
            if (!upwardDrag) {
                active = false
                return Action.NONE
            }
        }

        if (!multi && started) {
            lockArmed = horizontalDrag >= lockDistance && horizontalDrag > abs(verticalDrag)
        }
        if (!pressed) {
            active = false
            locked = lockArmed
            return when {
                locked -> Action.LOCK
                !started && canTap -> Action.TAP
                else -> Action.NONE
            }
        }
        return if (started && !multi && !lockArmed && deltaY != 0f) Action.ZOOM else Action.NONE
    }
}
