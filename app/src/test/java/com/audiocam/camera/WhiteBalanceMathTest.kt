package com.audiocam.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WhiteBalanceMathTest {

    @Test
    fun warmKelvin_boostsBlueOverRedToNeutralizeWarmLight() {
        val warm = WhiteBalanceMath.kelvinAndTintToGains(kelvin = 2800, tint = 0)
        val cool = WhiteBalanceMath.kelvinAndTintToGains(kelvin = 8500, tint = 0)

        assertTrue("Warm light should have higher blue gain than cool light", warm.blue > cool.blue)
        assertTrue("Cool light should have higher red gain than warm light", cool.red > warm.red)
        assertEquals(1.0f, warm.greenEven, 1e-5f)
        assertEquals(1.0f, warm.greenOdd, 1e-5f)
    }

    @Test
    fun tint_scalesRedAndBlueSymmetricallyAroundGreen() {
        val greenTint = WhiteBalanceMath.kelvinAndTintToGains(kelvin = 5500, tint = -40)
        val magentaTint = WhiteBalanceMath.kelvinAndTintToGains(kelvin = 5500, tint = 40)

        assertTrue(magentaTint.red > greenTint.red)
        assertTrue(magentaTint.blue > greenTint.blue)
    }

    @Test
    fun outOfRangeKelvinAndTint_areClampedSafely() {
        val tooLow = WhiteBalanceMath.kelvinAndTintToGains(kelvin = 500, tint = -200)
        val minClamped = WhiteBalanceMath.kelvinAndTintToGains(
            kelvin = WhiteBalanceMath.MIN_KELVIN,
            tint = WhiteBalanceMath.MIN_TINT
        )
        assertEquals(minClamped, tooLow)

        val tooHigh = WhiteBalanceMath.kelvinAndTintToGains(kelvin = 25000, tint = 200)
        val maxClamped = WhiteBalanceMath.kelvinAndTintToGains(
            kelvin = WhiteBalanceMath.MAX_KELVIN,
            tint = WhiteBalanceMath.MAX_TINT
        )
        assertEquals(maxClamped, tooHigh)
    }
}
