#!/usr/bin/env python3
"""Diagnostica ADB per Google Pixel 9 Pro XL, AudioFlinger HAL, dispositivi USB e Camera2."""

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


def parse_adb_devices(output: str) -> list[dict[str, str]]:
    """Analizza l'output di `adb devices -l` restituendo i dispositivi pronti."""
    devices: list[dict[str, str]] = []
    for raw_line in output.splitlines():
        line = raw_line.strip()
        if not line or line.startswith("List of devices"):
            continue
        parts = line.split()
        if len(parts) >= 2:
            serial, state = parts[0], parts[1]
            meta = " ".join(parts[2:])
            devices.append({"serial": serial, "state": state, "meta": meta})
    return devices


def run_adb(adb_bin: str, serial: str | None, args: list[str], timeout: int = 15) -> str:
    """Esegue un comando adb e restituisce stdout."""
    cmd = [adb_bin]
    if serial:
        cmd.extend(["-s", serial])
    cmd.extend(args)
    proc = subprocess.run(cmd, capture_output=True, text=True, timeout=timeout)
    if proc.returncode != 0:
        return proc.stderr.strip()
    return proc.stdout.strip()


def extract_usb_audio_lines(audio_dump: str) -> list[str]:
    """Estrae righe rilevanti per microfoni USB / built-in da dumpsys audio."""
    interesting = []
    pattern = re.compile(r"(USB|DJI|BUILTIN_MIC|INPUT|record|routed)", re.IGNORECASE)
    for line in audio_dump.splitlines():
        if pattern.search(line):
            interesting.append(line.strip())
    return interesting[:80]


def main() -> int:
    parser = argparse.ArgumentParser(description="Diagnostica Pixel 9 Pro XL e sottosistema audio/camera via ADB.")
    parser.add_argument("--serial", default=os.environ.get("ADB_SERIAL"), help="Seriale ADB specifico.")
    parser.add_argument("--allow-no-device", action="store_true", help="Restituisce exit code 0 se nessun dispositivo e collegato.")
    args = parser.parse_args()

    TMP_DIR.mkdir(parents=True, exist_ok=True)
    adb_bin = shutil.which("adb") or "/home/marco/Android/Sdk/platform-tools/adb"
    devices_out = run_adb(adb_bin, None, ["devices", "-l"])
    devices = parse_adb_devices(devices_out)
    online = [d for d in devices if d["state"] == "device"]

    if not online:
        report = {
            "ok": False,
            "device_connected": False,
            "devices": devices,
            "message": "Nessun dispositivo Android autorizzato collegato via ADB. Abilita Debug USB sul Pixel 9 Pro XL.",
        }
        report_path = TMP_DIR / "device_diagnostics.json"
        report_path.write_text(json.dumps(report, indent=2), encoding="utf-8")
        print(f"[INFO] {report['message']}")
        print(f"Report salvato in: {report_path}")
        return 0 if args.allow_no_device else 1

    target_serial = args.serial or online[0]["serial"]
    model = run_adb(adb_bin, target_serial, ["shell", "getprop", "ro.product.model"])
    android_ver = run_adb(adb_bin, target_serial, ["shell", "getprop", "ro.build.version.release"])
    sdk_int = run_adb(adb_bin, target_serial, ["shell", "getprop", "ro.build.version.sdk"])
    audio_dump = run_adb(adb_bin, target_serial, ["shell", "dumpsys", "audio"], timeout=20)
    flinger_dump = run_adb(adb_bin, target_serial, ["shell", "dumpsys", "media.audio_flinger"], timeout=20)
    usb_dump = run_adb(adb_bin, target_serial, ["shell", "dumpsys", "usb"], timeout=15)

    report = {
        "ok": True,
        "device_connected": True,
        "serial": target_serial,
        "model": model,
        "android_release": android_ver,
        "sdk_int": sdk_int,
        "audio_highlights": extract_usb_audio_lines(audio_dump),
        "audio_flinger_input_threads": [
            line.strip() for line in flinger_dump.splitlines() if "Input thread" in line or "Record" in line
        ][:40],
        "usb_audio_mentions": [
            line.strip() for line in usb_dump.splitlines() if "Audio" in line or "DJI" in line or "Mic" in line
        ][:30],
    }
    report_path = TMP_DIR / "device_diagnostics.json"
    report_path.write_text(json.dumps(report, indent=2), encoding="utf-8")
    print(f"[OK] Dispositivo: {model} (Android {android_ver}, API {sdk_int})")
    print(f"Report salvato in: {report_path}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
