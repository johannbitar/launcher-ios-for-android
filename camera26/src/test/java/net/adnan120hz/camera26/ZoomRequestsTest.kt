package net.adnan120hz.camera26

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ZoomRequestsTest {
    @Test
    fun keepsOnlyTheLastDragPositionDuringAnInFlightRequest() {
        val requests = ZoomRequests()
        val first = checkNotNull(requests.offer(1f))
        assertNull(requests.offer(1.3f))
        assertNull(requests.offer(2.15f))
        val last = checkNotNull(requests.complete(first))
        assertEquals(2.15f, last.ratio, 0f)
        assertNull(requests.complete(last))
    }

    @Test
    fun oldCameraCannotFlushTheNewCameraQueue() {
        val requests = ZoomRequests()
        val old = checkNotNull(requests.offer(1f))
        requests.reset()
        val current = checkNotNull(requests.offer(1f))
        assertNull(requests.offer(3f))
        assertNull(requests.complete(old))
        assertEquals(3f, checkNotNull(requests.complete(current)).ratio, 0f)
    }

    @Test
    fun aRejectedZoomRatioCanBeRequestedAgain() {
        val requests = ZoomRequests()
        val attempted = checkNotNull(requests.offer(2f))
        assertNull(requests.complete(attempted, applied = false))
        assertEquals(2f, checkNotNull(requests.offer(2f)).ratio, 0f)
    }
}
