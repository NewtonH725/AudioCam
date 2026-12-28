#!/usr/bin/env python3
"""Installa l'APK AudioCam su Pixel 9 Pro XL, avvia MainActivity e cattura logcat opzionale."""

from __future__ import annotations

import argparse
import os
import shutil
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
TMP_DIR = ROOT / ".tmp"
DEFAULT_APK = ROOT / "app/build/outputs/apk/debug/app-debug.apk"


def main() -> int:
    parser = argparse.ArgumentParser(description="Installa e avvia AudioCam via ADB.")
    parser.add_argument("--apk", type=Path, default=DEFAULT_APK, help="Percorso APK da installare.")
    parser.add_argument("--serial", default=os.environ.get("ADB_SERIAL"), help="Seriale ADB target.")
    parser.add_argument("--logcat-seconds", type=int, default=0, help="Secondi di logcat da catturare in .tmp/logcat.txt.")
    args = parser.parse_args()

    if not args.apk.is_file():
        print(f"[FAIL] APK non trovato: {args.apk}. Esegui prima python3 execution/build_apk.py", file=sys.stderr)
        return 1

    adb_bin = shutil.which("adb") or "/home/marco/Android/Sdk/platform-tools/adb"
    base = [adb_bin] + (["-s", args.serial] if args.serial else [])

    install = subprocess.run(base + ["install", "-r", "-g", str(args.apk)], capture_output=True, text=True)
    if install.returncode != 0:
        print(f"[FAIL] adb install fallito:\n{install.stderr or install.stdout}", file=sys.stderr)
        return 1
    print(f"[OK] APK installato: {args.apk.name}")

    launch = subprocess.run(
        base + ["shell", "am", "start", "-n", "com.audiocam/.MainActivity"],
        capture_output=True,
        text=True,
    )
    if launch.returncode != 0:
        print(f"[FAIL] avvio MainActivity fallito:\n{launch.stderr or launch.stdout}", file=sys.stderr)
        return 1
    print("[OK] MainActivity avviata.")

    if args.logcat_seconds > 0:
        TMP_DIR.mkdir(parents=True, exist_ok=True)
        log_path = TMP_DIR / "logcat.txt"
        try:
            proc = subprocess.run(
                base + ["logcat", "-s", "AudioCam:*", "AndroidRuntime:E"],
                capture_output=True,
                text=True,
                timeout=args.logcat_seconds,
            )
            log_path.write_text(proc.stdout, encoding="utf-8")
        except subprocess.TimeoutExpired as exc:
            stdout_text = exc.stdout.decode("utf-8", errors="replace") if isinstance(exc.stdout, bytes) else (exc.stdout or "")
            log_path.write_text(stdout_text, encoding="utf-8")
        print(f"Logcat salvato in: {log_path}")

    return 0


if __name__ == "__main__":
    sys.exit(main())
