package com.audiocam.camera

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import kotlin.math.atan2

/**
 * Legge il giroscopio (TYPE_GYROSCOPE) e il vettore di rotazione (TYPE_ROTATION_VECTOR)
 * alla massima frequenza disponibile per alimentare:
 * 1. `GyroStabilizerState` (Action OIS + Gyro GPU + Horizon Lock)
 * 2. `GyroflowGcsvWriter` (telemetria .gcsv per post-produzione)
 */
class GyroTelemetryTracker(context: Context) : SensorEventListener {

    private val sensorManager = context.getSystemService(SensorManager::class.java)
    private val gyroSensor = sensorManager?.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
    private val rotSensor = sensorManager?.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)

    val stabilizerState = GyroStabilizerState()

    @Volatile
    var horizonLock: Boolean = true

    @Volatile
    private var gcsvWriter: GyroflowGcsvWriter? = null

    private var lastGyroTimestampNs: Long = -1L

    @Volatile
    private var latestGravityRollRad: Float? = null
    private val rotMatrix = FloatArray(9)

    private var registered = false

    fun start() {
        if (registered) return
        stabilizerState.reset()
        lastGyroTimestampNs = -1L
        latestGravityRollRad = null
        gyroSensor?.let {
            try {
                sensorManager?.registerListener(this, it, SensorManager.SENSOR_DELAY_FASTEST)
            } catch (_: SecurityException) {
                sensorManager?.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME)
            }
        }
        rotSensor?.let {
            sensorManager?.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME)
        }
        registered = true
    }

    fun stop() {
        if (!registered) return
        sensorManager?.unregisterListener(this)
        registered = false
        gcsvWriter = null
    }

    fun setGcsvWriter(writer: GyroflowGcsvWriter?) {
        gcsvWriter = writer
    }

    override fun onSensorChanged(event: SensorEvent) {
        when (event.sensor.type) {
            Sensor.TYPE_ROTATION_VECTOR -> {
                SensorManager.getRotationMatrixFromVector(rotMatrix, event.values)
                // Roll assoluto rispetto alla gravita (radiani)
                latestGravityRollRad = atan2(-rotMatrix[6].toDouble(), rotMatrix[7].toDouble()).toFloat()
            }
            Sensor.TYPE_GYROSCOPE -> {
                val gx = event.values[0]
                val gy = event.values[1]
                val gz = event.values[2]
                val tsNs = event.timestamp

                if (lastGyroTimestampNs > 0L) {
                    val dtSec = (tsNs - lastGyroTimestampNs) / 1_000_000_000.0f
                    stabilizerState.update(
                        gxRadPerSec = gx,
                        gyRadPerSec = gy,
                        gzRadPerSec = gz,
                        dtSec = dtSec,
                        horizonLock = horizonLock,
                        gravityRollRad = if (horizonLock) latestGravityRollRad else null
                    )
                }
                lastGyroTimestampNs = tsNs
                gcsvWriter?.writeSample(tsNs, gx, gy, gz)
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
}
