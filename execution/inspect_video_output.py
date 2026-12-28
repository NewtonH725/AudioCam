#!/usr/bin/env python3
"""Ispeziona un file MP4 prodotto da AudioCam tramite ffprobe/ffmpeg (HDR, FPS, audio, sync)."""

from __future__ import annotations

import argparse
import json
import os
import re
import shutil
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
TMP_DIR = ROOT / ".tmp"


def parse_fps(rate_str: str) -> float:
    """Converte una stringa frazionaria tipo '60000/1001' o '30/1' in float."""
    if not rate_str or "/" not in rate_str:
        return float(rate_str or 0.0)
    num_s, den_s = rate_str.split("/", 1)
    den = float(den_s)
    return round(float(num_s) / den, 3) if den != 0 else 0.0


def inspect_mp4(mp4_path: Path) -> dict:
    """Analizza stream video/audio, metadati HDR HLG10, volumi e delta sincronia A/V."""
    ffprobe = shutil.which("ffprobe")
    ffmpeg = shutil.which("ffmpeg")
    if not ffprobe or not ffmpeg:
        return {"ok": False, "error": "ffprobe o ffmpeg non presenti nel PATH"}
    if not mp4_path.is_file():
        return {"ok": False, "error": f"File non trovato: {mp4_path}"}

    probe_proc = subprocess.run(
        [ffprobe, "-v", "quiet", "-print_format", "json", "-show_format", "-show_streams", str(mp4_path)],
        capture_output=True,
        text=True,
        timeout=20,
    )
    if probe_proc.returncode != 0:
        return {"ok": False, "error": f"ffprobe fallito: {probe_proc.stderr}"}

    probe = json.loads(probe_proc.stdout)
    streams = probe.get("streams", [])
    video = next((s for s in streams if s.get("codec_type") == "video"), None)
    audio = next((s for s in streams if s.get("codec_type") == "audio"), None)

    vol_proc = subprocess.run(
        [ffmpeg, "-i", str(mp4_path), "-af", "volumedetect", "-vn", "-sn", "-dn", "-f", "null", "-"],
        capture_output=True,
        text=True,
        timeout=30,
    )
    vol_out = vol_proc.stderr or ""
    mean_match = re.search(r"mean_volume:\s*([-\d.]+)\s*dB", vol_out)
    max_match = re.search(r"max_volume:\s*([-\d.]+)\s*dB", vol_out)

    video_dur = float(video.get("duration", 0.0)) if video else 0.0
    audio_dur = float(audio.get("duration", 0.0)) if audio else 0.0
    av_delta = round(abs(video_dur - audio_dur), 4) if (video and audio) else None

    video_summary = None
    if video:
        video_summary = {
            "codec": video.get("codec_name"),
            "profile": video.get("profile"),
            "width": video.get("width"),
            "height": video.get("height"),
            "fps": parse_fps(video.get("avg_frame_rate", "0/1")),
            "pix_fmt": video.get("pix_fmt"),
            "color_transfer": video.get("color_transfer"),
            "color_primaries": video.get("color_primaries"),
            "is_10bit_hlg": video.get("pix_fmt", "").endswith("10le")
            and video.get("color_transfer") == "arib-std-b67",
            "duration_s": video_dur,
        }

    audio_summary = None
    if audio:
        audio_summary = {
            "codec": audio.get("codec_name"),
            "sample_rate": int(audio.get("sample_rate", 0)),
            "channels": int(audio.get("channels", 0)),
            "duration_s": audio_dur,
            "mean_volume_db": float(mean_match.group(1)) if mean_match else None,
            "max_volume_db": float(max_match.group(1)) if max_match else None,
        }

    ok = bool(video_summary and audio_summary and (av_delta is not None and av_delta <= 0.25))
    return {
        "ok": ok,
        "file": str(mp4_path),
        "size_bytes": mp4_path.stat().st_size,
        "video": video_summary,
        "audio": audio_summary,
        "av_duration_delta_s": av_delta,
    }


def pull_latest_from_device(serial: str | None) -> Path | None:
    """Scarica l'ultimo MP4 da /sdcard/Movies/AudioCam/ in .tmp/."""
    adb_bin = shutil.which("adb") or "/home/marco/Android/Sdk/platform-tools/adb"
    base = [adb_bin] + (["-s", serial] if serial else [])
    remote_dir = os.environ.get("DEVICE_VIDEO_DIR", "/sdcard/Movies/AudioCam")
    ls_proc = subprocess.run(base + ["shell", "ls", "-t", remote_dir], capture_output=True, text=True)
    if ls_proc.returncode != 0:
        return None
    files = [line.strip() for line in ls_proc.stdout.splitlines() if line.strip().endswith(".mp4")]
    if not files:
        return None
    latest = files[0]
    local_target = TMP_DIR / latest
    pull = subprocess.run(base + ["pull", f"{remote_dir}/{latest}", str(local_target)], capture_output=True, text=True)
    return local_target if pull.returncode == 0 and local_target.is_file() else None


def main() -> int:
    parser = argparse.ArgumentParser(description="Verifica qualita video HDR/audio/sync di un MP4 AudioCam.")
    group = parser.add_mutually_exclusive_group(required=True)
    group.add_argument("--file", type=Path, help="Percorso locale del file MP4 da ispezionare.")
    group.add_argument("--pull-latest", action="store_true", help="Scarica l'ultimo MP4 dal Pixel via ADB.")
    parser.add_argument("--serial", default=os.environ.get("ADB_SERIAL"), help="Seriale ADB target.")
    args = parser.parse_args()

    TMP_DIR.mkdir(parents=True, exist_ok=True)
    target_file = args.file
    if args.pull_latest:
        target_file = pull_latest_from_device(args.serial)
        if target_file is None:
            print("[FAIL] Nessun MP4 trovato sul dispositivo in /sdcard/Movies/AudioCam", file=sys.stderr)
            return 1

    report = inspect_mp4(target_file)
    report_path = TMP_DIR / "video_inspection.json"
    report_path.write_text(json.dumps(report, indent=2), encoding="utf-8")
    print(json.dumps(report, indent=2))
    print(f"Report salvato in: {report_path}")
    return 0 if report["ok"] else 1


if __name__ == "__main__":
    sys.exit(main())
