package net.adnan120hz.camera26

/** The camera receives one request at a time. UI input can keep moving while it settles. */
internal class ZoomRequests {
    class Request(val ratio: Float)

    private var inFlight: Request? = null
    private var pending: Float? = null
    private var lastApplied: Float? = null

    fun offer(ratio: Float): Request? {
        if (!ratio.isFinite() || ratio <= 0f) return null
        pending = ratio
        return next()
    }

    fun complete(request: Request, applied: Boolean = true): Request? {
        if (request !== inFlight) return null
        inFlight = null
        if (applied) lastApplied = request.ratio
        return next()
    }

    fun reset() {
        inFlight = null
        pending = null
        lastApplied = null
    }

    private fun next(): Request? {
        if (inFlight != null) return null
        val ratio = pending ?: return null
        pending = null
        if (ratio == lastApplied) return null
        return Request(ratio).also { inFlight = it }
    }
}
