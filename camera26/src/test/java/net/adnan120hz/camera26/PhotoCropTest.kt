package net.adnan120hz.camera26

import org.junit.Assert.assertEquals
import org.junit.Test

class PhotoCropTest {
    @Test fun wideCropUsesWidthAndNeverClaimsTheEntireTwelveMegapixels() {
        assertEquals(CropSize(4080, 2295), photoCropSize(4080, 3060, PhotoAspect.RATIO_16_9, 1f))
        assertEquals(CropSize(2295, 4080), photoCropSize(3060, 4080, PhotoAspect.RATIO_16_9, 1f))
    }

    @Test fun threefoldExtraCropKeepsOnlyOneNinthOfTheSourcePixels() {
        assertEquals(CropSize(1360, 1020), photoCropSize(4080, 3060, null, 3f))
        assertEquals(CropSize(1360, 765), photoCropSize(4080, 3060, PhotoAspect.RATIO_16_9, 3f))
    }

    @Test fun nativeSquareAndMalformedZoomRemainBounded() {
        assertEquals(CropSize(3060, 3060), photoCropSize(4080, 3060, PhotoAspect.SQUARE, 1f))
        assertEquals(CropSize(4080, 3060), photoCropSize(4080, 3060, null, Float.NaN))
    }
}
