"""Check failures before gate.py starts without a real SDK or emulator."""
import json
import os
import shutil
from pathlib import Path
import subprocess
import tempfile
import unittest


class SetupDiagnosticsTest(unittest.TestCase):
    def test_sdk_exit_code_and_partial_report(self):
        script = Path(__file__).with_name("ci.sh").resolve()
        with tempfile.TemporaryDirectory() as work:
            folder = Path(work)
            suite = folder / "tools/e2e"
            suite.mkdir(parents=True)
            for name in ("Driver.kt", "gate.py"):
                (suite / name).write_text("fixture")
            # No real git, SDK, downloads or emulator.
            setup = 'git() { echo "$EXPECTED"; }; sdkmanager() { return 46; }; source "$0" . report.json'
            env = dict(os.environ, EXPECTED="a" * 40, ANDROID_HOME=".", RUNNER_TEMP=".")
            result = subprocess.run(
                [shutil.which("bash"), "-c", setup, script.as_posix()],
                env=env, cwd=folder, capture_output=True, text=True, timeout=15)
            self.assertEqual(46, result.returncode, result.stderr)
            self.assertIn("::error title=Android E2E::sdk failed (exit 46)", result.stdout)
            self.assertEqual(dict(stage="sdk", exit_code=46, complete=False, cases=[]),
                             json.loads((folder / "report.json").read_text()))
