package net.adnan120hz.camera26

import org.junit.Assert.*
import org.junit.Test

class AutomaticToneTest {
    @Test fun onlyLiftsAnEligibleBacklitHistogram() {
        val backlit = IntArray(256).apply {
            this[43] = 60
            this[220] = 40
        }
        val balanced = IntArray(256).apply { this[120] = 60; this[224] = 40 }
        val veryDark = IntArray(256).apply { this[12] = 94; this[221] = 6 }
        assertTrue(AutomaticTone.shadowLift(backlit) in 3..17)
        assertEquals(0, AutomaticTone.shadowLift(balanced))
        assertEquals(0, AutomaticTone.shadowLift(veryDark))
    }

    @Test fun toneLiftPreservesWhiteBlackAndShadowChannelBalance() {
        val strength = 15
        val shadow = 0xFF324664.toInt()
        val corrected = AutomaticTone.correctedPixel(shadow, strength)
        fun red(pixel: Int) = (pixel ushr 16) and 255
        fun green(pixel: Int) = (pixel ushr 8) and 255
        assertTrue(red(corrected) > red(shadow))
        assertEquals(0.50, red(corrected).toDouble() / (corrected and 255), 0.02)
        assertEquals(0.70, green(corrected).toDouble() / (corrected and 255), 0.02)
        assertEquals(0xFF000000.toInt(), AutomaticTone.correctedPixel(0xFF000000.toInt(), strength))
        assertEquals(0xFFFFFFFF.toInt(), AutomaticTone.correctedPixel(0xFFFFFFFF.toInt(), strength))
        assertEquals(shadow, AutomaticTone.correctedPixel(shadow, 0))
    }
}
