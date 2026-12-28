# Direttiva 05 — Diagnostica Pixel 9 Pro XL e Verifica Output MP4

## 1. Obiettivo
Validare il comportamento reale su hardware **Google Pixel 9 Pro XL** con **DJI Mic Mini RX** collegato e verificare che il file MP4 prodotto soddisfi i requisiti video e audio.

## 2. Procedura su Dispositivo Fisico

### Passo 1: Diagnostica Dispositivo & Audio/Camera HAL
Collegare il Pixel 9 Pro XL (Debug USB attivo) e il DJI Mic Mini RX alla porta USB-C:
```bash
python3 execution/device_diagnostics.py
```
Verifica:
- Modello dispositivo e versione Android
- Stato `dumpsys media.audio_flinger` (thread attivi USB e Built-in)
- Stato `dumpsys audio` e dispositivi USB rilevati
- Capacità `dumpsys media.camera`
Output: `.tmp/device_diagnostics.json`.
*(Se non c'è nessun telefono collegato durante lo sviluppo offline, usare `--allow-no-device` per verifica non bloccante).*

### Passo 2: Installazione e Avvio
```bash
python3 execution/install_and_launch.py --logcat-seconds 15
```
Installa `app/build/outputs/apk/debug/app-debug.apk` con permessi concessi (`-r -g`), avvia `com.audiocam/.MainActivity` e cattura eventuali log con tag `AudioCam` in `.tmp/logcat.txt`.

### Passo 3: Verifica Output Video/Audio MP4
Dopo aver registrato un clip di prova nell'app:
```bash
python3 execution/inspect_video_output.py --pull-latest
```
Oppure su un file locale:
```bash
python3 execution/inspect_video_output.py --file path/to/video.mp4
```
Controlli eseguiti tramite `ffprobe` e `ffmpeg`:
- **Video**: codec (`hevc`), risoluzione (`3840x2160` o `1920x1080`), frame rate (`~30` o `~60 fps`), pixel format (`yuv420p10le` per HLG10), `color_transfer` (`arib-std-b67` per HLG10) e `color_primaries` (`bt2020`).
- **Audio**: codec (`aac`), sample rate (`48000 Hz`), canali (`2` stereo), volume medio e di picco (`volumedetect`, verifica assenza silenzio totale o clipping costante).
- **Sincronia A/V**: differenza durata tra stream video e stream audio (`|delta| < 0.25 s`).
Output: `.tmp/video_inspection.json`.
