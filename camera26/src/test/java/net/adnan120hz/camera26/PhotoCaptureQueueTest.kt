package net.adnan120hz.camera26

import org.junit.Assert.*
import org.junit.Test

class PhotoCaptureQueueTest {
    @Test fun limitsNativeRequestsAndAcceptsAnotherAfterSave() {
        val queue = PhotoCaptureQueue()
        val first = checkNotNull(queue.enqueue(edited = false))
        assertNotNull(queue.enqueue(edited = false))
        assertNotNull(queue.enqueue(edited = false))
        assertNull(queue.enqueue(edited = false))
        queue.finish(first)
        queue.finish(first)
        assertNotNull(queue.enqueue(edited = false))
        assertNull(queue.enqueue(edited = false))
    }

    @Test fun slowEditDoesNotReserveTheNativeLane() {
        val queue = PhotoCaptureQueue()
        val edit = checkNotNull(queue.enqueue(edited = true))
        assertNull(queue.enqueue(edited = true))
        val native = checkNotNull(queue.enqueue(edited = false))
        queue.finish(native)
        queue.finish(edit)
        assertFalse(queue.busy)
    }
}
