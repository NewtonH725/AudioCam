package com.audiocam.camera

import org.junit.Assert.assertEquals
import org.junit.Test

class CameraCapabilitiesTest {

    @Test
    fun pickBestFpsPair_prefersExactMatchThenUpperMatch() {
        val ranges = listOf(
            15 to 30,
            30 to 30,
            24 to 60
        )
        assertEquals(30 to 30, CameraCapabilities.pickBestFpsPair(ranges, 30))
        assertEquals(24 to 60, CameraCapabilities.pickBestFpsPair(ranges, 60))
    }

    @Test
    fun pickBestFpsPair_handlesEmptyList() {
        assertEquals(60 to 60, CameraCapabilities.pickBestFpsPair(emptyList(), 60))
    }

    @Test
    fun computeOrientationHint_handlesPortraitAndLandscape() {
        // Rear camera (sensorOrientation = 90)
        assertEquals(90, CameraCapabilities.computeOrientationHint(90, 0, isFront = false))
        assertEquals(0, CameraCapabilities.computeOrientationHint(90, 270, isFront = false))
        assertEquals(180, CameraCapabilities.computeOrientationHint(90, 90, isFront = false))

        // Front camera (sensorOrientation = 270)
        assertEquals(270, CameraCapabilities.computeOrientationHint(270, 0, isFront = true))
        assertEquals(0, CameraCapabilities.computeOrientationHint(270, 270, isFront = true))
    }
}
