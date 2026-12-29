package com.audiocam.camera

import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.params.DynamicRangeProfiles
import android.media.MediaRecorder
import android.util.Range
import android.util.Size
import kotlin.math.abs

/**
 * Interroga CameraCharacteristics per scoprire le capacita reali del Pixel 9 Pro XL
 * (HLG10, Preview Stabilization, OIS, 60fps, range zoom logico).
 */
object CameraCapabilities {

    fun findCameraId(cameraManager: CameraManager, front: Boolean): String? {
        val targetFacing = if (front) {
            CameraCharacteristics.LENS_FACING_FRONT
        } else {
            CameraCharacteristics.LENS_FACING_BACK
        }
        return cameraManager.cameraIdList.firstOrNull { id ->
            val chars = cameraManager.getCameraCharacteristics(id)
            chars.get(CameraCharacteristics.LENS_FACING) == targetFacing
        }
    }

    fun query(cameraManager: CameraManager, cameraId: String): CameraCapabilitiesInfo {
        val chars = cameraManager.getCameraCharacteristics(cameraId)

        val profiles = chars.get(CameraCharacteristics.REQUEST_AVAILABLE_DYNAMIC_RANGE_PROFILES)
        val supportsHlg10 = profiles?.supportedProfiles?.contains(DynamicRangeProfiles.HLG10) == true

        val videoStabModes = chars.get(CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES)
            ?: IntArray(0)
        val supportsPreviewStab = videoStabModes.contains(
            CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_PREVIEW_STABILIZATION
        )

        val oisModes = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION)
            ?: IntArray(0)
        val supportsOis = oisModes.contains(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON)

        val fpsRanges = chars.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
            ?: emptyArray()
        val supports60Fps = fpsRanges.any { it.upper >= 60 }

        val capabilities = chars.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)
            ?: IntArray(0)
        val supportsManualColor = capabilities.contains(
            CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_POST_PROCESSING
        )

        val zoomRange = chars.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE)
        val minZoom = zoomRange?.lower ?: 1.0f
        val maxZoom = zoomRange?.upper ?: 1.0f

        val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
        val recorderSizes = map?.getOutputSizes(MediaRecorder::class.java)?.toList() ?: emptyList()
        val textureSizes = map?.getOutputSizes(SurfaceTexture::class.java)?.toList() ?: emptyList()
        val sizes = if (recorderSizes.isNotEmpty() && textureSizes.isNotEmpty()) {
            val texSet = textureSizes.map { it.width to it.height }.toSet()
            val common = recorderSizes.filter { (it.width to it.height) in texSet }
            common.ifEmpty { recorderSizes }
        } else {
            recorderSizes
        }
        val sensorOrientation = chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
        val supportsFlash = chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
        val aeRange = chars.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE)
        val aeStep = chars.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP)?.toFloat() ?: 0f
        val activeArray = chars.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)

        return CameraCapabilitiesInfo(
            cameraId = cameraId,
            sensorOrientation = sensorOrientation,
            supportsHlg10 = supportsHlg10,
            supportsPreviewStabilization = supportsPreviewStab,
            supportsOis = supportsOis,
            supports60Fps = supports60Fps,
            supportsManualColorCorrection = supportsManualColor,
            supportsFlash = supportsFlash,
            aeCompMin = aeRange?.lower ?: 0,
            aeCompMax = aeRange?.upper ?: 0,
            aeCompStep = aeStep,
            sensorActiveArrayWidth = activeArray?.width() ?: 4000,
            sensorActiveArrayHeight = activeArray?.height() ?: 3000,
            minZoom = minZoom,
            maxZoom = maxZoom,
            supportedSizes = sizes,
            supportedFpsRanges = fpsRanges.toList()
        )
    }

    fun pickBestSize(supportedSizes: List<Size>, desired: VideoResolution): Size {
        val pairs = supportedSizes.map { it.width to it.height }
        val best = pickBestSizePairs(pairs, desired.width, desired.height)
        return Size(best.first, best.second)
    }

    fun pickBestSizePairs(
        supportedSizes: List<Pair<Int, Int>>,
        desiredW: Int,
        desiredH: Int
    ): Pair<Int, Int> {
        val exact = supportedSizes.firstOrNull { (w, h) -> w == desiredW && h == desiredH }
        if (exact != null) return exact

        val aspect169 = supportedSizes.filter { (w, h) ->
            h > 0 && abs(w.toFloat() / h - 16f / 9f) < 0.03f && w <= desiredW && h <= desiredH
        }
        if (aspect169.isNotEmpty()) {
            return aspect169.maxBy { (w, h) -> w * h }
        }

        return supportedSizes
            .filter { (w, h) -> w <= desiredW && h <= desiredH }
            .maxByOrNull { (w, h) -> w * h }
            ?: (desiredW to desiredH)
    }

    fun pickBestFpsRange(supportedRanges: List<Range<Int>>, targetFps: Int): Range<Int> {
        val pairs = supportedRanges.map { it.lower to it.upper }
        val best = pickBestFpsPair(pairs, targetFps)
        return Range(best.first, best.second)
    }

    fun pickBestFpsPair(supportedRanges: List<Pair<Int, Int>>, targetFps: Int): Pair<Int, Int> {
        if (supportedRanges.isEmpty()) return targetFps to targetFps
        return supportedRanges.firstOrNull { it.first == targetFps && it.second == targetFps }
            ?: supportedRanges
                .filter { it.second == targetFps }
                .maxByOrNull { it.first }
            ?: supportedRanges
                .filter { it.second >= targetFps }
                .minByOrNull { it.second }
            ?: supportedRanges.maxByOrNull { it.second }
            ?: (targetFps to targetFps)
    }

    fun computeOrientationHint(sensorOrientation: Int, deviceDegrees: Int, isFront: Boolean): Int {
        val normalized = ((deviceDegrees % 360) + 360) % 360
        return if (isFront) {
            (sensorOrientation - normalized + 360) % 360
        } else {
            (sensorOrientation + normalized) % 360
        }
    }
}
