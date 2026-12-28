# Direttiva 03 — Cattura Audio Dual-Source e Mixer Real-Time

## 1. Obiettivo
Catturare contemporaneamente:
- **Sorgente 1 (Voce / Principale)**: DJI Mic Mini Receiver collegato via USB-C (`TYPE_USB_DEVICE` / `TYPE_USB_HEADSET`)
- **Sorgente 2 (Ambientale)**: Microfoni integrati del Google Pixel 9 Pro XL (`TYPE_BUILTIN_MIC`)

Mixarle in tempo reale a **48 kHz, 2 canali (Stereo)** e muxarle nel file MP4 finale perfettamente sincronizzate con il video.

## 2. Architettura Principaria (Path A — Android `AudioRecord` Dual-Stream)
1. **Rilevamento Dispositivi (`AudioDeviceMonitor`)**:
   - Usa `AudioManager.getDevices(AudioManager.GET_DEVICES_INPUTS)` + `AudioDeviceCallback` per gestire hot-plug del ricevitore DJI Mic Mini senza crash.
2. **Routing Esplicito**:
   - Istanza 1 (`djiRecord`): `AudioSource.MIC` (o `UNPROCESSED` se disponibile), `48000 Hz`, `AudioFormat.CHANNEL_IN_STEREO` (fallback `MONO`), `ENCODING_PCM_FLOAT`, `setPreferredDevice(usbDeviceInfo)`.
   - Istanza 2 (`ambientRecord`): `AudioSource.CAMCORDER` (fallback `MIC`), `48000 Hz`, `CHANNEL_IN_STEREO` (fallback `MONO`), `ENCODING_PCM_FLOAT`, `setPreferredDevice(builtinMicInfo)`.
3. **Verifica Post-Avvio (`routedDevice`)**:
   - Subito dopo `startRecording()` e all'arrivo dei primi frame, verificare `audioRecord.routedDevice?.id`.
   - Stati possibili esposti in UI:
     - `DUAL_ACTIVE`: entrambe le sorgenti attive e routate su ID fisici distinti.
     - `USB_ONLY`: solo DJI Mic Mini attivo.
     - `AMBIENT_ONLY`: solo microfono Pixel attivo (es. DJI scollegato).
     - `ROUTING_CONFLICT`: Android AudioFlinger ha forzato entrambi gli `AudioRecord` sullo stesso dispositivo fisico.
4. **Compensazione Clock Drift (`AudioRingBuffer`)**:
   - I clock del DAC/ADC USB-C del DJI Mic Mini e del codec interno Tensor G4 non condividono lo stesso quarzo.
   - Ogni stream scrive in un `AudioRingBuffer` dedicato da ~200 ms.
   - Il thread del mixer legge frame fissi da **20 ms (960 sample/canale @ 48 kHz)**:
     - In caso di underrun: zero-fill e incremento contatore `underruns`.
     - In caso di overrun (buffer > 85%): drop controllato dei campioni più vecchi (slip) e incremento `overruns`.
5. **DSP Mixer (`AudioMixerDsp`)**:
   - Conversione guadagno per canale: `linear = 10^(gainDb / 20)` (range `-30 dB` .. `+18 dB`) + flag `mute`.
   - Somma stereo bilanciata (upmix mono->stereo uniforme se una sorgente è mono).
   - **Soft Limiter** (curva dolce sopra `-1.0 dBFS`, hard ceiling `-0.1 dBFS`) per evitare clipping digitale.
   - Calcolo RMS e Peak in dBFS per i 3 VU meter live (DJI, Ambient, Master).
6. **Sincronia A/V**:
   - `AvMediaRecorder` utilizza un'origine temporale monotonica condivisa `SystemClock.elapsedRealtimeNanos() / 1000L` (`t0Us`) fissata al primo frame video/audio valido.

## 3. Architettura Attiva (Path B — USB Host UAC Isochronous + AudioRecord Pixel)
I test dal vivo su **Google Pixel 9 Pro XL (Android 17)** con **DJI Mic Mini RX** hanno confermato che Android AudioPolicyManager/AudioFlinger forza entrambi gli `AudioRecord` sul microfono integrato (`ROUTING_CONFLICT`) quando si tenta di aprire due `AudioRecord` simultanei (Path A).

Pertanto è stato attivato **Path B in produzione**:
- **DJI Mic Mini RX (USB-C)**: cattura isocrona diretta via `UsbManager` + NDK/C++ (`app/src/main/cpp/usb_uac_iso.cpp`, `usbdevfs` URB 48 kHz 2ch 24-bit packed PCM) tramite `UsbUacCaptureSource`, bypassando completamente AudioFlinger.
- **Microfono integrato Pixel**: `AudioRecord` PCM 16-bit (`CAMCORDER`, `setPreferredDevice(builtinMic)`), libero da qualsiasi conflitto di routing.
- **Permesso USB**: gestito automaticamente da `MainActivity` via `UsbManager.requestPermission` (`ACTION_USB_PERMISSION`).
