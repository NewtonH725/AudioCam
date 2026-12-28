package com.audiocam.audio

import android.annotation.SuppressLint
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Process
import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Motore di cattura audio dual-stream:
 * - Stream 1 (DJI Mic Mini RX): Path B diretto via USB Host UAC Isochronous (`UsbUacCaptureSource`)
 *   bypassando Android AudioFlinger per evitare ROUTING_CONFLICT.
 * - Stream 2 (Pixel 9 Pro XL): `AudioRecord` PCM 16-bit sul microfono integrato (`TYPE_BUILTIN_MIC`).
 * Esegue il mix stereo 48 kHz in tempo reale con compensazione drift via `AudioRingBuffer`.
 */
class DualAudioCaptureEngine(
    private val deviceMonitor: AudioDeviceMonitor,
    private val usbUacInspector: UsbUacInspector,
    private val usbUacSource: UsbUacCaptureSource
) {
    companion object {
        private const val TAG = "AudioCamAudio"
        const val SAMPLE_RATE = 48000
        const val FRAME_SAMPLES = 960 // 20 ms @ 48 kHz
        private const val RING_CAPACITY_MS = 240
    }

    private val _levels = MutableStateFlow(AudioLevels())
    val levels: StateFlow<AudioLevels> = _levels.asStateFlow()

    private val _diagnostics = MutableStateFlow(AudioEngineDiagnostics())
    val diagnostics: StateFlow<AudioEngineDiagnostics> = _diagnostics.asStateFlow()

    private val _needsUsbPermission = MutableStateFlow(false)
    val needsUsbPermission: StateFlow<Boolean> = _needsUsbPermission.asStateFlow()

    private val mixerConfig = AtomicReference(AudioMixerConfig())
    private val running = AtomicBoolean(false)

    private var djiThread: Thread? = null
    private var ambientThread: Thread? = null
    private var mixerThread: Thread? = null

    private var djiRecord: AudioRecord? = null
    private var ambientRecord: AudioRecord? = null
    private var djiChannels = 1
    private var ambientChannels = 1
    private var djiUsingUsbUac = false
    private var djiUacName: String? = null

    private var djiRing: AudioRingBuffer? = null
    private var ambientRing: AudioRingBuffer? = null

    private val djiReadFrames = AtomicLong(0L)
    private val ambientReadFrames = AtomicLong(0L)

    @Volatile
    private var pcmSink: ((ByteArray, Int, Long) -> Unit)? = null

    fun updateMixerConfig(config: AudioMixerConfig) {
        mixerConfig.set(config)
    }

    fun getMixerConfig(): AudioMixerConfig = mixerConfig.get()

    fun setPcmSink(sink: ((pcm16Stereo: ByteArray, byteCount: Int, timestampNs: Long) -> Unit)?) {
        pcmSink = sink
    }

    fun isUsbUacActive(): Boolean = djiUsingUsbUac && usbUacSource.isCapturing

    fun requestUsbPermissionIfNeeded(): Boolean {
        val uacCfg = usbUacSource.findCaptureDevice() ?: return false
        if (!usbUacSource.hasPermission(uacCfg.device)) {
            usbUacSource.requestPermission(uacCfg.device)
            return true
        }
        return false
    }

    @Synchronized
    fun start() {
        if (running.get()) return
        deviceMonitor.refresh()
        val uacCfg = usbUacSource.findCaptureDevice()
        val usbDevice = deviceMonitor.getUsbAudioDeviceInfo()
        val builtinDevice = deviceMonitor.getBuiltinAudioDeviceInfo()

        djiUsingUsbUac = false
        djiUacName = null
        _needsUsbPermission.value = false

        val ringSamplesPerCh = (SAMPLE_RATE * RING_CAPACITY_MS) / 1000
        djiReadFrames.set(0L)
        ambientReadFrames.set(0L)

        // Path B: se il DJI Mic Mini UAC e presente ed ha permesso USB, leggiamolo direttamente via usbdevfs
        var uacStarted = false
        if (uacCfg != null) {
            if (usbUacSource.hasPermission(uacCfg.device)) {
                djiChannels = uacCfg.channels
                val ring = AudioRingBuffer(ringSamplesPerCh * djiChannels)
                djiRing = ring
                uacStarted = usbUacSource.start(uacCfg) { samples, count ->
                    ring.write(samples, 0, count)
                    djiReadFrames.addAndGet((count / djiChannels).toLong())
                }
                if (uacStarted) {
                    djiUsingUsbUac = true
                    djiUacName = "${uacCfg.device.productName ?: "USB Mic"} (USB UAC)"
                }
            } else {
                _needsUsbPermission.value = true
                Log.i(TAG, "Dispositivo USB UAC trovato (${uacCfg.device.productName}), richiesta permesso USB")
                usbUacSource.requestPermission(uacCfg.device)
            }
        }

        // Microfono integrato Pixel via AudioRecord (MIC ha latenza inferiore rispetto a CAMCORDER)
        val ambTuple = builtinDevice?.let {
            createAudioRecord(MediaRecorder.AudioSource.MIC, it)
                ?: createAudioRecord(MediaRecorder.AudioSource.CAMCORDER, it)
        }
        ambientRecord = ambTuple?.first
        ambientChannels = ambTuple?.second ?: 1
        ambientRing = AudioRingBuffer(ringSamplesPerCh * ambientChannels)

        // Fallback Path A solo se UAC non e disponibile e nessun builtin e stato aperto
        if (!uacStarted && usbDevice != null && ambientRecord == null) {
            val djiTuple = createAudioRecord(MediaRecorder.AudioSource.MIC, usbDevice)
            djiRecord = djiTuple?.first
            djiChannels = djiTuple?.second ?: 1
            djiRing = AudioRingBuffer(ringSamplesPerCh * djiChannels)
        } else if (!uacStarted) {
            djiRecord = null
            djiRing = AudioRingBuffer(ringSamplesPerCh)
        }

        if (!djiUsingUsbUac && djiRecord == null && ambientRecord == null) {
            Log.e(TAG, "Nessuna sorgente audio inizializzata")
            return
        }

        running.set(true)

        djiRecord?.let { rec ->
            rec.startRecording()
            djiThread = Thread({ captureLoop(rec, djiChannels, djiRing!!, djiReadFrames) }, "AudioCam-DJI").apply { start() }
        }
        ambientRecord?.let { rec ->
            rec.startRecording()
            ambientThread = Thread({ captureLoop(rec, ambientChannels, ambientRing!!, ambientReadFrames) }, "AudioCam-Ambient").apply { start() }
        }

        mixerThread = Thread({ mixerLoop() }, "AudioCam-Mixer").apply { start() }
    }

    @Synchronized
    fun stop() {
        if (!running.getAndSet(false)) {
            usbUacSource.stop()
            return
        }

        usbUacSource.stop()
        stopRecordOnly(djiRecord)
        stopRecordOnly(ambientRecord)

        listOfNotNull(djiThread, ambientThread, mixerThread).forEach { t ->
            try {
                t.join(500)
            } catch (_: InterruptedException) {
            }
        }
        djiThread = null
        ambientThread = null
        mixerThread = null

        releaseRecordOnly(djiRecord)
        releaseRecordOnly(ambientRecord)
        djiRecord = null
        ambientRecord = null
        djiUsingUsbUac = false
        djiUacName = null
        _levels.value = AudioLevels()
        _diagnostics.value = AudioEngineDiagnostics(usbUacSummary = usbUacInspector.summarizeConnectedUacDevices())
    }

    fun restart() {
        val currentSink = pcmSink
        stop()
        pcmSink = currentSink
        start()
    }

    @SuppressLint("MissingPermission")
    private fun createAudioRecord(source: Int, preferred: AudioDeviceInfo): Pair<AudioRecord, Int>? {
        val channelCandidates = if ((preferred.channelCounts.maxOrNull() ?: 1) >= 2) {
            listOf(AudioFormat.CHANNEL_IN_STEREO to 2, AudioFormat.CHANNEL_IN_MONO to 1)
        } else {
            listOf(AudioFormat.CHANNEL_IN_MONO to 1)
        }

        for ((channelMask, chCount) in channelCandidates) {
            val minBuf = AudioRecord.getMinBufferSize(SAMPLE_RATE, channelMask, AudioFormat.ENCODING_PCM_16BIT)
            if (minBuf <= 0) continue
            val bufBytes = maxOf(minBuf * 2, FRAME_SAMPLES * chCount * 2 * 4)
            try {
                val format = AudioFormat.Builder()
                    .setSampleRate(SAMPLE_RATE)
                    .setChannelMask(channelMask)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .build()
                val record = AudioRecord.Builder()
                    .setAudioSource(source)
                    .setAudioFormat(format)
                    .setBufferSizeInBytes(bufBytes)
                    .build()
                if (record.state == AudioRecord.STATE_INITIALIZED) {
                    val routed = record.setPreferredDevice(preferred)
                    Log.i(TAG, "AudioRecord init source=$source ch=$chCount fmt=PCM16 pref=${preferred.productName} ok=$routed")
                    return record to chCount
                }
                record.release()
            } catch (t: Throwable) {
                Log.w(TAG, "Errore init AudioRecord ch=$chCount: ${t.message}")
            }
        }
        return null
    }

    private fun captureLoop(
        record: AudioRecord,
        channels: Int,
        ring: AudioRingBuffer,
        readCounter: AtomicLong
    ) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        val shortBuf = ShortArray(FRAME_SAMPLES * channels)
        val floatBuf = FloatArray(FRAME_SAMPLES * channels)
        while (running.get()) {
            val read = record.read(shortBuf, 0, shortBuf.size, AudioRecord.READ_BLOCKING)
            if (read > 0) {
                for (i in 0 until read) {
                    floatBuf[i] = shortBuf[i] / 32768f
                }
                ring.write(floatBuf, 0, read)
                readCounter.addAndGet((read / channels).toLong())
            } else if (read < 0) {
                if (!running.get()) break
                Log.w(TAG, "AudioRecord read error=$read")
                try {
                    Thread.sleep(10)
                } catch (_: InterruptedException) {
                    break
                }
            }
        }
    }

    private fun mixerLoop() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        val djiFrame = FloatArray(FRAME_SAMPLES * djiChannels)
        val djiDelayed = FloatArray(FRAME_SAMPLES * djiChannels)
        val ambFrame = FloatArray(FRAME_SAMPLES * ambientChannels)
        val outPcm16 = ByteArray(FRAME_SAMPLES * 4) // Stereo 16-bit
        val duckingState = AudioMixerDsp.DuckingState()

        val maxDelaySamples = (SAMPLE_RATE * 350 / 1000) * djiChannels
        val delayRing = FloatArray(maxDelaySamples)
        var delayWriteIdx = 0

        var tickCount = 0
        val framePeriodNs = 20_000_000L // 20 ms
        var nextDeadlineNs = SystemClock.elapsedRealtimeNanos()

        while (running.get()) {
            val djiActive = djiUsingUsbUac || djiRecord != null
            val ambActive = ambientRecord != null
            val cfg = mixerConfig.get()

            if (djiActive) {
                val count = FRAME_SAMPLES * djiChannels
                djiRing?.read(djiFrame, 0, count)
                val delaySamples = ((cfg.djiDelayMs.coerceIn(0, 300) * SAMPLE_RATE) / 1000) * djiChannels
                for (i in 0 until count) {
                    delayRing[delayWriteIdx] = djiFrame[i]
                    val readIdx = (delayWriteIdx - delaySamples + maxDelaySamples) % maxDelaySamples
                    djiDelayed[i] = if (delaySamples == 0) djiFrame[i] else delayRing[readIdx]
                    delayWriteIdx = (delayWriteIdx + 1) % maxDelaySamples
                }
            }
            if (ambActive) {
                ambientRing?.read(ambFrame, 0, FRAME_SAMPLES * ambientChannels)
            }

            val timestampNs = SystemClock.elapsedRealtimeNanos()
            val levels = AudioMixerDsp.mixFrame(
                frames = FRAME_SAMPLES,
                djiBuf = djiDelayed,
                djiChannels = djiChannels,
                djiActive = djiActive,
                ambientBuf = ambFrame,
                ambientChannels = ambientChannels,
                ambientActive = ambActive,
                config = cfg,
                outStereoPcm16 = outPcm16,
                duckingState = duckingState
            )
            _levels.value = levels
            pcmSink?.invoke(outPcm16, outPcm16.size, timestampNs)

            tickCount++
            if (tickCount % 15 == 1) {
                publishDiagnostics()
            }
            if (tickCount % 100 == 1) {
                val d = _diagnostics.value
                Log.i(
                    TAG,
                    "levels djiPeak=${"%.1f".format(levels.djiPeakDb)}dB ambPeak=${"%.1f".format(levels.ambientPeakDb)}dB " +
                        "reads=(${djiReadFrames.get()},${ambientReadFrames.get()}) status=${d.routingStatus} " +
                        "routed=(${d.djiRoutedDeviceName}:${d.djiRoutedDeviceId},${d.ambientRoutedDeviceName}:${d.ambientRoutedDeviceId})"
                )
            }

            nextDeadlineNs += framePeriodNs
            val nowNs = SystemClock.elapsedRealtimeNanos()
            val sleepNs = nextDeadlineNs - nowNs
            if (sleepNs > 1_000_000L) {
                try {
                    Thread.sleep(sleepNs / 1_000_000L, (sleepNs % 1_000_000L).toInt())
                } catch (_: InterruptedException) {
                    break
                }
            } else if (sleepNs < -40_000_000L) {
                nextDeadlineNs = nowNs
            }
        }
    }

    private fun publishDiagnostics() {
        val djiRouted = djiRecord?.routedDevice
        val ambRouted = ambientRecord?.routedDevice

        val status = when {
            djiUsingUsbUac && ambientRecord != null -> AudioRoutingStatus.DUAL_ACTIVE
            djiUsingUsbUac -> AudioRoutingStatus.USB_ONLY
            djiRecord != null && ambientRecord != null -> {
                if (djiRouted != null && ambRouted != null && djiRouted.id == ambRouted.id) {
                    AudioRoutingStatus.ROUTING_CONFLICT
                } else {
                    AudioRoutingStatus.DUAL_ACTIVE
                }
            }
            djiRecord != null -> AudioRoutingStatus.USB_ONLY
            ambientRecord != null -> AudioRoutingStatus.AMBIENT_ONLY
            else -> AudioRoutingStatus.IDLE
        }

        _diagnostics.value = AudioEngineDiagnostics(
            routingStatus = status,
            djiRoutedDeviceName = if (djiUsingUsbUac) djiUacName else djiRouted?.productName?.toString(),
            djiRoutedDeviceId = if (djiUsingUsbUac) 999 else djiRouted?.id,
            ambientRoutedDeviceName = ambRouted?.productName?.toString(),
            ambientRoutedDeviceId = ambRouted?.id,
            djiUnderruns = djiRing?.underruns ?: 0L,
            djiOverruns = djiRing?.overruns ?: 0L,
            ambientUnderruns = ambientRing?.underruns ?: 0L,
            ambientOverruns = ambientRing?.overruns ?: 0L,
            usbUacSummary = usbUacInspector.summarizeConnectedUacDevices()
        )
    }

    private fun stopRecordOnly(record: AudioRecord?) {
        if (record == null) return
        try {
            if (record.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                record.stop()
            }
        } catch (_: IllegalStateException) {
        }
    }

    private fun releaseRecordOnly(record: AudioRecord?) {
        if (record == null) return
        try {
            record.release()
        } catch (_: Throwable) {
        }
    }
}
