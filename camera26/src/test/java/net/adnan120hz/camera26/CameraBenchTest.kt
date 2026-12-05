package net.adnan120hz.camera26

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CameraBenchTest {
    @Test fun noiseInAnUnchangedSceneDoesNotQualifyAsVisibleZoom() {
        val reference = IntArray(48 * 32) { 12 + it % 200 }
        val noise = IntArray(reference.size) { reference[it] + (it % 7 - 3) }
        assertTrue(previewMeanDifference(reference, noise) < PREVIEW_CHANGE_THRESHOLD)
    }

    @Test fun visiblePixelChangesAndInvalidFramesAreSeparated() {
        assertEquals(20.0, previewMeanDifference(intArrayOf(60, 90), intArrayOf(80, 70)), 0.001)
        assertEquals(0.0, previewMeanDifference(intArrayOf(60), intArrayOf()), 0.001)
    }
}
