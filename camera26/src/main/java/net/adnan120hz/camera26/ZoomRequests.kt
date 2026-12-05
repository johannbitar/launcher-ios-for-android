package net.adnan120hz.camera26

/** The camera receives one request at a time. UI input can keep moving while it settles. */
internal class ZoomRequests {
    class Request(val ratio: Float)

    private var inFlight: Request? = null
    private var pending: Float? = null
    private var lastSent: Float? = null

    fun offer(ratio: Float): Request? {
        if (!ratio.isFinite() || ratio <= 0f) return null
        pending = ratio
        return next()
    }

    fun complete(request: Request): Request? {
        if (request !== inFlight) return null
        inFlight = null
        return next()
    }

    fun reset() {
        inFlight = null
        pending = null
        lastSent = null
    }

    private fun next(): Request? {
        if (inFlight != null) return null
        val ratio = pending ?: return null
        pending = null
        if (ratio == lastSent) return null
        lastSent = ratio
        return Request(ratio).also { inFlight = it }
    }
}
