package com.audiocam.audio

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class AudioRingBufferTest {

    @Test
    fun writeAndRead_preservesOrderAcrossWrapAround() {
        val ring = AudioRingBuffer(8)
        ring.write(floatArrayOf(1f, 2f, 3f, 4f, 5f))
        val firstRead = FloatArray(3)
        assertEquals(3, ring.read(firstRead))
        assertArrayEquals(floatArrayOf(1f, 2f, 3f), firstRead, 1e-5f)

        ring.write(floatArrayOf(6f, 7f, 8f, 9f, 10f))
        val secondRead = FloatArray(7)
        assertEquals(7, ring.read(secondRead))
        assertArrayEquals(floatArrayOf(4f, 5f, 6f, 7f, 8f, 9f, 10f), secondRead, 1e-5f)
        assertEquals(0L, ring.overruns)
        assertEquals(0L, ring.underruns)
    }

    @Test
    fun overrun_dropsOldestSamplesAndTracksCounter() {
        val ring = AudioRingBuffer(4)
        ring.write(floatArrayOf(1f, 2f, 3f))
        ring.write(floatArrayOf(4f, 5f, 6f))
        assertEquals(1L, ring.overruns)
        val out = FloatArray(4)
        assertEquals(4, ring.read(out))
        assertArrayEquals(floatArrayOf(3f, 4f, 5f, 6f), out, 1e-5f)
    }

    @Test
    fun underrun_zeroFillsRemainingAndTracksCounter() {
        val ring = AudioRingBuffer(4)
        ring.write(floatArrayOf(0.5f, -0.5f))
        val out = FloatArray(4)
        assertEquals(2, ring.read(out))
        assertEquals(1L, ring.underruns)
        assertArrayEquals(floatArrayOf(0.5f, -0.5f, 0f, 0f), out, 1e-5f)
    }
}
