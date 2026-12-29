package com.audiocam.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class Lut3DLoaderTest {

    @Test
    fun parseCube_identity2x2x2_packs2DStripCorrectly() {
        val cube = """
            # Test identity 2x2x2
            TITLE "Identity"
            LUT_3D_SIZE 2
            DOMAIN_MIN 0.0 0.0 0.0
            DOMAIN_MAX 1.0 1.0 1.0
            0.0 0.0 0.0
            1.0 0.0 0.0
            0.0 1.0 0.0
            1.0 1.0 0.0
            0.0 0.0 1.0
            1.0 0.0 1.0
            0.0 1.0 1.0
            1.0 1.0 1.0
        """.trimIndent()

        val data = Lut3DLoader.parseCube(cube)
        assertEquals(2, data.size)
        assertEquals(4, data.width)
        assertEquals(2, data.height)
        assertEquals(4 * 2 * 3, data.rgbBytes.size)

        // (r=1, g=0, b=1) -> x = 1*2 + 1 = 3, y = 0 -> (255, 0, 255)
        val idx = (0 * data.width + 3) * 3
        assertEquals(255, data.rgbBytes[idx].toInt() and 0xFF)
        assertEquals(0, data.rgbBytes[idx + 1].toInt() and 0xFF)
        assertEquals(255, data.rgbBytes[idx + 2].toInt() and 0xFF)

        // (r=0, g=1, b=1) -> x = 1*2 + 0 = 2, y = 1 -> (0, 255, 255)
        val idx2 = (1 * data.width + 2) * 3
        assertEquals(0, data.rgbBytes[idx2].toInt() and 0xFF)
        assertEquals(255, data.rgbBytes[idx2 + 1].toInt() and 0xFF)
        assertEquals(255, data.rgbBytes[idx2 + 2].toInt() and 0xFF)
    }

    @Test
    fun parseCube_allBundledAssetLuts_areValid33x33x33() {
        val lutsDir = listOf(
            File("src/main/assets/luts"),
            File("app/src/main/assets/luts")
        ).firstOrNull { it.isDirectory }
        assertTrue("Directory assets/luts non trovata", lutsDir != null)

        val expected = listOf(
            "fujifilm_eterna.cube",
            "kodak_2383.cube",
            "teal_orange.cube",
            "kodak_portra_400.cube",
            "fuji_3513.cube",
            "cinestill_800t.cube"
        )
        expected.forEach { fileName ->
            val file = File(lutsDir, fileName)
            assertTrue("File mancante: ${file.path}", file.exists())
            val data = Lut3DLoader.parseCube(file.readText())
            assertEquals("size mismatch in $fileName", 33, data.size)
            assertEquals("width mismatch in $fileName", 1089, data.width)
            assertEquals("height mismatch in $fileName", 33, data.height)
            assertEquals("bytes mismatch in $fileName", 1089 * 33 * 3, data.rgbBytes.size)
        }
    }
}
