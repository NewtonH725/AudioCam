package com.audiocam.camera

import android.net.Uri
import android.util.Range
import android.util.Size

enum class VideoResolution(val label: String, val width: Int, val height: Int) {
    UHD_4K("4K", 3840, 2160),
    FHD_1080P("1080p", 1920, 1080);

    fun toSize(): Size = Size(width, height)
}

enum class FrameRate(val fps: Int, val label: String) {
    FPS_30(30, "30 fps"),
    FPS_60(60, "60 fps")
}

enum class DynamicRangeMode(val label: String) {
    HDR_HLG10("HDR 10-bit"),
    SDR_8BIT("SDR 8-bit")
}

enum class StabilizationMode(val label: String) {
    PREVIEW_EIS_OIS("EIS + OIS"),
    ACTION_GYRO_GPU("Action Gyro"),
    STANDARD_EIS("EIS Standard"),
    OFF("Off")
}

enum class WhiteBalanceMode(val label: String) {
    AUTO("Auto"),
    DAYLIGHT("Sole"),
    CLOUDY("Nuvoloso"),
    INCANDESCENT("Tungsteno"),
    FLUORESCENT("Fluorescente"),
    SHADE("Ombra"),
    CUSTOM_KELVIN("Custom K")
}

data class WhiteBalanceConfig(
    val mode: WhiteBalanceMode = WhiteBalanceMode.AUTO,
    val kelvin: Int = 5500,
    val tint: Int = 0 // -50 (verde) .. +50 (magenta)
)

enum class OrientationLock(val label: String) {
    AUTO("Auto"),
    PORTRAIT("Verticale"),
    LANDSCAPE("Orizzontale")
}

enum class ColorLutPreset(
    val label: String,
    val assetPath: String?,
    val halationStrength: Float = 0f
) {
    NONE("Off", null),
    FUJIFILM_ETERNA("Eterna", "luts/fujifilm_eterna.cube"),
    KODAK_2383("Kodak 2383", "luts/kodak_2383.cube"),
    TEAL_ORANGE("Teal & Orange", "luts/teal_orange.cube"),
    KODAK_PORTRA_400("Portra 400", "luts/kodak_portra_400.cube"),
    FUJI_3513("Fuji 3513", "luts/fuji_3513.cube"),
    CINESTILL_800T("CineStill 800T", "luts/cinestill_800t.cube", halationStrength = 0.18f)
}

data class CameraConfig(
    val useFrontCamera: Boolean = false,
    val resolution: VideoResolution = VideoResolution.UHD_4K,
    val frameRate: FrameRate = FrameRate.FPS_60,
    val dynamicRange: DynamicRangeMode = DynamicRangeMode.SDR_8BIT,
    val stabilization: StabilizationMode = StabilizationMode.PREVIEW_EIS_OIS,
    val orientationLock: OrientationLock = OrientationLock.AUTO,
    val zoomRatio: Float = 1.0f,
    val torchEnabled: Boolean = false,
    val exposureCompensation: Int = 0,
    val showGrid: Boolean = false,
    val showFocalLengthMm: Boolean = false,
    val slowMotionHalfSpeed: Boolean = false,
    val colorLut: ColorLutPreset = ColorLutPreset.NONE,
    val horizonLock: Boolean = true,
    val saveGyroGcsv: Boolean = true,
    val whiteBalance: WhiteBalanceConfig = WhiteBalanceConfig()
)

data class CameraCapabilitiesInfo(
    val cameraId: String = "0",
    val sensorOrientation: Int = 90,
    val supportsHlg10: Boolean = false,
    val supportsPreviewStabilization: Boolean = false,
    val supportsOis: Boolean = false,
    val supports60Fps: Boolean = false,
    val supportsManualColorCorrection: Boolean = false,
    val supportsFlash: Boolean = false,
    val aeCompMin: Int = 0,
    val aeCompMax: Int = 0,
    val aeCompStep: Float = 0f,
    val sensorActiveArrayWidth: Int = 4000,
    val sensorActiveArrayHeight: Int = 3000,
    val minZoom: Float = 1.0f,
    val maxZoom: Float = 1.0f,
    val supportedSizes: List<Size> = emptyList(),
    val supportedFpsRanges: List<Range<Int>> = emptyList()
)

data class RecordingState(
    val isRecording: Boolean = false,
    val isFinalizing: Boolean = false,
    val durationMs: Long = 0L,
    val lastSavedFileName: String? = null,
    val lastSavedUri: Uri? = null,
    val errorMessage: String? = null
)
