#!/usr/bin/env python3
"""Compila l'APK AudioCam in modo deterministico tramite Gradle Wrapper."""

from __future__ import annotations

import argparse
import json
import os
import subprocess
import sys
import time
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
TMP_DIR = ROOT / ".tmp"


def build_apk(variant: str = "debug", run_lint: bool = False) -> dict:
    """Esegue assembleDebug/assembleRelease e verifica il file APK prodotto."""
    gradlew = ROOT / "gradlew"
    if not gradlew.is_file():
        return {"ok": False, "error": f"gradlew non trovato in {gradlew}"}

    task = "assembleDebug" if variant == "debug" else "assembleRelease"
    cmd = [str(gradlew), task]
    if run_lint:
        cmd.append("lintDebug" if variant == "debug" else "lintRelease")

    env = os.environ.copy()
    env.setdefault("ANDROID_HOME", "/home/marco/Android/Sdk")
    env.setdefault("JAVA_HOME", "/snap/android-studio/current/jbr")

    start = time.monotonic()
    proc = subprocess.run(cmd, cwd=ROOT, env=env, capture_output=True, text=True)
    elapsed = round(time.monotonic() - start, 2)

    apk_rel = (
        Path("app/build/outputs/apk/debug/app-debug.apk")
        if variant == "debug"
        else Path("app/build/outputs/apk/release/app-release-unsigned.apk")
    )
    apk_path = ROOT / apk_rel
    apk_exists = apk_path.is_file()
    apk_size = apk_path.stat().st_size if apk_exists else 0

    return {
        "ok": proc.returncode == 0 and apk_exists and apk_size > 0,
        "variant": variant,
        "tasks": cmd[1:],
        "returncode": proc.returncode,
        "elapsed_seconds": elapsed,
        "apk_path": str(apk_path),
        "apk_exists": apk_exists,
        "apk_size_bytes": apk_size,
        "stdout_tail": proc.stdout.splitlines()[-30:],
        "stderr_tail": proc.stderr.splitlines()[-30:],
    }


def main() -> int:
    parser = argparse.ArgumentParser(description="Compila l'APK AudioCam.")
    parser.add_argument("--variant", choices=["debug", "release"], default="debug", help="Variante build.")
    parser.add_argument("--lint", action="store_true", help="Esegue anche Android Lint.")
    args = parser.parse_args()

    TMP_DIR.mkdir(parents=True, exist_ok=True)
    report = build_apk(variant=args.variant, run_lint=args.lint)
    report_path = TMP_DIR / "build_report.json"
    report_path.write_text(json.dumps(report, indent=2), encoding="utf-8")

    if report["ok"]:
        print(f"[OK] APK compilato ({report['elapsed_seconds']}s): {report['apk_path']} ({report['apk_size_bytes']} bytes)")
    else:
        print(f"[FAIL] Build fallita (exit={report.get('returncode')})")
        for line in report.get("stderr_tail", []):
            print(line, file=sys.stderr)
    print(f"Report salvato in: {report_path}")
    return 0 if report["ok"] else 1


if __name__ == "__main__":
    sys.exit(main())
