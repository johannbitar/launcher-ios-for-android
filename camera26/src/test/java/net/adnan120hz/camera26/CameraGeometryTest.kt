package net.adnan120hz.camera26

import org.junit.Assert.assertEquals
import org.junit.Test

class CameraGeometryTest {
    @Test fun fitsFourByThreeWithoutReservingAnArtificialTopBand() {
        val (width, height) = previewAreaDp(PhotoAspect.RATIO_4_3, true, 393f, 590f)
        assertEquals(393f, width, 0.01f)
        assertEquals(524f, height, 0.01f)
    }

    @Test fun preservesWideFramingOnShortDisplaysAndInVideo() {
        val (width, height) = previewAreaDp(PhotoAspect.RATIO_4_3, false, 393f, 590f)
        assertEquals(590f * 9f / 16f, width, 0.01f)
        assertEquals(590f, height, 0.01f)
    }
}
