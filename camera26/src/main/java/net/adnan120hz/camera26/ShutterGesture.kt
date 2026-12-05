package net.adnan120hz.camera26

import kotlin.math.abs

/** Tracks the original shutter pointer even when it moves outside the button. */
internal class ShutterGesture(private val lockDistance: Float, private val slop: Float) {
    enum class Action { NONE, TAP, ZOOM, LOCK }

    var active = true
        private set
    var started = false
        private set
    var locked = false
        private set
    var lockArmed = false
        private set

    fun beginHold(): Boolean {
        if (!active) return false
        started = true
        return true
    }

    fun move(x: Float, y: Float, deltaY: Float, multi: Boolean, pressed: Boolean, cancelled: Boolean): Action {
        if (!active) return Action.NONE
        if (cancelled || (!started && (multi || abs(x) > slop || abs(y) > slop))) {
            active = false
            return Action.NONE
        }
        if (!multi && started) {
            lockArmed = x >= lockDistance && x > abs(y)
        } else if (multi) {
            lockArmed = false
        }
        if (!pressed) {
            active = false
            locked = lockArmed
            return when {
                locked -> Action.LOCK
                !started -> Action.TAP
                else -> Action.NONE
            }
        }
        return if (started && !multi && !lockArmed && deltaY != 0f) Action.ZOOM else Action.NONE
    }
}
