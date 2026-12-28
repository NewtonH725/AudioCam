package com.audiocam.audio

import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * Motore DSP deterministico per il mix stereo a 48 kHz tra sorgente DJI Mic Mini e microfono Pixel.
 */
object AudioMixerDsp {
    private const val MIN_DB = -60f
    private const val LIMITER_THRESHOLD = 0.89125f // -1.0 dBFS
    private const val HARD_CEILING = 0.98855f      // -0.1 dBFS

    fun dbToLinear(db: Float): Float {
        if (db <= MIN_DB) return 0f
        return 10f.pow(db / 20f)
    }

    fun linearToDb(linear: Float): Float {
        if (linear <= 1e-6f) return MIN_DB
        return max(MIN_DB, 20f * log10(linear))
    }

    /**
     * Applica soft-clipping dolce sopra -1.0 dBFS per evitare distorsioni digitali dure.
     */
    fun softLimit(sample: Float): Float {
        val absVal = abs(sample)
        if (absVal <= LIMITER_THRESHOLD) return sample
        val sign = if (sample >= 0f) 1f else -1f
        val excess = absVal - LIMITER_THRESHOLD
        val headroom = HARD_CEILING - LIMITER_THRESHOLD
        val compressed = LIMITER_THRESHOLD + headroom * tanh(excess / headroom)
        return sign * compressed.coerceAtMost(HARD_CEILING)
    }

    /**
     * Mixa un frame di lunghezza `frames` campioni per canale:
     * - `djiBuf` (mono o stereo interleaved)
     * - `ambientBuf` (mono o stereo interleaved)
     * Produce:
     * - `outStereoPcm16`: ByteArray little-endian stereo (4 byte per frame) pronto per MediaCodec AAC
     * - `AudioLevels`: livelli RMS e Peak per i 3 VU meter.
     */
    fun mixFrame(
        frames: Int,
        djiBuf: FloatArray,
        djiChannels: Int,
        djiActive: Boolean,
        ambientBuf: FloatArray,
        ambientChannels: Int,
        ambientActive: Boolean,
        config: AudioMixerConfig,
        outStereoPcm16: ByteArray
    ): AudioLevels {
        val djiGain = if (djiActive && !config.djiMuted) dbToLinear(config.djiGainDb) else 0f
        val ambientGain = if (ambientActive && !config.ambientMuted) dbToLinear(config.ambientGainDb) else 0f

        var djiSumSq = 0.0
        var djiPeak = 0f
        var ambSumSq = 0.0
        var ambPeak = 0f
        var masterSumSq = 0.0
        var masterPeak = 0f

        for (i in 0 until frames) {
            val djiL: Float
            val djiR: Float
            if (djiActive && djiChannels >= 2) {
                val idx = i * djiChannels
                djiL = djiBuf[idx] * djiGain
                djiR = djiBuf[idx + 1] * djiGain
            } else if (djiActive && djiChannels == 1) {
                val s = djiBuf[i] * djiGain
                djiL = s
                djiR = s
            } else {
                djiL = 0f
                djiR = 0f
            }

            val ambL: Float
            val ambR: Float
            if (ambientActive && ambientChannels >= 2) {
                val idx = i * ambientChannels
                ambL = ambientBuf[idx] * ambientGain
                ambR = ambientBuf[idx + 1] * ambientGain
            } else if (ambientActive && ambientChannels == 1) {
                val s = ambientBuf[i] * ambientGain
                ambL = s
                ambR = s
            } else {
                ambL = 0f
                ambR = 0f
            }

            val djiMono = 0.5f * (djiL + djiR)
            val ambMono = 0.5f * (ambL + ambR)
            djiSumSq += (djiMono * djiMono).toDouble()
            djiPeak = max(djiPeak, max(abs(djiL), abs(djiR)))
            ambSumSq += (ambMono * ambMono).toDouble()
            ambPeak = max(ambPeak, max(abs(ambL), abs(ambR)))

            var mixL = djiL + ambL
            var mixR = djiR + ambR
            if (config.limiterEnabled) {
                mixL = softLimit(mixL)
                mixR = softLimit(mixR)
            } else {
                mixL = mixL.coerceIn(-1f, 1f)
                mixR = mixR.coerceIn(-1f, 1f)
            }

            val masterMono = 0.5f * (mixL + mixR)
            masterSumSq += (masterMono * masterMono).toDouble()
            masterPeak = max(masterPeak, max(abs(mixL), abs(mixR)))

            val sL = (mixL * 32767f).toInt().coerceIn(-32768, 32767)
            val sR = (mixR * 32767f).toInt().coerceIn(-32768, 32767)
            val byteIdx = i * 4
            outStereoPcm16[byteIdx] = (sL and 0xFF).toByte()
            outStereoPcm16[byteIdx + 1] = ((sL ushr 8) and 0xFF).toByte()
            outStereoPcm16[byteIdx + 2] = (sR and 0xFF).toByte()
            outStereoPcm16[byteIdx + 3] = ((sR ushr 8) and 0xFF).toByte()
        }

        val denom = frames.coerceAtLeast(1).toDouble()
        return AudioLevels(
            djiRmsDb = linearToDb(sqrt(djiSumSq / denom).toFloat()),
            djiPeakDb = linearToDb(djiPeak),
            ambientRmsDb = linearToDb(sqrt(ambSumSq / denom).toFloat()),
            ambientPeakDb = linearToDb(ambPeak),
            masterRmsDb = linearToDb(sqrt(masterSumSq / denom).toFloat()),
            masterPeakDb = linearToDb(masterPeak)
        )
    }
}
