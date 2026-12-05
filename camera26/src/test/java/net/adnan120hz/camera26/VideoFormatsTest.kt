package net.adnan120hz.camera26

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VideoFormatsTest {
    @Test fun declared8kProfileCanUseCameraDefaultExposureRange() {
        assertEquals(30, selectEightKFrameRate(30, 33_333_334L, emptyList()))
    }

    @Test fun slower8kStreamFallsBackToAReported24FpsRange() {
        assertEquals(24, selectEightKFrameRate(30, 41_666_667L, listOf(15..30, 24..24)))
    }

    @Test fun absentTimingMetadataDoesNotInventAn8kFrameRate() {
        assertNull(selectEightKFrameRate(null, 0L, listOf(15..30)))
        assertNull(selectEightKFrameRate(null, 33_333_334L, listOf(15..60)))
    }
}
