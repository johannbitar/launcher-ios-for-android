package net.adnan120hz.camera26

/** Admission control for still requests on the main thread. A bitmap edit can hold several full-size buffers. */
internal class PhotoCaptureQueue {
    class Shot(val edited: Boolean)

    private val active = mutableSetOf<Shot>()
    val busy: Boolean get() = active.isNotEmpty()

    fun enqueue(edited: Boolean): Shot? {
        if (active.size >= 3 || (edited && active.any { it.edited })) return null
        return Shot(edited).also(active::add)
    }

    fun finish(shot: Shot) {
        active.remove(shot)
    }
}
