package com.audiocam.audio

import org.junit.Assert.assertEquals
import org.junit.Test

class AudioSlowMotionTest {

    private fun packStereo(vararg pairs: Pair<Int, Int>): ByteArray {
        val out = ByteArray(pairs.size * 4)
        pairs.forEachIndexed { idx, (l, r) ->
            val o = idx * 4
            out[o] = (l and 0xFF).toByte()
            out[o + 1] = ((l ushr 8) and 0xFF).toByte()
            out[o + 2] = (r and 0xFF).toByte()
            out[o + 3] = ((r ushr 8) and 0xFF).toByte()
        }
        return out
    }

    private fun unpackStereo(bytes: ByteArray): List<Pair<Int, Int>> {
        val frames = bytes.size / 4
        return List(frames) { idx ->
            val o = idx * 4
            val l = ((bytes[o + 1].toInt()) shl 8) or (bytes[o].toInt() and 0xFF)
            val r = ((bytes[o + 3].toInt()) shl 8) or (bytes[o + 2].toInt() and 0xFF)
            l to r
        }
    }

    @Test
    fun stretch2x_doublesLengthAndInterpolatesAcrossChunks() {
        val state = AudioSlowMotion.State()
        val chunk1 = packStereo(100 to -100, 300 to -300)
        val out1 = AudioSlowMotion.stretch2xStereoPcm16(chunk1, chunk1.size, state)
        assertEquals(16, out1.size)
        assertEquals(
            listOf(100 to -100, 100 to -100, 200 to -200, 300 to -300),
            unpackStereo(out1)
        )

        val chunk2 = packStereo(500 to -500)
        val out2 = AudioSlowMotion.stretch2xStereoPcm16(chunk2, chunk2.size, state)
        assertEquals(8, out2.size)
        assertEquals(
            listOf(400 to -400, 500 to -500),
            unpackStereo(out2)
        )
    }
}
