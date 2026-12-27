"""Fail-closed contract for Android releases. No emulator, GitHub or credentials needed."""

from copy import deepcopy
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

import gate


ROOT = Path(__file__).resolve().parents[2]
TAG_COMMIT, BRANCH_COMMIT = "a" * 40, "b" * 40


def measurements(name):
    if name.endswith("_sequence"):
        return dict(part_two_ms=2958, part_ten_ms=3958, first_audio_buffers=12, next_audio_buffers=15,
                    recorded_movies=2, frame_focus=1, reopen_press=1, cancelled_folder=1, folders_read=3 if name == "player_smb_sequence" else 1)
    if name == "player_error":
        return dict(second_missing=1, retried_movie_frames=6)
    if name == "player_completion":
        return dict(resume_error_ms=250, restart_ms=200, ended_ms=14917)
    if name in ("player_decoder", "player_software"):
        sw = int(name == "player_software")
        return {"decoder_" + key: value for key, value in {
            "hardware": 1 - sw, "software": sw, "software_supported": 1, "injected": 1,
            "fallback_expected": 1 - sw, "manual_retry": sw, "error_ui": sw, "software_after": 1,
            "frames_before": 10, "frames_after": 5, "audio_buffers": 2, "resume_error_ms": 150, "errors": 1,
        }.items()}
    if name in ("player_seek", "player_playing", "smb_wire"):
        values = {side + "_" + key: value for side in ("left", "right") for key, value in {
            "frames": 3, "held_ms": 2200, "travel_ms": 90000, "settle_ms": 500, "steps": 6, "pts_error_ms": 0,
        }.items()}
        return dict(values, delayed_reads=10, buffering_deferrals=1, smb_requests=14, smb_bytes=170000, smb_offset=120000)
    return dict(catalog_items=2000, hold_steps=12)


def record(name):
    raw = "".join(f"INSTRUMENTATION_RESULT: measure_{key}={value}\n" for key, value in measurements(name).items())
    return raw + f"INSTRUMENTATION_RESULT: result=PASS {name} 3\nINSTRUMENTATION_CODE: -1\n"


class DeviceStub(gate.Device):
    """Simulate both packages and Android's real output grammar, without invoking adb."""
    def __init__(self):
        self.installed = set()
        self.cleared = []
        self.failure = ""

    def call(self, operation, *args, timeout=None):
        if operation == "install":
            self.installed.add(gate.PACKAGE if "app-local" in args[0] else gate.TARGET)
        elif operation == "uninstall":
            self.installed.remove(args[0])
        elif args[:2] == ("pm", "clear"):
            self.cleared.append(args[-1])
        elif args[:2] == ("am", "instrument"):
            if args[-2] == self.failure:
                raise TimeoutError
            return record(args[-2])
        else:
            raise AssertionError((operation, args))
        return "Success"

    def exists(self, package):
        return package in self.installed

    def identity(self, package):
        assert self.exists(package)
        return package


class ReleaseGateTest(unittest.TestCase):
    def setUp(self):
        self.valid = {"commit": TAG_COMMIT, "complete": True, "apk_sha256": "c" * 64, "cases": [
            dict(gate.parse(name, record(name)), elapsed_ms=1200) for name in gate.REQUIRED
        ]}

    def reject(self, report):
        with self.assertRaises((ValueError, KeyError)):
            gate.verify(report, TAG_COMMIT)

    def test_require_the_planned_tag_commit_even_if_the_workflow_ran_elsewhere(self):
        gate.verify(self.valid, TAG_COMMIT)
        self.reject(dict(self.valid, commit=BRANCH_COMMIT))
        self.reject(dict(self.valid, commit=TAG_COMMIT[:7]))

    def test_incomplete_or_skipped_run(self):
        self.reject({})
        self.reject(dict(self.valid, complete=False))
        self.reject(dict(self.valid, cases=[]))
        self.reject(dict(self.valid, cases=self.valid["cases"] * 2))
        with patch.object(gate, "REQUIRED", ()):
            self.reject(dict(self.valid, cases=[]))
        for index, _ in enumerate(gate.REQUIRED):
            incomplete = deepcopy(self.valid)
            incomplete["cases"].pop(index)
            self.reject(incomplete)
            changed = deepcopy(self.valid)
            for status in ("skipped", "failed", "ignored"):
                changed["cases"][index]["status"] = status
                self.reject(changed)

    def test_missing_frame_or_decoder_evidence(self):
        for name, changes in (
            ("player_folder_sequence", {"folders_read": 3, "part_two_ms": 100}),
            ("player_smb_sequence", {"folders_read": 1, "part_ten_ms": 2958, "cancelled_folder": 0, "reopen_press": 0, "frame_focus": 0}),
            ("player_file_sequence", {"part_two_ms": 3958, "part_ten_ms": 2000, "recorded_movies": 1}),
            ("player_error", {"second_missing": 0, "retried_movie_frames": 0}),
            ("player_tree_sequence", {"part_ten_ms": 0, "next_audio_buffers": 0}),
            ("player_audio_sequence", {"first_audio_buffers": 0, "next_audio_buffers": 0}),
            ("player_completion", {"ended_ms": 1000, "restart_ms": 10025, "resume_error_ms": 9600}),
            ("smb_wire", {"smb_requests": 0, "smb_bytes": 1, "smb_offset": 0}),
            ("player_seek", {"left_frames": 0, "right_pts_error_ms": 1500, "delayed_reads": 0}),
            ("player_playing", {"left_steps": 1, "right_frames": 0, "buffering_deferrals": 0}),
            ("player_decoder", {"decoder_errors": 2, "decoder_injected": 0, "decoder_software_after": 0}),
            ("player_software", {"decoder_manual_retry": 0, "decoder_error_ui": 0, "decoder_audio_buffers": 0}),
        ):
            for key, bad in changes.items():
                changed = deepcopy(self.valid)
                row = next(item for item in changed["cases"] if item["name"] == name)
                row["metrics"][key] = bad
                self.reject(changed)
                del row["metrics"][key]
                self.reject(changed)

    def test_device_only_report_and_wrong_emulator_cannot_pass(self):
        rows = [case for case in self.valid["cases"] if case["name"] != "smb_wire"]
        self.reject(dict(self.valid, complete=False, cases=rows))
        self.reject(dict(self.valid, complete=True, cases=rows))
        with self.assertRaises(ValueError):
            gate.wire_run(gate.Device("phone"), None)

    def test_android_failure_even_if_stdout_contains_pass(self):
        ok = record("home_list")
        for raw in ("", ok * 2, record("home_tiles"), ok.replace("PASS", "SKIP"),
                    ok.replace("-1", "0"), ok.replace("home_list 3", "home_list 0"),
                    ok + "INSTRUMENTATION_FAILED: crash", ok + "INSTRUMENTATION_RESULT: shortMsg=crash",
                    ok + "INSTRUMENTATION_RESULT: measure_hold_steps=15"):
            self.assertEqual("failed", gate.parse("home_list", raw)["status"])

    def test_unfinished_report_cleanup_and_no_overwrite(self):
        with tempfile.TemporaryDirectory() as work:
            folder = Path(work)
            (folder / "revision").write_text(TAG_COMMIT)
            apk = folder / "app/build/outputs/apk/local/app-local.apk"
            apk.parent.mkdir(parents=True)
            apk.write_bytes(b"fixture")
            output = folder / "result.json"
            device = DeviceStub()
            device.failure = gate.REQUIRED[0]
            with self.assertRaises(TimeoutError):
                gate.run(device, folder, output, TAG_COMMIT)
            self.assertEqual([gate.PACKAGE], device.cleared)
            self.assertFalse(device.installed)
            self.reject(json.loads(output.read_text()))
            with self.assertRaises(ValueError):
                gate.run(device, folder, output, TAG_COMMIT)
            output.unlink()
            device.installed.add(gate.PACKAGE)
            with self.assertRaises(ValueError):
                gate.run(device, folder, output, TAG_COMMIT)
            self.assertEqual({gate.PACKAGE}, device.installed)
            self.assertFalse(output.exists())

    def test_actual_runner_rejects_one_failed_case_despite_the_other_passes(self):
        class Failed(DeviceStub):
            def run(self, name):
                result = super().run(name)
                if name == "backup_password":
                    result["status"] = "failed"
                return result

        for test, expected in ((Failed, "failed"), (DeviceStub, "passed")):
            with tempfile.TemporaryDirectory() as work:
                folder = Path(work)
                (folder / "revision").write_text(TAG_COMMIT)
                apk = folder / "app/build/outputs/apk/local/app-local.apk"
                apk.parent.mkdir(parents=True)
                apk.write_bytes(b"fixture")
                output = folder / "result.json"
                device = test()
                with patch("builtins.print"), patch.object(gate, "wire_run",
                        side_effect=lambda device, _: device.run("smb_wire")), patch.object(
                        gate.time, "monotonic", side_effect=range(len(gate.REQUIRED) * 2)):
                    gate.run(device, folder, output, TAG_COMMIT)
                self.assertFalse(device.installed)
                report = json.loads(output.read_text())
                self.assertEqual(len(report["cases"]), len(gate.REQUIRED))
                if expected == "failed":
                    self.reject(report)
                else:
                    gate.verify(report, TAG_COMMIT)

    def test_missing_suite_rejected_before_copy_or_emulator(self):
        import prepare
        with tempfile.TemporaryDirectory() as work:
            folder = Path(work)
            with self.assertRaisesRegex(ValueError, "Missing E2E input"):
                prepare.prepare(folder / "output", folder / "tag")
            self.assertFalse((folder / "output").exists())

    def test_every_registered_android_case_is_required(self):
        import re
        declared = []
        for path in Path(__file__).parent.glob("*Cases.kt"):
            declared.extend(re.findall(r'^    "([a-z_]+)" to ', path.read_text("utf-8"), re.M))
        self.assertCountEqual(gate.REQUIRED, declared)
        self.assertEqual(len(set(declared)), len(declared))

    def test_workflow_requires_the_verified_revision_before_signing_or_publishing(self):
        workflows = ROOT / ".github/workflows"
        release = (workflows / "releases.yml").read_text("utf-8")
        e2e = release.split("  e2e:\n")[1].split("  verify:\n")[0]
        self.assertIn("ref: $" + "{{ needs.plan.outputs.commit }}", e2e)
        self.assertIn("bash pipeline/tools/e2e/ci.sh", e2e)
        verify = release.split("  verify:\n")[1].split("  sign:\n")[0]
        self.assertIn("needs.e2e.result == 'success' && needs.e2e.outputs.report != ''", verify)
        self.assertIn('gate.py verify --expected "$EXPECTED" --report results/e2e.json', verify)
        for job, parent in (("sign", "build"), ("publish", "sign")):
            block = release.split(f"  {job}:\n")[1].split("    runs-on:")[0]
            self.assertIn(f"needs: [plan, {parent}, verify]", block)
            self.assertIn(f"if: needs.{parent}.outputs.artifact != '' && needs.verify.result == 'success' && needs.verify.outputs.tested != '' && "
                          "needs.verify.outputs.tested == needs.plan.outputs.commit", block)
        self.assertNotIn("continue-on-error", release)
        for word in ("secrets.", "GH_TOKEN:", "environment:", "contents: write"):
            self.assertNotIn(word, e2e + verify)
        self.assertIn("releases.yml", (workflows / "version-tag.yml").read_text("utf-8"))
