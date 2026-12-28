package com.audiocam.audio

import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Monitora dinamicamente i dispositivi audio di ingresso (DJI Mic Mini USB-C RX e microfoni Pixel).
 */
class AudioDeviceMonitor(context: Context) {
    private val audioManager = context.getSystemService(AudioManager::class.java)
    private val mainHandler = Handler(Looper.getMainLooper())

    private val _deviceState = MutableStateFlow(AudioDeviceState())
    val deviceState: StateFlow<AudioDeviceState> = _deviceState.asStateFlow()

    private var rawUsbDevice: AudioDeviceInfo? = null
    private var rawBuiltinDevice: AudioDeviceInfo? = null
    private var registered = false

    private val callback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
            refresh()
        }

        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
            refresh()
        }
    }

    fun start() {
        if (!registered) {
            audioManager.registerAudioDeviceCallback(callback, mainHandler)
            registered = true
        }
        refresh()
    }

    fun stop() {
        if (registered) {
            audioManager.unregisterAudioDeviceCallback(callback)
            registered = false
        }
    }

    fun getUsbAudioDeviceInfo(): AudioDeviceInfo? = rawUsbDevice

    fun getBuiltinAudioDeviceInfo(): AudioDeviceInfo? = rawBuiltinDevice

    fun refresh() {
        val inputs = audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS).toList()

        val usb = inputs.firstOrNull { isUsbMicType(it.type) }
        val builtin = inputs.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC }

        rawUsbDevice = usb
        rawBuiltinDevice = builtin

        _deviceState.value = AudioDeviceState(
            usbMic = usb?.toSourceInfo(isUsb = true),
            builtinMic = builtin?.toSourceInfo(isUsb = false),
            allInputs = inputs.map { it.toSourceInfo(isUsb = isUsbMicType(it.type)) }
        )
    }

    private fun isUsbMicType(type: Int): Boolean {
        return type == AudioDeviceInfo.TYPE_USB_DEVICE ||
            type == AudioDeviceInfo.TYPE_USB_HEADSET ||
            type == AudioDeviceInfo.TYPE_WIRED_HEADSET
    }

    private fun AudioDeviceInfo.toSourceInfo(isUsb: Boolean): AudioSourceInfo {
        val maxCh = channelCounts.maxOrNull() ?: 1
        return AudioSourceInfo(
            id = id,
            productName = productName?.toString().orEmpty().ifBlank { "Input #$id" },
            type = type,
            isUsb = isUsb,
            maxChannelCount = maxCh,
            sampleRates = sampleRates.toList()
        )
    }
}
