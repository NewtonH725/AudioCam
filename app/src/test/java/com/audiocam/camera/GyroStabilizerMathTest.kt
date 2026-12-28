package com.audiocam.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GyroStabilizerMathTest {

    @Test
    fun horizonLock_cancelsGravityRollWithinBounds() {
        val state = GyroStabilizerState()
        state.update(
            gxRadPerSec = 0f,
            gyRadPerSec = 0f,
            gzRadPerSec = 0f,
            dtSec = 0.01f,
            horizonLock = true,
            gravityRollRad = 0.25f
        )
        assertEquals(-0.25f, state.corrRoll, 1e-4f)
    }

    @Test
    fun stabilizationMatrix_staysWithinUnitTextureBoundsAtCorners() {
        val mat = FloatArray(16)
        GyroStabilizerState.computeStabilizationMatrix(
            corrYawRad = 0.1f,
            corrPitchRad = -0.1f,
            corrRollRad = 0.05f,
            cropZoom = 1.26f,
            outMatrix = mat
        )
        val corners = listOf(0f to 0f, 1f to 0f, 0f to 1f, 1f to 1f)
        for ((u, v) in corners) {
            val outU = mat[0] * u + mat[4] * v + mat[12]
            val outV = mat[1] * u + mat[5] * v + mat[13]
            assertTrue("u=$outU out of bounds [0,1]", outU in 0.0f..1.0f)
            assertTrue("v=$outV out of bounds [0,1]", outV in 0.0f..1.0f)
        }
    }

    @Test
    fun gcsvFormatter_producesValidGyroflowV13HeaderAndRow() {
        val header = GyroflowGcsvWriter.formatHeader("Pixel9ProXL")
        assertTrue(header.contains("GYROFLOW IMU LOG"))
        assertTrue(header.contains("version,1.3"))
        assertTrue(header.contains("tscale,0.000001"))

        val row = GyroflowGcsvWriter.formatSample(12345L, 0.125f, -0.5f, 1.0f)
        assertEquals("12345,0.125000,-0.500000,1.000000", row)
    }
}
