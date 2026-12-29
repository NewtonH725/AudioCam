package com.audiocam.ui

import android.app.Application
import android.content.ContentUris
import android.graphics.Bitmap
import android.hardware.camera2.CameraManager
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Environment
import android.os.StatFs
import android.provider.MediaStore
import android.util.Size
import android.view.Surface
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.audiocam.audio.AudioDeviceMonitor
import com.audiocam.audio.AudioDeviceState
import com.audiocam.audio.AudioEngineDiagnostics
import com.audiocam.audio.AudioLevels
import com.audiocam.audio.AudioMixerConfig
import com.audiocam.audio.DualAudioCaptureEngine
import com.audiocam.audio.UsbUacCaptureSource
import com.audiocam.audio.UsbUacInspector
import com.audiocam.camera.AvMediaRecorder
import com.audiocam.camera.Camera2VideoController
import com.audiocam.camera.CameraCapabilities
import com.audiocam.camera.CameraCapabilitiesInfo
import com.audiocam.camera.CameraConfig
import com.audiocam.camera.ColorLutPreset
import com.audiocam.camera.DynamicRangeMode
import com.audiocam.camera.FrameRate
import com.audiocam.camera.GlGyroStabilizerPipeline
import com.audiocam.camera.GyroTelemetryTracker
import com.audiocam.camera.GyroflowGcsvWriter
import com.audiocam.camera.Lut3DLoader
import com.audiocam.camera.OrientationLock
import com.audiocam.camera.RecordingState
import com.audiocam.camera.StabilizationMode
import com.audiocam.camera.VideoResolution
import com.audiocam.camera.WhiteBalanceMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

class AudioCamViewModel(application: Application) : AndroidViewModel(application) {

    companion object {
        private const val MIN_FREE_STORAGE_BYTES = 500L * 1024L * 1024L
        private const val PREFS_MIXER = "audiocam_mixer_prefs"
        private const val KEY_DJI_GAIN = "dji_gain_db"
        private const val KEY_AMB_GAIN = "ambient_gain_db"
        private const val KEY_DJI_MUTE = "dji_muted"
        private const val KEY_AMB_MUTE = "ambient_muted"
        private const val KEY_ANTI_ECHO = "anti_echo_ducking"
        private const val KEY_DJI_DELAY = "dji_delay_ms"
        private const val KEY_SHOW_FOCAL_MM = "show_focal_length_mm"
    }

    private val mixerPrefs = application.getSharedPreferences(PREFS_MIXER, android.content.Context.MODE_PRIVATE)

    private val audioManager = application.getSystemService(AudioManager::class.java)
    private val cameraManager = application.getSystemService(CameraManager::class.java)
    private val deviceMonitor = AudioDeviceMonitor(application)
    private val usbUacInspector = UsbUacInspector(application)
    private val usbUacSource = UsbUacCaptureSource(application)
    private val audioEngine = DualAudioCaptureEngine(deviceMonitor, usbUacInspector, usbUacSource)
    private val cameraController = Camera2VideoController(application)
    private val gyroTracker = GyroTelemetryTracker(application)
    private val glPipeline = GlGyroStabilizerPipeline(gyroTracker.stabilizerState)
    private var gcsvWriter: GyroflowGcsvWriter? = null
    private var mediaRecorder: AvMediaRecorder? = null
    private var activeAudioFocusRequest: AudioFocusRequest? = null

    val audioDevices: StateFlow<AudioDeviceState> = deviceMonitor.deviceState
    val audioLevels: StateFlow<AudioLevels> = audioEngine.levels
    val audioDiagnostics: StateFlow<AudioEngineDiagnostics> = audioEngine.diagnostics
    val cameraCapabilities: StateFlow<CameraCapabilitiesInfo> = cameraController.capabilities

    private val _cameraConfig = MutableStateFlow(
        CameraConfig(showFocalLengthMm = mixerPrefs.getBoolean(KEY_SHOW_FOCAL_MM, false))
    )
    val cameraConfig: StateFlow<CameraConfig> = _cameraConfig.asStateFlow()

    private val _mixerConfig = MutableStateFlow(loadSavedMixerConfig())
    val mixerConfig: StateFlow<AudioMixerConfig> = _mixerConfig.asStateFlow()

    private val _recordingState = MutableStateFlow(RecordingState())
    val recordingState: StateFlow<RecordingState> = _recordingState.asStateFlow()

    private val _deviceOrientationDegrees = MutableStateFlow(0)
    val deviceOrientationDegrees: StateFlow<Int> = _deviceOrientationDegrees.asStateFlow()

    private val _savedBanner = MutableStateFlow<String?>(null)
    val savedBanner: StateFlow<String?> = _savedBanner.asStateFlow()

    private val _lastClipThumbnail = MutableStateFlow<Bitmap?>(null)
    val lastClipThumbnail: StateFlow<Bitmap?> = _lastClipThumbnail.asStateFlow()

    private var previewSurface: Surface? = null
    private var timerJob: Job? = null
    private var openJob: Job? = null
    private var recordingUsedGlPipeline: Boolean = false
    private var cameraSessionActive: Boolean = false
    private var pendingCloseAfterFinalize: Boolean = false
    private val lutCache = mutableMapOf<ColorLutPreset, Lut3DLoader.Lut3DData>()

    init {
        audioEngine.updateMixerConfig(_mixerConfig.value)
        viewModelScope.launch {
            var lastUsbId: Int? = null
            audioDevices.collect { state ->
                val currentUsbId = state.usbMic?.id
                if (currentUsbId != lastUsbId) {
                    lastUsbId = currentUsbId
                    if (!_recordingState.value.isRecording && !_recordingState.value.isFinalizing && previewSurface != null) {
                        if (currentUsbId == null || !audioEngine.isUsbUacActive()) {
                            audioEngine.restart()
                        }
                    }
                }
            }
        }
    }

    fun onPermissionsGranted() {
        onAppForeground()
    }

    fun onAppForeground() {
        pendingCloseAfterFinalize = false
        deviceMonitor.start()
        audioEngine.start()
        syncGyroTrackerState(_cameraConfig.value)
        if (_lastClipThumbnail.value == null) {
            loadLatestSavedClip()
        }
        val surface = previewSurface
        if (surface != null && surface.isValid && !cameraSessionActive &&
            !_recordingState.value.isRecording && !_recordingState.value.isFinalizing
        ) {
            openCameraWithCurrentConfig(surface)
        }
    }

    fun onAppBackground() {
        if (_recordingState.value.isRecording || _recordingState.value.isFinalizing) {
            pendingCloseAfterFinalize = true
            if (_recordingState.value.isRecording) {
                stopRecording()
            }
        } else {
            openJob?.cancel()
            cameraSessionActive = false
            cameraController.close()
            glPipeline.release()
        }
        gyroTracker.stop()
        audioEngine.stop()
        deviceMonitor.stop()
    }

    fun onUsbPermissionGranted() {
        if (!_recordingState.value.isRecording) {
            audioEngine.restart()
        }
    }

    fun onUsbDeviceChanged() {
        if (!_recordingState.value.isRecording) {
            audioEngine.restart()
        }
    }

    fun onDeviceOrientationChanged(degrees: Int) {
        _deviceOrientationDegrees.value = degrees
    }

    fun setOrientationLock(lock: OrientationLock) {
        _cameraConfig.update { it.copy(orientationLock = lock) }
    }

    fun cycleOrientationLock() {
        if (_recordingState.value.isRecording || _recordingState.value.isFinalizing) return
        val next = when (_cameraConfig.value.orientationLock) {
            OrientationLock.AUTO -> OrientationLock.PORTRAIT
            OrientationLock.PORTRAIT -> OrientationLock.LANDSCAPE
            OrientationLock.LANDSCAPE -> OrientationLock.AUTO
        }
        _cameraConfig.update { it.copy(orientationLock = next) }
    }

    fun onPreviewSurfaceAvailable(surface: Surface) {
        if (surface === previewSurface && cameraSessionActive &&
            glPipeline.isRunning() == needsGlPipeline(_cameraConfig.value)
        ) {
            return
        }
        previewSurface = surface
        pendingCloseAfterFinalize = false
        openCameraWithCurrentConfig(surface)
    }

    fun onPreviewSurfaceDestroyed() {
        previewSurface = null
        if (_recordingState.value.isRecording || _recordingState.value.isFinalizing) {
            pendingCloseAfterFinalize = true
            if (_recordingState.value.isRecording) {
                stopRecording()
            }
        } else {
            openJob?.cancel()
            cameraSessionActive = false
            cameraController.close()
            glPipeline.release()
        }
    }

    fun toggleRecording() {
        val state = _recordingState.value
        if (state.isFinalizing) return
        if (state.isRecording) {
            stopRecording()
        } else {
            startRecording()
        }
    }

    private fun needsGlPipeline(config: CameraConfig): Boolean {
        // Pipeline GPU sempre attiva in SDR (0 ms switch LUT/Gyro, zero conflitti API_CAMERA vs API_EGL);
        // disattivata solo in HDR 10-bit HLG (che usa connessione diretta Camera2 -> SurfaceView).
        return config.dynamicRange != DynamicRangeMode.HDR_HLG10
    }

    private fun resolveLutData(preset: ColorLutPreset): Lut3DLoader.Lut3DData? {
        val path = preset.assetPath ?: return null
        return lutCache.getOrPut(preset) {
            Lut3DLoader.loadFromAsset(getApplication(), path)
        }
    }

    private fun openCameraWithCurrentConfig(preview: Surface, config: CameraConfig = _cameraConfig.value) {
        syncGyroTrackerState(config)
        val clearTransientError = {
            _recordingState.update { if (it.errorMessage != null) it.copy(errorMessage = null) else it }
        }
        openJob?.cancel()
        openJob = viewModelScope.launch(Dispatchers.Default) {
            cameraController.closeSync()
            if (!preview.isValid || pendingCloseAfterFinalize) return@launch

            val targetCaps = CameraCapabilities.findCameraId(cameraManager, config.useFrontCamera)?.let { camId ->
                CameraCapabilities.query(cameraManager, camId)
            }
            val streamSize = if (targetCaps != null) {
                CameraCapabilities.pickBestSize(targetCaps.supportedSizes, config.resolution)
            } else {
                config.resolution.toSize()
            }
            val sensorOri = targetCaps?.sensorOrientation ?: if (config.useFrontCamera) 270 else 90

            if (needsGlPipeline(config)) {
                glPipeline.gyroStabilizationEnabled = config.stabilization == StabilizationMode.ACTION_GYRO_GPU
                glPipeline.horizonLock = config.horizonLock
                glPipeline.isFrontCamera = config.useFrontCamera
                glPipeline.sensorOrientation = sensorOri
                val lutData = try {
                    resolveLutData(config.colorLut)
                } catch (t: Throwable) {
                    _recordingState.update { it.copy(errorMessage = "Errore caricamento LUT: ${t.message}") }
                    null
                }
                glPipeline.setLutData(lutData, halationStrength = config.colorLut.halationStrength)
                glPipeline.start(
                    previewSurface = preview,
                    width = streamSize.width,
                    height = streamSize.height,
                    onReady = { glCamSurface ->
                        cameraSessionActive = true
                        cameraController.openCamera(
                            previewSurface = glCamSurface,
                            config = config,
                            onReady = {
                                glPipeline.sensorOrientation = cameraCapabilities.value.sensorOrientation
                                clearTransientError()
                            },
                            onError = { msg -> _recordingState.update { it.copy(errorMessage = msg) } }
                        )
                    },
                    onError = { msg -> _recordingState.update { it.copy(errorMessage = msg) } }
                )
            } else {
                glPipeline.setLutData(null)
                glPipeline.release()
                cameraSessionActive = true
                cameraController.openCamera(
                    previewSurface = preview,
                    config = config,
                    onReady = clearTransientError,
                    onError = { msg -> _recordingState.update { it.copy(errorMessage = msg) } }
                )
            }
        }
    }

    private fun syncGyroTrackerState(config: CameraConfig) {
        gyroTracker.horizonLock = config.horizonLock
        if (config.stabilization == StabilizationMode.ACTION_GYRO_GPU || config.saveGyroGcsv) {
            gyroTracker.start()
        } else {
            gyroTracker.stop()
        }
    }

    private fun hasEnoughStorage(): Boolean {
        return try {
            val stat = StatFs(Environment.getExternalStorageDirectory().path)
            stat.availableBytes >= MIN_FREE_STORAGE_BYTES
        } catch (_: Throwable) {
            true
        }
    }

    private fun requestExclusiveAudioFocus() {
        val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                    .build()
            )
            .build()
        activeAudioFocusRequest = req
        audioManager?.requestAudioFocus(req)
    }

    private fun abandonAudioFocus() {
        activeAudioFocusRequest?.let { req ->
            audioManager?.abandonAudioFocusRequest(req)
        }
        activeAudioFocusRequest = null
    }

    private fun startRecording() {
        val preview = previewSurface ?: return
        if (!hasEnoughStorage()) {
            _recordingState.update {
                it.copy(errorMessage = "Spazio di archiviazione insufficiente (< 500 MB liberi).")
            }
            return
        }

        val config = _cameraConfig.value
        val caps = cameraCapabilities.value
        val size = CameraCapabilities.pickBestSize(caps.supportedSizes, config.resolution)
        val useGlPipeline = needsGlPipeline(config)
        val hdr10 = config.dynamicRange == DynamicRangeMode.HDR_HLG10 && caps.supportsHlg10 && !useGlPipeline

        val effectiveDeviceDegrees = when (config.orientationLock) {
            OrientationLock.AUTO -> _deviceOrientationDegrees.value
            OrientationLock.PORTRAIT -> 0
            OrientationLock.LANDSCAPE -> 270
        }
        val orientationHint = CameraCapabilities.computeOrientationHint(
            sensorOrientation = caps.sensorOrientation,
            deviceDegrees = effectiveDeviceDegrees,
            isFront = config.useFrontCamera
        )

        val recorder = AvMediaRecorder(getApplication())
        try {
            val encoderSurface = recorder.prepare(
                size = size,
                fps = config.frameRate.fps,
                hdr10Hlg = hdr10,
                orientationHintDegrees = orientationHint,
                slowMotionScale = if (config.slowMotionHalfSpeed) 2 else 1
            )
            mediaRecorder = recorder
            recordingUsedGlPipeline = useGlPipeline
            requestExclusiveAudioFocus()
            _recordingState.update {
                it.copy(isRecording = true, isFinalizing = false, durationMs = 0L, errorMessage = null)
            }

            if (config.saveGyroGcsv && recorder.outputFileName != null) {
                val gw = GyroflowGcsvWriter(getApplication())
                gw.open(recorder.outputFileName!!)
                gcsvWriter = gw
                gyroTracker.start()
                gyroTracker.setGcsvWriter(gw)
            }

            if (useGlPipeline) {
                recorder.start()
                glPipeline.setEncoderSurface(encoderSurface)
                audioEngine.setPcmSink { pcm, count, tsNs ->
                    recorder.submitAudioPcm(pcm, count, tsNs)
                }
                startDurationTimer()
            } else {
                cameraController.openCamera(
                    previewSurface = preview,
                    config = config,
                    recordSurface = encoderSurface,
                    onReady = {
                        if (mediaRecorder === recorder) {
                            recorder.start()
                            audioEngine.setPcmSink { pcm, count, tsNs ->
                                recorder.submitAudioPcm(pcm, count, tsNs)
                            }
                            startDurationTimer()
                        }
                    },
                    onError = { msg ->
                        audioEngine.setPcmSink(null)
                        abandonAudioFocus()
                        gcsvWriter?.close()
                        gcsvWriter = null
                        gyroTracker.setGcsvWriter(null)
                        if (mediaRecorder === recorder) {
                            mediaRecorder = null
                        }
                        viewModelScope.launch(Dispatchers.IO) {
                            recorder.stopAndRelease()
                        }
                        _recordingState.update { it.copy(isRecording = false, errorMessage = msg) }
                    }
                )
            }
        } catch (t: Throwable) {
            recorder.stopAndRelease()
            mediaRecorder = null
            audioEngine.setPcmSink(null)
            abandonAudioFocus()
            gcsvWriter?.close()
            gcsvWriter = null
            gyroTracker.setGcsvWriter(null)
            _recordingState.update { it.copy(isRecording = false, errorMessage = "Errore avvio rec: ${t.message}") }
        }
    }

    private fun stopRecording() {
        timerJob?.cancel()
        timerJob = null
        audioEngine.setPcmSink(null)
        abandonAudioFocus()

        gyroTracker.setGcsvWriter(null)
        val gw = gcsvWriter
        gcsvWriter = null

        val recorder = mediaRecorder
        mediaRecorder = null
        _recordingState.update { it.copy(isRecording = false, isFinalizing = true) }

        val config = _cameraConfig.value
        val usedGl = recordingUsedGlPipeline
        recordingUsedGlPipeline = false

        viewModelScope.launch(Dispatchers.IO) {
            if (usedGl) {
                glPipeline.clearEncoderSurfaceSync()
            } else {
                val preview = previewSurface
                if (preview != null && preview.isValid && !pendingCloseAfterFinalize) {
                    cameraController.openCamera(
                        previewSurface = preview,
                        config = config,
                        recordSurface = null
                    )
                }
                delay(120)
            }
            val savedClip = recorder?.stopAndRelease()
            gw?.close()
            if (pendingCloseAfterFinalize) {
                pendingCloseAfterFinalize = false
                cameraSessionActive = false
                cameraController.close()
                glPipeline.release()
            }
            _recordingState.update {
                it.copy(
                    isRecording = false,
                    isFinalizing = false,
                    lastSavedFileName = savedClip?.fileName ?: it.lastSavedFileName,
                    lastSavedUri = savedClip?.uri ?: it.lastSavedUri,
                    errorMessage = if (savedClip == null && recorder != null) {
                        "Registrazione non salvata (nessun frame valido)."
                    } else {
                        it.errorMessage
                    }
                )
            }
            if (savedClip != null) {
                _lastClipThumbnail.value = loadVideoThumbnail(savedClip.uri)
                _savedBanner.value = "Salvato: ${savedClip.fileName}"
                delay(3000)
                _savedBanner.value = null
            }
        }
    }

    private fun loadLatestSavedClip() {
        viewModelScope.launch(Dispatchers.IO) {
            val ctx = getApplication<Application>()
            val projection = arrayOf(
                MediaStore.Video.Media._ID,
                MediaStore.Video.Media.DISPLAY_NAME
            )
            val selection = "${MediaStore.Video.Media.RELATIVE_PATH} LIKE ? AND ${MediaStore.Video.Media.IS_PENDING} = 0"
            val args = arrayOf("%Movies/AudioCam%")
            val sort = "${MediaStore.Video.Media.DATE_ADDED} DESC"
            try {
                ctx.contentResolver.query(
                    MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                    projection,
                    selection,
                    args,
                    sort
                )?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val id = cursor.getLong(0)
                        val name = cursor.getString(1)
                        val uri = ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, id)
                        val bmp = loadVideoThumbnail(uri)
                        _recordingState.update {
                            if (it.lastSavedUri == null) it.copy(lastSavedFileName = name, lastSavedUri = uri) else it
                        }
                        if (_lastClipThumbnail.value == null && bmp != null) {
                            _lastClipThumbnail.value = bmp
                        }
                    }
                }
            } catch (_: Throwable) {
            }
        }
    }

    private fun loadVideoThumbnail(uri: Uri): Bitmap? {
        val ctx = getApplication<Application>()
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(ctx, uri)
            val frame = retriever.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            if (frame != null) {
                val scaled = Bitmap.createScaledBitmap(frame, 160, 160, true)
                if (scaled !== frame) {
                    frame.recycle()
                }
                return scaled
            }
        } catch (_: Throwable) {
        } finally {
            try {
                retriever.release()
            } catch (_: Throwable) {
            }
        }
        return try {
            ctx.contentResolver.loadThumbnail(uri, Size(160, 160), null)
        } catch (_: Throwable) {
            null
        }
    }

    private fun startDurationTimer() {
        timerJob?.cancel()
        timerJob = viewModelScope.launch {
            val startMs = System.currentTimeMillis()
            while (true) {
                _recordingState.update { it.copy(durationMs = System.currentTimeMillis() - startMs) }
                delay(250)
            }
        }
    }

    fun setZoom(zoom: Float) {
        updateLiveCameraConfig { it.copy(zoomRatio = zoom) }
    }

    fun toggleTorch() {
        updateLiveCameraConfig { it.copy(torchEnabled = !it.torchEnabled) }
    }

    fun toggleGrid() {
        _cameraConfig.update { it.copy(showGrid = !it.showGrid) }
    }

    fun toggleFocalLengthMm() {
        val next = !_cameraConfig.value.showFocalLengthMm
        _cameraConfig.update { it.copy(showFocalLengthMm = next) }
        mixerPrefs.edit().putBoolean(KEY_SHOW_FOCAL_MM, next).apply()
    }

    fun toggleHorizonLock() {
        val next = !_cameraConfig.value.horizonLock
        _cameraConfig.update { it.copy(horizonLock = next) }
        gyroTracker.horizonLock = next
        glPipeline.horizonLock = next
    }

    fun toggleSaveGyroGcsv() {
        val next = !_cameraConfig.value.saveGyroGcsv
        _cameraConfig.update { it.copy(saveGyroGcsv = next) }
        syncGyroTrackerState(_cameraConfig.value)
    }

    fun setExposureCompensation(ev: Int) {
        updateLiveCameraConfig { it.copy(exposureCompensation = ev) }
    }

    fun tapToFocus(normX: Float, normY: Float) {
        cameraController.tapToFocus(normX, normY, _cameraConfig.value)
    }

    fun setWhiteBalanceMode(mode: WhiteBalanceMode) {
        updateLiveCameraConfig {
            it.copy(whiteBalance = it.whiteBalance.copy(mode = mode))
        }
    }

    fun setWhiteBalanceKelvin(kelvin: Int) {
        updateLiveCameraConfig {
            it.copy(
                whiteBalance = it.whiteBalance.copy(
                    mode = WhiteBalanceMode.CUSTOM_KELVIN,
                    kelvin = kelvin
                )
            )
        }
    }

    fun setWhiteBalanceTint(tint: Int) {
        updateLiveCameraConfig {
            it.copy(
                whiteBalance = it.whiteBalance.copy(
                    mode = WhiteBalanceMode.CUSTOM_KELVIN,
                    tint = tint
                )
            )
        }
    }

    fun setResolution(res: VideoResolution) {
        reopenSessionWithConfig { it.copy(resolution = res) }
    }

    fun toggleSlowMotionHalfSpeed() {
        if (_recordingState.value.isRecording || _recordingState.value.isFinalizing) return
        val current = _cameraConfig.value
        val nextSlowMo = !current.slowMotionHalfSpeed
        if (nextSlowMo) {
            val needsReopen = current.frameRate != FrameRate.FPS_60 ||
                current.dynamicRange == DynamicRangeMode.HDR_HLG10
            if (needsReopen) {
                reopenSessionWithConfig {
                    it.copy(
                        slowMotionHalfSpeed = true,
                        frameRate = FrameRate.FPS_60,
                        dynamicRange = DynamicRangeMode.SDR_8BIT
                    )
                }
            } else {
                _cameraConfig.update { it.copy(slowMotionHalfSpeed = true) }
            }
        } else {
            _cameraConfig.update { it.copy(slowMotionHalfSpeed = false) }
        }
    }

    fun setFrameRate(fps: FrameRate) {
        reopenSessionWithConfig {
            if (fps == FrameRate.FPS_60) {
                it.copy(frameRate = fps, dynamicRange = DynamicRangeMode.SDR_8BIT)
            } else {
                it.copy(frameRate = fps, slowMotionHalfSpeed = false)
            }
        }
    }

    fun setColorLut(preset: ColorLutPreset) {
        if (_recordingState.value.isRecording || _recordingState.value.isFinalizing) return
        val current = _cameraConfig.value
        if (current.colorLut == preset) return
        val next = if (preset != ColorLutPreset.NONE) {
            current.copy(colorLut = preset, dynamicRange = DynamicRangeMode.SDR_8BIT)
        } else {
            current.copy(colorLut = preset)
        }
        val wasGl = needsGlPipeline(current)
        val willBeGl = needsGlPipeline(next)
        if (wasGl && willBeGl) {
            _cameraConfig.value = next
            val lutData = try {
                resolveLutData(preset)
            } catch (t: Throwable) {
                _recordingState.update { it.copy(errorMessage = "Errore caricamento LUT: ${t.message}") }
                null
            }
            glPipeline.setLutData(lutData, halationStrength = preset.halationStrength)
        } else {
            reopenSessionWithConfig { next }
        }
    }

    fun setDynamicRange(mode: DynamicRangeMode) {
        reopenSessionWithConfig {
            if (mode == DynamicRangeMode.HDR_HLG10) {
                val nextStab = if (it.stabilization == StabilizationMode.ACTION_GYRO_GPU) {
                    StabilizationMode.PREVIEW_EIS_OIS
                } else {
                    it.stabilization
                }
                it.copy(
                    dynamicRange = mode,
                    frameRate = FrameRate.FPS_30,
                    slowMotionHalfSpeed = false,
                    colorLut = ColorLutPreset.NONE,
                    stabilization = nextStab
                )
            } else {
                it.copy(dynamicRange = mode)
            }
        }
    }

    fun setStabilization(mode: StabilizationMode) {
        val current = _cameraConfig.value
        val nextBase = if (mode == StabilizationMode.ACTION_GYRO_GPU) {
            current.copy(stabilization = mode, dynamicRange = DynamicRangeMode.SDR_8BIT)
        } else {
            current.copy(stabilization = mode)
        }
        val wasGl = needsGlPipeline(current)
        val willBeGl = needsGlPipeline(nextBase)
        if (wasGl != willBeGl) {
            reopenSessionWithConfig { nextBase }
        } else {
            glPipeline.gyroStabilizationEnabled = mode == StabilizationMode.ACTION_GYRO_GPU
            updateLiveCameraConfig { nextBase }
        }
    }

    fun toggleCameraFacing() {
        reopenSessionWithConfig {
            it.copy(useFrontCamera = !it.useFrontCamera, zoomRatio = 1.0f, torchEnabled = false)
        }
    }

    fun updateMixer(transform: (AudioMixerConfig) -> AudioMixerConfig) {
        val next = transform(_mixerConfig.value)
        _mixerConfig.value = next
        audioEngine.updateMixerConfig(next)
        saveMixerConfig(next)
    }

    private fun loadSavedMixerConfig(): AudioMixerConfig {
        val defaults = AudioMixerConfig()
        return AudioMixerConfig(
            djiGainDb = mixerPrefs.getFloat(KEY_DJI_GAIN, defaults.djiGainDb).coerceIn(-24f, 12f),
            ambientGainDb = mixerPrefs.getFloat(KEY_AMB_GAIN, defaults.ambientGainDb).coerceIn(-24f, 12f),
            djiMuted = mixerPrefs.getBoolean(KEY_DJI_MUTE, defaults.djiMuted),
            ambientMuted = mixerPrefs.getBoolean(KEY_AMB_MUTE, defaults.ambientMuted),
            limiterEnabled = defaults.limiterEnabled,
            antiEchoDucking = mixerPrefs.getBoolean(KEY_ANTI_ECHO, defaults.antiEchoDucking),
            djiDelayMs = mixerPrefs.getInt(KEY_DJI_DELAY, defaults.djiDelayMs).coerceIn(0, 300)
        )
    }

    private fun saveMixerConfig(cfg: AudioMixerConfig) {
        mixerPrefs.edit()
            .putFloat(KEY_DJI_GAIN, cfg.djiGainDb)
            .putFloat(KEY_AMB_GAIN, cfg.ambientGainDb)
            .putBoolean(KEY_DJI_MUTE, cfg.djiMuted)
            .putBoolean(KEY_AMB_MUTE, cfg.ambientMuted)
            .putBoolean(KEY_ANTI_ECHO, cfg.antiEchoDucking)
            .putInt(KEY_DJI_DELAY, cfg.djiDelayMs)
            .apply()
    }

    fun clearError() {
        _recordingState.update { it.copy(errorMessage = null) }
    }

    private fun updateLiveCameraConfig(transform: (CameraConfig) -> CameraConfig) {
        val next = transform(_cameraConfig.value)
        _cameraConfig.value = next
        cameraController.updateLiveControls(next)
    }

    private fun reopenSessionWithConfig(transform: (CameraConfig) -> CameraConfig) {
        if (_recordingState.value.isRecording || _recordingState.value.isFinalizing) return
        val next = transform(_cameraConfig.value)
        _cameraConfig.value = next
        previewSurface?.let { preview ->
            if (preview.isValid) {
                openCameraWithCurrentConfig(preview, next)
            }
        }
    }

    override fun onCleared() {
        super.onCleared()
        timerJob?.cancel()
        abandonAudioFocus()
        gyroTracker.stop()
        gcsvWriter?.close()
        glPipeline.release()
        audioEngine.stop()
        deviceMonitor.stop()
        cameraController.release()
    }
}
