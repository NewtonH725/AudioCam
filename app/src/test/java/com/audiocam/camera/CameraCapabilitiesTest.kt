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

    @Test
    fun pickBestSizePairs_prefers16by9OverLarger4by3() {
        val sizes = listOf(
            3264 to 2448, // 4:3 (7.99M px)
            1920 to 1080, // 16:9 (2.07M px)
            1600 to 1200  // 4:3
        )
        assertEquals(1920 to 1080, CameraCapabilities.pickBestSizePairs(sizes, 3840, 2160))

        val with4k = sizes + (3840 to 2160)
        assertEquals(3840 to 2160, CameraCapabilities.pickBestSizePairs(with4k, 3840, 2160))
    }
}
