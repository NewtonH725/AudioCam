package com.audiocam.audio

import android.content.Context
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbManager

/**
 * Ispeziona i dispositivi USB Audio Class collegati via UsbManager (diagnostica e preparazione Path B).
 */
class UsbUacInspector(context: Context) {
    private val usbManager = context.getSystemService(UsbManager::class.java)

    fun summarizeConnectedUacDevices(): String {
        val devices = usbManager?.deviceList?.values ?: return "UsbManager non disponibile"
        val audioDevices = devices.filter { dev ->
            dev.deviceClass == UsbConstants.USB_CLASS_AUDIO ||
                (0 until dev.interfaceCount).any { idx ->
                    dev.getInterface(idx).interfaceClass == UsbConstants.USB_CLASS_AUDIO
                }
        }
        if (audioDevices.isEmpty()) {
            return "Nessun dispositivo USB Audio Class (UAC) rilevato"
        }
        return audioDevices.joinToString(separator = " | ") { dev ->
            val name = dev.productName ?: "USB Audio"
            val vidPid = String.format("%04X:%04X", dev.vendorId, dev.productId)
            val audioIfaces = (0 until dev.interfaceCount).count {
                dev.getInterface(it).interfaceClass == UsbConstants.USB_CLASS_AUDIO
            }
            "$name ($vidPid, $audioIfaces interfacce UAC)"
        }
    }
}
