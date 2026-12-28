package com.audiocam.camera

import android.hardware.camera2.params.ColorSpaceTransform
import android.hardware.camera2.params.RggbChannelVector
import android.util.Rational
import kotlin.math.ln
import kotlin.math.pow

/**
 * Conversione deterministica da Temperatura Colore (Kelvin 2000..10000) + Tint (-50..+50)
 * a guadagni RGGB per Camera2 COLOR_CORRECTION_GAINS.
 */
object WhiteBalanceMath {
    const val MIN_KELVIN = 2000
    const val MAX_KELVIN = 10000
    const val MIN_TINT = -50
    const val MAX_TINT = 50

    data class RggbGains(
        val red: Float,
        val greenEven: Float,
        val greenOdd: Float,
        val blue: Float
    )

    /**
     * Calcola i guadagni RGGB normalizzati (con canale verde base = 1.0) usando l'approssimazione
     * di Tanner Helland invertita per compensazione AWB in Camera2:
     * - Temperature calde (< 5500K) riducono il guadagno rosso e aumentano il blu?
     *   In Camera2 i guadagni compensano l'illuminante:
     *   - Luce calda (es. 2800K tungsteno, ricca di rosso) richiede piu Blu e meno Rosso per rendere neutro il bianco;
     *   - Luce fredda/ombra (es. 8000K, ricca di blu) richiede piu Rosso e meno Blu.
     */
    fun kelvinAndTintToGains(kelvin: Int, tint: Int = 0): RggbGains {
        val k = kelvin.coerceIn(MIN_KELVIN, MAX_KELVIN)
        val t = tint.coerceIn(MIN_TINT, MAX_TINT)
        val temp = k / 100.0

        val rgbRed = if (temp <= 66.0) {
            255.0
        } else {
            val r = 329.698727446 * (temp - 60.0).pow(-0.1332047592)
            r.coerceIn(1.0, 255.0)
        }

        val rgbGreen = if (temp <= 66.0) {
            val g = 99.4708025861 * ln(temp) - 161.1195681661
            g.coerceIn(1.0, 255.0)
        } else {
            val g = 288.1221695283 * (temp - 60.0).pow(-0.0755148492)
            g.coerceIn(1.0, 255.0)
        }

        val rgbBlue = when {
            temp >= 66.0 -> 255.0
            temp <= 19.0 -> 1.0
            else -> {
                val b = 138.5177312231 * ln(temp - 10.0) - 305.0447927307
                b.coerceIn(1.0, 255.0)
            }
        }

        // Inversione rispetto al verde per ottenere i guadagni di compensazione WB
        var redGain = (rgbGreen / rgbRed).toFloat()
        var blueGain = (rgbGreen / rgbBlue).toFloat()

        // Normalizzazione: manteniamo un guadagno medio bilanciato rispetto a D65 (~6500K -> ~1.9R, 1.0G, 1.5B)
        // Scala tipica Camera2 per sensori Bayer (0.8 .. 4.0)
        redGain = (redGain * 1.45f).coerceIn(0.6f, 4.5f)
        blueGain = (blueGain * 1.45f).coerceIn(0.6f, 4.5f)

        // Tint: negativo = spinge verso verde (riduce R e B insieme rispetto a G), positivo = spinge verso magenta (aumenta R e B)
        val tintFactor = 1.0f + (t / 100.0f) * 0.45f
        val finalRed = (redGain * tintFactor).coerceIn(0.5f, 5.0f)
        val finalBlue = (blueGain * tintFactor).coerceIn(0.5f, 5.0f)

        return RggbGains(
            red = finalRed,
            greenEven = 1.0f,
            greenOdd = 1.0f,
            blue = finalBlue
        )
    }

    fun toRggbChannelVector(kelvin: Int, tint: Int): RggbChannelVector {
        val g = kelvinAndTintToGains(kelvin, tint)
        return RggbChannelVector(g.red, g.greenEven, g.greenOdd, g.blue)
    }

    fun identityColorTransform(): ColorSpaceTransform {
        return ColorSpaceTransform(
            arrayOf(
                Rational(1, 1), Rational(0, 1), Rational(0, 1),
                Rational(0, 1), Rational(1, 1), Rational(0, 1),
                Rational(0, 1), Rational(0, 1), Rational(1, 1)
            )
        )
    }
}
