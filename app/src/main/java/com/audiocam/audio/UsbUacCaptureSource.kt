package com.audiocam.audio

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.os.Process
import android.util.Log

/**
 * Bridge JNI verso libaudiocam_uac.so per lettura isocrona diretta via usbdevfs.
 */
object UsbUacNative {
    init {
        System.loadLibrary("audiocam_uac")
    }

    external fun nativeRunIsoLoop(
        fd: Int,
        endpointAddress: Int,
        maxPacketSize: Int,
        bytesPerSample: Int,
        callback: IsoSamplesCallback
    ): Int

    external fun nativeStopIsoLoop()
}

fun interface IsoSamplesCallback {
    fun onSamples(samples: FloatArray, count: Int)
}

data class UsbUacEndpointConfig(
    val device: UsbDevice,
    val streamingInterface: UsbInterface,
    val idleInterface: UsbInterface?,
    val endpoint: UsbEndpoint,
    val channels: Int,
    val bytesPerSample: Int
)

/**
 * Cattura audio USB Audio Class (UAC 1.0) direttamente via Android UsbManager + usbdevfs isochronous,
 * bypassando Android AudioFlinger per evitare ROUTING_CONFLICT con il microfono integrato Pixel.
 */
class UsbUacCaptureSource(private val context: Context) {

    companion object {
        private const val TAG = "AudioCamUAC"
        const val ACTION_USB_PERMISSION = "com.audiocam.USB_PERMISSION"
        private const val SAMPLE_RATE = 48000
    }

    private val usbManager = context.getSystemService(UsbManager::class.java)

    private var connection: UsbDeviceConnection? = null
    private var activeConfig: UsbUacEndpointConfig? = null
    private var captureThread: Thread? = null

    @Volatile
    var isCapturing: Boolean = false
        private set

    fun findCaptureDevice(): UsbUacEndpointConfig? {
        val devices = usbManager?.deviceList?.values ?: return null
        for (dev in devices) {
            var idleIface: UsbInterface? = null
            var bestIface: UsbInterface? = null
            var bestEp: UsbEndpoint? = null

            for (i in 0 until dev.interfaceCount) {
                val iface = dev.getInterface(i)
                // USB Audio Class (1), AudioStreaming subclass (2)
                if (iface.interfaceClass == UsbConstants.USB_CLASS_AUDIO && iface.interfaceSubclass == 2) {
                    if (iface.endpointCount == 0 && iface.alternateSetting == 0) {
                        idleIface = iface
                    }
                    for (e in 0 until iface.endpointCount) {
                        val ep = iface.getEndpoint(e)
                        if (ep.direction == UsbConstants.USB_DIR_IN &&
                            ep.type == UsbConstants.USB_ENDPOINT_XFER_ISOC
                        ) {
                            if (bestEp == null || ep.maxPacketSize > bestEp.maxPacketSize) {
                                bestIface = iface
                                bestEp = ep
                            }
                        }
                    }
                }
            }

            if (bestIface != null && bestEp != null) {
                val maxPkt = bestEp.maxPacketSize
                // 48 kHz = 48 frames/ms:
                // 288 B = 48 * 2ch * 3B (24-bit stereo)
                // 192 B = 48 * 2ch * 2B (16-bit stereo)
                // 144 B = 48 * 1ch * 3B (24-bit mono)
                //  96 B = 48 * 1ch * 2B (16-bit mono)
                val (channels, bytesPerSample) = when {
                    maxPkt >= 288 -> 2 to 3
                    maxPkt >= 192 -> 2 to 2
                    maxPkt >= 144 -> 1 to 3
                    else -> 1 to 2
                }
                return UsbUacEndpointConfig(
                    device = dev,
                    streamingInterface = bestIface,
                    idleInterface = idleIface,
                    endpoint = bestEp,
                    channels = channels,
                    bytesPerSample = bytesPerSample
                )
            }
        }
        return null
    }

    fun hasPermission(device: UsbDevice): Boolean {
        return usbManager?.hasPermission(device) == true
    }

    fun requestPermission(device: UsbDevice) {
        val manager = usbManager ?: return
        val intent = Intent(ACTION_USB_PERMISSION).setPackage(context.packageName)
        val pi = PendingIntent.getBroadcast(
            context,
            0,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
        )
        manager.requestPermission(device, pi)
    }

    @Synchronized
    fun start(
        config: UsbUacEndpointConfig,
        onSamples: (samples: FloatArray, count: Int) -> Unit
    ): Boolean {
        stop()
        val manager = usbManager ?: return false
        if (!manager.hasPermission(config.device)) {
            Log.w(TAG, "Permesso USB mancante per ${config.device.productName}")
            return false
        }

        val conn = manager.openDevice(config.device) ?: run {
            Log.e(TAG, "openDevice fallito per ${config.device.productName}")
            return false
        }

        if (!conn.claimInterface(config.streamingInterface, true)) {
            Log.e(TAG, "claimInterface fallito per iface=${config.streamingInterface.id}")
            conn.close()
            return false
        }

        if (!conn.setInterface(config.streamingInterface)) {
            Log.e(TAG, "setInterface alt=${config.streamingInterface.alternateSetting} fallito")
            conn.releaseInterface(config.streamingInterface)
            conn.close()
            return false
        }

        // UAC 1.0 SET_CUR (0x01) su Sampling Frequency Control (0x0100) dell'endpoint IN
        val freqBytes = byteArrayOf(
            (SAMPLE_RATE and 0xFF).toByte(),
            ((SAMPLE_RATE ushr 8) and 0xFF).toByte(),
            ((SAMPLE_RATE ushr 16) and 0xFF).toByte()
        )
        val ctrlRc = conn.controlTransfer(
            0x22, // Host-to-device | Class | Endpoint
            0x01, // SET_CUR
            0x0100,
            config.endpoint.address,
            freqBytes,
            freqBytes.size,
            500
        )
        Log.i(
            TAG,
            "USB UAC aperto: ${config.device.productName} ch=${config.channels} bps=${config.bytesPerSample} " +
                "ep=0x${config.endpoint.address.toString(16)} maxPkt=${config.endpoint.maxPacketSize} setFreqRc=$ctrlRc"
        )

        connection = conn
        activeConfig = config
        isCapturing = true

        val callback = IsoSamplesCallback { samples, count ->
            onSamples(samples, count)
        }

        captureThread = Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
            val rc = UsbUacNative.nativeRunIsoLoop(
                fd = conn.fileDescriptor,
                endpointAddress = config.endpoint.address,
                maxPacketSize = config.endpoint.maxPacketSize,
                bytesPerSample = config.bytesPerSample,
                callback = callback
            )
            Log.i(TAG, "nativeRunIsoLoop terminato rc=$rc")
        }, "AudioCam-UsbUacIso").apply { start() }

        return true
    }

    @Synchronized
    fun stop() {
        isCapturing = false
        UsbUacNative.nativeStopIsoLoop()
        captureThread?.let { t ->
            try {
                t.join(600)
            } catch (_: InterruptedException) {
            }
        }
        captureThread = null

        val conn = connection
        val cfg = activeConfig
        connection = null
        activeConfig = null

        if (conn != null && cfg != null) {
            try {
                cfg.idleInterface?.let { conn.setInterface(it) }
            } catch (_: Throwable) {
            }
            try {
                conn.releaseInterface(cfg.streamingInterface)
            } catch (_: Throwable) {
            }
            try {
                conn.close()
            } catch (_: Throwable) {
            }
        }
    }
}
