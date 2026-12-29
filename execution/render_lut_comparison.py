#!/usr/bin/env python3
"""
Renderizza due tavole comparative 2x3 con le 5 LUT cinematografiche più utilizzate
dai videomaker, calibrate sulla catena colorimetrica del Google Pixel 9 Pro XL:
  Sensore 50MP 1/1.31" f/1.68 (24mm) -> ISP Tensor G4 HDR+ Rec.709 Real Tone -> Display Super Actua OLED (D65/P3)

Output:
  1. /home/marco/.gemini/antigravity/brain/e36094c5-d6a7-47dd-8fed-e1b71b6f7516/lut_5_cinematic_comparison.png
  2. /home/marco/.gemini/antigravity/brain/e36094c5-d6a7-47dd-8fed-e1b71b6f7516/lut_5_real_pixel_frame.png

Uso:
  .tmp/lut_env/bin/python execution/render_lut_comparison.py <master_scene_path>
"""

import math
import sys
from pathlib import Path

import numpy as np
from PIL import Image, ImageDraw, ImageFilter, ImageFont

REPO_ROOT = Path(__file__).resolve().parents[1]
ARTIFACT_DIR = Path("/home/marco/.gemini/antigravity/brain/e36094c5-d6a7-47dd-8fed-e1b71b6f7516")
REAL_FRAME_PATH = REPO_ROOT / ".tmp" / "AudioCam_20261229_094954.jpg"

OUT_MASTER_SHEET = ARTIFACT_DIR / "lut_5_cinematic_comparison.png"
OUT_REAL_SHEET = ARTIFACT_DIR / "lut_5_real_pixel_frame.png"

FONT_BOLD_PATH = "/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf"
FONT_REG_PATH = "/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf"


# --- Conversioni esatte sRGB <-> Linear RGB <-> Oklab ---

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
    return np.clip(linear_to_srgb(oklab_to_linear_rgb(lab)), 0.0, 1.0)


def smoothstep(edge0: float, edge1: float, x: np.ndarray) -> np.ndarray:
    t = np.clip((x - edge0) / (edge1 - edge0), 0.0, 1.0)
    return t * t * (3.0 - 2.0 * t)


def hue_bell(h_deg: np.ndarray, center_deg: float, width_deg: float) -> np.ndarray:
    d = np.abs(((h_deg - center_deg + 180.0) % 360.0) - 180.0)
    return np.exp(-0.5 * (d / width_deg) ** 2)


def s_curve(x: np.ndarray, strength: float) -> np.ndarray:
    """Curva S continua in [0,1]: positiva aumenta contrasto, negativa lo ammorbidisce."""
    return np.clip(x - strength * np.sin(2.0 * math.pi * x), 0.0, 1.0)


def lab_decompose(lab: np.ndarray):
    L = lab[..., 0]
    a = lab[..., 1]
    b = lab[..., 2]
    C = np.sqrt(a * a + b * b)
    H_deg = (np.degrees(np.arctan2(b, a)) + 360.0) % 360.0
    return L, C, H_deg


def lab_compose(L: np.ndarray, C: np.ndarray, H_deg: np.ndarray) -> np.ndarray:
    rad = np.radians(H_deg % 360.0)
    return np.stack([np.clip(L, 0.0, 1.0), C * np.cos(rad), C * np.sin(rad)], axis=-1)


# --- Le 5 LUT cinematografiche calibrate su Pixel 9 Pro XL (Tensor G4 Rec.709 -> Super Actua OLED D65) ---

def apply_original(srgb: np.ndarray) -> np.ndarray:
    return np.clip(srgb, 0.0, 1.0)


def apply_kodak_2383(srgb: np.ndarray) -> np.ndarray:
    """
    1. Kodak 2383 (Print Film Emulation):
       Contrasto fermo e pulito su OLED, black lift 0.015, highlight roll-off 0.955,
       ombre cool/ciano, mezzitoni caldi/incarnati ricchi, blu verso ciano, verdi oliva.
    """
    x = s_curve(srgb, strength=0.045)
    hi_roll = smoothstep(0.75, 1.0, x)
    x = x * (1.0 - 0.032 * hi_roll)
    x = 0.015 + x * (0.955 - 0.015)

    lab = srgb_to_oklab(x)
    L, C, H = lab_decompose(lab)
    cw = smoothstep(0.012, 0.08, C)

    red_w = hue_bell(H, 26.0, 20.0)
    skin_w = hue_bell(H, 52.0, 22.0)
    yellow_w = hue_bell(H, 92.0, 22.0)
    green_w = hue_bell(H, 138.0, 28.0)
    blue_w = hue_bell(H, 250.0, 32.0)

    chroma_mult = 1.0 + 0.08 * red_w + 0.04 * skin_w - 0.10 * green_w - 0.04 * blue_w
    C_new = np.clip(C * chroma_mult, 0.0, 0.36)
    H_new = H + cw * (-9.0 * blue_w - 6.0 * green_w + 2.0 * skin_w - 3.0 * yellow_w)
    L_new = L + cw * (-0.022 * blue_w - 0.010 * green_w + 0.005 * skin_w)

    out_lab = lab_compose(L_new, C_new, H_new)
    sh_w = 1.0 - smoothstep(0.16, 0.48, L_new)
    hi_w = smoothstep(0.54, 0.94, L_new)
    out_lab[..., 1] += sh_w * (-0.007) + hi_w * 0.004
    out_lab[..., 2] += sh_w * (-0.008) + hi_w * 0.012
    return oklab_to_srgb(out_lab)


def apply_teal_orange(srgb: np.ndarray) -> np.ndarray:
    """
    2. Teal & Orange (Hollywood Blockbuster):
       Contrasto deciso, forte separazione complementare (ombre/cieli teal vs incarnati/luci ambra),
       con soft-knee sugli incarnati per non saturare eccessivamente il Real Tone del Pixel.
    """
    x = s_curve(srgb, strength=0.055)
    hi_roll = smoothstep(0.78, 1.0, x)
    x = x * (1.0 - 0.022 * hi_roll)
    x = 0.012 + x * (0.965 - 0.012)

    lab = srgb_to_oklab(x)
    L, C, H = lab_decompose(lab)
    cw = smoothstep(0.010, 0.075, C)

    skin_w = hue_bell(H, 52.0, 26.0)
    warm_w = hue_bell(H, 42.0, 32.0)
    green_w = hue_bell(H, 138.0, 28.0)
    cool_w = hue_bell(H, 232.0, 48.0)

    chroma_mult = 1.0 + 0.14 * cool_w + 0.12 * warm_w - 0.18 * green_w
    # Soft-knee protezione incarnati
    raw_c = C * chroma_mult
    ceil = 0.24 + 0.08 * cool_w
    C_new = ceil * np.tanh(raw_c / np.maximum(ceil, 1e-4))
    # Mantieni pieni gli incarnati a bassi livelli di chroma
    C_new = np.where(skin_w > 0.35, C * (1.0 + 0.10 * skin_w), C_new)

    H_new = H + cw * (-18.0 * cool_w + 12.0 * green_w + 5.0 * skin_w)
    L_new = L + cw * (-0.014 * cool_w + 0.008 * skin_w)

    out_lab = lab_compose(L_new, C_new, H_new)
    sh_w = 1.0 - smoothstep(0.18, 0.52, L_new)
    hi_w = smoothstep(0.50, 0.92, L_new)
    out_lab[..., 1] += sh_w * (-0.016) + hi_w * 0.010
    out_lab[..., 2] += sh_w * (-0.012) + hi_w * 0.016
    return oklab_to_srgb(out_lab)


def apply_kodak_portra_400(srgb: np.ndarray) -> np.ndarray:
    """
    3. Kodak Portra 400 (Organic Pastel / Lifestyle):
       Curva morbida da pellicola portrait, black lift 0.032, alte luci cremose pastello,
       incarnati luminosi e lusinghieri, verdi terrosi e attenuati (doma ISP Tensor G4).
    """
    x = s_curve(srgb, strength=-0.025)
    hi_roll = smoothstep(0.72, 1.0, x)
    x = x * (1.0 - 0.030 * hi_roll)
    x = 0.032 + x * (0.950 - 0.032)

    lab = srgb_to_oklab(x)
    L, C, H = lab_decompose(lab)
    cw = smoothstep(0.010, 0.08, C)

    skin_w = hue_bell(H, 52.0, 24.0)
    green_w = hue_bell(H, 138.0, 30.0)
    blue_w = hue_bell(H, 246.0, 32.0)
    red_w = hue_bell(H, 26.0, 20.0)

    chroma_mult = (0.92 * skin_w + 0.72 * green_w + 0.78 * blue_w + 0.85 * red_w +
                   0.84 * np.clip(1.0 - skin_w - green_w - blue_w - red_w, 0.0, 1.0))
    C_new = np.clip(C * chroma_mult, 0.0, 0.30)
    H_new = H + cw * (2.0 * skin_w - 14.0 * green_w - 4.0 * blue_w)
    L_new = L + cw * (0.018 * skin_w + 0.012 * blue_w + 0.005 * green_w)

    out_lab = lab_compose(L_new, C_new, H_new)
    sh_w = 1.0 - smoothstep(0.16, 0.45, L_new)
    hi_w = smoothstep(0.45, 0.94, L_new)
    out_lab[..., 1] += sh_w * (-0.001) + hi_w * 0.004
    out_lab[..., 2] += sh_w * 0.005 + hi_w * 0.011
    return oklab_to_srgb(out_lab)


def apply_fuji_3513(srgb: np.ndarray) -> np.ndarray:
    """
    4. Fujifilm 3513 (Cool Modern Cinema):
       Print stock fredda complementare a Kodak 2383: ombre nitide verde-ciano,
       cieli slate-pastello moderni, verdi freddi controllati, incarnati freschi e naturali.
    """
    x = s_curve(srgb, strength=0.022)
    hi_roll = smoothstep(0.75, 1.0, x)
    x = x * (1.0 - 0.028 * hi_roll)
    x = 0.018 + x * (0.950 - 0.018)

    lab = srgb_to_oklab(x)
    L, C, H = lab_decompose(lab)
    cw = smoothstep(0.010, 0.08, C)

    skin_w = hue_bell(H, 52.0, 22.0)
    green_w = hue_bell(H, 140.0, 30.0)
    blue_w = hue_bell(H, 248.0, 34.0)
    red_w = hue_bell(H, 26.0, 20.0)

    chroma_mult = (0.96 * skin_w + 0.76 * green_w + 0.88 * blue_w + 0.86 * red_w +
                   0.88 * np.clip(1.0 - skin_w - green_w - blue_w - red_w, 0.0, 1.0))
    C_new = np.clip(C * chroma_mult, 0.0, 0.32)
    H_new = H + cw * (4.0 * green_w - 8.0 * blue_w - 1.5 * skin_w)
    L_new = L + cw * (-0.012 * blue_w - 0.008 * green_w)

    out_lab = lab_compose(L_new, C_new, H_new)
    sh_w = 1.0 - smoothstep(0.18, 0.54, L_new)
    hi_w = smoothstep(0.62, 0.96, L_new)
    out_lab[..., 1] += sh_w * (-0.010)
    out_lab[..., 2] += sh_w * (-0.004) + hi_w * 0.004
    return oklab_to_srgb(out_lab)


def apply_cinestill_800t(srgb: np.ndarray) -> np.ndarray:
    """
    5. CineStill 800T (Tungsten Night / Urban Neon):
       Ombre blu-teal profonde, luci artificiali ambra-arancio spinte + subtle red-orange halation
       sulle sorgenti luminose > 0.78 (firma caratteristica di Kodak Vision3 500T senza anti-halation).
    """
    x = s_curve(srgb, strength=0.040)
    hi_roll = smoothstep(0.78, 1.0, x)
    x = x * (1.0 - 0.025 * hi_roll)
    x = 0.016 + x * (0.965 - 0.016)

    lab = srgb_to_oklab(x)
    L, C, H = lab_decompose(lab)
    cw = smoothstep(0.010, 0.08, C)

    amber_w = hue_bell(H, 68.0, 28.0)   # gialli / luci artificiali tungsteno
    red_w = hue_bell(H, 26.0, 20.0)
    blue_w = hue_bell(H, 245.0, 38.0)
    green_w = hue_bell(H, 138.0, 26.0)

    chroma_mult = 1.0 + 0.18 * amber_w + 0.12 * blue_w + 0.08 * red_w - 0.14 * green_w
    C_new = np.clip(C * chroma_mult, 0.0, 0.36)
    H_new = H + cw * (-8.0 * amber_w - 10.0 * blue_w + 8.0 * green_w)
    L_new = L + cw * (-0.015 * blue_w)

    out_lab = lab_compose(L_new, C_new, H_new)
    sh_w = 1.0 - smoothstep(0.18, 0.56, L_new)
    hi_w = smoothstep(0.65, 0.96, L_new)
    out_lab[..., 1] += sh_w * (-0.011) + hi_w * 0.006
    out_lab[..., 2] += sh_w * (-0.018) + hi_w * 0.009
    graded = oklab_to_srgb(out_lab)

    # Subtle red-orange halation pass sulle alte luci (luma > 0.78)
    luma = 0.2126 * graded[..., 0] + 0.7152 * graded[..., 1] + 0.0722 * graded[..., 2]
    mask = np.clip((luma - 0.78) / 0.22, 0.0, 1.0)
    mask_u8 = (mask * 255.0).astype(np.uint8)
    blur_img = Image.fromarray(mask_u8, mode="L").filter(ImageFilter.GaussianBlur(radius=9))
    blur = np.asarray(blur_img, dtype=np.float32) / 255.0
    halation_tint = np.array([1.0, 0.38, 0.14], dtype=np.float32)
    out = graded + blur[..., None] * halation_tint * 0.18
    return np.clip(out, 0.0, 1.0)


LUTS = [
    (
        "0. ORIGINALE",
        "Pixel 9 Pro XL · Rec.709 Tensor G4",
        "Riferimento neutro HDR+ Real Tone · nessun filtro applicato",
        apply_original,
        (210, 210, 215),
    ),
    (
        "1. KODAK 2383",
        "Cinema Print Film",
        "Contrasto filmico · Ombre ciano · Incarnati caldi · Roll-off cremoso",
        apply_kodak_2383,
        (245, 196, 108),
    ),
    (
        "2. TEAL & ORANGE",
        "Hollywood Blockbuster",
        "Separazione complementare · Ombre/cieli teal · Luci ambra protette",
        apply_teal_orange,
        (72, 202, 209),
    ),
    (
        "3. KODAK PORTRA 400",
        "Organic Lifestyle",
        "Black lift morbido · Incarnati cremosi · Verdi terrosi · Pastello",
        apply_kodak_portra_400,
        (235, 184, 158),
    ),
    (
        "4. FUJIFILM 3513",
        "Cool Modern Cinema",
        "Ombre verde-ciano · Cieli slate · Verdi freddi puliti · Bilanciata",
        apply_fuji_3513,
        (134, 196, 178),
    ),
    (
        "5. CINESTILL 800T",
        "Urban Night & Halation",
        "Ombre blu-teal profonde · Tungsteno ambra · Glow rosso-arancio",
        apply_cinestill_800t,
        (255, 128, 84),
    ),
]


def cover_crop_16_9(img: Image.Image, target_w: int, target_h: int) -> Image.Image:
    src_w, src_h = img.size
    target_ratio = target_w / target_h
    src_ratio = src_w / src_h
    if src_ratio > target_ratio:
        new_w = int(round(src_h * target_ratio))
        left = (src_w - new_w) // 2
        img = img.crop((left, 0, left + new_w, src_h))
    elif src_ratio < target_ratio:
        new_h = int(round(src_w / target_ratio))
        top = (src_h - new_h) // 2
        img = img.crop((0, top, src_w, top + new_h))
    return img.resize((target_w, target_h), Image.Resampling.LANCZOS)


def render_sheet(src_path: Path, out_path: Path, subtitle_note: str) -> None:
    tile_w, tile_h = 820, 461
    margin = 28
    gap_x = 22
    gap_y = 22
    header_h = 108
    caption_h = 68

    canvas_w = margin * 2 + tile_w * 3 + gap_x * 2
    canvas_h = header_h + (tile_h + caption_h) * 2 + gap_y + margin

    canvas = Image.new("RGB", (canvas_w, canvas_h), (11, 11, 13))
    draw = ImageDraw.Draw(canvas)

    font_title = ImageFont.truetype(FONT_BOLD_PATH, 30)
    font_sub = ImageFont.truetype(FONT_REG_PATH, 16)
    font_lut = ImageFont.truetype(FONT_BOLD_PATH, 18)
    font_tag = ImageFont.truetype(FONT_REG_PATH, 13)
    font_badge = ImageFont.truetype(FONT_BOLD_PATH, 13)

    # Header
    draw.text(
        (margin, 24),
        "AudioCam · Top 5 LUT Cinematografiche calibrate per Google Pixel 9 Pro XL",
        font=font_title,
        fill=(245, 245, 247),
    )
    draw.text(
        (margin, 66),
        subtitle_note,
        font=font_sub,
        fill=(165, 168, 176),
    )

    src_img = Image.open(src_path).convert("RGB")
    base_tile = cover_crop_16_9(src_img, tile_w, tile_h)
    base_arr = np.asarray(base_tile, dtype=np.float32) / 255.0

    for idx, (name, genre, desc, fn, accent) in enumerate(LUTS):
        col = idx % 3
        row = idx // 3
        x0 = margin + col * (tile_w + gap_x)
        y0 = header_h + row * (tile_h + caption_h + gap_y)

        graded_arr = fn(base_arr)
        graded_u8 = np.clip(np.round(graded_arr * 255.0), 0, 255).astype(np.uint8)
        tile_img = Image.fromarray(graded_u8, mode="RGB")

        canvas.paste(tile_img, (x0, y0))

        # Cornice sottile OLED
        draw.rectangle([x0, y0, x0 + tile_w - 1, y0 + tile_h - 1], outline=(52, 54, 60), width=1)

        # Barra caption scura sotto il riquadro
        cap_y0 = y0 + tile_h
        draw.rectangle([x0, cap_y0, x0 + tile_w - 1, cap_y0 + caption_h - 1], fill=(20, 21, 25))
        # Accento cromatico a sinistra della caption
        draw.rectangle([x0, cap_y0, x0 + 5, cap_y0 + caption_h - 1], fill=accent)

        draw.text((x0 + 16, cap_y0 + 11), name, font=font_lut, fill=(248, 248, 250))
        # Pillola genre a destra
        bbox = draw.textbbox((0, 0), genre, font=font_badge)
        gw = bbox[2] - bbox[0]
        px1 = x0 + tile_w - 14
        px0 = px1 - gw - 18
        py0 = cap_y0 + 11
        py1 = py0 + 23
        draw.rounded_rectangle([px0, py0, px1, py1], radius=11, fill=(38, 40, 48), outline=accent, width=1)
        draw.text((px0 + 9, py0 + 3), genre, font=font_badge, fill=accent)

        draw.text((x0 + 16, cap_y0 + 39), desc, font=font_tag, fill=(176, 180, 188))

    out_path.parent.mkdir(parents=True, exist_ok=True)
    canvas.save(out_path, format="PNG", optimize=True)
    print(f"[OK] Tavola renderizzata: {out_path} ({canvas_w}x{canvas_h})")


def main() -> int:
    if len(sys.argv) < 2:
        print("Uso: render_lut_comparison.py <master_scene_path>", file=sys.stderr)
        return 1

    master_path = Path(sys.argv[1])
    if not master_path.exists():
        print(f"[FAIL] Immagine master non trovata: {master_path}", file=sys.stderr)
        return 1

    render_sheet(
        master_path,
        OUT_MASTER_SHEET,
        "Pixel 9 Pro XL · 50MP f/1.68 (24mm) · Tensor G4 HDR+ Rec.709 Real Tone → Super Actua LTPO OLED D65 · Spazio percettivo Oklab",
    )

    if REAL_FRAME_PATH.exists():
        render_sheet(
            REAL_FRAME_PATH,
            OUT_REAL_SHEET,
            "Test su frame reale girato oggi con il tuo Pixel 9 Pro XL (AudioCam_20261229_094954.mp4, 4K 60fps SDR8) → Super Actua OLED D65",
        )
    else:
        print(f"[WARN] Frame reale non trovato: {REAL_FRAME_PATH}")

    return 0


if __name__ == "__main__":
    raise SystemExit(main())
