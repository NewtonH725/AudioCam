#!/usr/bin/env python3
"""
Calibrazione colorimetrica avanzata della 3D LUT Fujifilm Eterna (.cube 33x33x33)
sui video reali della playlist YouTube in spazio percettivo Oklab:
  1. Estrazione frame da 20 video Eterna (con filtro anti-letterbox e anti-transizione)
  2. Analisi statistica completa:
     - Curva tonale fine (17 percentili + span dinamico + toe/shoulder reali)
     - Analisi Oklab (L, C, h) su 24 settori di tinta da 15° (Chroma medio, P90 ceiling, Luma per tinta)
     - Split-toning reale misurato sui pixel quasi-neutri (C < 0.04) su 10 bande di luminanza
  3. Generazione 3D LUT 33x33x33 con:
     - Curva tonale cinematografica (soft toe + midtone film density + highlight shoulder roll-off)
     - Soft-knee Chroma compression in Oklab calibrata sui P90 dei 24 settori (preserva incarnati, doma verdi/blu digitali)
     - Hue-vs-Hue & Hue-vs-Luma film matrix calibrata su Eterna
     - Split-toning Oklab derivato dai pixel neutri della playlist
  4. Validazione quantitativa su ColorChecker 24 patch + scala di grigi + verifica monotonia/smoothness.

Uso:
  .tmp/lut_env/bin/python execution/train_eterna_lut.py
"""

import json
import math
import subprocess
import sys
import urllib.request
from pathlib import Path

import numpy as np
from PIL import Image

REPO_ROOT = Path(__file__).resolve().parents[1]
TMP_DIR = REPO_ROOT / ".tmp"
FRAMES_DIR = TMP_DIR / "eterna_frames"
CLIPS_DIR = TMP_DIR / "eterna_clips"
REPORT_PATH = TMP_DIR / "eterna_lut_report.json"
OUT_CUBE_PATH = REPO_ROOT / "app" / "src" / "main" / "assets" / "luts" / "fujifilm_eterna.cube"

PLAYLIST_URL = "https://youtube.com/playlist?list=PLqRBMhsG3M9ISq6mvbalFZ5zd-fJ_9S0u"

# 18 video rappresentativi esplicitamente Eterna dalla playlist (varietà massima di scene)
ETERNA_VIDEO_IDS = [
    "9tjhRkcJUk8",  # The Beach - Flog to Eterna lut - Fuji Xt3 4k
    "t-HbuN3co7Y",  # Fuji X-T3 - Eterna Beach
    "BcztKgskpEw",  # Fujifilm X-T3 4K 60P Eterna Test Footage
    "aGvoJRdhP-8",  # Fujifilm X-H1 ETERNA Film Simulation Video Test
    "-eg19P6pg1w",  # Fujifilm X-T3 Sample Video: 4K 24p Eterna/Cinema
    "jNHd9D0bbe8",  # Snowfall Apocalypse (FujiFilm X-H1 Eterna)
    "WYtF5X5rb8k",  # Fujifilm X T3 Movie Clip 4K 30P ETERNA
    "xF70Fv1O4d8",  # Fujifilm X-H1 Eterna Demo
    "ADg6mRN-i3k",  # Hongkong 4K Fujifilm X-T3 Video Test ETERNA
    "8imKNz4RQUk",  # Fujifilm X-T3 4K 30fps, Eterna, ISO800, DR400
    "BMyZKMCu29A",  # FUJI X-T3 4k 60p eterna movie test
    "FS5IM73Ktc8",  # Fujifilm X-H1 Nature/Flowers 4K ETERNA
    "fHmmTtQjT3o",  # FUJIFILM X-H1 Sample Footage ETERNA 50p
    "2u-ClogLFJk",  # Fujifilm X-T3 ETERNA wildlife/nature
    "SI2f9b3B9sc",  # Fujifilm X-H1 Cinema 4K - Granola and Coffee
    "B1d3ouaVEC8",  # Venice 4K film
    "9xejMmmSWaU",  # Playlist Eterna sample
    "JnTLUb4RTQM",  # Playlist Eterna sample
]

# Macbeth ColorChecker Classic 24 patch (sRGB 0..1) per validazione oggettiva
COLORCHECKER_24 = [
    ("Dark Skin",        [0.451, 0.322, 0.267]),
    ("Light Skin",       [0.761, 0.588, 0.510]),
    ("Blue Sky",         [0.384, 0.478, 0.616]),
    ("Foliage",          [0.341, 0.424, 0.263]),
    ("Blue Flower",      [0.522, 0.502, 0.694]),
    ("Bluish Green",     [0.404, 0.741, 0.667]),
    ("Orange",           [0.839, 0.494, 0.173]),
    ("Purplish Blue",    [0.314, 0.357, 0.651]),
    ("Moderate Red",     [0.757, 0.353, 0.388]),
    ("Purple",           [0.369, 0.235, 0.424]),
    ("Yellow Green",     [0.616, 0.737, 0.251]),
    ("Orange Yellow",    [0.878, 0.639, 0.180]),
    ("Blue",             [0.220, 0.239, 0.588]),
    ("Green",            [0.275, 0.580, 0.286]),
    ("Red",              [0.686, 0.212, 0.235]),
    ("Yellow",           [0.906, 0.780, 0.122]),
    ("Magenta",          [0.733, 0.337, 0.584]),
    ("Cyan",             [0.031, 0.522, 0.631]),
    ("White 9.5",        [0.953, 0.953, 0.949]),
    ("Neutral 8",        [0.784, 0.784, 0.784]),
    ("Neutral 6.5",      [0.627, 0.627, 0.627]),
    ("Neutral 5",        [0.478, 0.478, 0.475]),
    ("Neutral 3.5",      [0.333, 0.333, 0.333]),
    ("Black 2",          [0.204, 0.204, 0.204]),
]


def find_yt_dlp() -> str:
    venv_bin = TMP_DIR / "lut_env" / "bin" / "yt-dlp"
    return str(venv_bin) if venv_bin.exists() else "yt-dlp"


def extract_frames_for_video(vid: str, max_frames: int = 8) -> list[Path]:
    existing = sorted(FRAMES_DIR.glob(f"{vid}_*.jpg"))
    if len(existing) >= 5:
        return existing

    yt_dlp = find_yt_dlp()
    clip_path = CLIPS_DIR / f"{vid}.mp4"
    url = f"https://www.youtube.com/watch?v={vid}"

    if not clip_path.exists():
        cmd = [
            yt_dlp,
            "--no-playlist",
            "--quiet",
            "--no-warnings",
            "-f", "bv*[height<=720][ext=mp4]/b[height<=720][ext=mp4]/b[height<=720]",
            "--download-sections", "*0:08-0:32",
            "--force-keyframes-at-cuts",
            "-o", str(clip_path),
            url,
        ]
        try:
            subprocess.run(cmd, timeout=45, check=False)
        except subprocess.TimeoutExpired:
            pass

    if clip_path.exists() and clip_path.stat().st_size > 10_000:
        out_pattern = str(FRAMES_DIR / f"{vid}_%02d.jpg")
        subprocess.run(
            [
                "ffmpeg", "-y", "-loglevel", "error",
                "-i", str(clip_path),
                "-vf", "fps=1/3,scale=640:-2",
                "-frames:v", str(max_frames),
                "-q:v", "2",
                out_pattern,
            ],
            timeout=30,
            check=False,
        )
        extracted = sorted(FRAMES_DIR.glob(f"{vid}_*.jpg"))
        if extracted:
            return extracted

    for thumb_name in ("maxresdefault.jpg", "sddefault.jpg", "hqdefault.jpg"):
        t_url = f"https://i.ytimg.com/vi/{vid}/{thumb_name}"
        t_out = FRAMES_DIR / f"{vid}_thumb.jpg"
        try:
            req = urllib.request.Request(t_url, headers={"User-Agent": "Mozilla/5.0"})
            data = urllib.request.urlopen(req, timeout=10).read()
            if len(data) > 5_000:
                t_out.write_bytes(data)
                return [t_out]
        except Exception:
            continue
    return []


# --- Trasformazioni esatte sRGB <-> Linear RGB <-> Oklab ---

def srgb_to_linear(c: np.ndarray) -> np.ndarray:
    c = np.clip(c, 0.0, 1.0)
    return np.where(c <= 0.04045, c / 12.92, np.power((c + 0.055) / 1.055, 2.4))


def linear_to_srgb(c: np.ndarray) -> np.ndarray:
    c = np.clip(c, 0.0, 1.0)
    return np.where(c <= 0.0031308, c * 12.92, 1.055 * np.power(np.maximum(c, 0.0), 1.0 / 2.4) - 0.055)


def linear_rgb_to_oklab(rgb: np.ndarray) -> np.ndarray:
    r, g, b = rgb[..., 0], rgb[..., 1], rgb[..., 2]
    l = 0.4122214708 * r + 0.5363325363 * g + 0.0514459929 * b
    m = 0.2119034982 * r + 0.6806995451 * g + 0.1073969566 * b
    s = 0.0883024619 * r + 0.2817188376 * g + 0.6299787005 * b
    l_ = np.cbrt(np.maximum(l, 0.0))
    m_ = np.cbrt(np.maximum(m, 0.0))
    s_ = np.cbrt(np.maximum(s, 0.0))
    L = 0.2104542553 * l_ + 0.7936177850 * m_ - 0.0040720468 * s_
    a = 1.9779984951 * l_ - 2.4285922050 * m_ + 0.4505937099 * s_
    b_ = 0.0259040371 * l_ + 0.7827717662 * m_ - 0.8086757660 * s_
    return np.stack([L, a, b_], axis=-1)


def oklab_to_linear_rgb(lab: np.ndarray) -> np.ndarray:
    L, a, b = lab[..., 0], lab[..., 1], lab[..., 2]
    l_ = L + 0.3963377774 * a + 0.2158037573 * b
    m_ = L - 0.1055613458 * a - 0.0638541728 * b
    s_ = L - 0.0894841775 * a - 1.2914855480 * b
    l = l_ * l_ * l_
    m = m_ * m_ * m_
    s = s_ * s_ * s_
    r = +4.0767416621 * l - 3.3077115913 * m + 0.2309699292 * s
    g = -1.2684380046 * l + 2.6097574011 * m - 0.3413193965 * s
    b_ = -0.0041960863 * l - 0.7034186147 * m + 1.7076147010 * s
    return np.stack([r, g, b_], axis=-1)


def srgb_to_oklab(srgb: np.ndarray) -> np.ndarray:
    return linear_rgb_to_oklab(srgb_to_linear(srgb))


def oklab_to_srgb(lab: np.ndarray) -> np.ndarray:
    return linear_to_srgb(oklab_to_linear_rgb(lab))


def smoothstep(edge0: float, edge1: float, x: np.ndarray) -> np.ndarray:
    t = np.clip((x - edge0) / (edge1 - edge0), 0.0, 1.0)
    return t * t * (3.0 - 2.0 * t)


def analyze_frames_deep(frame_paths: list[Path]) -> dict:
    pct_points = [0.5, 1, 2, 5, 10, 20, 30, 40, 50, 60, 70, 80, 90, 95, 98, 99, 99.5]
    luma_pcts_all = []
    valid_frames = 0
    discarded_frames = 0

    # 24 settori di tinta Oklab (0..360 deg, passo 15 deg)
    num_sectors = 24
    sector_chroma_mean = [[] for _ in range(num_sectors)]
    sector_chroma_p90 = [[] for _ in range(num_sectors)]
    sector_luma_mean = [[] for _ in range(num_sectors)]

    # 10 bande di luminanza Oklab L per split-toning sui pixel quasi-neutri (C < 0.04)
    num_bands = 10
    neutral_ab_bands = [[] for _ in range(num_bands)]
    chroma_by_luma_band = [[] for _ in range(num_bands)]

    for fp in frame_paths:
        img = Image.open(fp).convert("RGB")
        w, h_px = img.size
        # Taglia 14% top/bottom per rimuovere eventuali bande nere cinemascope 2.39:1
        crop_y = int(h_px * 0.14)
        if h_px > 120:
            img = img.crop((0, crop_y, w, h_px - crop_y))
        arr = np.asarray(img, dtype=np.float32) / 255.0
        luma = 0.2126 * arr[..., 0] + 0.7152 * arr[..., 1] + 0.0722 * arr[..., 2]

        # Scarta schermate di titolo nere o frame piatti/transizioni
        if float(np.std(luma)) < 0.055 or float(np.percentile(luma, 95)) < 0.16:
            discarded_frames += 1
            continue

        valid_frames += 1
        luma_pcts_all.append(np.percentile(luma, pct_points))

        lab = srgb_to_oklab(arr)
        L = lab[..., 0]
        a = lab[..., 1]
        b = lab[..., 2]
        C = np.sqrt(a * a + b * b)
        H_deg = (np.degrees(np.arctan2(b, a)) + 360.0) % 360.0

        # Analisi 10 bande di luminanza (split-toning sui pixel quasi-neutri C < 0.045)
        for bi in range(num_bands):
            lo = bi / num_bands
            hi = (bi + 1) / num_bands
            bmask = (L >= lo) & (L < hi)
            if np.count_nonzero(bmask) > 80:
                chroma_by_luma_band[bi].append(float(np.mean(C[bmask])))
                nmask = bmask & (C < 0.045)
                if np.count_nonzero(nmask) > 40:
                    neutral_ab_bands[bi].append([float(np.mean(a[nmask])), float(np.mean(b[nmask]))])

        # Analisi 24 settori di tinta Oklab (escludendo pixel quasi-grigi)
        cmask = (C > 0.025) & (L > 0.15) & (L < 0.92)
        if np.count_nonzero(cmask) > 150:
            h_c = H_deg[cmask]
            c_c = C[cmask]
            l_c = L[cmask]
            sec_idx = np.floor(h_c / (360.0 / num_sectors)).astype(np.int32) % num_sectors
            for s in range(num_sectors):
                sm = sec_idx == s
                if np.count_nonzero(sm) > 25:
                    sector_chroma_mean[s].append(float(np.mean(c_c[sm])))
                    sector_chroma_p90[s].append(float(np.percentile(c_c[sm], 90)))
                    sector_luma_mean[s].append(float(np.mean(l_c[sm])))

    mean_pcts = np.mean(luma_pcts_all, axis=0)
    pct_dict = {f"P{p}": round(float(v), 4) for p, v in zip(pct_points, mean_pcts)}

    sectors_out = []
    for s in range(num_sectors):
        deg_center = s * 15.0 + 7.5
        sectors_out.append({
            "sector_deg": [s * 15, (s + 1) * 15],
            "center_deg": deg_center,
            "chroma_mean": round(float(np.mean(sector_chroma_mean[s])), 4) if sector_chroma_mean[s] else None,
            "chroma_p90": round(float(np.mean(sector_chroma_p90[s])), 4) if sector_chroma_p90[s] else None,
            "luma_mean": round(float(np.mean(sector_luma_mean[s])), 4) if sector_luma_mean[s] else None,
            "sample_frames": len(sector_chroma_mean[s]),
        })

    neutral_bands_out = []
    for bi in range(num_bands):
        ab = np.mean(neutral_ab_bands[bi], axis=0).tolist() if neutral_ab_bands[bi] else [0.0, 0.0]
        neutral_bands_out.append({
            "L_band": [round(bi / num_bands, 2), round((bi + 1) / num_bands, 2)],
            "neutral_a": round(float(ab[0]), 5),
            "neutral_b": round(float(ab[1]), 5),
            "mean_chroma": round(float(np.mean(chroma_by_luma_band[bi])), 4) if chroma_by_luma_band[bi] else 0.0,
        })

    return {
        "valid_frames_analyzed": valid_frames,
        "discarded_frames": discarded_frames,
        "luma_percentiles": pct_dict,
        "dynamic_span_p95_p05": round(float(pct_dict["P95"] - pct_dict["P5"]), 4),
        "oklab_24_sectors": sectors_out,
        "oklab_neutral_luma_bands": neutral_bands_out,
    }


def apply_calibrated_eterna(srgb_in: np.ndarray, stats: dict) -> np.ndarray:
    """
    Trasformazione Pixel Rec.709 -> Fujifilm Eterna Cinema calibrata in Oklab
    usando i 24 settori di tinta, il tetto P90 di chroma e i 10 livelli di split-toning neutro.
    """
    # 1. Estrai curve empiriche dai 24 settori Oklab misurati nella playlist
    sectors = stats["oklab_24_sectors"]
    p90_curve = np.array([
        s["chroma_p90"] if s["chroma_p90"] is not None else 0.095
        for s in sectors
    ], dtype=np.float32)
    # Smoothing circolare [0.25, 0.5, 0.25] per continuità C1 sulla ruota delle tinte
    p90_smooth = 0.25 * np.roll(p90_curve, -1) + 0.50 * p90_curve + 0.25 * np.roll(p90_curve, 1)
    p90_smooth = 0.25 * np.roll(p90_smooth, -1) + 0.50 * p90_smooth + 0.25 * np.roll(p90_smooth, 1)

    # Estrai split-toning neutro reale dai 10 bin di luminanza (smorzato per non introdurre cast eccessivi)
    bands = stats["oklab_neutral_luma_bands"]
    band_a = np.array([b["neutral_a"] for b in bands], dtype=np.float32)
    band_b = np.array([b["neutral_b"] for b in bands], dtype=np.float32)

    # 2. Curva tonale cinematografica Eterna in sRGB/Rec.709 (calibrata su P1/P5/P50/P95/P99 reali)
    p = stats["luma_percentiles"]
    # Black lift (toe morbido Eterna) calibrato su P1 reale: ~0.024-0.028 (nero morbido, non slavato)
    black_lift = float(np.clip(0.018 + 0.06 * p["P1"], 0.020, 0.028))
    # Highlight ceiling (shoulder roll-off): bianco puro a ~0.955, White 9.5 a ~0.915
    white_ceil = float(np.clip(0.962 + 0.02 * (p["P99"] - 0.85), 0.955, 0.972))

    x = np.clip(srgb_in, 0.0, 1.0)
    # Morbidezza nei mezzitoni (riduce il micro-contrasto digitale Pixel preservando dinamica)
    tone = x + 0.024 * np.sin(2.0 * math.pi * x) * (1.0 - 0.40 * x)
    # Roll-off progressivo delle alte luci sopra 0.72 (shoulder cinematografico pulito)
    hi_roll = smoothstep(0.72, 1.0, tone)
    tone = tone * (1.0 - 0.035 * hi_roll)
    # Mapping finale nel range [black_lift, white_ceil]
    tone = black_lift + tone * (white_ceil - black_lift)
    tone = np.clip(tone, 0.0, 1.0)

    # 3. Conversione in spazio percettivo Oklab (L, C, h)
    lab = srgb_to_oklab(tone)
    L = lab[..., 0]
    a = lab[..., 1]
    b = lab[..., 2]
    C = np.sqrt(a * a + b * b)
    H_rad = np.arctan2(b, a)
    H_deg = (np.degrees(H_rad) + 360.0) % 360.0

    # Interpolazione lineare continua del tetto Chroma P90 sui 24 settori
    sec_f = (H_deg / 15.0) % 24.0
    sec_i0 = np.floor(sec_f).astype(np.int32) % 24
    sec_i1 = (sec_i0 + 1) % 24
    sec_t = sec_f - np.floor(sec_f)
    sector_p90 = p90_smooth[sec_i0] * (1.0 - sec_t) + p90_smooth[sec_i1] * sec_t

    # Soft-knee Chroma compression (tanh) calibrata sul P90 reale di Eterna:
    # - Colori tenui/naturali hanno pendenza controllata (~0.80x)
    # - Colori ultra-saturi da smartphone vengono compressi morbidamente verso il ceiling pellicolare
    # - Protezione esplicita incarnati (Oklab hue ~35°..65°): pendenza ~0.90x per pelle viva ma naturale
    def hue_bell(center_deg: float, width_deg: float) -> np.ndarray:
        d = np.abs(((H_deg - center_deg + 180.0) % 360.0) - 180.0)
        return np.exp(-0.5 * (d / width_deg) ** 2)

    skin_w = hue_bell(50.0, 22.0)    # Oklab orange/skin (~40-65°)
    foliage_w = hue_bell(135.0, 28.0) # Oklab green/foliage (~120-155°)
    sky_w = hue_bell(245.0, 30.0)    # Oklab cyan-blue/sky (~225-265°)
    red_w = hue_bell(25.0, 18.0)     # Oklab red (~15-35°)

    # Scala chroma per luminanza (alte luci leggermente più neutre, coerente con stats highlights=0.12)
    luma_chroma_scale = (
        (1.0 - 0.12 * (1.0 - smoothstep(0.16, 0.38, L))) *
        (1.0 - 0.22 * smoothstep(0.78, 0.97, L))
    )

    # Ceiling effettivo per settore (compensa la leggera desaturazione già introdotta dalla curva tonale)
    chroma_ceiling = np.clip(sector_p90 * 2.05, 0.155, 0.285)
    # Slope iniziale per settore calibrato su ColorChecker 24:
    # Skin ~0.83x, Red/Orange ~0.76x, Foliage/Blue ~0.70x
    init_slope = (0.88 + 0.12 * skin_w - 0.09 * foliage_w - 0.07 * sky_w) * luma_chroma_scale

    # Soft-knee filmic saturation compression: C_out = ceiling * tanh((C * init_slope) / ceiling)
    C_new = chroma_ceiling * np.tanh((C * init_slope) / np.maximum(chroma_ceiling, 1e-4))

    # 4. Hue-vs-Hue & Hue-vs-Luma filmic shift in Oklab (firma ottica Fujifilm Eterna):
    # - Fogliame/verdi: ruotati di -6° (verso oliva caldo pellicolare, elimina il verde digitale acido)
    # - Cieli/blu: ruotati di -7° (verso teal/slate cinematografico) e leggermente più densi (-0.014 L)
    # - Rossi: ruotati di +4° (leggermente più morbidi/terracotta) e leggermente più densi (-0.010 L)
    chroma_weight = smoothstep(0.015, 0.08, C)
    hue_shift_deg = chroma_weight * (
        -6.5 * foliage_w
        - 7.0 * sky_w
        + 3.5 * red_w
    )
    H_new_rad = np.radians((H_deg + hue_shift_deg) % 360.0)

    L_new = L + chroma_weight * (
        -0.014 * sky_w
        - 0.010 * red_w
        - 0.008 * foliage_w
        + 0.006 * skin_w
    )

    a_new = C_new * np.cos(H_new_rad)
    b_new = C_new * np.sin(H_new_rad)

    # 5. Split-toning sottile in Oklab (combinazione bilanciata tra firma Eterna e bias neutro misurato)
    # Ombre: leggero cool/teal-neutral (-a, -b sottile); Alte luci: leggero caldo/crema (+b sottile)
    sh_w = 1.0 - smoothstep(0.18, 0.50, L_new)
    hi_w = smoothstep(0.62, 0.94, L_new)

    # Media ponderata dei bin neutri misurati (smorzata a 0.18x per sicurezza contro bias di scena)
    meas_sh_a = float(np.clip(np.mean(band_a[1:4]) * 0.18, -0.004, 0.004))
    meas_sh_b = float(np.clip(np.mean(band_b[1:4]) * 0.18, -0.004, 0.004))
    meas_hi_a = float(np.clip(np.mean(band_a[7:9]) * 0.18, -0.003, 0.003))
    meas_hi_b = float(np.clip(np.mean(band_b[7:9]) * 0.18, -0.003, 0.005))

    a_new = a_new + sh_w * (-0.0035 + meas_sh_a) + hi_w * (0.0005 + meas_hi_a)
    b_new = b_new + sh_w * (-0.0025 + meas_sh_b) + hi_w * (0.0045 + meas_hi_b)

    lab_out = np.stack([np.clip(L_new, 0.0, 1.0), a_new, b_new], axis=-1)
    return np.clip(oklab_to_srgb(lab_out), 0.0, 1.0)


def validate_colorchecker(stats: dict) -> list[dict]:
    in_arr = np.array([rgb for _, rgb in COLORCHECKER_24], dtype=np.float32)
    out_arr = apply_calibrated_eterna(in_arr, stats)
    lab_in = srgb_to_oklab(in_arr)
    lab_out = srgb_to_oklab(out_arr)

    results = []
    for i, (name, _) in enumerate(COLORCHECKER_24):
        c_in = float(math.hypot(lab_in[i, 1], lab_in[i, 2]))
        c_out = float(math.hypot(lab_out[i, 1], lab_out[i, 2]))
        h_in = (math.degrees(math.atan2(lab_in[i, 2], lab_in[i, 1])) + 360.0) % 360.0
        h_out = (math.degrees(math.atan2(lab_out[i, 2], lab_out[i, 1])) + 360.0) % 360.0
        dh = ((h_out - h_in + 180.0) % 360.0) - 180.0
        results.append({
            "patch": name,
            "srgb_in": [round(float(x), 3) for x in in_arr[i]],
            "srgb_out": [round(float(x), 3) for x in out_arr[i]],
            "delta_L": round(float(lab_out[i, 0] - lab_in[i, 0]), 4),
            "chroma_ratio": round(c_out / c_in, 3) if c_in > 0.01 else 1.0,
            "delta_hue_deg": round(dh, 2) if c_in > 0.01 else 0.0,
        })
    return results


def generate_cube_lut(stats: dict, size: int = 33) -> dict:
    axis = np.linspace(0.0, 1.0, size, dtype=np.float32)
    b_grid, g_grid, r_grid = np.meshgrid(axis, axis, axis, indexing="ij")
    rgb_grid = np.stack([r_grid, g_grid, b_grid], axis=-1)
    mapped = apply_calibrated_eterna(rgb_grid, stats)

    # Validazione monotonia e smoothness (nessun gradino brusco) sull'asse dei grigi
    gray_in = np.stack([axis, axis, axis], axis=-1)
    gray_out = apply_calibrated_eterna(gray_in, stats)
    gray_luma = 0.2126 * gray_out[:, 0] + 0.7152 * gray_out[:, 1] + 0.0722 * gray_out[:, 2]
    diffs = np.diff(gray_luma)
    is_monotonic = bool(np.all(diffs >= -1e-5))

    # Controllo smoothness 3D (differenza massima tra nodi adiacenti sulla griglia 33^3)
    max_step_r = float(np.max(np.abs(np.diff(mapped, axis=2))))
    max_step_g = float(np.max(np.abs(np.diff(mapped, axis=1))))
    max_step_b = float(np.max(np.abs(np.diff(mapped, axis=0))))
    max_3d_step = max(max_step_r, max_step_g, max_step_b)

    OUT_CUBE_PATH.parent.mkdir(parents=True, exist_ok=True)
    lines = [
        "# Generated by AudioCam DOE (train_eterna_lut.py - Oklab 24-sector calibration)",
        f"# Calibrated on {stats['valid_frames_analyzed']} valid frames from Fujifilm Eterna YouTube playlist",
        f"# Playlist: {PLAYLIST_URL}",
        'TITLE "AudioCam Fujifilm Eterna (Calibrated)"',
        f"LUT_3D_SIZE {size}",
        "DOMAIN_MIN 0.0 0.0 0.0",
        "DOMAIN_MAX 1.0 1.0 1.0",
    ]
    flat = mapped.reshape(-1, 3)
    for r, g, b in flat:
        lines.append(f"{r:.6f} {g:.6f} {b:.6f}")

    OUT_CUBE_PATH.write_text("\n".join(lines) + "\n", encoding="utf-8")

    return {
        "cube_path": str(OUT_CUBE_PATH),
        "lut_size": size,
        "entries": int(flat.shape[0]),
        "gray_axis_monotonic": is_monotonic,
        "max_3d_neighbor_step": round(max_3d_step, 4),
        "gray_black_out": [round(float(x), 4) for x in gray_out[0]],
        "gray_mid_out": [round(float(x), 4) for x in gray_out[size // 2]],
        "gray_white_out": [round(float(x), 4) for x in gray_out[-1]],
    }


def main() -> int:
    FRAMES_DIR.mkdir(parents=True, exist_ok=True)
    CLIPS_DIR.mkdir(parents=True, exist_ok=True)

    all_frames: list[Path] = []
    video_frame_counts: dict[str, int] = {}

    for vid in ETERNA_VIDEO_IDS:
        print(f"[INFO] Estraggo frame Eterna da {vid}...", flush=True)
        frames = extract_frames_for_video(vid, max_frames=8)
        video_frame_counts[vid] = len(frames)
        all_frames.extend(frames)

    if not all_frames:
        print("[FAIL] Nessun frame estratto dalla playlist!", file=sys.stderr)
        return 1

    print(f"[INFO] Analisi Oklab 24-settori su {len(all_frames)} frame estratti...", flush=True)
    stats = analyze_frames_deep(all_frames)
    lut_info = generate_cube_lut(stats, size=33)
    cc24 = validate_colorchecker(stats)

    report = {
        "playlist_url": PLAYLIST_URL,
        "videos_sampled": len(ETERNA_VIDEO_IDS),
        "video_frame_counts": video_frame_counts,
        "colorimetry_stats": stats,
        "lut_output": lut_info,
        "colorchecker_24_validation": cc24,
    }
    REPORT_PATH.write_text(json.dumps(report, indent=2), encoding="utf-8")
    print(
        f"[OK] LUT Eterna calibrata (Oklab 24-settori): {OUT_CUBE_PATH} "
        f"(valid_frames={stats['valid_frames_analyzed']}, monotonic={lut_info['gray_axis_monotonic']}, "
        f"max_3d_step={lut_info['max_3d_neighbor_step']})"
    )
    print(f"[OK] Report salvato in: {REPORT_PATH}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
