package com.audiocam

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.usb.UsbManager
import android.os.Bundle
import android.view.KeyEvent
import android.view.OrientationEventListener
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.audiocam.audio.UsbUacCaptureSource
import com.audiocam.ui.AudioCamViewModel
import com.audiocam.ui.CameraScreen
import com.audiocam.ui.theme.AudioCamTheme

class MainActivity : ComponentActivity() {

    private val viewModel: AudioCamViewModel by viewModels()
    private var hasPermissions by mutableStateOf(false)
    private var usbReceiverRegistered = false
    private var orientationListener: OrientationEventListener? = null
    private var lastSnappedOrientation = 0

    private val usbReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                UsbUacCaptureSource.ACTION_USB_PERMISSION -> {
                    val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
                    if (granted) {
                        viewModel.onUsbPermissionGranted()
                    }
                }
                UsbManager.ACTION_USB_DEVICE_ATTACHED,
                UsbManager.ACTION_USB_DEVICE_DETACHED -> {
                    viewModel.onUsbDeviceChanged()
                }
            }
        }
    }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        val granted = grants[Manifest.permission.CAMERA] == true &&
            grants[Manifest.permission.RECORD_AUDIO] == true
        hasPermissions = granted
        if (granted) {
            viewModel.onPermissionsGranted()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        enableEdgeToEdge()
        orientationListener = object : OrientationEventListener(this) {
            override fun onOrientationChanged(orientation: Int) {
                if (orientation == ORIENTATION_UNKNOWN) return
                val snapped = when {
                    orientation >= 330 || orientation < 30 -> 0
                    orientation in 60..120 -> 90
                    orientation in 150..210 -> 180
                    orientation in 240..300 -> 270
                    else -> return
                }
                if (snapped != lastSnappedOrientation) {
                    lastSnappedOrientation = snapped
                    viewModel.onDeviceOrientationChanged(snapped)
                }
            }
        }
        hasPermissions = checkRequiredPermissions()
        if (!hasPermissions) {
            requestRequiredPermissions()
        }

        setContent {
            AudioCamTheme {
                Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    if (hasPermissions) {
                        CameraScreen(viewModel = viewModel)
                    } else {
                        Column(
                            modifier = Modifier.fillMaxSize().padding(24.dp),
                            verticalArrangement = Arrangement.Center,
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Text(
                                text = "AudioCam richiede i permessi Fotocamera e Microfono per registrare video HDR e mixare DJI Mic Mini + audio ambientale.",
                                color = MaterialTheme.colorScheme.onBackground,
                                modifier = Modifier.padding(bottom = 16.dp)
                            )
                            Button(onClick = { requestRequiredPermissions() }) {
                                Text("Concedi permessi")
                            }
                        }
                    }
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        registerUsbReceiver()
        orientationListener?.enable()
        if (checkRequiredPermissions()) {
            hasPermissions = true
            viewModel.onAppForeground()
        }
    }

    override fun onStop() {
        super.onStop()
        orientationListener?.disable()
        unregisterUsbReceiver()
        viewModel.onAppBackground()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (hasPermissions && (keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN)) {
            if (event?.repeatCount == 0) {
                viewModel.toggleRecording()
            }
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    private fun registerUsbReceiver() {
        if (usbReceiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(UsbUacCaptureSource.ACTION_USB_PERMISSION)
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
        }
        ContextCompat.registerReceiver(this, usbReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        usbReceiverRegistered = true
    }

    private fun unregisterUsbReceiver() {
        if (!usbReceiverRegistered) return
        try {
            unregisterReceiver(usbReceiver)
        } catch (_: Throwable) {
        }
        usbReceiverRegistered = false
    }

    private fun checkRequiredPermissions(): Boolean {
        val cam = ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        val mic = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        return cam && mic
    }

    private fun requestRequiredPermissions() {
        permissionLauncher.launch(
            arrayOf(
                Manifest.permission.CAMERA,
                Manifest.permission.RECORD_AUDIO
            )
        )
    }
}
