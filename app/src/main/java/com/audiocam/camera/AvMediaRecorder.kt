package com.audiocam.camera

import android.content.ContentValues
import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Log
import android.util.Size
import android.view.Surface
import com.audiocam.audio.AudioSlowMotion
import com.audiocam.audio.DualAudioCaptureEngine
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Pipeline hardware MediaCodec (HEVC Main10 HLG10 o 8-bit SDR + AAC-LC 48kHz stereo)
 * con MediaMuxer verso MediaStore (Movies/AudioCam/).
 */
class AvMediaRecorder(private val context: Context) {

    companion object {
        private const val TAG = "AudioCamRecorder"
        private const val AUDIO_SAMPLE_RATE = DualAudioCaptureEngine.SAMPLE_RATE
        private const val AUDIO_CHANNELS = 2
        private const val AUDIO_BITRATE = 256_000
        private const val MAX_DRAIN_IDLE_TICKS = 150
    }

    data class SavedClip(val fileName: String, val uri: Uri)

    private data class AudioChunk(val data: ByteArray, val size: Int, val ptsUs: Long)

    private var videoEncoder: MediaCodec? = null
    private var audioEncoder: MediaCodec? = null
    private var muxer: MediaMuxer? = null
    private var outputPfd: ParcelFileDescriptor? = null
    private var outputUri: Uri? = null
    var outputFileName: String? = null
        private set

    var inputSurface: Surface? = null
        private set

    private val running = AtomicBoolean(false)
    private val audioEosQueued = AtomicBoolean(false)
    private val muxerLock = Any()
    private var muxerStartedLatch = CountDownLatch(1)
    private var videoTrackIndex = -1
    private var audioTrackIndex = -1
    private var muxerStarted = false
    private val videoFramesWritten = AtomicInteger(0)
    private val audioFramesWritten = AtomicInteger(0)

    private val baseTimeNs = AtomicLong(-1L)
    private val firstVideoPtsUs = AtomicLong(-1L)
    private var lastVideoPtsUs = -1L
    private var lastAudioPtsUs = -1L
    private var slowMotionScale = 1
    private var totalAudioOutputFrames = 0L
    private val audioSlowMoState = AudioSlowMotion.State()
    private val audioQueue = ArrayBlockingQueue<AudioChunk>(64)

    private var videoDrainThread: Thread? = null
    private var audioFeedThread: Thread? = null
    private var audioDrainThread: Thread? = null

    fun prepare(
        size: Size,
        fps: Int,
        hdr10Hlg: Boolean,
        orientationHintDegrees: Int,
        slowMotionScale: Int = 1
    ): Surface {
        this.slowMotionScale = slowMotionScale.coerceIn(1, 2)
        val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val suffix = if (this.slowMotionScale > 1) "_slomo" else ""
        val fileName = "AudioCam_$timestamp$suffix.mp4"
        outputFileName = fileName

        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, fileName)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/AudioCam")
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        val uri = context.contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
            ?: throw IllegalStateException("Impossibile creare entry MediaStore per $fileName")
        outputUri = uri
        val pfd = context.contentResolver.openFileDescriptor(uri, "rw")
            ?: throw IllegalStateException("Impossibile aprire FileDescriptor per $uri")
        outputPfd = pfd

        muxer = MediaMuxer(pfd.fileDescriptor, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4).apply {
            setOrientationHint(orientationHintDegrees)
        }

        val bitrate = when {
            size.width >= 3840 && fps >= 60 -> 50_000_000
            size.width >= 3840 -> 35_000_000
            fps >= 60 -> 24_000_000
            else -> 18_000_000
        }
        val outputFps = (fps / this.slowMotionScale).coerceAtLeast(15)
        val videoMime = MediaFormat.MIMETYPE_VIDEO_HEVC
        val videoFormat = MediaFormat.createVideoFormat(videoMime, size.width, size.height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
            setInteger(MediaFormat.KEY_FRAME_RATE, outputFps)
            if (this@AvMediaRecorder.slowMotionScale > 1) {
                setInteger(MediaFormat.KEY_OPERATING_RATE, fps)
            }
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            if (hdr10Hlg) {
                setInteger(MediaFormat.KEY_PROFILE, MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10)
                setInteger(MediaFormat.KEY_COLOR_STANDARD, MediaFormat.COLOR_STANDARD_BT2020)
                setInteger(MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.COLOR_TRANSFER_HLG)
                setInteger(MediaFormat.KEY_COLOR_RANGE, MediaFormat.COLOR_RANGE_LIMITED)
            } else {
                setInteger(MediaFormat.KEY_PROFILE, MediaCodecInfo.CodecProfileLevel.HEVCProfileMain)
                setInteger(MediaFormat.KEY_COLOR_STANDARD, MediaFormat.COLOR_STANDARD_BT709)
                setInteger(MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.COLOR_TRANSFER_SDR_VIDEO)
                setInteger(MediaFormat.KEY_COLOR_RANGE, MediaFormat.COLOR_RANGE_LIMITED)
            }
        }

        videoEncoder = MediaCodec.createEncoderByType(videoMime).apply {
            configure(videoFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            inputSurface = createInputSurface()
        }

        val audioFormat = MediaFormat.createAudioFormat(
            MediaFormat.MIMETYPE_AUDIO_AAC,
            AUDIO_SAMPLE_RATE,
            AUDIO_CHANNELS
        ).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, AUDIO_BITRATE)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384)
        }
        audioEncoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC).apply {
            configure(audioFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        }

        return inputSurface!!
    }

    fun start() {
        baseTimeNs.set(SystemClock.elapsedRealtimeNanos())
        firstVideoPtsUs.set(-1L)
        lastVideoPtsUs = -1L
        lastAudioPtsUs = -1L
        totalAudioOutputFrames = 0L
        audioSlowMoState.reset()
        videoTrackIndex = -1
        audioTrackIndex = -1
        muxerStarted = false
        videoFramesWritten.set(0)
        audioFramesWritten.set(0)
        audioEosQueued.set(false)
        muxerStartedLatch = CountDownLatch(1)
        audioQueue.clear()
        running.set(true)

        videoEncoder?.start()
        audioEncoder?.start()

        videoDrainThread = Thread({ drainEncoder(videoEncoder!!, isVideo = true) }, "AudioCam-VidDrain").apply { start() }
        audioDrainThread = Thread({ drainEncoder(audioEncoder!!, isVideo = false) }, "AudioCam-AudDrain").apply { start() }
        audioFeedThread = Thread({ feedAudioLoop() }, "AudioCam-AudFeed").apply { start() }
    }

    fun submitAudioPcm(pcm16Stereo: ByteArray, byteCount: Int, timestampNs: Long) {
        if (!running.get()) return
        val origin = baseTimeNs.get()
        if (origin < 0L) return
        val ptsUs = ((timestampNs - origin) / 1000L).coerceAtLeast(0L)
        val copy = pcm16Stereo.copyOf(byteCount)
        if (!audioQueue.offer(AudioChunk(copy, byteCount, ptsUs))) {
            audioQueue.poll()
            audioQueue.offer(AudioChunk(copy, byteCount, ptsUs))
        }
    }

    fun stopAndRelease(): SavedClip? {
        val wasRunning = running.getAndSet(false)
        if (wasRunning) {
            try {
                videoEncoder?.signalEndOfInputStream()
            } catch (_: Throwable) {
            }

            try {
                audioFeedThread?.join(2500)
            } catch (_: InterruptedException) {
            }

            // Se uno dei due encoder non ha ancora emesso INFO_OUTPUT_FORMAT_CHANGED, sblocca i thread drain
            if (!muxerStarted) {
                try {
                    muxerStartedLatch.await(1500, TimeUnit.MILLISECONDS)
                } catch (_: InterruptedException) {
                }
                muxerStartedLatch.countDown()
            }

            listOfNotNull(videoDrainThread, audioDrainThread).forEach { t ->
                try {
                    t.join(5000)
                } catch (_: InterruptedException) {
                }
            }
        }
        audioFeedThread = null
        videoDrainThread = null
        audioDrainThread = null

        releaseEncoder(videoEncoder)
        releaseEncoder(audioEncoder)
        videoEncoder = null
        audioEncoder = null

        var didStartMuxer = false
        var muxerStoppedCleanly = false
        val vFrames = videoFramesWritten.get()
        val aFrames = audioFramesWritten.get()
        synchronized(muxerLock) {
            didStartMuxer = muxerStarted
            if (muxerStarted && vFrames > 0) {
                try {
                    muxer?.stop()
                    muxerStoppedCleanly = true
                } catch (t: Throwable) {
                    Log.w(TAG, "muxer.stop warning: ${t.message}")
                }
            }
            try {
                muxer?.release()
            } catch (_: Throwable) {
            }
            muxer = null
            muxerStarted = false
        }
        Log.i(TAG, "stopAndRelease: started=$didStartMuxer cleanly=$muxerStoppedCleanly videoFrames=$vFrames audioFrames=$aFrames")

        try {
            inputSurface?.release()
        } catch (_: Throwable) {
        }
        inputSurface = null

        try {
            outputPfd?.close()
        } catch (_: Throwable) {
        }
        outputPfd = null

        var savedClip: SavedClip? = null
        outputUri?.let { uri ->
            if (muxerStoppedCleanly && vFrames >= 2 && !outputFileName.isNullOrBlank()) {
                val doneValues = ContentValues().apply {
                    put(MediaStore.Video.Media.IS_PENDING, 0)
                }
                context.contentResolver.update(uri, doneValues, null, null)
                savedClip = SavedClip(outputFileName!!, uri)
            } else {
                try {
                    context.contentResolver.delete(uri, null, null)
                } catch (_: Throwable) {
                }
                outputFileName = null
            }
        }
        outputUri = null

        return savedClip
    }

    private fun feedAudioLoop() {
        val encoder = audioEncoder ?: return
        while (running.get() || audioQueue.isNotEmpty()) {
            val chunk = audioQueue.poll(30, TimeUnit.MILLISECONDS)
            if (chunk != null) {
                val pcmBytes: ByteArray
                val totalSize: Int
                if (slowMotionScale == 2) {
                    pcmBytes = AudioSlowMotion.stretch2xStereoPcm16(chunk.data, chunk.size, audioSlowMoState)
                    totalSize = pcmBytes.size
                } else {
                    pcmBytes = chunk.data
                    totalSize = chunk.size
                }
                var offset = 0
                while (offset < totalSize) {
                    val inputIndex = encoder.dequeueInputBuffer(10_000)
                    if (inputIndex < 0) continue
                    val buf = encoder.getInputBuffer(inputIndex) ?: break
                    buf.clear()
                    val toWrite = minOf(totalSize - offset, buf.remaining()) and 0x7FFFFFFC
                    if (toWrite <= 0) break
                    buf.put(pcmBytes, offset, toWrite)
                    val ptsUs = (totalAudioOutputFrames * 1_000_000L) / AUDIO_SAMPLE_RATE
                    encoder.queueInputBuffer(inputIndex, 0, toWrite, ptsUs, 0)
                    totalAudioOutputFrames += (toWrite / 4).toLong()
                    offset += toWrite
                }
            }
        }
        val inputIndex = encoder.dequeueInputBuffer(50_000)
        if (inputIndex >= 0) {
            val eosPts = (totalAudioOutputFrames * 1_000_000L) / AUDIO_SAMPLE_RATE
            encoder.queueInputBuffer(
                inputIndex,
                0,
                0,
                eosPts,
                MediaCodec.BUFFER_FLAG_END_OF_STREAM
            )
            audioEosQueued.set(true)
        }
    }

    private fun drainEncoder(encoder: MediaCodec, isVideo: Boolean) {
        val info = MediaCodec.BufferInfo()
        var idleTicksAfterStop = 0
        while (true) {
            val outIndex = encoder.dequeueOutputBuffer(info, 15_000)
            when {
                outIndex == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                    if (!running.get()) {
                        idleTicksAfterStop++
                        if (idleTicksAfterStop >= MAX_DRAIN_IDLE_TICKS) break
                        if (!isVideo && audioEosQueued.get() && audioQueue.isEmpty() && idleTicksAfterStop >= 25) break
                    }
                }
                outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    idleTicksAfterStop = 0
                    synchronized(muxerLock) {
                        val m = muxer ?: return
                        if (isVideo) {
                            videoTrackIndex = m.addTrack(encoder.outputFormat)
                        } else {
                            audioTrackIndex = m.addTrack(encoder.outputFormat)
                        }
                        if (videoTrackIndex >= 0 && audioTrackIndex >= 0 && !muxerStarted) {
                            m.start()
                            muxerStarted = true
                            muxerStartedLatch.countDown()
                        }
                    }
                }
                outIndex >= 0 -> {
                    idleTicksAfterStop = 0
                    val encodedData = encoder.getOutputBuffer(outIndex)
                    if (encodedData != null && (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0 && info.size > 0) {
                        if (isVideo) {
                            firstVideoPtsUs.compareAndSet(-1L, info.presentationTimeUs)
                            val normalized = ((info.presentationTimeUs - firstVideoPtsUs.get()).coerceAtLeast(0L)) * slowMotionScale
                            info.presentationTimeUs = if (normalized <= lastVideoPtsUs) lastVideoPtsUs + 1L else normalized
                            lastVideoPtsUs = info.presentationTimeUs
                        } else {
                            val normalized = info.presentationTimeUs.coerceAtLeast(0L)
                            info.presentationTimeUs = if (normalized <= lastAudioPtsUs) lastAudioPtsUs + 1L else normalized
                            lastAudioPtsUs = info.presentationTimeUs
                        }
                        if (!muxerStarted) {
                            muxerStartedLatch.await(3, TimeUnit.SECONDS)
                        }
                        synchronized(muxerLock) {
                            if (muxerStarted) {
                                val track = if (isVideo) videoTrackIndex else audioTrackIndex
                                encodedData.position(info.offset)
                                encodedData.limit(info.offset + info.size)
                                try {
                                    muxer?.writeSampleData(track, encodedData, info)
                                    if (isVideo) {
                                        videoFramesWritten.incrementAndGet()
                                    } else {
                                        audioFramesWritten.incrementAndGet()
                                    }
                                } catch (t: Throwable) {
                                    Log.e(TAG, "writeSampleData error (isVideo=$isVideo): ${t.message}")
                                }
                            }
                        }
                    }
                    encoder.releaseOutputBuffer(outIndex, false)
                    if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                        break
                    }
                }
            }
        }
    }

    private fun releaseEncoder(encoder: MediaCodec?) {
        if (encoder == null) return
        try {
            encoder.stop()
        } catch (_: Throwable) {
        }
        try {
            encoder.release()
        } catch (_: Throwable) {
        }
    }
}
