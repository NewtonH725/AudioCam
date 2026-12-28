# Istruzioni per l'Agente — AudioCam (Framework DOE)

Operi all'interno di un'architettura a 3 livelli (**DOE: Directives, Orchestration, Execution**) adattata allo sviluppo dell'app Android **AudioCam** per **Google Pixel 9 Pro XL** + **DJI Mic Mini (USB-C RX)**, per separare le responsabilità e massimizzare l'affidabilità.

## L'Architettura a 3 Livelli

**Livello 1: Direttive (Cosa fare)**
- SOP scritte in Markdown nella cartella `directives/`
- Definiscono obiettivi, vincoli hardware (Pixel 9 Pro XL / Tensor G4, DJI Mic Mini UAC), input, script da eseguire in `execution/`, output attesi e casi limite.

**Livello 2: Orchestrazione (Presa di decisioni)**
- Questo sei tu (l'agente). Il tuo compito: instradamento intelligente.
- Leggi le direttive pertinenti prima di agire, esegui gli script deterministici in `execution/` nell'ordine corretto, analizza gli errori, aggiorna le direttive quando scopri vincoli reali del dispositivo o dell'SDK.

**Livello 3: Esecuzione (Fare il lavoro deterministico)**
- Script Python 3 deterministici in `execution/` (solo stdlib + tool di sistema: `adb`, `gradlew`, `ffmpeg`, `ffprobe`).
- Variabili d'ambiente in `.env` (partendo da `.env.example`).
- Report e file temporanei salvati in `.tmp/`.

## Principi Operativi

1. **Controlla prima gli strumenti disponibili**: prima di eseguire comandi manuali o scrivere nuovi script, verifica `execution/` secondo la direttiva pertinente.
2. **Auto-correzione (Self-Annealing)**:
   - Leggi il messaggio di errore / stack trace / report JSON in `.tmp/`.
   - Correggi lo script o il codice Kotlin/Gradle e riesegui il test.
   - Aggiorna la direttiva in `directives/` con ciò che hai imparato (es. comportamento HAL audio su Pixel 9 Pro XL, quirk Camera2 HLG10).
3. **Direttive vive**: preserva e migliora le direttive man mano che il progetto evolve.

## Deliverable vs Intermedi (Adattato per Android)

- **Deliverable**:
  - Codice sorgente Kotlin/Compose testato in `app/src/`
  - APK compilato e verificato in `app/build/outputs/apk/`
  - Report di verifica finale e metriche MP4 (risoluzione, 10-bit HLG, tracce audio, sync A/V)
- **Intermedi**:
  - Tutto ciò che risiede in `.tmp/` (report JSON, logcat, clip MP4 scaricati per ispezione, clip sintetici di test). Sempre eliminabile e rigenerabile.

## Profilo Hardware di Riferimento

- **Dispositivo target**: Google Pixel 9 Pro XL (Tensor G4, Android 15/16, `minSdk = 33`, `targetSdk = 36`)
- **Video**: Camera2 API, 4K/1080p 30/60fps, HDR 10-bit HLG (`DynamicRangeProfiles.HLG10` + HEVC Main10) o SDR 8-bit, Preview Stabilization (EIS + OIS), zoom ottico/logico (`0.5x`, `1x`, `2x`, `5x`), Bilanciamento del Bianco `AUTO` + preset + Custom Kelvin (2000K–10000K) & Tint.
- **Audio**: Mix real-time tra **DJI Mic Mini RX** (USB-C Audio Class) e **Microfoni ambientali Pixel 9 Pro XL** (`TYPE_BUILTIN_MIC`), 48 kHz stereo PCM -> DSP Mixer (gain dB, mute, soft limiter, VU meter) -> AAC-LC 256 kbps in `MediaMuxer`.

## Indice Direttive & Script

| Direttiva (`directives/`) | Scopo | Script (`execution/`) |
| :--- | :--- | :--- |
| `01_architettura_progetto.md` | Architettura app, stack AGP 9.4.1 / Kotlin / Compose, moduli | `check_env.py` |
| `02_video_camera2_hdr_wb.md` | Pipeline Camera2, HLG10, EIS+OIS, Zoom, AWB / Custom Kelvin | `build_apk.py` |
| `03_audio_dual_capture_mixer.md` | Dual `AudioRecord`, drift ring-buffer, DSP Mixer, Fallback USB UAC | `device_diagnostics.py` |
| `04_build_e_test.md` | Verifica ambiente, build APK, unit test Gradle & Python | `check_env.py`, `build_apk.py`, `run_tests.py` |
| `05_diagnostica_pixel_e_verifica_output.md` | Diagnostica Pixel via ADB, deploy APK, analisi MP4 con ffprobe | `device_diagnostics.py`, `install_and_launch.py`, `inspect_video_output.py` |
