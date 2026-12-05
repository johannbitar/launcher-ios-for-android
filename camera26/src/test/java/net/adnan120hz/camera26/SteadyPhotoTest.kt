package net.adnan120hz.camera26

import kotlin.math.abs
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SteadyPhotoTest {
    private fun grey(value: Int) = 0xFF000000.toInt() or (value * 0x010101)

    @Test fun alignsSmallIntegerCameraJitter() {
        val width = 192
        val height = 144
        val random = Random(24)
        val pixels = IntArray(width * height) { grey(random.nextInt(40, 180)) }
        fun source(x: Int, y: Int) = pixels[y * width + x]
        val alignment = requireNotNull(SteadyPhoto.align(width, height, ::source) { x, y ->
            source((x - 3).coerceIn(0, width - 1), (y + 3).coerceIn(0, height - 1))
        })
        assertEquals(3, alignment.x)
        assertEquals(-3, alignment.y)
        assertEquals(0.0, alignment.error, 0.01)
    }

    @Test fun rejectsBrightnessChangesAndPreservesLargeLocalDifferences() {
        assertNull(SteadyPhoto.align(192, 144, { _, _ -> grey(70) }, { _, _ -> grey(130) }))
        assertEquals(grey(76), SteadyPhoto.blend(grey(76), grey(124)))
        assertEquals(grey(241), SteadyPhoto.blend(grey(241), grey(248)))
    }

    @Test fun reducesSyntheticNoiseAgainstKnownReference() {
        val random = Random(405)
        var baselineError = 0
        var mergedError = 0
        repeat(20_000) { i ->
            val truth = 55 + i % 100
            val first = truth + random.nextInt(-5, 6)
            val second = truth + random.nextInt(-5, 6)
            baselineError += abs(first - truth)
            mergedError += abs((SteadyPhoto.blend(grey(first), grey(second)) and 255) - truth)
        }
        println("Synthetic noise MAE: ${baselineError / 20_000.0} native, ${mergedError / 20_000.0} paired")
        assertTrue("Baseline absolute error=$baselineError, fused=$mergedError", mergedError < baselineError)
    }

    @Test fun portraitMaskKeepsSolidSubjectAndSoftensBoundaries() {
        assertEquals(255, smoothPortraitBackground(0f))
        assertEquals(0, smoothPortraitBackground(1f))
        assertTrue(smoothPortraitBackground(0.5f) in 124..130)
    }
}
