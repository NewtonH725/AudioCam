# Direttiva 04 — Build, Lint e Test Suite

## 1. Obiettivo
Garantire che ogni modifica al codice Android o agli script Python sia verificata in modo deterministico prima di qualsiasi deploy sul Pixel 9 Pro XL.

## 2. Sequenza Standard di Verifica

### Passo 1: Verifica Ambiente
```bash
python3 execution/check_env.py
```
Controlla: `JAVA_HOME`, `ANDROID_HOME`, platform `android-36`, `build-tools/36.0.0`, `adb`, `ffmpeg`, `ffprobe`, `./gradlew`.
Output: `.tmp/env_report.json`.

### Passo 2: Compilazione APK
```bash
python3 execution/build_apk.py --variant debug
```
Opzionale con lint:
```bash
python3 execution/build_apk.py --variant debug --lint
```
Output: `app/build/outputs/apk/debug/app-debug.apk` e report `.tmp/build_report.json`.

### Passo 3: Esecuzione Unit Test (Kotlin + Python)
```bash
python3 execution/run_tests.py
```
Esegue:
1. `./gradlew testDebugUnitTest` (test JVM su `AudioRingBuffer`, `AudioMixerDsp`, `WhiteBalanceMath`)
2. `python3 -m unittest discover -s execution/tests -v` (test sugli script di esecuzione e su `inspect_video_output.py` con clip MP4 10-bit HLG sintetico)
Output: `.tmp/test_report.json`.

## 3. Regola di Auto-Correzione
Se uno step fallisce:
1. Ispezionare `.tmp/build_report.json` o `.tmp/test_report.json`.
2. Correggere la causa radice (non silenziare i test).
3. Rieseguire lo script fino a exit code `0`.
4. Aggiornare la direttiva se è emerso un vincolo nuovo di Gradle/SDK.
