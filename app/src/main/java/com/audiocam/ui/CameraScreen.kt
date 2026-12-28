package com.audiocam.ui

import android.content.res.Configuration
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Cameraswitch
import androidx.compose.material.icons.rounded.FlashlightOff
import androidx.compose.material.icons.rounded.FlashlightOn
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.ScreenRotation
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.VolumeOff
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.delay
import com.audiocam.audio.AudioRoutingStatus
import com.audiocam.camera.DynamicRangeMode
import com.audiocam.camera.FrameRate
import com.audiocam.camera.OrientationLock
import com.audiocam.camera.StabilizationMode
import com.audiocam.camera.VideoResolution
import com.audiocam.camera.WhiteBalanceMath
import com.audiocam.camera.WhiteBalanceMode
import kotlin.math.abs
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun CameraScreen(viewModel: AudioCamViewModel) {
    val cameraConfig by viewModel.cameraConfig.collectAsState()
    val caps by viewModel.cameraCapabilities.collectAsState()
    val audioDevices by viewModel.audioDevices.collectAsState()
    val audioLevels by viewModel.audioLevels.collectAsState()
    val audioDiag by viewModel.audioDiagnostics.collectAsState()
    val mixerConfig by viewModel.mixerConfig.collectAsState()
    val recording by viewModel.recordingState.collectAsState()
    val deviceOrientation by viewModel.deviceOrientationDegrees.collectAsState()
    val savedBanner by viewModel.savedBanner.collectAsState()

    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current

    var showMixer by remember { mutableStateOf(true) }
    var showWb by remember { mutableStateOf(false) }
    var showSettings by remember { mutableStateOf(false) }
    var showDiag by remember { mutableStateOf(false) }
    var focusPoint by remember { mutableStateOf<Offset?>(null) }
    var previewSize by remember { mutableStateOf(IntSize(1, 1)) }

    LaunchedEffect(focusPoint) {
        if (focusPoint != null) {
            delay(1500)
            focusPoint = null
        }
    }

    val spatialSpring = MaterialTheme.motionScheme.defaultSpatialSpec<androidx.compose.ui.unit.Dp>()
    val effectsSpring = MaterialTheme.motionScheme.defaultEffectsSpec<Color>()
    val floatSpring = MaterialTheme.motionScheme.defaultSpatialSpec<Float>()

    val isLandscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE

    Box(modifier = Modifier.fillMaxSize().background(Color.Black)) {
        // Viewfinder Camera2 16:9 con Tap-to-Focus + Pinch-to-Zoom
        Box(
            modifier = Modifier
                .align(Alignment.Center)
                .aspectRatio(if (isLandscape) 16f / 9f else 9f / 16f)
                .onSizeChanged { previewSize = it }
                .pointerInput(caps.minZoom, caps.maxZoom) {
                    detectTransformGestures { _, _, zoomChange, _ ->
                        if (zoomChange != 1f) {
                            val nextZoom = (cameraConfig.zoomRatio * zoomChange)
                                .coerceIn(caps.minZoom, caps.maxZoom)
                            viewModel.setZoom(nextZoom)
                        }
                    }
                }
                .pointerInput(Unit) {
                    detectTapGestures { offset ->
                        val w = previewSize.width.coerceAtLeast(1).toFloat()
                        val h = previewSize.height.coerceAtLeast(1).toFloat()
                        focusPoint = offset
                        viewModel.tapToFocus(offset.x / w, offset.y / h)
                    }
                }
        ) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    SurfaceView(ctx).apply {
                        holder.setFixedSize(1920, 1080)
                        holder.addCallback(object : SurfaceHolder.Callback {
                            override fun surfaceCreated(holder: SurfaceHolder) = Unit

                            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                                viewModel.onPreviewSurfaceAvailable(holder.surface)
                            }

                            override fun surfaceDestroyed(holder: SurfaceHolder) {
                                viewModel.onPreviewSurfaceDestroyed()
                            }
                        })
                    }
                }
            )

            focusPoint?.let { pt ->
                val halfPx = with(density) { 28.dp.toPx() }
                Box(
                    modifier = Modifier
                        .offset { IntOffset((pt.x - halfPx).roundToInt(), (pt.y - halfPx).roundToInt()) }
                        .size(56.dp)
                        .border(2.dp, MaterialTheme.colorScheme.primary, CircleShape)
                )
            }
        }

        // Barra superiore espressiva
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 14.dp, vertical = 10.dp)
                .align(Alignment.TopCenter),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                val effectiveFps = if (cameraConfig.frameRate == FrameRate.FPS_60 && caps.supports60Fps) 60 else 30
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.86f),
                    shape = RoundedCornerShape(24.dp),
                    modifier = Modifier.clickable(enabled = !recording.isRecording) { showSettings = true }
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "${cameraConfig.resolution.label} · ${effectiveFps}fps",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        val isHdr = cameraConfig.dynamicRange == DynamicRangeMode.HDR_HLG10 && caps.supportsHlg10
                        Surface(
                            color = if (isHdr) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Text(
                                text = if (isHdr) "HLG10" else "SDR8",
                                style = MaterialTheme.typography.labelMedium,
                                color = if (isHdr) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                            )
                        }
                        if (cameraConfig.stabilization != StabilizationMode.OFF) {
                            Surface(
                                color = MaterialTheme.colorScheme.surfaceVariant,
                                shape = RoundedCornerShape(12.dp)
                            ) {
                                Text(
                                    text = "EIS",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                )
                            }
                        }
                        val isLandscapeClip = when (cameraConfig.orientationLock) {
                            OrientationLock.LANDSCAPE -> true
                            OrientationLock.PORTRAIT -> false
                            OrientationLock.AUTO -> deviceOrientation == 90 || deviceOrientation == 270
                        }
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Text(
                                text = if (isLandscapeClip) "16:9" else "9:16",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                        if (recording.isRecording) {
                            Surface(
                                color = MaterialTheme.colorScheme.error,
                                shape = RoundedCornerShape(12.dp)
                            ) {
                                Text(
                                    text = "● ${formatDuration(recording.durationMs)}",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onError,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                                )
                            }
                        }
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (caps.supportsFlash && !cameraConfig.useFrontCamera) {
                        FilledTonalIconButton(
                            onClick = {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                viewModel.toggleTorch()
                            },
                            colors = IconButtonDefaults.filledTonalIconButtonColors(
                                containerColor = if (cameraConfig.torchEnabled) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.86f)
                                },
                                contentColor = if (cameraConfig.torchEnabled) {
                                    MaterialTheme.colorScheme.onPrimary
                                } else {
                                    MaterialTheme.colorScheme.onSurface
                                }
                            )
                        ) {
                            Icon(
                                imageVector = if (cameraConfig.torchEnabled) Icons.Rounded.FlashlightOn else Icons.Rounded.FlashlightOff,
                                contentDescription = "Torcia"
                            )
                        }
                    }
                    FilledTonalIconButton(
                        onClick = { showDiag = true },
                        colors = IconButtonDefaults.filledTonalIconButtonColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.86f)
                        )
                    ) {
                        Icon(Icons.Rounded.Info, contentDescription = "Diagnostica")
                    }
                    FilledTonalIconButton(
                        onClick = { if (!recording.isRecording) showSettings = true },
                        enabled = !recording.isRecording,
                        colors = IconButtonDefaults.filledTonalIconButtonColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.86f)
                        )
                    ) {
                        Icon(Icons.Rounded.Settings, contentDescription = "Impostazioni")
                    }
                }
            }

            AnimatedVisibility(visible = savedBanner != null, enter = fadeIn(), exit = fadeOut()) {
                savedBanner?.let { msg ->
                    Surface(
                        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.94f),
                        shape = RoundedCornerShape(16.dp)
                    ) {
                        Text(
                            text = msg,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                        )
                    }
                }
            }

            // Pillola stato sorgenti audio con colori tonali Material 3
            val routingBg by animateColorAsState(
                targetValue = when (audioDiag.routingStatus) {
                    AudioRoutingStatus.DUAL_ACTIVE -> MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.90f)
                    AudioRoutingStatus.ROUTING_CONFLICT -> MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.92f)
                    AudioRoutingStatus.USB_ONLY, AudioRoutingStatus.AMBIENT_ONLY -> MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.88f)
                    AudioRoutingStatus.IDLE -> MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.82f)
                },
                animationSpec = effectsSpring,
                label = "routingBg"
            )
            val routingFg = when (audioDiag.routingStatus) {
                AudioRoutingStatus.DUAL_ACTIVE -> MaterialTheme.colorScheme.onTertiaryContainer
                AudioRoutingStatus.ROUTING_CONFLICT -> MaterialTheme.colorScheme.onErrorContainer
                AudioRoutingStatus.USB_ONLY, AudioRoutingStatus.AMBIENT_ONLY -> MaterialTheme.colorScheme.onSecondaryContainer
                AudioRoutingStatus.IDLE -> MaterialTheme.colorScheme.onSurface
            }
            val djiLabel = audioDevices.usbMic?.productName ?: "DJI Mic Mini: Scollegato"

            Surface(
                color = routingBg,
                shape = RoundedCornerShape(20.dp)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Rounded.Mic, contentDescription = null, tint = routingFg, modifier = Modifier.size(15.dp))
                    Text(
                        text = "${audioDiag.routingStatus.name} · $djiLabel",
                        style = MaterialTheme.typography.labelMedium,
                        color = routingFg
                    )
                }
            }
        }

        // Pannelli + Dock inferiore Material 3 Expressive
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            AnimatedVisibility(
                visible = showWb,
                enter = fadeIn() + slideInVertically { it / 3 },
                exit = fadeOut() + slideOutVertically { it / 3 }
            ) {
                ExpressiveWhiteBalanceCard(
                    mode = cameraConfig.whiteBalance.mode,
                    kelvin = cameraConfig.whiteBalance.kelvin,
                    tint = cameraConfig.whiteBalance.tint,
                    onModeSelected = viewModel::setWhiteBalanceMode,
                    onKelvinChange = viewModel::setWhiteBalanceKelvin,
                    onTintChange = viewModel::setWhiteBalanceTint
                )
            }

            AnimatedVisibility(
                visible = showMixer,
                enter = fadeIn() + slideInVertically { it / 3 },
                exit = fadeOut() + slideOutVertically { it / 3 }
            ) {
                ExpressiveAudioMixerCard(
                    djiConnected = audioDevices.usbMic != null,
                    djiGainDb = mixerConfig.djiGainDb,
                    ambientGainDb = mixerConfig.ambientGainDb,
                    djiMuted = mixerConfig.djiMuted,
                    ambientMuted = mixerConfig.ambientMuted,
                    antiEchoDucking = mixerConfig.antiEchoDucking,
                    djiDelayMs = mixerConfig.djiDelayMs,
                    djiMeterDb = maxOf(audioLevels.djiRmsDb, audioLevels.djiPeakDb - 3f),
                    ambientMeterDb = maxOf(audioLevels.ambientRmsDb, audioLevels.ambientPeakDb - 3f),
                    masterMeterDb = maxOf(audioLevels.masterRmsDb, audioLevels.masterPeakDb - 3f),
                    onDjiGain = { g -> viewModel.updateMixer { it.copy(djiGainDb = g) } },
                    onAmbientGain = { g -> viewModel.updateMixer { it.copy(ambientGainDb = g) } },
                    onToggleDjiMute = { viewModel.updateMixer { it.copy(djiMuted = !it.djiMuted) } },
                    onToggleAmbientMute = { viewModel.updateMixer { it.copy(ambientMuted = !it.ambientMuted) } },
                    onToggleAntiEcho = { viewModel.updateMixer { it.copy(antiEchoDucking = !it.antiEchoDucking) } },
                    onDjiDelayChange = { ms -> viewModel.updateMixer { it.copy(djiDelayMs = ms) } }
                )
            }

            // Selettore Zoom connesso con animazione spring
            val zoomStops = listOf(0.5f, 1.0f, 2.0f, 5.0f).filter { it in caps.minZoom..caps.maxZoom }
            if (zoomStops.isNotEmpty()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.Center
                ) {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.85f),
                        shape = RoundedCornerShape(24.dp)
                    ) {
                        Row(
                            modifier = Modifier.padding(4.dp),
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            zoomStops.forEach { stop ->
                                val selected = abs(cameraConfig.zoomRatio - stop) < 0.15f
                                val corner by animateDpAsState(
                                    targetValue = if (selected) 18.dp else 12.dp,
                                    animationSpec = spatialSpring,
                                    label = "zoomCorner"
                                )
                                val chipBg by animateColorAsState(
                                    targetValue = if (selected) MaterialTheme.colorScheme.primary else Color.Transparent,
                                    animationSpec = effectsSpring,
                                    label = "zoomBg"
                                )
                                Surface(
                                    color = chipBg,
                                    shape = RoundedCornerShape(corner),
                                    modifier = Modifier.clickable { viewModel.setZoom(stop) }
                                ) {
                                    Text(
                                        text = if (stop < 1f) "${stop}x" else "${stop.toInt()}x",
                                        style = MaterialTheme.typography.labelLarge,
                                        color = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Floating Dock inferiore con Shutter morphing elastico
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.88f),
                shape = RoundedCornerShape(32.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    FilledTonalIconButton(
                        onClick = { showMixer = !showMixer },
                        modifier = Modifier.size(50.dp),
                        colors = IconButtonDefaults.filledTonalIconButtonColors(
                            containerColor = if (showMixer) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHighest,
                            contentColor = if (showMixer) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface
                        )
                    ) {
                        Icon(Icons.Rounded.GraphicEq, contentDescription = "Mixer Audio")
                    }

                    FilledTonalIconButton(
                        onClick = { showWb = !showWb },
                        modifier = Modifier.size(50.dp),
                        colors = IconButtonDefaults.filledTonalIconButtonColors(
                            containerColor = if (showWb) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHighest,
                            contentColor = if (showWb) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface
                        )
                    ) {
                        Icon(Icons.Rounded.Tune, contentDescription = "Bilanciamento Bianco")
                    }

                    // Shutter Button Expressive (Cerchio -> Squircle durante REC)
                    val innerSize by animateDpAsState(
                        targetValue = if (recording.isRecording) 30.dp else 58.dp,
                        animationSpec = spatialSpring,
                        label = "shutterSize"
                    )
                    val innerCorner by animateDpAsState(
                        targetValue = if (recording.isRecording) 9.dp else 29.dp,
                        animationSpec = spatialSpring,
                        label = "shutterCorner"
                    )
                    val scaleHint by animateFloatAsState(
                        targetValue = if (recording.isRecording) 1.05f else 1.0f,
                        animationSpec = floatSpring,
                        label = "shutterScale"
                    )
                    Box(
                        modifier = Modifier
                            .size((72 * scaleHint).dp)
                            .clip(CircleShape)
                            .border(3.5.dp, Color.White, CircleShape)
                            .clickable {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                viewModel.toggleRecording()
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Box(
                            modifier = Modifier
                                .size(innerSize)
                                .clip(RoundedCornerShape(innerCorner))
                                .background(MaterialTheme.colorScheme.error)
                        )
                    }

                    // Tasto diretto orientamento Portrait / Landscape / Auto sulla console
                    Surface(
                        color = if (cameraConfig.orientationLock == OrientationLock.AUTO) {
                            MaterialTheme.colorScheme.surfaceContainerHighest
                        } else {
                            MaterialTheme.colorScheme.secondaryContainer
                        },
                        shape = CircleShape,
                        modifier = Modifier
                            .height(50.dp)
                            .clip(CircleShape)
                            .clickable(enabled = !recording.isRecording && !recording.isFinalizing) {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                viewModel.cycleOrientationLock()
                            }
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                Icons.Rounded.ScreenRotation,
                                contentDescription = "Orientamento Video",
                                modifier = Modifier.size(18.dp),
                                tint = if (recording.isRecording) Color.Gray else MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = when (cameraConfig.orientationLock) {
                                    OrientationLock.AUTO -> "Auto"
                                    OrientationLock.PORTRAIT -> "9:16"
                                    OrientationLock.LANDSCAPE -> "16:9"
                                },
                                style = MaterialTheme.typography.labelMedium,
                                color = if (recording.isRecording) Color.Gray else MaterialTheme.colorScheme.onSurface
                            )
                        }
                    }

                    FilledTonalIconButton(
                        onClick = { if (!recording.isRecording) viewModel.toggleCameraFacing() },
                        enabled = !recording.isRecording,
                        modifier = Modifier.size(50.dp),
                        colors = IconButtonDefaults.filledTonalIconButtonColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHighest
                        )
                    ) {
                        Icon(Icons.Rounded.Cameraswitch, contentDescription = "Cambia Camera")
                    }
                }
            }
        }
    }

    if (showSettings) {
        ModalBottomSheet(
            onDismissRequest = { showSettings = false },
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
        ) {
            SettingsSheetContent(
                resolution = cameraConfig.resolution,
                frameRate = cameraConfig.frameRate,
                dynamicRange = cameraConfig.dynamicRange,
                stabilization = cameraConfig.stabilization,
                orientationLock = cameraConfig.orientationLock,
                supportsHlg10 = caps.supportsHlg10,
                supports60Fps = caps.supports60Fps,
                onResolution = viewModel::setResolution,
                onFrameRate = viewModel::setFrameRate,
                onDynamicRange = viewModel::setDynamicRange,
                onStabilization = viewModel::setStabilization,
                onOrientationLock = viewModel::setOrientationLock,
                onDone = { showSettings = false }
            )
        }
    }

    if (showDiag) {
        ModalBottomSheet(
            onDismissRequest = { showDiag = false },
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 8.dp)
                    .navigationBarsPadding(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("Diagnostica Hardware Pixel & Audio", style = MaterialTheme.typography.titleLarge)
                Text("Routing Audio: ${audioDiag.routingStatus}", style = MaterialTheme.typography.bodyMedium)
                Text("DJI Routed: ${audioDiag.djiRoutedDeviceName ?: "N/A"} (id=${audioDiag.djiRoutedDeviceId})", fontSize = 13.sp)
                Text("Pixel Mic Routed: ${audioDiag.ambientRoutedDeviceName ?: "N/A"} (id=${audioDiag.ambientRoutedDeviceId})", fontSize = 13.sp)
                Text("Ring Drift DJI (U/O): ${audioDiag.djiUnderruns} / ${audioDiag.djiOverruns}", fontSize = 13.sp)
                Text("Ring Drift Ambient (U/O): ${audioDiag.ambientUnderruns} / ${audioDiag.ambientOverruns}", fontSize = 13.sp)
                Text("USB UAC: ${audioDiag.usbUacSummary}", fontSize = 13.sp)
                Text("Camera2: HLG10=${caps.supportsHlg10}, PreviewEIS=${caps.supportsPreviewStabilization}, OIS=${caps.supportsOis}", fontSize = 13.sp)
                recording.lastSavedFileName?.let {
                    Text("Ultimo clip: Movies/AudioCam/$it", fontSize = 13.sp, color = MaterialTheme.colorScheme.secondary)
                }
                Spacer(modifier = Modifier.height(8.dp))
            }
        }
    }

    recording.errorMessage?.let { err ->
        AlertDialog(
            onDismissRequest = viewModel::clearError,
            title = { Text("Avviso") },
            text = { Text(err) },
            confirmButton = {
                TextButton(onClick = viewModel::clearError) { Text("OK") }
            }
        )
    }
}

@Composable
private fun ExpressiveAudioMixerCard(
    djiConnected: Boolean,
    djiGainDb: Float,
    ambientGainDb: Float,
    djiMuted: Boolean,
    ambientMuted: Boolean,
    antiEchoDucking: Boolean,
    djiDelayMs: Int,
    djiMeterDb: Float,
    ambientMeterDb: Float,
    masterMeterDb: Float,
    onDjiGain: (Float) -> Unit,
    onAmbientGain: (Float) -> Unit,
    onToggleDjiMute: () -> Unit,
    onToggleAmbientMute: () -> Unit,
    onToggleAntiEcho: () -> Unit,
    onDjiDelayChange: (Int) -> Unit
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.88f),
        shape = RoundedCornerShape(28.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            ChannelControlRow(
                label = if (djiConnected) "DJI Mic Mini" else "DJI (Offline)",
                gainDb = djiGainDb,
                rmsDb = djiMeterDb,
                muted = djiMuted,
                onGainChange = onDjiGain,
                onToggleMute = onToggleDjiMute
            )
            ChannelControlRow(
                label = "Pixel Ambient",
                gainDb = ambientGainDb,
                rmsDb = ambientMeterDb,
                muted = ambientMuted,
                onGainChange = onAmbientGain,
                onToggleMute = onToggleAmbientMute
            )
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Master Mix", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.width(82.dp))
                SegmentedVuMeter(db = masterMeterDb, modifier = Modifier.weight(1f))
                Text("${masterMeterDb.roundToInt()} dB", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilterChip(
                    selected = antiEchoDucking,
                    onClick = onToggleAntiEcho,
                    label = { Text("Anti-Eco", style = MaterialTheme.typography.labelMedium) }
                )
                Text("Sync ${djiDelayMs}ms", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Slider(
                    value = djiDelayMs.toFloat(),
                    onValueChange = { onDjiDelayChange(it.roundToInt()) },
                    valueRange = 0f..300f,
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

@Composable
private fun ChannelControlRow(
    label: String,
    gainDb: Float,
    rmsDb: Float,
    muted: Boolean,
    onGainChange: (Float) -> Unit,
    onToggleMute: () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.width(96.dp))
            Slider(
                value = gainDb,
                onValueChange = onGainChange,
                valueRange = -24f..12f,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = "${gainDb.roundToInt()} dB",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.width(46.dp)
            )
            FilledTonalIconButton(
                onClick = onToggleMute,
                modifier = Modifier.size(34.dp),
                colors = IconButtonDefaults.filledTonalIconButtonColors(
                    containerColor = if (muted) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.surfaceContainerHighest
                )
            ) {
                Icon(
                    imageVector = if (muted) Icons.Rounded.VolumeOff else Icons.Rounded.VolumeUp,
                    contentDescription = "Mute $label",
                    tint = if (muted) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
        SegmentedVuMeter(db = rmsDb, modifier = Modifier.fillMaxWidth())
    }
}

@Composable
private fun SegmentedVuMeter(db: Float, modifier: Modifier = Modifier) {
    val norm = ((db + 60f) / 60f).coerceIn(0f, 1f)
    val totalSegments = 18
    val litSegments = (norm * totalSegments).roundToInt()
    Row(
        modifier = modifier.height(6.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        for (i in 0 until totalSegments) {
            val lit = i < litSegments
            val segColor = when {
                !lit -> MaterialTheme.colorScheme.surfaceContainerHighest
                i >= 15 -> Color(0xFFFF5449)
                i >= 12 -> Color(0xFFFFB74D)
                else -> Color(0xFF66BB6A)
            }
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(6.dp)
                    .clip(RoundedCornerShape(3.dp))
                    .background(segColor)
            )
        }
    }
}

@Composable
private fun ExpressiveWhiteBalanceCard(
    mode: WhiteBalanceMode,
    kelvin: Int,
    tint: Int,
    onModeSelected: (WhiteBalanceMode) -> Unit,
    onKelvinChange: (Int) -> Unit,
    onTintChange: (Int) -> Unit
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.88f),
        shape = RoundedCornerShape(28.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items(WhiteBalanceMode.entries) { wbMode ->
                    FilterChip(
                        selected = mode == wbMode,
                        onClick = { onModeSelected(wbMode) },
                        label = { Text(wbMode.label, style = MaterialTheme.typography.labelMedium) }
                    )
                }
            }
            if (mode == WhiteBalanceMode.CUSTOM_KELVIN) {
                // Indicatore graduato Caldo -> Freddo
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(4.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(
                            Brush.horizontalGradient(
                                listOf(Color(0xFFFF8F00), Color(0xFFFFF8E1), Color(0xFF4FC3F7))
                            )
                        )
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("${kelvin}K", style = MaterialTheme.typography.labelLarge, modifier = Modifier.width(62.dp))
                    Slider(
                        value = kelvin.toFloat(),
                        onValueChange = { onKelvinChange(it.roundToInt()) },
                        valueRange = WhiteBalanceMath.MIN_KELVIN.toFloat()..WhiteBalanceMath.MAX_KELVIN.toFloat(),
                        modifier = Modifier.weight(1f)
                    )
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(4.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(
                            Brush.horizontalGradient(
                                listOf(Color(0xFF66BB6A), Color(0xFFE0E0E0), Color(0xFFEC407A))
                            )
                        )
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Tint $tint", style = MaterialTheme.typography.labelLarge, modifier = Modifier.width(62.dp))
                    Slider(
                        value = tint.toFloat(),
                        onValueChange = { onTintChange(it.roundToInt()) },
                        valueRange = WhiteBalanceMath.MIN_TINT.toFloat()..WhiteBalanceMath.MAX_TINT.toFloat(),
                        colors = SliderDefaults.colors(thumbColor = MaterialTheme.colorScheme.secondary),
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
    }
}

@Composable
private fun SettingsSheetContent(
    resolution: VideoResolution,
    frameRate: FrameRate,
    dynamicRange: DynamicRangeMode,
    stabilization: StabilizationMode,
    orientationLock: OrientationLock,
    supportsHlg10: Boolean,
    supports60Fps: Boolean,
    onResolution: (VideoResolution) -> Unit,
    onFrameRate: (FrameRate) -> Unit,
    onDynamicRange: (DynamicRangeMode) -> Unit,
    onStabilization: (StabilizationMode) -> Unit,
    onOrientationLock: (OrientationLock) -> Unit,
    onDone: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 8.dp)
            .navigationBarsPadding(),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("Impostazioni Video Pixel", style = MaterialTheme.typography.titleLarge)

        Text("Risoluzione", style = MaterialTheme.typography.titleMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            VideoResolution.entries.forEach { res ->
                FilterChip(
                    selected = resolution == res,
                    onClick = { onResolution(res) },
                    label = { Text(res.label) }
                )
            }
        }

        Text("Frame Rate", style = MaterialTheme.typography.titleMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FrameRate.entries.forEach { fps ->
                FilterChip(
                    selected = frameRate == fps,
                    enabled = fps == FrameRate.FPS_30 || supports60Fps,
                    onClick = { onFrameRate(fps) },
                    label = { Text(fps.label) }
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column {
                Text("HDR 10-bit (HLG)", style = MaterialTheme.typography.titleMedium)
                Text(
                    text = if (supportsHlg10) "HEVC Main10 BT.2020 (30 fps su Pixel)" else "Non supportato da questo sensore",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Switch(
                checked = dynamicRange == DynamicRangeMode.HDR_HLG10 && supportsHlg10,
                enabled = supportsHlg10,
                onCheckedChange = { checked ->
                    onDynamicRange(if (checked) DynamicRangeMode.HDR_HLG10 else DynamicRangeMode.SDR_8BIT)
                }
            )
        }

        Text("Stabilizzazione", style = MaterialTheme.typography.titleMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StabilizationMode.entries.forEach { stab ->
                FilterChip(
                    selected = stabilization == stab,
                    onClick = { onStabilization(stab) },
                    label = { Text(stab.label, fontSize = 12.sp) }
                )
            }
        }

        Text("Orientamento Video", style = MaterialTheme.typography.titleMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OrientationLock.entries.forEach { lock ->
                FilterChip(
                    selected = orientationLock == lock,
                    onClick = { onOrientationLock(lock) },
                    label = { Text(lock.label, fontSize = 12.sp) }
                )
            }
        }

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(onClick = onDone) { Text("Fine") }
        }
    }
}

private fun formatDuration(durationMs: Long): String {
    val totalSec = durationMs / 1000
    val min = totalSec / 60
    val sec = totalSec % 60
    return String.format("%02d:%02d", min, sec)
}
