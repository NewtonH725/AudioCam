# Direttiva 01 — Architettura del Progetto AudioCam

## 1. Obiettivo
Realizzare un'app Android nativa per **Google Pixel 9 Pro XL** che consenta di registrare video con qualità equivalente all'app Google Fotocamera (risoluzione 4K/1080p, 30/60fps, profondità colore 10-bit HLG HDR, stabilizzazione Preview EIS + OIS, zoom logico multi-camera, bilanciamento del bianco AUTO o Custom Kelvin) catturando simultaneamente e mixando in tempo reale:
1. Audio dal **DJI Mic Mini Receiver** (connesso via USB-C)
2. Audio ambientale dai **microfoni integrati del Pixel 9 Pro XL**

## 2. Stack Tecnico Verificato
- **Android Gradle Plugin (AGP)**: `9.4.1` (con Kotlin built-in; non applicare `org.jetbrains.kotlin.android` per evitare conflitti con AGP 9.x)
- **Gradle**: `9.6.0`
- **Kotlin**: `2.2.10` + `org.jetbrains.kotlin.plugin.compose`
- **SDK**: `minSdk = 33` (Android 13, richiesto per `DynamicRangeProfiles.HLG10` e `PREVIEW_STABILIZATION`), `compileSdk = 36`, `targetSdk = 36`
- **UI**: Jetpack Compose (`compose-bom:2025.09.00`) + Material 3 Dark Cinema Theme

## 3. Struttura dei Package (`com.audiocam`)

```text
app/src/main/java/com/audiocam/
├── MainActivity.kt                  # Permessi CAMERA + RECORD_AUDIO, lifecycle, host Compose
├── audio/
│   ├── AudioModels.kt               # Stati dispositivi, routing, config mixer, livelli dBFS
│   ├── AudioRingBuffer.kt           # Ring buffer PCM float lock-safe con tracking drift
│   ├── AudioMixerDsp.kt             # Gain dB -> lineare, mix stereo, soft limiter, VU meter
│   ├── AudioDeviceMonitor.kt        # AudioDeviceCallback per hot-plug DJI USB-C / Mic Pixel
│   ├── UsbUacInspector.kt           # Ispezione UsbManager per diagnostica UAC / Fallback Path B
│   └── DualAudioCaptureEngine.kt    # Dual AudioRecord + setPreferredDevice + mixer loop 20ms
├── camera/
│   ├── CameraModels.kt              # Risoluzioni, FPS, HLG10/SDR, EIS, WhiteBalanceConfig
│   ├── WhiteBalanceMath.kt          # Conversione deterministica Kelvin (2000-10000K) + Tint -> RGGB
│   ├── CameraCapabilities.kt        # Query CameraCharacteristics per lenti e profili Pixel
│   ├── AvMediaRecorder.kt           # MediaCodec (HEVC Main10 / AVC + AAC-LC) + MediaMuxer -> MediaStore
│   └── Camera2VideoController.kt    # SessionConfiguration, HLG10 OutputConfiguration, EIS+OIS, WB live
└── ui/
    ├── AudioCamViewModel.kt         # Stato unificato Camera + Audio + Recording
    ├── CameraScreen.kt              # Viewfinder SurfaceView, zoom pills, mixer panel, WB panel
    └── theme/Theme.kt               # Tema scuro Material 3
```

## 4. Verifica preliminare
Prima di qualsiasi modifica o build, eseguire:
```bash
python3 execution/check_env.py
```
Il report viene salvato in `.tmp/env_report.json`.
