package com.audiocam.ui

import android.content.Intent
import android.content.res.Configuration
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.compose.foundation.Image
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.material.icons.rounded.GridOff
import androidx.compose.material.icons.rounded.GridOn
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.ScreenRotation
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.SlowMotionVideo
import androidx.compose.material.icons.rounded.VolumeOff
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.audiocam.audio.AudioRoutingStatus
import com.audiocam.camera.ColorLutPreset
import com.audiocam.camera.DynamicRangeMode
import com.audiocam.camera.FrameRate
import com.audiocam.camera.OrientationLock
import com.audiocam.camera.StabilizationMode
import com.audiocam.camera.VideoResolution
import com.audiocam.camera.WhiteBalanceMath
import com.audiocam.camera.WhiteBalanceMode
import kotlinx.coroutines.delay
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
    val lastClipThumbnail by viewModel.lastClipThumbnail.collectAsState()

    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current

    var showMixer by remember { mutableStateOf(true) }
    var showWb by remember { mutableStateOf(false) }
    var showLut by remember { mutableStateOf(false) }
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
        // Viewfinder Camera2 16:9 con Griglia dei Terzi + Tap-to-Focus + Pinch-to-Zoom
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
            val usesGlPipeline = cameraConfig.dynamicRange != DynamicRangeMode.HDR_HLG10
            val targetBufW = if (usesGlPipeline) 1080 else 1920
            val targetBufH = if (usesGlPipeline) 1920 else 1080

            // Ricrea pulitamente il SurfaceView solo al cambio tra pipeline GL (SDR) e Camera2 diretto (HDR10)
            // evitando conflitti NATIVE_WINDOW_API_CAMERA vs NATIVE_WINDOW_API_EGL.
            androidx.compose.runtime.key(usesGlPipeline) {
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { ctx ->
                        SurfaceView(ctx).apply {
                            holder.setFixedSize(targetBufW, targetBufH)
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
            }

            // Overlay Griglia dei Terzi
            if (cameraConfig.showGrid) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val strokePx = 1.dp.toPx()
                    val gridColor = Color.White.copy(alpha = 0.38f)
                    val x1 = size.width / 3f
                    val x2 = size.width * 2f / 3f
                    val y1 = size.height / 3f
                    val y2 = size.height * 2f / 3f
                    drawLine(gridColor, Offset(x1, 0f), Offset(x1, size.height), strokeWidth = strokePx)
                    drawLine(gridColor, Offset(x2, 0f), Offset(x2, size.height), strokeWidth = strokePx)
                    drawLine(gridColor, Offset(0f, y1), Offset(size.width, y1), strokeWidth = strokePx)
                    drawLine(gridColor, Offset(0f, y2), Offset(size.width, y2), strokeWidth = strokePx)
                }
            }

            focusPoint?.let { pt ->
                val halfPx = with(density) { 21.dp.toPx() }
                Box(
                    modifier = Modifier
                        .offset { IntOffset((pt.x - halfPx).roundToInt(), (pt.y - halfPx).roundToInt()) }
                        .size(42.dp)
                        .border(1.5.dp, MaterialTheme.colorScheme.primary, CircleShape)
                )
            }
        }

        // Barra superiore compatta: Info video (SX), tasto LUT (CENTRO), controlli rapidi (DX)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 8.dp, vertical = 4.dp)
                .align(Alignment.TopCenter),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Box(
                modifier = Modifier.fillMaxWidth()
            ) {
                val effectiveFps = if (cameraConfig.frameRate == FrameRate.FPS_60 && caps.supports60Fps) 60 else 30
                val isHdr = cameraConfig.dynamicRange == DynamicRangeMode.HDR_HLG10 && caps.supportsHlg10 && cameraConfig.colorLut == ColorLutPreset.NONE
                val isLandscapeClip = when (cameraConfig.orientationLock) {
                    OrientationLock.LANDSCAPE -> true
                    OrientationLock.PORTRAIT -> false
                    OrientationLock.AUTO -> deviceOrientation == 90 || deviceOrientation == 270
                }
                val stabLabel = when (cameraConfig.stabilization) {
                    StabilizationMode.ACTION_GYRO_GPU -> if (cameraConfig.horizonLock) "GYRO·HL" else "GYRO"
                    StabilizationMode.OFF -> null
                    else -> "EIS"
                }

                // Info video pulite sullo sfondo nero (stile Android Camera, senza pillole)
                Row(
                    modifier = Modifier
                        .align(Alignment.CenterStart)
                        .clickable(enabled = !recording.isRecording) { showSettings = true }
                        .padding(horizontal = 4.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = if (cameraConfig.slowMotionHalfSpeed) {
                            "${cameraConfig.resolution.label} 0.5x"
                        } else {
                            "${cameraConfig.resolution.label} ${effectiveFps}fps"
                        },
                        fontSize = 11.5.sp,
                        fontWeight = if (cameraConfig.slowMotionHalfSpeed) FontWeight.Bold else FontWeight.SemiBold,
                        color = if (cameraConfig.slowMotionHalfSpeed) Color(0xFFFFD54F) else Color.White
                    )
                    Text(
                        text = if (isHdr) "HLG10" else "SDR8",
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Medium,
                        color = if (isHdr) MaterialTheme.colorScheme.primary else Color.White.copy(alpha = 0.72f)
                    )
                    if (stabLabel != null) {
                        Text(
                            text = stabLabel,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Medium,
                            color = if (cameraConfig.stabilization == StabilizationMode.ACTION_GYRO_GPU) {
                                MaterialTheme.colorScheme.secondary
                            } else {
                                Color.White.copy(alpha = 0.72f)
                            }
                        )
                    }
                    Text(
                        text = if (isLandscapeClip) "16:9" else "9:16",
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Medium,
                        color = Color.White.copy(alpha = 0.72f)
                    )
                    if (recording.isRecording) {
                        Text(
                            text = "● ${formatDuration(recording.durationMs)}",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                }

                // Tasto LUT centrato nella barra superiore nello spazio nero
                val lutActive = cameraConfig.colorLut != ColorLutPreset.NONE
                val lutPillBg by animateColorAsState(
                    targetValue = when {
                        lutActive -> Color(0xFF80CBC4).copy(alpha = 0.26f)
                        showLut -> Color.White.copy(alpha = 0.16f)
                        else -> Color.Transparent
                    },
                    animationSpec = effectsSpring,
                    label = "lutTopBg"
                )
                Box(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .clip(RoundedCornerShape(14.dp))
                        .background(lutPillBg)
                        .clickable(enabled = !recording.isRecording && !recording.isFinalizing) {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            showLut = !showLut
                        }
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = if (lutActive) "LUT · ${cameraConfig.colorLut.label}" else "LUT",
                        fontSize = if (lutActive) 11.5.sp else 12.sp,
                        maxLines = 1,
                        fontWeight = if (lutActive || showLut) FontWeight.ExtraBold else FontWeight.SemiBold,
                        color = when {
                            recording.isRecording && !lutActive -> Color.White.copy(alpha = 0.35f)
                            lutActive -> Color(0xFF80CBC4)
                            else -> Color.White
                        }
                    )
                }

                // Icone in alto a destra senza sfondo circolare (stile Android Camera)
                Row(
                    modifier = Modifier.align(Alignment.CenterEnd),
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (caps.supportsFlash && !cameraConfig.useFrontCamera) {
                        IconButton(
                            onClick = {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                viewModel.toggleTorch()
                            },
                            modifier = Modifier.size(36.dp)
                        ) {
                            Icon(
                                imageVector = if (cameraConfig.torchEnabled) Icons.Rounded.FlashlightOn else Icons.Rounded.FlashlightOff,
                                contentDescription = "Torcia",
                                tint = if (cameraConfig.torchEnabled) MaterialTheme.colorScheme.primary else Color.White.copy(alpha = 0.88f),
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                    IconButton(
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            viewModel.toggleGrid()
                        },
                        modifier = Modifier.size(36.dp)
                    ) {
                        Icon(
                            imageVector = if (cameraConfig.showGrid) Icons.Rounded.GridOn else Icons.Rounded.GridOff,
                            contentDescription = "Griglia dei terzi",
                            tint = if (cameraConfig.showGrid) MaterialTheme.colorScheme.primary else Color.White.copy(alpha = 0.88f),
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    IconButton(
                        onClick = { if (!recording.isRecording) showSettings = true },
                        enabled = !recording.isRecording,
                        modifier = Modifier.size(36.dp)
                    ) {
                        Icon(
                            Icons.Rounded.Settings,
                            contentDescription = "Impostazioni",
                            tint = if (recording.isRecording) Color.White.copy(alpha = 0.35f) else Color.White.copy(alpha = 0.88f),
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }

            AnimatedVisibility(visible = showLut && !recording.isRecording, enter = fadeIn(), exit = fadeOut()) {
                LazyRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(Color.Black.copy(alpha = 0.56f))
                        .padding(horizontal = 8.dp, vertical = 5.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    items(ColorLutPreset.entries) { preset ->
                        val selected = cameraConfig.colorLut == preset
                        val pillBg by animateColorAsState(
                            targetValue = if (selected) Color.White.copy(alpha = 0.22f) else Color.Transparent,
                            animationSpec = effectsSpring,
                            label = "lutItemBg"
                        )
                        val textColor by animateColorAsState(
                            targetValue = if (selected) Color.White else Color.White.copy(alpha = 0.62f),
                            animationSpec = effectsSpring,
                            label = "lutItemText"
                        )
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(16.dp))
                                .background(pillBg)
                                .clickable {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    viewModel.setColorLut(preset)
                                    showLut = false
                                }
                                .padding(horizontal = 12.dp, vertical = 5.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = preset.label,
                                fontSize = if (selected) 12.5.sp else 11.5.sp,
                                maxLines = 1,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                color = textColor
                            )
                        }
                    }
                }
            }

            AnimatedVisibility(visible = savedBanner != null, enter = fadeIn(), exit = fadeOut()) {
                savedBanner?.let { msg ->
                    Surface(
                        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.90f),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Text(
                            text = msg,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                        )
                    }
                }
            }
        }

        // Pannelli + Dock inferiore compatti (~25-30% più snelli)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp)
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

            // Selettore Obiettivi stile Android Camera mode-switcher (tap o swipe orizzontale, niente pillola esterna)
            val zoomStops = buildList {
                if (caps.minZoom < 0.95f) {
                    add(caps.minZoom)
                }
                listOf(1.0f, 2.0f, 5.0f).forEach { stop ->
                    if (stop in caps.minZoom..caps.maxZoom) add(stop)
                }
            }
            if (zoomStops.isNotEmpty()) {
                val baseEqMm = if (cameraConfig.useFrontCamera) 17f else 24f
                val activeIndex = zoomStops.indices.minByOrNull { idx ->
                    abs(cameraConfig.zoomRatio - zoomStops[idx])
                } ?: 0
                var dragAccum by remember { mutableStateOf(0f) }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .pointerInput(zoomStops, activeIndex) {
                            detectHorizontalDragGestures(
                                onDragStart = { dragAccum = 0f },
                                onDragEnd = { dragAccum = 0f },
                                onDragCancel = { dragAccum = 0f },
                                onHorizontalDrag = { _, dragAmount ->
                                    dragAccum += dragAmount
                                    val thresholdPx = 48f
                                    if (dragAccum <= -thresholdPx && activeIndex < zoomStops.lastIndex) {
                                        dragAccum = 0f
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        viewModel.setZoom(zoomStops[activeIndex + 1])
                                    } else if (dragAccum >= thresholdPx && activeIndex > 0) {
                                        dragAccum = 0f
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        viewModel.setZoom(zoomStops[activeIndex - 1])
                                    }
                                }
                            )
                        }
                        .padding(vertical = 2.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    zoomStops.forEachIndexed { idx, stop ->
                        val selected = idx == activeIndex && abs(cameraConfig.zoomRatio - stop) < 0.25f
                        val pillBg by animateColorAsState(
                            targetValue = if (selected) Color.White.copy(alpha = 0.20f) else Color.Transparent,
                            animationSpec = effectsSpring,
                            label = "lensPillBg"
                        )
                        val textColor by animateColorAsState(
                            targetValue = if (selected) Color.White else Color.White.copy(alpha = 0.62f),
                            animationSpec = effectsSpring,
                            label = "lensTextColor"
                        )
                        val label = if (cameraConfig.showFocalLengthMm) {
                            "${kotlin.math.round(baseEqMm * stop).toInt()} mm"
                        } else if (stop < 1f) {
                            String.format(java.util.Locale.US, "%.1fx", stop)
                        } else {
                            "${stop.toInt()}x"
                        }
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(18.dp))
                                .background(pillBg)
                                .clickable {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    viewModel.setZoom(stop)
                                }
                                .padding(horizontal = 13.dp, vertical = 6.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = label,
                                fontSize = if (selected) 13.5.sp else 12.5.sp,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                color = textColor
                            )
                        }
                    }
                }
            }

            // Barra inferiore pulita sullo spazio nero: due metà weight(1f) con SpaceEvenly + otturatore perfettamente centrato
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 2.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                // Metà sinistra: Anteprima ultima clip + Mixer + WB distribuiti uniformemente
                Row(
                    modifier = Modifier.weight(1f),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                        // Anteprima primo frame ultima clip (apre la Galleria / player video)
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .clip(RoundedCornerShape(11.dp))
                                .background(MaterialTheme.colorScheme.surfaceContainerHighest)
                                .border(
                                    width = 1.5.dp,
                                    color = if (recording.lastSavedUri != null) {
                                        Color.White.copy(alpha = 0.72f)
                                    } else {
                                        Color.White.copy(alpha = 0.25f)
                                    },
                                    shape = RoundedCornerShape(11.dp)
                                )
                                .clickable(enabled = !recording.isRecording && recording.lastSavedUri != null) {
                                    val uri = recording.lastSavedUri ?: return@clickable
                                    val viewIntent = Intent(Intent.ACTION_VIEW).apply {
                                        setDataAndType(uri, "video/mp4")
                                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                    }
                                    try {
                                        context.startActivity(viewIntent)
                                    } catch (_: Throwable) {
                                    }
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            val bmp = lastClipThumbnail
                            if (bmp != null) {
                                Image(
                                    bitmap = bmp.asImageBitmap(),
                                    contentDescription = "Apri ultima clip",
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize()
                                )
                            } else {
                                Icon(
                                    Icons.Rounded.PlayArrow,
                                    contentDescription = "Nessuna clip",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f),
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }

                        IconButton(
                            onClick = { showMixer = !showMixer },
                            modifier = Modifier.size(40.dp)
                        ) {
                            Icon(
                                Icons.Rounded.GraphicEq,
                                contentDescription = "Mixer Audio",
                                tint = if (showMixer) MaterialTheme.colorScheme.primary else Color.White,
                                modifier = Modifier.size(22.dp)
                            )
                        }

                        IconButton(
                            onClick = { showWb = !showWb },
                            modifier = Modifier.size(40.dp)
                        ) {
                            Text(
                                text = "WB",
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.ExtraBold,
                                letterSpacing = (-0.5).sp,
                                color = if (showWb) MaterialTheme.colorScheme.primary else Color.White
                            )
                        }
                    }

                    // Shutter Button rosso centrato esattamente al centro della barra
                    val innerSize by animateDpAsState(
                        targetValue = if (recording.isRecording) 24.dp else 46.dp,
                        animationSpec = spatialSpring,
                        label = "shutterSize"
                    )
                    val innerCorner by animateDpAsState(
                        targetValue = if (recording.isRecording) 7.dp else 23.dp,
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
                            .size((60 * scaleHint).dp)
                            .clip(CircleShape)
                            .border(3.dp, Color.White, CircleShape)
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

                    // Metà destra: Slow-Mo + Orientamento + Switch Camera distribuiti uniformemente
                    Row(
                        modifier = Modifier.weight(1f),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val slowMoActive = cameraConfig.slowMotionHalfSpeed
                        val slowMoBg by animateColorAsState(
                            targetValue = if (slowMoActive) Color(0xFFFFD54F) else Color.Transparent,
                            animationSpec = effectsSpring,
                            label = "slowMoBg"
                        )
                        val slowMoFg = when {
                            recording.isRecording && !slowMoActive -> Color.White.copy(alpha = 0.35f)
                            slowMoActive -> Color.Black
                            else -> Color.White
                        }
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .background(slowMoBg)
                                .clickable(enabled = !recording.isRecording && !recording.isFinalizing) {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    viewModel.toggleSlowMotionHalfSpeed()
                                }
                                .padding(horizontal = 6.dp, vertical = 5.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "Slow-Mo",
                                fontSize = 10.5.sp,
                                fontWeight = if (slowMoActive) FontWeight.ExtraBold else FontWeight.SemiBold,
                                color = slowMoFg
                            )
                        }

                        val orientColor = when {
                            recording.isRecording -> Color.White.copy(alpha = 0.35f)
                            cameraConfig.orientationLock != OrientationLock.AUTO -> MaterialTheme.colorScheme.primary
                            else -> Color.White
                        }
                        Row(
                            modifier = Modifier
                                .height(40.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .clickable(enabled = !recording.isRecording && !recording.isFinalizing) {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    viewModel.cycleOrientationLock()
                                }
                                .padding(horizontal = 3.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Icon(
                                Icons.Rounded.ScreenRotation,
                                contentDescription = "Orientamento Video",
                                modifier = Modifier.size(16.dp),
                                tint = orientColor
                            )
                            Text(
                                text = when (cameraConfig.orientationLock) {
                                    OrientationLock.AUTO -> "Auto"
                                    OrientationLock.PORTRAIT -> "9:16"
                                    OrientationLock.LANDSCAPE -> "16:9"
                                },
                                fontSize = 10.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = orientColor
                            )
                        }

                        IconButton(
                            onClick = { if (!recording.isRecording) viewModel.toggleCameraFacing() },
                            enabled = !recording.isRecording,
                            modifier = Modifier.size(34.dp)
                        ) {
                            Icon(
                                Icons.Rounded.Cameraswitch,
                                contentDescription = "Cambia Camera",
                                tint = if (recording.isRecording) Color.White.copy(alpha = 0.35f) else Color.White,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                }
        }
    }

    if (showSettings) {
        ModalBottomSheet(
            onDismissRequest = { showSettings = false },
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)
        ) {
            SettingsSheetContent(
                resolution = cameraConfig.resolution,
                frameRate = cameraConfig.frameRate,
                dynamicRange = cameraConfig.dynamicRange,
                stabilization = cameraConfig.stabilization,
                orientationLock = cameraConfig.orientationLock,
                showGrid = cameraConfig.showGrid,
                showFocalLengthMm = cameraConfig.showFocalLengthMm,
                horizonLock = cameraConfig.horizonLock,
                saveGyroGcsv = cameraConfig.saveGyroGcsv,
                supportsHlg10 = caps.supportsHlg10,
                supports60Fps = caps.supports60Fps,
                onResolution = viewModel::setResolution,
                onFrameRate = viewModel::setFrameRate,
                onDynamicRange = viewModel::setDynamicRange,
                onStabilization = viewModel::setStabilization,
                onOrientationLock = viewModel::setOrientationLock,
                onToggleGrid = viewModel::toggleGrid,
                onToggleFocalLengthMm = viewModel::toggleFocalLengthMm,
                onToggleHorizonLock = viewModel::toggleHorizonLock,
                onToggleSaveGyroGcsv = viewModel::toggleSaveGyroGcsv,
                onDone = { showSettings = false }
            )
        }
    }

    if (showDiag) {
        ModalBottomSheet(
            onDismissRequest = { showDiag = false },
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)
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
private fun CompactBadge(text: String, bg: Color, fg: Color) {
    Surface(color = bg, shape = RoundedCornerShape(8.dp)) {
        Text(
            text = text,
            fontSize = 9.sp,
            fontWeight = FontWeight.Bold,
            color = fg,
            modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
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
        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.74f),
        shape = RoundedCornerShape(20.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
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
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Master", fontSize = 10.5.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.width(70.dp))
                SegmentedVuMeter(db = masterMeterDb, modifier = Modifier.weight(1f))
                Text("${masterMeterDb.roundToInt()} dB", fontSize = 10.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Surface(
                    color = if (antiEchoDucking) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHighest,
                    shape = RoundedCornerShape(11.dp),
                    modifier = Modifier.clickable { onToggleAntiEcho() }
                ) {
                    Text(
                        text = if (antiEchoDucking) "Anti-Eco ON" else "Anti-Eco OFF",
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = if (antiEchoDucking) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
                Text("Sync ${djiDelayMs}ms", fontSize = 10.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Slider(
                    value = djiDelayMs.toFloat(),
                    onValueChange = { onDjiDelayChange(it.roundToInt()) },
                    valueRange = 0f..300f,
                    modifier = Modifier.weight(1f).height(26.dp)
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
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.width(82.dp))
            Slider(
                value = gainDb,
                onValueChange = onGainChange,
                valueRange = -24f..12f,
                modifier = Modifier.weight(1f).height(28.dp)
            )
            Text(
                text = "${gainDb.roundToInt()} dB",
                fontSize = 10.5.sp,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.width(40.dp)
            )
            FilledTonalIconButton(
                onClick = onToggleMute,
                modifier = Modifier.size(30.dp),
                colors = IconButtonDefaults.filledTonalIconButtonColors(
                    containerColor = if (muted) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.surfaceContainerHighest
                )
            ) {
                Icon(
                    imageVector = if (muted) Icons.Rounded.VolumeOff else Icons.Rounded.VolumeUp,
                    contentDescription = "Mute $label",
                    tint = if (muted) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.size(16.dp)
                )
            }
        }
        SegmentedVuMeter(db = rmsDb, modifier = Modifier.fillMaxWidth())
    }
}

@Composable
private fun SegmentedVuMeter(db: Float, modifier: Modifier = Modifier) {
    val norm = ((db + 60f) / 60f).coerceIn(0f, 1f)
    val totalSegments = 16
    val litSegments = (norm * totalSegments).roundToInt()
    Row(
        modifier = modifier.height(5.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        for (i in 0 until totalSegments) {
            val lit = i < litSegments
            val segColor = when {
                !lit -> MaterialTheme.colorScheme.surfaceContainerHighest
                i >= 13 -> Color(0xFFFF5449)
                i >= 10 -> Color(0xFFFFB74D)
                else -> Color(0xFF66BB6A)
            }
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(5.dp)
                    .clip(RoundedCornerShape(2.5.dp))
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
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(if (mode == WhiteBalanceMode.CUSTOM_KELVIN) Color.Black.copy(alpha = 0.62f) else Color.Black.copy(alpha = 0.42f))
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        LazyRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically
        ) {
            items(WhiteBalanceMode.entries) { wbMode ->
                val selected = mode == wbMode
                val pillBg by animateColorAsState(
                    targetValue = if (selected) Color.White.copy(alpha = 0.20f) else Color.Transparent,
                    label = "wbPillBg"
                )
                val textColor by animateColorAsState(
                    targetValue = if (selected) Color.White else Color.White.copy(alpha = 0.62f),
                    label = "wbTextColor"
                )
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(18.dp))
                        .background(pillBg)
                        .clickable { onModeSelected(wbMode) }
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = wbMode.label,
                        fontSize = if (selected) 13.sp else 12.sp,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                        color = textColor
                    )
                }
            }
        }
        if (mode == WhiteBalanceMode.CUSTOM_KELVIN) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(3.5.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(
                        Brush.horizontalGradient(
                            listOf(Color(0xFFFF8F00), Color(0xFFFFF8E1), Color(0xFF4FC3F7))
                        )
                    )
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("${kelvin}K", fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold, color = Color.White, modifier = Modifier.width(56.dp))
                Slider(
                    value = kelvin.toFloat(),
                    onValueChange = { onKelvinChange(it.roundToInt()) },
                    valueRange = WhiteBalanceMath.MIN_KELVIN.toFloat()..WhiteBalanceMath.MAX_KELVIN.toFloat(),
                    modifier = Modifier.weight(1f).height(28.dp)
                )
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(3.5.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(
                        Brush.horizontalGradient(
                            listOf(Color(0xFF66BB6A), Color(0xFFE0E0E0), Color(0xFFEC407A))
                        )
                    )
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Tint $tint", fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold, color = Color.White, modifier = Modifier.width(56.dp))
                Slider(
                    value = tint.toFloat(),
                    onValueChange = { onTintChange(it.roundToInt()) },
                    valueRange = WhiteBalanceMath.MIN_TINT.toFloat()..WhiteBalanceMath.MAX_TINT.toFloat(),
                    colors = SliderDefaults.colors(thumbColor = MaterialTheme.colorScheme.secondary),
                    modifier = Modifier.weight(1f).height(28.dp)
                )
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
    showGrid: Boolean,
    showFocalLengthMm: Boolean,
    horizonLock: Boolean,
    saveGyroGcsv: Boolean,
    supportsHlg10: Boolean,
    supports60Fps: Boolean,
    onResolution: (VideoResolution) -> Unit,
    onFrameRate: (FrameRate) -> Unit,
    onDynamicRange: (DynamicRangeMode) -> Unit,
    onStabilization: (StabilizationMode) -> Unit,
    onOrientationLock: (OrientationLock) -> Unit,
    onToggleGrid: () -> Unit,
    onToggleFocalLengthMm: () -> Unit,
    onToggleHorizonLock: () -> Unit,
    onToggleSaveGyroGcsv: () -> Unit,
    onDone: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 8.dp)
            .navigationBarsPadding(),
        verticalArrangement = Arrangement.spacedBy(10.dp)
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

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("Griglia dei terzi", style = MaterialTheme.typography.titleMedium)
            Switch(
                checked = showGrid,
                onCheckedChange = { onToggleGrid() }
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column {
                Text("Focale equivalente (mm)", style = MaterialTheme.typography.titleMedium)
                Text(
                    text = "Mostra obiettivi in mm Full Frame (12 / 24 / 48 / 120 mm)",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Switch(
                checked = showFocalLengthMm,
                onCheckedChange = { onToggleFocalLengthMm() }
            )
        }

        Text("Stabilizzazione", style = MaterialTheme.typography.titleMedium)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(StabilizationMode.entries) { stab ->
                FilterChip(
                    selected = stabilization == stab,
                    onClick = { onStabilization(stab) },
                    label = { Text(stab.label, fontSize = 12.sp) }
                )
            }
        }

        if (stabilization == StabilizationMode.ACTION_GYRO_GPU) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text("Horizon Lock", style = MaterialTheme.typography.titleMedium)
                    Text(
                        text = "Orizzonte bloccato via giroscopio GPU",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = horizonLock,
                    onCheckedChange = { onToggleHorizonLock() }
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column {
                Text("Telemetria Gyroflow (.gcsv)", style = MaterialTheme.typography.titleMedium)
                Text(
                    text = "Salva log giroscopio in Downloads/AudioCam",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Switch(
                checked = saveGyroGcsv,
                onCheckedChange = { onToggleSaveGyroGcsv() }
            )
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
