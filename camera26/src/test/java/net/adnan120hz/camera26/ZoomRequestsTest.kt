package net.adnan120hz.camera26

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ZoomRequestsTest {
    @Test fun slowAcknowledgementCannotHoldTheLatestTarget() {
        val requests = ZoomRequests()
        requests.offer(1f)
        val first = checkNotNull(requests.take())
        requests.offer(1.3f)
        requests.offer(2.15f)
        val latest = checkNotNull(requests.take())
        assertEquals(2.15f, latest.ratio, 0f)
        assertTrue(requests.isSuperseded(first))
        assertFalse(requests.isSuperseded(latest))
        assertNull(requests.take())
    }

    @Test fun callbacksFromAnOldSessionCannotClearTheNewTarget() {
        val requests = ZoomRequests()
        requests.offer(2f)
        val old = checkNotNull(requests.take())
        requests.reset()
        requests.offer(3f)
        val current = checkNotNull(requests.take())
        requests.retryAfterFailure(old)
        requests.offer(3f)
        assertNull(requests.take())
        requests.retryAfterFailure(current)
        requests.offer(3f)
        assertEquals(3f, requests.take()?.ratio)
    }

    @Test fun thousandInputEventsNeedOnlyOnePendingTarget() {
        val requests = ZoomRequests()
        repeat(1_000) { requests.offer(1f + it / 100f) }
        assertEquals(10.99f, checkNotNull(requests.take()).ratio, 0.001f)
        assertNull(requests.take())
    }

    @Test fun identicalAndInvalidValuesDoNotScheduleWork() {
        val requests = ZoomRequests()
        requests.reset(1f)
        requests.offer(-1f)
        requests.offer(Float.NaN)
        requests.offer(1f)
        assertNull(requests.take())
    }

    @Test fun aCameraXCancellationIsDistinctFromAnInvalidRequest() {
        assertEquals(ZoomOutcome.SUPERSEDED, classifyZoomOutcome(true, true, true))
        assertEquals(ZoomOutcome.SESSION_CHANGED, classifyZoomOutcome(false, true, true))
        assertEquals(ZoomOutcome.CANCELLED, classifyZoomOutcome(true, false, true))
        assertEquals(ZoomOutcome.FAILED, classifyZoomOutcome(true, true, false))
    }
}
