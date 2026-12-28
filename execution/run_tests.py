#!/usr/bin/env python3
"""Esegue gli unit test Kotlin/Gradle e i test Python della suite DOE."""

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


def run_gradle_tests() -> dict:
    """Esegue ./gradlew testDebugUnitTest."""
    gradlew = ROOT / "gradlew"
    if not gradlew.is_file():
        return {"ok": False, "error": f"gradlew non trovato in {gradlew}"}

    env = os.environ.copy()
    env.setdefault("ANDROID_HOME", "/home/marco/Android/Sdk")
    env.setdefault("JAVA_HOME", "/snap/android-studio/current/jbr")

    start = time.monotonic()
    proc = subprocess.run([str(gradlew), "testDebugUnitTest"], cwd=ROOT, env=env, capture_output=True, text=True)
    elapsed = round(time.monotonic() - start, 2)
    return {
        "ok": proc.returncode == 0,
        "returncode": proc.returncode,
        "elapsed_seconds": elapsed,
        "stdout_tail": proc.stdout.splitlines()[-25:],
        "stderr_tail": proc.stderr.splitlines()[-25:],
    }


def run_python_tests() -> dict:
    """Esegue python3 -m unittest discover -s execution/tests -v."""
    start = time.monotonic()
    proc = subprocess.run(
        [sys.executable, "-m", "unittest", "discover", "-s", "execution/tests", "-v"],
        cwd=ROOT,
        capture_output=True,
        text=True,
    )
    elapsed = round(time.monotonic() - start, 2)
    return {
        "ok": proc.returncode == 0,
        "returncode": proc.returncode,
        "elapsed_seconds": elapsed,
        "stdout_tail": proc.stdout.splitlines()[-25:],
        "stderr_tail": proc.stderr.splitlines()[-25:],
    }


def main() -> int:
    parser = argparse.ArgumentParser(description="Esegue unit test Kotlin/Gradle e Python.")
    parser.add_argument("--gradle-only", action="store_true", help="Esegue solo testDebugUnitTest.")
    parser.add_argument("--python-only", action="store_true", help="Esegue solo i test Python.")
    args = parser.parse_args()

    TMP_DIR.mkdir(parents=True, exist_ok=True)
    results: dict[str, dict] = {}
    if not args.python_only:
        results["gradle_unit_tests"] = run_gradle_tests()
    if not args.gradle_only:
        results["python_unit_tests"] = run_python_tests()

    all_ok = bool(results) and all(section["ok"] for section in results.values())
    report = {"ok": all_ok, "results": results}
    report_path = TMP_DIR / "test_report.json"
    report_path.write_text(json.dumps(report, indent=2), encoding="utf-8")

    for name, sec in results.items():
        status = "OK" if sec["ok"] else "FAIL"
        print(f"[{status}] {name} ({sec['elapsed_seconds']}s)")
        if not sec["ok"]:
            for line in sec.get("stderr_tail", []):
                print(f"  {line}", file=sys.stderr)
    print(f"Report salvato in: {report_path}")
    return 0 if all_ok else 1


if __name__ == "__main__":
    sys.exit(main())
