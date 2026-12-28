# Direttiva 02 — Pipeline Video Camera2, HDR 10-bit, Stabilizzazione e Bilanciamento del Bianco

## 1. Obiettivo
Replicare la resa video nativa della Google Fotocamera su Pixel 9 Pro XL, mantenendo il pieno controllo manuale opzionale sul Bilanciamento del Bianco.

## 2. Specifiche Video Target
- **Risoluzioni**:
  - `UHD 4K` (`3840x2160`) — default
  - `FHD 1080p` (`1920x1080`)
- **Frame Rate**: `30 fps` e `60 fps` tramite `CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE` (verificando i range supportati da `CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES`).
- **Profondità Colore & Gamma Dinamica**:
  - **HDR 10-bit HLG** (default se supportato):
    - Camera2: `OutputConfiguration.setDynamicRangeProfile(DynamicRangeProfiles.HLG10)` su preview e surface encoder.
    - Encoder `MediaCodec`: `MIMETYPE_VIDEO_HEVC` (`video/hevc`), `HEVCProfileMain10`, `COLOR_FormatSurface`, `COLOR_STANDARD_BT2020`, `COLOR_TRANSFER_HLG`, `COLOR_RANGE_LIMITED`, bitrate ~35 Mbps (4K) / ~18 Mbps (1080p).
  - **SDR 8-bit**:
    - Camera2: `DynamicRangeProfiles.STANDARD`.
    - Encoder `MediaCodec`: `MIMETYPE_VIDEO_HEVC` (`HEVCProfileMain`) o AVC High Profile, BT.709 / sRGB, bitrate ~24 Mbps (4K) / ~12 Mbps (1080p).
- **Stabilizzazione (EIS + OIS)**:
  - `PREVIEW_EIS_OIS`: `CONTROL_VIDEO_STABILIZATION_MODE_PREVIEW_STABILIZATION` + `LENS_OPTICAL_STABILIZATION_MODE_ON`. Garantisce che anche il viewfinder `SurfaceView` mostri la stessa stabilizzazione dell'output registrato.
  - Fallback automatico a `CONTROL_VIDEO_STABILIZATION_MODE_ON` se `PREVIEW_STABILIZATION` non è supportato dalla combinazione risoluzione/fps scelta.
- **Zoom Multi-Camera**:
  - La camera logica posteriore del Pixel 9 Pro XL espone `CONTROL_ZOOM_RATIO_RANGE` (tipicamente `0.5x` ultrawide fino a `20x`/`30x` digitale/tele).
  - Preset rapidi in UI: `0.5x`, `1x`, `2x`, `5x` (clampati dinamicamente al range reale del sensore attivo).

## 3. Bilanciamento del Bianco (Auto & Custom Kelvin + Tint)
- **Modalità `AUTO`** (default):
  - `CONTROL_AWB_MODE = CONTROL_AWB_MODE_AUTO`
  - `COLOR_CORRECTION_MODE = COLOR_CORRECTION_MODE_FAST` (ISP Pixel gestisce AWB nativo).
- **Preset AWB Hardware**:
  - `DAYLIGHT`, `CLOUDY`, `INCANDESCENT`, `FLUORESCENT`, `SHADE` mappati direttamente ai corrispondenti `CONTROL_AWB_MODE_*`.
- **Modalità `CUSTOM_KELVIN` (2000K – 10000K, Tint -50 – +50)**:
  - `CONTROL_AWB_MODE = CONTROL_AWB_MODE_OFF`
  - `COLOR_CORRECTION_MODE = COLOR_CORRECTION_MODE_TRANSFORM_MATRIX`
  - `COLOR_CORRECTION_TRANSFORM =` matrice identità 3x3 (`ColorSpaceTransform`)
  - `COLOR_CORRECTION_GAINS = WhiteBalanceMath.kelvinAndTintToRggb(kelvin, tint)` (`RggbChannelVector`).
  - L'aggiornamento avviene in tempo reale sia in preview che durante la registrazione via `setRepeatingRequest`.

## 4. Casi Limite
- **Pixel 9 Pro XL Lyric HAL (`HLG10` vs `60 fps`)**: i test dal vivo hanno confermato che `DynamicRangeProfiles.HLG10` e `FPS > 30` sono mutuamente esclusivi su Lyric HAL (`IsFeatureCombinationSupported returns false` / error `-22`). Pertanto:
  - Modalità `60 fps` usa automaticamente `SDR 8-bit`.
  - Modalità `HDR 10-bit (HLG10)` imposta automaticamente `30 fps`.
- Se si cambia risoluzione, FPS o profilo HDR, la `CameraCaptureSession` deve essere ricreata (non è consentito mentre `isRecording == true`: i controlli strutturali vanno bloccati durante la registrazione).
- Se l'encoder HEVC Main10 non è disponibile su un device di test/emulatore, effettuare fallback automatico a SDR 8-bit notificando lo stato nella UI.
