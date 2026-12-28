package com.audiocam.ui

import android.app.Application
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Environment
import android.os.StatFs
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
import com.audiocam.camera.DynamicRangeMode
import com.audiocam.camera.FrameRate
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
    }

    private val audioManager = application.getSystemService(AudioManager::class.java)
    private val deviceMonitor = AudioDeviceMonitor(application)
    private val usbUacInspector = UsbUacInspector(application)
    private val usbUacSource = UsbUacCaptureSource(application)
    private val audioEngine = DualAudioCaptureEngine(deviceMonitor, usbUacInspector, usbUacSource)
    private val cameraController = Camera2VideoController(application)
    private var mediaRecorder: AvMediaRecorder? = null
    private var activeAudioFocusRequest: AudioFocusRequest? = null

    val audioDevices: StateFlow<AudioDeviceState> = deviceMonitor.deviceState
    val audioLevels: StateFlow<AudioLevels> = audioEngine.levels
    val audioDiagnostics: StateFlow<AudioEngineDiagnostics> = audioEngine.diagnostics
    val cameraCapabilities: StateFlow<CameraCapabilitiesInfo> = cameraController.capabilities

    private val _cameraConfig = MutableStateFlow(CameraConfig())
    val cameraConfig: StateFlow<CameraConfig> = _cameraConfig.asStateFlow()

    private val _mixerConfig = MutableStateFlow(AudioMixerConfig())
    val mixerConfig: StateFlow<AudioMixerConfig> = _mixerConfig.asStateFlow()

    private val _recordingState = MutableStateFlow(RecordingState())
    val recordingState: StateFlow<RecordingState> = _recordingState.asStateFlow()

    private val _deviceOrientationDegrees = MutableStateFlow(0)
    val deviceOrientationDegrees: StateFlow<Int> = _deviceOrientationDegrees.asStateFlow()

    private val _savedBanner = MutableStateFlow<String?>(null)
    val savedBanner: StateFlow<String?> = _savedBanner.asStateFlow()

    private var previewSurface: Surface? = null
    private var timerJob: Job? = null

    init {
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
        deviceMonitor.start()
        audioEngine.start()
    }

    fun onAppBackground() {
        if (_recordingState.value.isRecording) {
            stopRecording()
        }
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
        previewSurface = surface
        cameraController.openCamera(
            previewSurface = surface,
            config = _cameraConfig.value,
            onError = { msg -> _recordingState.update { it.copy(errorMessage = msg) } }
        )
    }

    fun onPreviewSurfaceDestroyed() {
        if (_recordingState.value.isRecording) {
            stopRecording()
        }
        previewSurface = null
        cameraController.close()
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
        val hdr10 = config.dynamicRange == DynamicRangeMode.HDR_HLG10 && caps.supportsHlg10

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
                orientationHintDegrees = orientationHint
            )
            mediaRecorder = recorder
            requestExclusiveAudioFocus()
            _recordingState.value = RecordingState(isRecording = true, durationMs = 0L)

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
                    if (mediaRecorder === recorder) {
                        mediaRecorder = null
                    }
                    viewModelScope.launch(Dispatchers.IO) {
                        recorder.stopAndRelease()
                    }
                    _recordingState.update { it.copy(isRecording = false, errorMessage = msg) }
                }
            )
        } catch (t: Throwable) {
            recorder.stopAndRelease()
            mediaRecorder = null
            audioEngine.setPcmSink(null)
            abandonAudioFocus()
            _recordingState.update { it.copy(isRecording = false, errorMessage = "Errore avvio rec: ${t.message}") }
        }
    }

    private fun stopRecording() {
        timerJob?.cancel()
        timerJob = null
        audioEngine.setPcmSink(null)
        abandonAudioFocus()

        val recorder = mediaRecorder
        mediaRecorder = null
        _recordingState.update { it.copy(isRecording = false, isFinalizing = true) }

        // Prima scollega recordSurface dalla sessione Camera2, poi finalizza il muxer
        previewSurface?.let { preview ->
            if (preview.isValid) {
                cameraController.openCamera(
                    previewSurface = preview,
                    config = _cameraConfig.value,
                    recordSurface = null
                )
            }
        }

        viewModelScope.launch(Dispatchers.IO) {
            delay(120)
            val savedName = recorder?.stopAndRelease()
            _recordingState.update {
                it.copy(isRecording = false, isFinalizing = false, lastSavedFileName = savedName)
            }
            if (!savedName.isNullOrBlank()) {
                _savedBanner.value = "Salvato: $savedName"
                delay(3000)
                _savedBanner.value = null
            }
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

    fun setFrameRate(fps: FrameRate) {
        reopenSessionWithConfig {
            if (fps == FrameRate.FPS_60) {
                it.copy(frameRate = fps, dynamicRange = DynamicRangeMode.SDR_8BIT)
            } else {
                it.copy(frameRate = fps)
            }
        }
    }

    fun setDynamicRange(mode: DynamicRangeMode) {
        reopenSessionWithConfig {
            if (mode == DynamicRangeMode.HDR_HLG10) {
                it.copy(dynamicRange = mode, frameRate = FrameRate.FPS_30)
            } else {
                it.copy(dynamicRange = mode)
            }
        }
    }

    fun setStabilization(mode: StabilizationMode) {
        updateLiveCameraConfig { it.copy(stabilization = mode) }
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
                cameraController.openCamera(previewSurface = preview, config = next)
            }
        }
    }

    override fun onCleared() {
        super.onCleared()
        timerJob?.cancel()
        abandonAudioFocus()
        audioEngine.stop()
        deviceMonitor.stop()
        cameraController.release()
    }
}
