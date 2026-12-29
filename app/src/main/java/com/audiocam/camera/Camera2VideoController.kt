package com.audiocam.camera

import android.annotation.SuppressLint
import android.content.Context
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.params.DynamicRangeProfiles
import android.hardware.camera2.params.MeteringRectangle
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.view.Surface
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit

/**
 * Controller Camera2 per Pixel 9 Pro XL:
 * - Tutte le operazioni CameraDevice/Session sono serializzate sul thread dedicato AudioCam-Camera2.
 * - Preview + Recording in 4K/1080p @ 30/60fps
 * - Profilo HDR 10-bit HLG (DynamicRangeProfiles.HLG10) con fallback SDR 8-bit
 * - Preview Stabilization (EIS + OIS)
 * - Zoom ratio multi-lente
 * - Bilanciamento del Bianco Auto / Preset / Custom Kelvin + Tint live.
 */
class Camera2VideoController(context: Context) {

    companion object {
        private const val TAG = "AudioCamCamera2"
        private val RETRY_DELAYS_MS = longArrayOf(250L, 500L, 800L, 1200L)
    }

    private val cameraManager = context.getSystemService(CameraManager::class.java)
    private val cameraThread = HandlerThread("AudioCam-Camera2").apply { start() }
    private val cameraHandler = Handler(cameraThread.looper)
    private val cameraExecutor = Executor { command -> cameraHandler.post(command) }

    private val _capabilities = MutableStateFlow(CameraCapabilitiesInfo())
    val capabilities: StateFlow<CameraCapabilitiesInfo> = _capabilities.asStateFlow()

    // Stato confinato al thread AudioCam-Camera2
    private var cameraDevice: CameraDevice? = null
    private var captureSession: CameraCaptureSession? = null
    private var previewSurface: Surface? = null
    private var recordSurface: Surface? = null
    private var openGeneration: Long = 0L
    private var pendingRetryRunnable: Runnable? = null

    @SuppressLint("MissingPermission")
    fun openCamera(
        previewSurface: Surface,
        config: CameraConfig,
        recordSurface: Surface? = null,
        onReady: (() -> Unit)? = null,
        onError: ((String) -> Unit)? = null
    ) {
        cameraHandler.post {
            cancelPendingRetry()
            openGeneration += 1L
            val gen = openGeneration
            this.previewSurface = previewSurface
            this.recordSurface = recordSurface

            if (!previewSurface.isValid || (recordSurface != null && !recordSurface.isValid)) {
                Log.w(TAG, "openCamera ignorato (gen=$gen): surface non valida")
                return@post
            }

            val cameraId = CameraCapabilities.findCameraId(cameraManager, config.useFrontCamera)
                ?: run {
                    onError?.invoke("Nessuna fotocamera trovata")
                    return@post
                }

            val caps = CameraCapabilities.query(cameraManager, cameraId)
            _capabilities.value = caps

            closeSessionOnly()
            if (cameraDevice?.id == cameraId) {
                createSession(gen, previewSurface, recordSurface, config, caps, onReady, onError)
                return@post
            }

            closeCameraOnly()
            attemptOpenCamera(
                gen = gen,
                attempt = 0,
                cameraId = cameraId,
                previewSurface = previewSurface,
                recordSurface = recordSurface,
                config = config,
                caps = caps,
                onReady = onReady,
                onError = onError
            )
        }
    }

    @SuppressLint("MissingPermission")
    private fun attemptOpenCamera(
        gen: Long,
        attempt: Int,
        cameraId: String,
        previewSurface: Surface,
        recordSurface: Surface?,
        config: CameraConfig,
        caps: CameraCapabilitiesInfo,
        onReady: (() -> Unit)?,
        onError: ((String) -> Unit)?
    ) {
        if (gen != openGeneration) return
        if (!previewSurface.isValid || (recordSurface != null && !recordSurface.isValid)) {
            Log.w(TAG, "attemptOpenCamera annullato (gen=$gen): surface non più valida")
            return
        }

        fun scheduleRetryOrFail(reason: String, transient: Boolean) {
            if (gen != openGeneration) return
            if (!previewSurface.isValid) {
                Log.w(TAG, "Ignoro errore camera su surface ormai abbandonata (gen=$gen): $reason")
                return
            }
            if (transient && attempt < RETRY_DELAYS_MS.size) {
                val delayMs = RETRY_DELAYS_MS[attempt]
                Log.w(TAG, "Camera occupata/transitoria ($reason), retry #${attempt + 1} tra ${delayMs}ms (gen=$gen)")
                cancelPendingRetry()
                val r = Runnable {
                    pendingRetryRunnable = null
                    attemptOpenCamera(gen, attempt + 1, cameraId, previewSurface, recordSurface, config, caps, onReady, onError)
                }
                pendingRetryRunnable = r
                cameraHandler.postDelayed(r, delayMs)
            } else {
                Log.e(TAG, "Errore apertura Camera2 definitivo (gen=$gen, attempt=$attempt): $reason")
                onError?.invoke(reason)
            }
        }

        try {
            cameraManager.openCamera(
                cameraId,
                cameraExecutor,
                object : CameraDevice.StateCallback() {
                    override fun onOpened(camera: CameraDevice) {
                        if (gen != openGeneration) {
                            camera.close()
                            return
                        }
                        cameraDevice = camera
                        createSession(gen, previewSurface, recordSurface, config, caps, onReady, onError)
                    }

                    override fun onDisconnected(camera: CameraDevice) {
                        camera.close()
                        if (cameraDevice == camera) cameraDevice = null
                        if (gen == openGeneration) {
                            Log.w(TAG, "CameraDevice disconnesso (gen=$gen)")
                        }
                    }

                    override fun onError(camera: CameraDevice, error: Int) {
                        camera.close()
                        if (cameraDevice == camera) cameraDevice = null
                        val transient = error == ERROR_CAMERA_IN_USE ||
                            error == ERROR_MAX_CAMERAS_IN_USE ||
                            error == ERROR_CAMERA_DISABLED
                        scheduleRetryOrFail("Errore CameraDevice code=$error", transient)
                    }
                }
            )
        } catch (cae: android.hardware.camera2.CameraAccessException) {
            val transient = cae.reason == android.hardware.camera2.CameraAccessException.CAMERA_IN_USE ||
                cae.reason == android.hardware.camera2.CameraAccessException.MAX_CAMERAS_IN_USE ||
                cae.reason == android.hardware.camera2.CameraAccessException.CAMERA_DISABLED
            scheduleRetryOrFail("Impossibile aprire Camera2: ${cae.message}", transient)
        } catch (t: Throwable) {
            scheduleRetryOrFail("Impossibile aprire Camera2: ${t.message}", transient = false)
        }
    }

    fun updateLiveControls(config: CameraConfig) {
        cameraHandler.post {
            val session = captureSession ?: return@post
            val device = cameraDevice ?: return@post
            if (previewSurface?.isValid != true) return@post
            if (recordSurface != null && recordSurface?.isValid != true) return@post
            try {
                val builder = buildRepeatingRequest(device, config, _capabilities.value)
                session.setRepeatingRequest(builder.build(), null, cameraHandler)
            } catch (t: Throwable) {
                Log.w(TAG, "updateLiveControls warning: ${t.message}")
            }
        }
    }

    fun tapToFocus(normX: Float, normY: Float, config: CameraConfig) {
        cameraHandler.post {
            val session = captureSession ?: return@post
            val device = cameraDevice ?: return@post
            if (previewSurface?.isValid != true) return@post
            val caps = _capabilities.value
            val nx = normX.coerceIn(0f, 1f)
            val ny = normY.coerceIn(0f, 1f)

            // Mappa coordinate normalizzate schermo (portrait) su array sensore
            val (sx, sy) = when (caps.sensorOrientation) {
                90 -> ny to (1f - nx)
                270 -> (1f - ny) to nx
                180 -> (1f - nx) to (1f - ny)
                else -> nx to ny
            }
            val w = caps.sensorActiveArrayWidth
            val h = caps.sensorActiveArrayHeight
            val boxW = (w * 0.14f).toInt().coerceAtLeast(64)
            val boxH = (h * 0.14f).toInt().coerceAtLeast(64)
            val left = (sx * w - boxW / 2f).toInt().coerceIn(0, (w - boxW).coerceAtLeast(0))
            val top = (sy * h - boxH / 2f).toInt().coerceIn(0, (h - boxH).coerceAtLeast(0))
            val rect = MeteringRectangle(left, top, boxW, boxH, MeteringRectangle.METERING_WEIGHT_MAX - 1)

            try {
                val afBuilder = buildRepeatingRequest(device, config, caps).apply {
                    set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_AUTO)
                    set(CaptureRequest.CONTROL_AF_REGIONS, arrayOf(rect))
                    set(CaptureRequest.CONTROL_AE_REGIONS, arrayOf(rect))
                    set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_START)
                }
                session.capture(afBuilder.build(), null, cameraHandler)

                cameraHandler.postDelayed({
                    val s = captureSession ?: return@postDelayed
                    val d = cameraDevice ?: return@postDelayed
                    if (previewSurface?.isValid != true) return@postDelayed
                    try {
                        val resume = buildRepeatingRequest(d, config, _capabilities.value)
                        s.setRepeatingRequest(resume.build(), null, cameraHandler)
                    } catch (_: Throwable) {
                    }
                }, 3000L)
            } catch (t: Throwable) {
                Log.w(TAG, "tapToFocus warning: ${t.message}")
            }
        }
    }

    fun close() {
        cameraHandler.post {
            closeInternal()
        }
    }

    fun closeSync(timeoutMs: Long = 800L) {
        if (Thread.currentThread() === cameraThread) {
            closeInternal()
            return
        }
        val latch = CountDownLatch(1)
        if (cameraHandler.post {
                try {
                    closeInternal()
                } finally {
                    latch.countDown()
                }
            }
        ) {
            try {
                latch.await(timeoutMs, TimeUnit.MILLISECONDS)
            } catch (_: InterruptedException) {
            }
        }
    }

    private fun closeInternal() {
        cancelPendingRetry()
        openGeneration += 1L
        closeSessionOnly()
        closeCameraOnly()
        previewSurface = null
        recordSurface = null
    }

    fun release() {
        cameraHandler.post {
            cancelPendingRetry()
            openGeneration += 1L
            closeSessionOnly()
            closeCameraOnly()
            previewSurface = null
            recordSurface = null
            cameraThread.quitSafely()
        }
    }

    private fun cancelPendingRetry() {
        pendingRetryRunnable?.let { cameraHandler.removeCallbacks(it) }
        pendingRetryRunnable = null
    }

    private fun createSession(
        gen: Long,
        preview: Surface,
        recorder: Surface?,
        config: CameraConfig,
        caps: CameraCapabilitiesInfo,
        onReady: (() -> Unit)?,
        onError: ((String) -> Unit)?
    ) {
        if (gen != openGeneration) return
        val device = cameraDevice ?: return
        if (!preview.isValid || (recorder != null && !recorder.isValid)) {
            Log.w(TAG, "createSession annullato (gen=$gen): surface non valida")
            return
        }
        val targetFps = if (config.frameRate == FrameRate.FPS_60 && caps.supports60Fps && config.dynamicRange != DynamicRangeMode.HDR_HLG10) 60 else 30
        val useHlg10 = config.dynamicRange == DynamicRangeMode.HDR_HLG10 &&
            caps.supportsHlg10 &&
            targetFps <= 30 &&
            config.stabilization != StabilizationMode.ACTION_GYRO_GPU &&
            config.colorLut == ColorLutPreset.NONE
        val profile = if (useHlg10) DynamicRangeProfiles.HLG10 else DynamicRangeProfiles.STANDARD

        try {
            val outputs = mutableListOf<OutputConfiguration>()
            outputs += OutputConfiguration(preview).apply {
                if (useHlg10) dynamicRangeProfile = profile
            }
            if (recorder != null) {
                outputs += OutputConfiguration(recorder).apply {
                    if (useHlg10) dynamicRangeProfile = profile
                }
            }

            val sessionConfig = SessionConfiguration(
                SessionConfiguration.SESSION_REGULAR,
                outputs,
                cameraExecutor,
                object : CameraCaptureSession.StateCallback() {
                    override fun onConfigured(session: CameraCaptureSession) {
                        if (gen != openGeneration || !preview.isValid) {
                            try {
                                session.close()
                            } catch (_: Throwable) {
                            }
                            return
                        }
                        captureSession = session
                        try {
                            val req = buildRepeatingRequest(device, config, caps).build()
                            session.setRepeatingRequest(req, null, cameraHandler)
                            onReady?.invoke()
                        } catch (t: Throwable) {
                            if (gen == openGeneration && preview.isValid) {
                                Log.e(TAG, "Errore avvio repeating request (gen=$gen): ${t.message}")
                                onError?.invoke("Errore avvio repeating request: ${t.message}")
                            }
                        }
                    }

                    override fun onConfigureFailed(session: CameraCaptureSession) {
                        if (gen == openGeneration && preview.isValid) {
                            Log.e(TAG, "Configurazione CameraCaptureSession fallita (HDR=$useHlg10, gen=$gen)")
                            onError?.invoke("Configurazione CameraCaptureSession fallita (HDR=$useHlg10)")
                        }
                    }
                }
            )
            device.createCaptureSession(sessionConfig)
        } catch (t: Throwable) {
            Log.w(TAG, "createSession exception (gen=$gen): ${t.message}")
            if (gen == openGeneration && preview.isValid) {
                onError?.invoke("Errore sessione Camera2: ${t.message}")
            }
        }
    }

    private fun buildRepeatingRequest(
        device: CameraDevice,
        config: CameraConfig,
        caps: CameraCapabilitiesInfo
    ): CaptureRequest.Builder {
        val template = if (recordSurface != null) {
            CameraDevice.TEMPLATE_RECORD
        } else {
            CameraDevice.TEMPLATE_PREVIEW
        }
        return device.createCaptureRequest(template).apply {
            previewSurface?.let { addTarget(it) }
            recordSurface?.let { addTarget(it) }

            val targetFps = if (config.frameRate == FrameRate.FPS_60 && caps.supports60Fps && config.dynamicRange != DynamicRangeMode.HDR_HLG10) 60 else 30
            val fpsRange = CameraCapabilities.pickBestFpsRange(caps.supportedFpsRanges, targetFps)
            set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, fpsRange)
            set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO)
            set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)

            if (caps.aeCompMax > caps.aeCompMin) {
                set(
                    CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION,
                    config.exposureCompensation.coerceIn(caps.aeCompMin, caps.aeCompMax)
                )
            }
            val flashMode = if (config.torchEnabled && caps.supportsFlash && !config.useFrontCamera) {
                CaptureRequest.FLASH_MODE_TORCH
            } else {
                CaptureRequest.FLASH_MODE_OFF
            }
            set(CaptureRequest.FLASH_MODE, flashMode)

            when (config.stabilization) {
                StabilizationMode.PREVIEW_EIS_OIS -> {
                    val mode = if (caps.supportsPreviewStabilization) {
                        CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_PREVIEW_STABILIZATION
                    } else {
                        CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_ON
                    }
                    set(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE, mode)
                    if (caps.supportsOis) {
                        set(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE, CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON)
                    }
                }
                StabilizationMode.ACTION_GYRO_GPU -> {
                    // Spegne l'EIS Android per evitare doppio warp, mantiene attivo l'OIS ottico hardware
                    set(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE, CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_OFF)
                    if (caps.supportsOis) {
                        set(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE, CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON)
                    }
                }
                StabilizationMode.STANDARD_EIS -> {
                    set(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE, CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_ON)
                }
                StabilizationMode.OFF -> {
                    set(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE, CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_OFF)
                    if (caps.supportsOis) {
                        set(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE, CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_OFF)
                    }
                }
            }

            val clampedZoom = config.zoomRatio.coerceIn(caps.minZoom, caps.maxZoom)
            set(CaptureRequest.CONTROL_ZOOM_RATIO, clampedZoom)

            applyWhiteBalance(this, config.whiteBalance)
        }
    }

    private fun applyWhiteBalance(builder: CaptureRequest.Builder, wb: WhiteBalanceConfig) {
        when (wb.mode) {
            WhiteBalanceMode.AUTO -> {
                builder.set(CaptureRequest.CONTROL_AWB_MODE, CaptureRequest.CONTROL_AWB_MODE_AUTO)
                builder.set(CaptureRequest.COLOR_CORRECTION_MODE, CaptureRequest.COLOR_CORRECTION_MODE_FAST)
            }
            WhiteBalanceMode.DAYLIGHT -> {
                builder.set(CaptureRequest.CONTROL_AWB_MODE, CaptureRequest.CONTROL_AWB_MODE_DAYLIGHT)
                builder.set(CaptureRequest.COLOR_CORRECTION_MODE, CaptureRequest.COLOR_CORRECTION_MODE_FAST)
            }
            WhiteBalanceMode.CLOUDY -> {
                builder.set(CaptureRequest.CONTROL_AWB_MODE, CaptureRequest.CONTROL_AWB_MODE_CLOUDY_DAYLIGHT)
                builder.set(CaptureRequest.COLOR_CORRECTION_MODE, CaptureRequest.COLOR_CORRECTION_MODE_FAST)
            }
            WhiteBalanceMode.INCANDESCENT -> {
                builder.set(CaptureRequest.CONTROL_AWB_MODE, CaptureRequest.CONTROL_AWB_MODE_INCANDESCENT)
                builder.set(CaptureRequest.COLOR_CORRECTION_MODE, CaptureRequest.COLOR_CORRECTION_MODE_FAST)
            }
            WhiteBalanceMode.FLUORESCENT -> {
                builder.set(CaptureRequest.CONTROL_AWB_MODE, CaptureRequest.CONTROL_AWB_MODE_FLUORESCENT)
                builder.set(CaptureRequest.COLOR_CORRECTION_MODE, CaptureRequest.COLOR_CORRECTION_MODE_FAST)
            }
            WhiteBalanceMode.SHADE -> {
                builder.set(CaptureRequest.CONTROL_AWB_MODE, CaptureRequest.CONTROL_AWB_MODE_SHADE)
                builder.set(CaptureRequest.COLOR_CORRECTION_MODE, CaptureRequest.COLOR_CORRECTION_MODE_FAST)
            }
            WhiteBalanceMode.CUSTOM_KELVIN -> {
                builder.set(CaptureRequest.CONTROL_AWB_MODE, CaptureRequest.CONTROL_AWB_MODE_OFF)
                builder.set(
                    CaptureRequest.COLOR_CORRECTION_MODE,
                    CaptureRequest.COLOR_CORRECTION_MODE_TRANSFORM_MATRIX
                )
                builder.set(
                    CaptureRequest.COLOR_CORRECTION_TRANSFORM,
                    WhiteBalanceMath.identityColorTransform()
                )
                builder.set(
                    CaptureRequest.COLOR_CORRECTION_GAINS,
                    WhiteBalanceMath.toRggbChannelVector(wb.kelvin, wb.tint)
                )
            }
        }
    }

    private fun closeSessionOnly() {
        try {
            captureSession?.close()
        } catch (_: Throwable) {
        }
        captureSession = null
    }

    private fun closeCameraOnly() {
        try {
            cameraDevice?.close()
        } catch (_: Throwable) {
        }
        cameraDevice = null
    }
}
