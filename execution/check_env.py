#!/usr/bin/env python3
"""Verifica l'ambiente di sviluppo AudioCam (Java, Android SDK, ADB, ffmpeg, Gradle)."""

from __future__ import annotations

import argparse
import json
import os
import shutil
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
TMP_DIR = ROOT / ".tmp"


def run_version(cmd: list[str]) -> tuple[bool, str]:
    """Esegue un comando di versione e restituisce (ok, output_riga)."""
    try:
        proc = subprocess.run(cmd, capture_output=True, text=True, timeout=10)
        combined = (proc.stdout or proc.stderr or "").strip()
        first_line = combined.splitlines()[0] if combined else ""
        return proc.returncode == 0, first_line
    except (OSError, subprocess.TimeoutExpired) as exc:
        return False, str(exc)


def inspect_environment() -> dict:
    """Raccoglie lo stato deterministico di tutti i tool richiesti."""
    android_home = os.environ.get("ANDROID_HOME") or "/home/marco/Android/Sdk"
    java_home = os.environ.get("JAVA_HOME") or "/snap/android-studio/current/jbr"

    android_sdk_path = Path(android_home)
    platform_36 = android_sdk_path / "platforms" / "android-36"
    build_tools_36 = android_sdk_path / "build-tools" / "36.0.0"

    java_bin = shutil.which("java") or str(Path(java_home) / "bin" / "java")
    adb_bin = shutil.which("adb") or str(android_sdk_path / "platform-tools" / "adb")
    ffmpeg_bin = shutil.which("ffmpeg")
    ffprobe_bin = shutil.which("ffprobe")
    gradlew_path = ROOT / "gradlew"

    java_ok, java_ver = run_version([java_bin, "-version"]) if Path(java_bin).exists() or shutil.which("java") else (False, "missing")
    adb_ok, adb_ver = run_version([adb_bin, "version"]) if Path(adb_bin).exists() or shutil.which("adb") else (False, "missing")
    ffmpeg_ok, ffmpeg_ver = run_version([ffmpeg_bin, "-version"]) if ffmpeg_bin else (False, "missing")
    ffprobe_ok, ffprobe_ver = run_version([ffprobe_bin, "-version"]) if ffprobe_bin else (False, "missing")

    checks = {
        "java": {"ok": java_ok, "path": java_bin, "version": java_ver},
        "android_home": {"ok": android_sdk_path.is_dir(), "path": str(android_sdk_path)},
        "platform_android_36": {"ok": platform_36.is_dir(), "path": str(platform_36)},
        "build_tools_36": {"ok": build_tools_36.is_dir(), "path": str(build_tools_36)},
        "adb": {"ok": adb_ok, "path": adb_bin, "version": adb_ver},
        "ffmpeg": {"ok": ffmpeg_ok, "path": ffmpeg_bin or "", "version": ffmpeg_ver},
        "ffprobe": {"ok": ffprobe_ok, "path": ffprobe_bin or "", "version": ffprobe_ver},
        "gradlew": {"ok": gradlew_path.is_file() and os.access(gradlew_path, os.X_OK), "path": str(gradlew_path)},
    }
    all_ok = all(item["ok"] for item in checks.values())
    return {"ok": all_ok, "root": str(ROOT), "checks": checks}


def main() -> int:
    parser = argparse.ArgumentParser(description="Verifica l'ambiente di sviluppo AudioCam.")
    parser.add_argument("--json", action="store_true", help="Stampa il report JSON su stdout.")
    args = parser.parse_args()

    TMP_DIR.mkdir(parents=True, exist_ok=True)
    report = inspect_environment()
    report_path = TMP_DIR / "env_report.json"
    report_path.write_text(json.dumps(report, indent=2), encoding="utf-8")

    if args.json:
        print(json.dumps(report, indent=2))
    else:
        for name, info in report["checks"].items():
            status = "OK" if info["ok"] else "FAIL"
            detail = info.get("version") or info.get("path", "")
            print(f"[{status}] {name}: {detail}")
        print(f"Report salvato in: {report_path}")

    return 0 if report["ok"] else 1


if __name__ == "__main__":
    sys.exit(main())
