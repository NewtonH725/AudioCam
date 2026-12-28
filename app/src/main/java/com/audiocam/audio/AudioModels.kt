package com.audiocam.audio

/**
 * Descrive un dispositivo audio di ingresso rilevato dal sistema.
 */
data class AudioSourceInfo(
    val id: Int,
    val productName: String,
    val type: Int,
    val isUsb: Boolean,
    val maxChannelCount: Int,
    val sampleRates: List<Int>
)

/**
 * Stato corrente dei dispositivi di ingresso audio rilevati.
 */
data class AudioDeviceState(
    val usbMic: AudioSourceInfo? = null,
    val builtinMic: AudioSourceInfo? = null,
    val allInputs: List<AudioSourceInfo> = emptyList()
)

/**
 * Stato effettivo del routing verificato su AudioRecord.routedDevice.
 */
enum class AudioRoutingStatus {
    IDLE,
    DUAL_ACTIVE,
    USB_ONLY,
    AMBIENT_ONLY,
    ROUTING_CONFLICT
}

/**
 * Configurazione in tempo reale del mixer audio.
 */
data class AudioMixerConfig(
    val djiGainDb: Float = 0f,
    val ambientGainDb: Float = 0f,
    val djiMuted: Boolean = false,
    val ambientMuted: Boolean = false,
    val limiterEnabled: Boolean = true,
    val antiEchoDucking: Boolean = false,
    val djiDelayMs: Int = 40
)

/**
 * Livelli RMS e di picco (dBFS) per i VU meter live.
 */
data class AudioLevels(
    val djiRmsDb: Float = -60f,
    val djiPeakDb: Float = -60f,
    val ambientRmsDb: Float = -60f,
    val ambientPeakDb: Float = -60f,
    val masterRmsDb: Float = -60f,
    val masterPeakDb: Float = -60f
)

/**
 * Telemetria diagnostica del sottosistema di cattura audio dual-stream.
 */
data class AudioEngineDiagnostics(
    val routingStatus: AudioRoutingStatus = AudioRoutingStatus.IDLE,
    val djiRoutedDeviceName: String? = null,
    val djiRoutedDeviceId: Int? = null,
    val ambientRoutedDeviceName: String? = null,
    val ambientRoutedDeviceId: Int? = null,
    val djiUnderruns: Long = 0L,
    val djiOverruns: Long = 0L,
    val ambientUnderruns: Long = 0L,
    val ambientOverruns: Long = 0L,
    val usbUacSummary: String = ""
)
