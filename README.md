# AudioCam

App Android per **Google Pixel 9 Pro XL** progettata per registrare video con la stessa qualità della fotocamera nativa (4K/1080p, 30/60fps, **HDR 10-bit HLG**, **Stabilizzazione EIS + OIS**, zoom multi-lente, **Bilanciamento del Bianco AUTO o Custom Kelvin + Tint**) combinata a un **mixer audio real-time** tra:
- **DJI Mic Mini** (collegato via USB-C Receiver)
- **Microfoni ambientali** integrati nel Pixel 9 Pro XL

Il repository segue il framework **DOE (Directives, Orchestration, Execution)** definito in [AGENTS.md](AGENTS.md).

## Struttura del Repository

```text
AudioCam/
├── AGENTS.md                  # Manuale operativo agente (framework DOE)
├── directives/                # Livello 1: SOP in Markdown
├── execution/                 # Livello 3: Script Python deterministici
├── app/                       # Codice sorgente Android (Kotlin + Jetpack Compose + Camera2)
└── .tmp/                      # File intermedi e report JSON (gitignored)
```

## Quick Start (Framework DOE)

```bash
# 1. Verifica ambiente (Java, Android SDK, adb, ffmpeg, gradlew)
python3 execution/check_env.py

# 2. Compila l'APK Debug
python3 execution/build_apk.py

# 3. Esegui tutti gli unit test (Kotlin/Gradle + Python)
python3 execution/run_tests.py

# 4. Diagnostica Pixel 9 Pro XL collegato via USB/ADB
python3 execution/device_diagnostics.py

# 5. Installa e avvia l'app sul Pixel
python3 execution/install_and_launch.py

# 6. Verifica qualità video/HDR/audio dell'MP4 registrato
python3 execution/inspect_video_output.py --pull-latest
```
