package com.audiocam.camera

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import java.io.BufferedWriter
import java.io.File
import java.io.FileWriter
import java.io.OutputStreamWriter
import java.util.Locale

/**
 * Esporta i campioni del giroscopio in formato standard Gyroflow `.gcsv` (v1.3)
 * salvando in `Download/AudioCam/<nome_video>.gcsv` (o fallback nella cartella app).
 */
class GyroflowGcsvWriter(private val context: Context) {

    companion object {
        private const val TAG = "AudioCamGCSV"

        fun formatHeader(deviceName: String = "Pixel 9 Pro XL"): String {
            return buildString {
                appendLine("GYROFLOW IMU LOG")
                appendLine("version,1.3")
                appendLine("id,audiocam_$deviceName")
                appendLine("orientation,XYZ")
                appendLine("tscale,0.000001")
                appendLine("gscale,1.0")
                appendLine("t,gx,gy,gz")
            }
        }

        fun formatSample(relMicros: Long, gx: Float, gy: Float, gz: Float): String {
            return String.format(
                Locale.US,
                "%d,%.6f,%.6f,%.6f",
                relMicros.coerceAtLeast(0L),
                gx,
                gy,
                gz
            )
        }
    }

    private var writer: BufferedWriter? = null
    private var outputUri: Uri? = null
    private var startTimeNs: Long = -1L

    @Volatile
    var isOpen: Boolean = false
        private set

    fun open(videoFileName: String) {
        close()
        val baseName = videoFileName.substringBeforeLast('.')
        val gcsvName = "$baseName.gcsv"
        startTimeNs = -1L

        try {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, gcsvName)
                put(MediaStore.Downloads.MIME_TYPE, "text/csv")
                put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/AudioCam")
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            if (uri != null) {
                val os = context.contentResolver.openOutputStream(uri)
                if (os != null) {
                    outputUri = uri
                    writer = BufferedWriter(OutputStreamWriter(os, Charsets.UTF_8)).apply {
                        write(formatHeader())
                    }
                    isOpen = true
                    Log.i(TAG, "GCSV aperto in Downloads/AudioCam/$gcsvName")
                    return
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "MediaStore.Downloads fallback: ${t.message}")
        }

        // Fallback nella directory privata documenti dell'app
        try {
            val dir = context.getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS) ?: context.filesDir
            val file = File(dir, gcsvName)
            writer = BufferedWriter(FileWriter(file, false)).apply {
                write(formatHeader())
            }
            isOpen = true
            Log.i(TAG, "GCSV aperto in fallback: ${file.absolutePath}")
        } catch (t: Throwable) {
            Log.e(TAG, "Impossibile aprire GCSV: ${t.message}")
        }
    }

    @Synchronized
    fun writeSample(timestampNs: Long, gx: Float, gy: Float, gz: Float) {
        val w = writer ?: return
        if (!isOpen) return
        if (startTimeNs < 0L) {
            startTimeNs = timestampNs
        }
        val relUs = ((timestampNs - startTimeNs) / 1000L).coerceAtLeast(0L)
        try {
            w.write(formatSample(relUs, gx, gy, gz))
            w.newLine()
        } catch (_: Throwable) {
        }
    }

    @Synchronized
    fun close() {
        isOpen = false
        try {
            writer?.flush()
            writer?.close()
        } catch (_: Throwable) {
        }
        writer = null

        outputUri?.let { uri ->
            try {
                val done = ContentValues().apply {
                    put(MediaStore.Downloads.IS_PENDING, 0)
                }
                context.contentResolver.update(uri, done, null, null)
            } catch (_: Throwable) {
            }
        }
        outputUri = null
        startTimeNs = -1L
    }
}
