package com.audiocam.camera

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Motore matematico puro per stabilizzazione giroscopica real-time (Action OIS + Gyro GPU)
 * con supporto opzionale Horizon Lock e calcolo matrice UV 4x4 per OpenGL ES.
 */
class GyroStabilizerState(
    private val smoothingHz: Float = 2.2f,
    private val maxShiftRad: Float = 0.10f,
    private val maxRollRad: Float = (35.0 * PI / 180.0).toFloat()
) {
    private var rawPitch = 0f
    private var rawYaw = 0f
    private var rawRoll = 0f

    private var smoothPitch = 0f
    private var smoothYaw = 0f
    private var smoothRoll = 0f

    @Volatile
    var corrPitch: Float = 0f
        private set

    @Volatile
    var corrYaw: Float = 0f
        private set

    @Volatile
    var corrRoll: Float = 0f
        private set

    @Synchronized
    fun reset() {
        rawPitch = 0f
        rawYaw = 0f
        rawRoll = 0f
        smoothPitch = 0f
        smoothYaw = 0f
        smoothRoll = 0f
        corrPitch = 0f
        corrYaw = 0f
        corrRoll = 0f
    }

    /**
     * Aggiorna lo stato con le velocità angolari del giroscopio (rad/s) e `dtSec`.
     * Se `gravityRollRad` è fornito (da TYPE_ROTATION_VECTOR) viene usato come riferimento assoluto
     * per l'Horizon Lock, evitando qualsiasi deriva sul roll.
     */
    @Synchronized
    fun update(
        gxRadPerSec: Float,
        gyRadPerSec: Float,
        gzRadPerSec: Float,
        dtSec: Float,
        horizonLock: Boolean,
        gravityRollRad: Float? = null
    ) {
        if (dtSec <= 0f || dtSec > 0.1f) return

        rawPitch += gxRadPerSec * dtSec
        rawYaw += gyRadPerSec * dtSec
        rawRoll = gravityRollRad ?: (rawRoll + gzRadPerSec * dtSec)

        // Filtro passa-basso esponenziale per separare il pan intenzionale dalle vibrazioni
        val alpha = (1f - kotlin.math.exp(-2f * PI.toFloat() * smoothingHz * dtSec)).coerceIn(0.001f, 1f)
        smoothPitch += (rawPitch - smoothPitch) * alpha
        smoothYaw += (rawYaw - smoothYaw) * alpha
        smoothRoll += (rawRoll - smoothRoll) * alpha

        corrPitch = (rawPitch - smoothPitch).coerceIn(-maxShiftRad, maxShiftRad)
        corrYaw = (rawYaw - smoothYaw).coerceIn(-maxShiftRad, maxShiftRad)
        corrRoll = if (horizonLock) {
            (-rawRoll).coerceIn(-maxRollRad, maxRollRad)
        } else {
            (rawRoll - smoothRoll).coerceIn(-maxRollRad, maxRollRad)
        }
    }

    companion object {
        /**
         * Costruisce una matrice 4x4 column-major per trasformare le coordinate texture UV [0..1]
         * attorno al centro (0.5, 0.5), applicando zoom/crop, rotazione roll e traslazione
         * compensata e clampata dentro il margine del crop (zero bordi neri).
         */
        fun computeStabilizationMatrix(
            corrYawRad: Float,
            corrPitchRad: Float,
            corrRollRad: Float,
            cropZoom: Float,
            outMatrix: FloatArray
        ) {
            require(outMatrix.size >= 16)
            val zoom = cropZoom.coerceAtLeast(1.0f)
            val invScale = 1.0f / zoom

            // Margine massimo di traslazione consentito in spazio UV dopo il crop
            val maxUvShift = ((1.0f - invScale) * 0.42f).coerceAtLeast(0f)
            val tx = (corrYawRad * 0.55f).coerceIn(-maxUvShift, maxUvShift)
            val ty = (corrPitchRad * 0.55f).coerceIn(-maxUvShift, maxUvShift)

            val c = cos(corrRollRad) * invScale
            val s = sin(corrRollRad) * invScale

            // Matrice 2D affine centrata in (0.5, 0.5) in formato column-major OpenGL 4x4
            // p' = R_scaled * (p - 0.5) + 0.5 + T
            val cx = 0.5f + tx - 0.5f * c + 0.5f * s
            val cy = 0.5f + ty - 0.5f * s - 0.5f * c

            outMatrix[0] = c;   outMatrix[4] = -s;  outMatrix[8] = 0f;  outMatrix[12] = cx
            outMatrix[1] = s;   outMatrix[5] = c;   outMatrix[9] = 0f;  outMatrix[13] = cy
            outMatrix[2] = 0f;  outMatrix[6] = 0f;  outMatrix[10] = 1f; outMatrix[14] = 0f
            outMatrix[3] = 0f;  outMatrix[7] = 0f;  outMatrix[11] = 0f; outMatrix[15] = 1f
        }
    }
}
