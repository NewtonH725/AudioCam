package com.audiocam.audio

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioMixerDspTest {

    @Test
    fun dbToLinear_matchesReferencePoints() {
        assertEquals(1.0f, AudioMixerDsp.dbToLinear(0f), 1e-4f)
        assertEquals(0.50118f, AudioMixerDsp.dbToLinear(-6f), 1e-3f)
        assertEquals(0.0f, AudioMixerDsp.dbToLinear(-60f), 1e-5f)
    }

    @Test
    fun mixFrame_combinesMonoDjiAndStereoAmbientWithLimiter() {
        val frames = 4
        val djiMono = floatArrayOf(0.5f, 0.5f, -0.5f, -0.5f)
        val ambStereo = floatArrayOf(
            0.25f, 0.25f,
            0.25f, 0.25f,
            -0.25f, -0.25f,
            -0.25f, -0.25f
        )
        val out = ByteArray(frames * 4)
        val levels = AudioMixerDsp.mixFrame(
            frames = frames,
            djiBuf = djiMono,
            djiChannels = 1,
            djiActive = true,
            ambientBuf = ambStereo,
            ambientChannels = 2,
            ambientActive = true,
            config = AudioMixerConfig(djiGainDb = 0f, ambientGainDb = 0f, limiterEnabled = true),
            outStereoPcm16 = out
        )
        assertTrue(levels.masterRmsDb > -10f)
        val firstSampleL = ((out[1].toInt() shl 8) or (out[0].toInt() and 0xFF)).toShort()
        assertTrue(firstSampleL > 20000)
    }

    @Test
    fun mixFrame_mutedChannelsProduceSilence() {
        val frames = 4
        val djiStereo = FloatArray(frames * 2) { 0.8f }
        val ambStereo = FloatArray(frames * 2) { -0.6f }
        val out = ByteArray(frames * 4)
        val levels = AudioMixerDsp.mixFrame(
            frames = frames,
            djiBuf = djiStereo,
            djiChannels = 2,
            djiActive = true,
            ambientBuf = ambStereo,
            ambientChannels = 2,
            ambientActive = true,
            config = AudioMixerConfig(djiMuted = true, ambientMuted = true),
            outStereoPcm16 = out
        )
        assertArrayEquals(ByteArray(frames * 4), out)
        assertEquals(-60f, levels.masterRmsDb, 1e-3f)
    }

    @Test
    fun softLimit_preventsHardClippingAboveZeroDb() {
        val limited = AudioMixerDsp.softLimit(2.5f)
        assertTrue(limited < 1.0f)
        assertTrue(limited > 0.89f)
    }

    @Test
    fun antiEchoDucking_attenuatesAmbientWhenDjiSpeaksAndRecoversWhenSilent() {
        val ducking = AudioMixerDsp.DuckingState()
        val frames = 4
        val loudDji = FloatArray(frames) { 0.5f }
        val quietDji = FloatArray(frames) { 0.0f }
        val amb = FloatArray(frames * 2) { 0.4f }
        val out = ByteArray(frames * 4)

        val cfg = AudioMixerConfig(antiEchoDucking = true)
        AudioMixerDsp.mixFrame(frames, loudDji, 1, true, amb, 2, true, cfg, out, ducking)
        assertTrue("Ducking gain should drop when DJI speaks", ducking.currentGain < 0.7f)

        val duckedGain = ducking.currentGain
        AudioMixerDsp.mixFrame(frames, quietDji, 1, true, amb, 2, true, cfg, out, ducking)
        assertTrue("Ducking gain should recover when DJI is silent", ducking.currentGain > duckedGain)
    }
}
