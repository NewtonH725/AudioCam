"""Unit test per gli script deterministici del framework DOE in execution/."""

from __future__ import annotations

import shutil
import subprocess
import sys
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent.parent
sys.path.insert(0, str(ROOT / "execution"))

import check_env  # noqa: E402
import device_diagnostics  # noqa: E402
import inspect_video_output  # noqa: E402


class ExecutionScriptsTests(unittest.TestCase):
    def test_scripts_help_flag(self) -> None:
        scripts = [
            "check_env.py",
            "build_apk.py",
            "run_tests.py",
            "device_diagnostics.py",
            "install_and_launch.py",
            "inspect_video_output.py",
        ]
        for script in scripts:
            proc = subprocess.run(
                [sys.executable, str(ROOT / "execution" / script), "--help"],
                capture_output=True,
                text=True,
                timeout=10,
            )
            self.assertEqual(proc.returncode, 0, msg=f"{script} --help failed: {proc.stderr}")

    def test_parse_adb_devices(self) -> None:
        sample = (
            "List of devices attached\n"
            "48121FDKD00123\tdevice usb:1-1 product:komodo model:Pixel_9_Pro_XL device:komodo\n"
            "emulator-5554\toffline\n"
        )
        parsed = device_diagnostics.parse_adb_devices(sample)
        self.assertEqual(len(parsed), 2)
        self.assertEqual(parsed[0]["serial"], "48121FDKD00123")
        self.assertEqual(parsed[0]["state"], "device")
        self.assertEqual(parsed[1]["state"], "offline")

    def test_check_env_structure(self) -> None:
        report = check_env.inspect_environment()
        self.assertIn("checks", report)
        for key in ("java", "android_home", "platform_android_36", "adb", "ffmpeg", "ffprobe"):
            self.assertIn(key, report["checks"])
            self.assertTrue(report["checks"][key]["ok"], msg=f"Check {key} failed: {report['checks'][key]}")

    def test_inspect_video_output_synthetic_hlg_mp4(self) -> None:
        if not shutil.which("ffmpeg") or not shutil.which("ffprobe"):
            self.skipTest("ffmpeg/ffprobe non disponibili")

        tmp_dir = ROOT / ".tmp"
        tmp_dir.mkdir(parents=True, exist_ok=True)
        sample_mp4 = tmp_dir / "synthetic_test_hlg.mp4"

        cmd = [
            "ffmpeg",
            "-y",
            "-f",
            "lavfi",
            "-i",
            "testsrc2=size=1280x720:rate=30:duration=1",
            "-f",
            "lavfi",
            "-i",
            "sine=frequency=440:sample_rate=48000:duration=1",
            "-c:v",
            "libx265",
            "-pix_fmt",
            "yuv420p10le",
            "-x265-params",
            "colorprim=bt2020:transfer=arib-std-b67:colormatrix=bt2020nc",
            "-c:a",
            "aac",
            "-ac",
            "2",
            "-ar",
            "48000",
            str(sample_mp4),
        ]
        gen = subprocess.run(cmd, capture_output=True, text=True, timeout=30)
        self.assertEqual(gen.returncode, 0, msg=f"ffmpeg synthetic generation failed: {gen.stderr}")

        report = inspect_video_output.inspect_mp4(sample_mp4)
        self.assertTrue(report["ok"], msg=f"inspect_mp4 failed: {report}")
        self.assertEqual(report["video"]["codec"], "hevc")
        self.assertTrue(report["video"]["is_10bit_hlg"])
        self.assertEqual(report["audio"]["codec"], "aac")
        self.assertEqual(report["audio"]["sample_rate"], 48000)
        self.assertEqual(report["audio"]["channels"], 2)
        self.assertLessEqual(report["av_duration_delta_s"], 0.25)


if __name__ == "__main__":
    unittest.main()
