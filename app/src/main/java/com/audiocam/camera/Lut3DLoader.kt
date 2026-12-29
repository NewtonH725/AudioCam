package com.audiocam.camera

import android.content.Context
import java.io.BufferedReader
import java.io.InputStreamReader
import kotlin.math.roundToInt

/**
 * Caricatore e parser per 3D LUT standard Adobe (.cube).
 * Impacchetta la griglia NxNxN in una 2D strip RGB888 di dimensioni (N*N) x N
 * pronta per `GLES20.glTexImage2D` con interpolazione trilineare in fragment shader.
 */
object Lut3DLoader {

    data class Lut3DData(
        val size: Int,
        val width: Int,
        val height: Int,
        val rgbBytes: ByteArray
    )

    fun loadFromAsset(context: Context, assetPath: String): Lut3DData {
        context.assets.open(assetPath).use { stream ->
            val text = BufferedReader(InputStreamReader(stream)).readText()
            return parseCube(text)
        }
    }

    /**
     * Parsa una 3D LUT in formato Adobe `.cube` (ordinamento standard: R varia più velocemente,
     * poi G, poi B) e la impacchetta in una texture 2D strip (width = N*N, height = N):
     *   pixel(x = b * N + r, y = g) = (R, G, B) in [0..255].
     */
    fun parseCube(cubeText: String): Lut3DData {
        var size = 0
        val triplets = ArrayList<Float>(33 * 33 * 33 * 3)

        cubeText.lineSequence().forEach { rawLine ->
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("#")) return@forEach
            when {
                line.startsWith("LUT_3D_SIZE") -> {
                    size = line.substringAfter("LUT_3D_SIZE").trim().toIntOrNull() ?: 0
                }
                line.startsWith("TITLE") ||
                    line.startsWith("DOMAIN_MIN") ||
                    line.startsWith("DOMAIN_MAX") ||
                    line.startsWith("LUT_1D_SIZE") -> return@forEach
                else -> {
                    val parts = line.split(Regex("\\s+"))
                    if (parts.size >= 3) {
                        val r = parts[0].toFloatOrNull()
                        val g = parts[1].toFloatOrNull()
                        val b = parts[2].toFloatOrNull()
                        if (r != null && g != null && b != null) {
                            triplets.add(r)
                            triplets.add(g)
                            triplets.add(b)
                        }
                    }
                }
            }
        }

        require(size >= 2) { "LUT_3D_SIZE mancante o non valido nel file .cube" }
        val expectedEntries = size * size * size
        require(triplets.size == expectedEntries * 3) {
            "Numero voci LUT non valido: attese $expectedEntries, trovate ${triplets.size / 3}"
        }

        val width = size * size
        val height = size
        val rgbBytes = ByteArray(width * height * 3)

        var srcIdx = 0
        for (b in 0 until size) {
            for (g in 0 until size) {
                for (r in 0 until size) {
                    val outR = (triplets[srcIdx++].coerceIn(0f, 1f) * 255f).roundToInt().toByte()
                    val outG = (triplets[srcIdx++].coerceIn(0f, 1f) * 255f).roundToInt().toByte()
                    val outB = (triplets[srcIdx++].coerceIn(0f, 1f) * 255f).roundToInt().toByte()
                    val x = b * size + r
                    val y = g
                    val dst = (y * width + x) * 3
                    rgbBytes[dst] = outR
                    rgbBytes[dst + 1] = outG
                    rgbBytes[dst + 2] = outB
                }
            }
        }

        return Lut3DData(size = size, width = width, height = height, rgbBytes = rgbBytes)
    }
}
