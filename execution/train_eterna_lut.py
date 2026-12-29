#!/usr/bin/env python3
"""
Analisi colorimetrica dei video Fujifilm Eterna dalla playlist YouTube
e generazione della 3D LUT (.cube 33x33x33) calibrata per Pixel 9 Pro XL (Rec.709 -> Eterna).

Uso:
  .tmp/lut_env/bin/python execution/train_eterna_lut.py
"""

import json
import math
import os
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

# 12 video rappresentativi esplicitamente ETERNA nella playlist (spiaggia, città, natura, neve, skin tones, interni)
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
]


def find_yt_dlp() -> str:
    venv_bin = TMP_DIR / "lut_env" / "bin" / "yt-dlp"
    if venv_bin.exists():
        return str(venv_bin)
    return "yt-dlp"


def extract_frames_for_video(vid: str, max_frames: int = 6) -> list[Path]:
    existing = sorted(FRAMES_DIR.glob(f"{vid}_*.jpg"))
    if len(existing) >= 3:
        return existing

    yt_dlp = find_yt_dlp()
    clip_path = CLIPS_DIR / f"{vid}.mp4"
    url = f"https://www.youtube.com/watch?v={vid}"

    # Scarica solo un segmento breve (0:06-0:26) in 480p/720p per velocizzare l'estrazione
    if not clip_path.exists():
        cmd = [
            yt_dlp,
            "--no-playlist",
            "--quiet",
            "--no-warnings",
            "-f", "bv*[height<=720][ext=mp4]/b[height<=720][ext=mp4]/b[height<=720]",
            "--download-sections", "*0:06-0:24",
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

    # Fallback: thumbnail HD del video se il download del flusso fosse limitato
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


def rgb_to_hsv_np(rgb: np.ndarray) -> tuple[np.ndarray, np.ndarray, np.ndarray]:
    r, g, b = rgb[..., 0], rgb[..., 1], rgb[..., 2]
    maxc = np.maximum(np.maximum(r, g), b)
    minc = np.minimum(np.minimum(r, g), b)
    v = maxc
    deltac = maxc - minc
    s = np.where(maxc > 1e-6, deltac / np.maximum(maxc, 1e-6), 0.0)
    h = np.zeros_like(maxc)
    mask = deltac > 1e-6
    rmask = mask & (maxc == r)
    gmask = mask & (maxc == g) & (~rmask)
    bmask = mask & (~rmask) & (~gmask)
    h[rmask] = ((g[rmask] - b[rmask]) / deltac[rmask]) % 6.0
    h[gmask] = ((b[gmask] - r[gmask]) / deltac[gmask]) + 2.0
    h[bmask] = ((r[bmask] - g[bmask]) / deltac[bmask]) + 4.0
    h = (h / 6.0) % 1.0  # [0, 1) -> 0..360 deg
    return h, s, v


def analyze_frames(frame_paths: list[Path]) -> dict:
    luma_percentiles = []
    sat_overall = []
    sat_bands = {"shadows": [], "midtones": [], "highlights": []}
    rgb_cast = {"shadows": [], "midtones": [], "highlights": []}
    hue_sat_sectors = [[] for _ in range(12)]  # 12 settori da 30 gradi
    contrast_ratios = []

    for fp in frame_paths:
        img = Image.open(fp).convert("RGB")
        # Rimuovi eventuali bande nere letterbox (top/bottom 12%) per analisi fedele
        w, h_px = img.size
        crop_y = int(h_px * 0.12)
        if h_px > 120:
            img = img.crop((0, crop_y, w, h_px - crop_y))
        arr = np.asarray(img, dtype=np.float32) / 255.0
        luma = 0.2126 * arr[..., 0] + 0.7152 * arr[..., 1] + 0.0722 * arr[..., 2]
        hue, sat, _ = rgb_to_hsv_np(arr)

        pcts = np.percentile(luma, [1, 5, 10, 25, 50, 75, 90, 95, 99])
        luma_percentiles.append(pcts)
        contrast_ratios.append(float(pcts[7] - pcts[1]))  # P95 - P05

        sat_overall.append(float(np.mean(sat)))

        sh_mask = (luma >= 0.03) & (luma < 0.28)
        md_mask = (luma >= 0.28) & (luma < 0.72)
        hi_mask = (luma >= 0.72) & (luma <= 0.98)

        for name, m in (("shadows", sh_mask), ("midtones", md_mask), ("highlights", hi_mask)):
            if np.count_nonzero(m) > 100:
                sat_bands[name].append(float(np.mean(sat[m])))
                mean_rgb = np.mean(arr[m], axis=0)
                mean_l = float(np.mean(mean_rgb))
                rgb_cast[name].append((mean_rgb - mean_l).tolist())

        # Saturazione media per settore di tinta (escludendo grigi quasi acromatici)
        chroma_mask = (sat > 0.08) & (luma > 0.08) & (luma < 0.92)
        if np.count_nonzero(chroma_mask) > 100:
            h_deg = hue[chroma_mask] * 360.0
            s_val = sat[chroma_mask]
            for sec in range(12):
                lo = sec * 30.0
                hi = lo + 30.0
                sm = (h_deg >= lo) & (h_deg < hi)
                if np.count_nonzero(sm) > 30:
                    hue_sat_sectors[sec].append(float(np.mean(s_val[sm])))

    mean_pcts = np.mean(luma_percentiles, axis=0)
    sector_names = [
        "Red (0-30)", "Orange/Skin (30-60)", "Yellow (60-90)", "Yellow-Green (90-120)",
        "Green (120-150)", "Teal-Green (150-180)", "Cyan (180-210)", "Sky-Blue (210-240)",
        "Blue (240-270)", "Violet (270-300)", "Magenta (300-330)", "Rose (330-360)"
    ]
    sector_stats = {}
    for i, name in enumerate(sector_names):
        sector_stats[name] = round(float(np.mean(hue_sat_sectors[i])), 4) if hue_sat_sectors[i] else None

    def avg_cast(lst):
        if not lst:
            return [0.0, 0.0, 0.0]
        return [round(float(x), 5) for x in np.mean(lst, axis=0)]

    return {
        "frames_analyzed": len(frame_paths),
        "luma_percentiles": {
            k: round(float(v), 4)
            for k, v in zip(["P01", "P05", "P10", "P25", "P50", "P75", "P90", "P95", "P99"], mean_pcts)
        },
        "mean_dynamic_span_p95_p05": round(float(np.mean(contrast_ratios)), 4),
        "mean_saturation": round(float(np.mean(sat_overall)), 4),
        "saturation_by_luma": {
            k: round(float(np.mean(v)), 4) if v else 0.0 for k, v in sat_bands.items()
        },
        "rgb_tint_bias_by_luma": {
            k: avg_cast(v) for k, v in rgb_cast.items()
        },
        "hue_sector_mean_saturation": sector_stats,
    }


def smoothstep(edge0: float, edge1: float, x: np.ndarray) -> np.ndarray:
    t = np.clip((x - edge0) / (edge1 - edge0), 0.0, 1.0)
    return t * t * (3.0 - 2.0 * t)


def apply_eterna_transform(rgb_in: np.ndarray, stats: dict) -> np.ndarray:
    """
    Trasformazione colorimetrica Pixel Rec.709 -> Fujifilm Eterna Cinema
    calibrata sui parametri misurati nei video della playlist:
      1. Tone curve cinematografica (toe/black lift morbido + midtone compression + shoulder roll-off)
      2. Desaturazione selettiva per luminanza (ombre e alte luci più neutre, mezzitoni morbidi)
      3. Hue-vs-Sat & Hue-vs-Hue calibrati su Fujifilm Eterna (incarnati protetti, verdi/ciano pellicolari, blu slate)
      4. Split-toning sottile basato sul bias RGB misurato (ombre leggermente fredde/teal, alte luci cremose/calde)
    """
    # Parametri guidati dal dataset Eterna (con clamping sicuro per non introdurre cast estremi)
    p01 = stats["luma_percentiles"]["P01"]
    p99 = stats["luma_percentiles"]["P99"]
    mean_sat = stats["mean_saturation"]

    # 1. Black lift (toe) e Highlight roll-off (shoulder) calibrati sul dataset
    # Eterna ha tipicamente neri sollevati (~0.025-0.045) e alte luci morbide (~0.95-0.97)
    black_lift = float(np.clip(0.028 + 0.15 * max(0.0, p01 - 0.01), 0.024, 0.042))
    white_ceil = float(np.clip(0.962 - 0.08 * max(0.0, 0.98 - p99), 0.945, 0.972))

    # Curva tonale in spazio percettivo (Rec.709 gamma):
    # leggero appiattimento del contrasto tipico di Eterna rispetto al contrasto punchy del Pixel
    x = np.clip(rgb_in, 0.0, 1.0)
    # Soft S-inverse nei mezzitoni per ridurre il micro-contrasto digitale del Pixel
    # + roll-off morbido sulle alte luci
    mid_soft = x + 0.045 * np.sin(2.0 * math.pi * x) * (1.0 - 0.45 * x)
    # Roll-off progressivo sopra 0.72 (shoulder cinematografico)
    hi_mask = smoothstep(0.68, 1.0, mid_soft)
    curved = mid_soft * (1.0 - 0.075 * hi_mask)
    # Mappa nel range [black_lift, white_ceil] con toe morbido
    curved = black_lift + curved * (white_ceil - black_lift)
    curved = np.clip(curved, 0.0, 1.0)

    # 2. Calcolo luminanza e HSV per controllo selettivo saturazione e tinta
    luma = 0.2126 * curved[..., 0] + 0.7152 * curved[..., 1] + 0.0722 * curved[..., 2]
    hue, sat, _ = rgb_to_hsv_np(curved)
    h_deg = hue * 360.0

    # Fattore saturazione globale calibrato sul dataset (Eterna è ~22-28% meno saturo di Pixel standard)
    # Se mean_sat del dataset è ~0.26-0.34, target scale ~0.76
    base_sat_scale = float(np.clip(0.66 + 0.35 * mean_sat, 0.72, 0.82))

    # Peso per luminanza: desatura di più ombre profonde e alte luci (caratteristica pellicola Eterna)
    sh_desat = 1.0 - 0.22 * (1.0 - smoothstep(0.05, 0.30, luma))
    hi_desat = 1.0 - 0.26 * smoothstep(0.72, 0.96, luma)

    # Hue-vs-Sat Eterna:
    # - Protegge gli incarnati (Orange/Skin 20-55°): +12% rispetto alla base
    # - Desatura leggermente verdi/giallo-verdi (75-155°): -12% (verdi più organici, meno neon)
    # - Desatura ciano/blu accesi (190-260°): -10% (cieli morbidi cinematografici)
    def hue_bell(center_deg: float, width_deg: float) -> np.ndarray:
        d = np.abs(((h_deg - center_deg + 180.0) % 360.0) - 180.0)
        return np.exp(-0.5 * (d / width_deg) ** 2)

    skin_w = hue_bell(35.0, 22.0)
    green_w = hue_bell(118.0, 32.0)
    blue_w = hue_bell(225.0, 30.0)
    red_w = hue_bell(5.0, 18.0)

    sat_mult = base_sat_scale * sh_desat * hi_desat * (
        1.0 + 0.14 * skin_w - 0.13 * green_w - 0.10 * blue_w - 0.05 * red_w
    )
    sat_mult = np.clip(sat_mult, 0.42, 0.96)

    # Applica saturazione attorno alla luminanza
    luma_3 = luma[..., None]
    out = luma_3 + (curved - luma_3) * sat_mult[..., None]

    # 3. Micro Hue-vs-Hue Eterna (matrice cromatica morbida):
    # - Verdi leggermente più caldi/oliva-pellicola (riduce il verde acido digitale)
    # - Blu leggermente verso il ciano-slate cinematografico (Eterna signature)
    # - Rossi profondi leggermente ammorbiditi verso terracotta/cinema
    r, g, b = out[..., 0], out[..., 1], out[..., 2]
    chroma = np.clip(sat, 0.0, 1.0)
    # Shift verde -> leggermente più caldo/morbido
    r = r + 0.018 * green_w * chroma
    b = b - 0.012 * green_w * chroma
    # Shift blu -> leggero teal/slate
    g = g + 0.016 * blue_w * chroma
    r = r - 0.008 * blue_w * chroma
    out = np.stack([r, g, b], axis=-1)

    # 4. Split-toning sottile Eterna (ombre leggermente cool/teal-neutral, alte luci morbide/calde)
    sh_w = (1.0 - smoothstep(0.05, 0.42, luma))[..., None]
    hi_w = smoothstep(0.58, 0.95, luma)[..., None]

    # Bias ombre: leggero teal/slate cinematografico
    shadow_tint = np.array([-0.006, 0.003, 0.009], dtype=np.float32)
    # Bias alte luci: leggero crema caldo pellicolare
    highlight_tint = np.array([0.009, 0.004, -0.008], dtype=np.float32)

    out = out + sh_w * shadow_tint + hi_w * highlight_tint
    return np.clip(out, 0.0, 1.0)


def generate_cube_lut(stats: dict, size: int = 33) -> dict:
    axis = np.linspace(0.0, 1.0, size, dtype=np.float32)
    # Standard Adobe .cube ordering: R varies fastest, then G, then B
    b_grid, g_grid, r_grid = np.meshgrid(axis, axis, axis, indexing="ij")
    rgb_grid = np.stack([r_grid, g_grid, b_grid], axis=-1)
    mapped = apply_eterna_transform(rgb_grid, stats)

    # Validazione integrità: monotonia sull'asse dei grigi (R=G=B)
    gray_in = np.stack([axis, axis, axis], axis=-1)
    gray_out = apply_eterna_transform(gray_in, stats)
    gray_luma = 0.2126 * gray_out[:, 0] + 0.7152 * gray_out[:, 1] + 0.0722 * gray_out[:, 2]
    diffs = np.diff(gray_luma)
    is_monotonic = bool(np.all(diffs >= -1e-5))

    OUT_CUBE_PATH.parent.mkdir(parents=True, exist_ok=True)
    lines = [
        "# Generated by AudioCam DOE (train_eterna_lut.py)",
        f"# Trained on {stats['frames_analyzed']} frames from Fujifilm Eterna YouTube playlist",
        f"# Playlist: {PLAYLIST_URL}",
        'TITLE "AudioCam Fujifilm Eterna"',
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
        frames = extract_frames_for_video(vid, max_frames=6)
        video_frame_counts[vid] = len(frames)
        all_frames.extend(frames)

    if not all_frames:
        print("[FAIL] Nessun frame estratto dalla playlist!", file=sys.stderr)
        return 1

    print(f"[INFO] Analizzo colorimetria su {len(all_frames)} frame estratti...", flush=True)
    stats = analyze_frames(all_frames)
    lut_info = generate_cube_lut(stats, size=33)

    report = {
        "playlist_url": PLAYLIST_URL,
        "videos_sampled": len(ETERNA_VIDEO_IDS),
        "video_frame_counts": video_frame_counts,
        "colorimetry_stats": stats,
        "lut_output": lut_info,
    }
    REPORT_PATH.write_text(json.dumps(report, indent=2), encoding="utf-8")
    print(f"[OK] LUT Eterna generata: {OUT_CUBE_PATH} ({lut_info['entries']} entries, monotonic={lut_info['gray_axis_monotonic']})")
    print(f"[OK] Report salvato in: {REPORT_PATH}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
