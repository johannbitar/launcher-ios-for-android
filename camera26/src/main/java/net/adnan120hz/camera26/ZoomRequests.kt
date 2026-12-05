package net.adnan120hz.camera26

/** Holds at most one unsent value. The caller paces submissions independently of acknowledgements. */
internal class ZoomRequests {
    data class Request(val ratio: Float, val sequence: Long)
    private var sequence = 0L
    private var pending: Float? = null
    private var sentRatio: Float? = null
    val hasPending: Boolean get() = pending != null
    val requestedRatio: Float? get() = pending ?: sentRatio

    fun offer(ratio: Float) {
        if (!ratio.isFinite() || ratio <= 0f) return
        pending = ratio.takeUnless { it == sentRatio }
    }

    fun take(): Request? {
        val ratio = pending ?: return null
        pending = null
        sentRatio = ratio
        return Request(ratio, ++sequence)
    }

    fun isSuperseded(request: Request): Boolean = request.sequence != sequence

    fun retryAfterFailure(request: Request) {
        if (!isSuperseded(request)) sentRatio = null
    }

    fun reset(initialRatio: Float? = null) {
        sequence++
        pending = null
        sentRatio = initialRatio
    }
}

internal enum class ZoomOutcome { APPLIED, SUPERSEDED, SESSION_CHANGED, CANCELLED, FAILED }

internal fun classifyZoomOutcome(sameSession: Boolean, superseded: Boolean, cancelled: Boolean): ZoomOutcome =
    when {
        !sameSession -> ZoomOutcome.SESSION_CHANGED
        !cancelled -> ZoomOutcome.FAILED
        superseded -> ZoomOutcome.SUPERSEDED
        else -> ZoomOutcome.CANCELLED
    }
