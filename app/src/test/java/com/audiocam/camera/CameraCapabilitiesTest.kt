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
}
