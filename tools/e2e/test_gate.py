"""Fail-closed contract for Android releases. No emulator, GitHub or credentials needed."""

from contextlib import contextmanager, redirect_stdout
from copy import deepcopy
import io
import json
from pathlib import Path
import subprocess
import tempfile
from types import SimpleNamespace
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
            name = args[args.index("case") + 1]
            if name == self.failure:
                raise TimeoutError
            return record(name)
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
                        side_effect=lambda device, _, checkpoint: device.run("smb_wire")), patch.object(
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
        self.assertIn('gate.py" run --ci-avd', (ROOT / "tools/e2e/ci.sh").read_text("utf-8"))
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


class GateDiagnosticsTest(unittest.TestCase):
    def setUp(self):
        work = tempfile.TemporaryDirectory()
        self.addCleanup(work.cleanup)
        project = Path(work.name)
        (project / "revision").write_text(TAG_COMMIT)
        apk = project / "app/build/outputs/apk/local/app-local.apk"
        apk.parent.mkdir(parents=True)
        apk.write_bytes(b"fixture")
        self.args = SimpleNamespace(command="run", project=project, report=project / "report.json",
                                    expected=TAG_COMMIT, serial="emulator-5554", device_only=False, ci_avd=False)
        self.device = DeviceStub()

    def fail_run(self, *cases):
        stdout = io.StringIO()
        with patch.object(gate, "Device", return_value=self.device), patch.object(gate, "REQUIRED", cases), \
                patch.object(gate.time, "monotonic", side_effect=range(len(cases) * 2)), redirect_stdout(stdout):
            self.assertEqual(1, gate.execute(self.args))
        output = stdout.getvalue()
        self.assertIn("::error::Android E2E", output)
        self.assertNotIn("SECRET", output)
        self.assertNotIn("::warning", output)
        return json.loads(self.args.report.read_text()), output

    def simulate_avd(self, state, code="-1", extra="", avd="Svitlycia", sdk="34", qemu="1"):
        self.device.adb = ["adb", "-s", "emulator-5554"]
        self.args.ci_avd = True
        self.actions = []
        original = self.device.call

        def call(operation, *args, **kw):
            if operation == "emu":
                self.assertEqual(args, ("avd", "name"))
                return avd + "\nOK"
            if args[:1] == ("getprop",):
                return sdk if args[-1] == "ro.build.version.sdk" else qemu
            if args[:1] in (("input",), ("wm",)):
                self.actions.append(args)
                return ""
            if args[:2] == ("am", "instrument") and "prepare_avd" in args:
                self.actions.append("prepare_avd")
                return f"INSTRUMENTATION_RESULT: fullscreen={state}\nINSTRUMENTATION_CODE: {code}\n{extra}"
            return original(operation, *args, **kw)
        self.device.call = call

    def test_prepared_avd_and_one_time_tutorial_both_require_all_cases(self):
        for state in ("ready", "confirmed"):
            self.device = DeviceStub()
            self.simulate_avd(state)
            with patch.object(gate, "wire_run", side_effect=lambda device, _, checkpoint: device.run("smb_wire")), \
                    patch.object(gate.time, "monotonic", side_effect=range(len(gate.REQUIRED) * 2)), redirect_stdout(io.StringIO()):
                gate.run(self.device, self.args.project, self.args.report, self.args.expected, ci_avd=True)
            self.assertEqual([("input", "keyevent", "KEYCODE_WAKEUP"), ("wm", "dismiss-keyguard"), "prepare_avd"],
                             self.actions)
            report = json.loads(self.args.report.read_text())
            self.assertEqual(state, report["fullscreen"])
            self.assertEqual([gate.PACKAGE] * len(gate.REQUIRED), self.device.cleared)
            gate.verify(report, TAG_COMMIT)
            self.assertFalse(self.device.installed)
            self.args.report.unlink()

    def test_avd_preparation_refuses_wrong_devices_before_wake_or_install(self):
        for mismatch in ({"avd": "SECRET"}, {"sdk": "35"}, {"qemu": "0"}):
            self.device = DeviceStub()
            self.simulate_avd("ready", **mismatch)
            report, _ = self.fail_run("home_list")
            self.assertEqual("check_avd", report["stage"])
            self.assertFalse(self.actions)
            self.assertFalse(self.device.installed)
            self.args.report.unlink()
        with patch.object(gate.Device, "call") as call, self.assertRaises(gate.GateError):
            gate.Device("not-an-emulator").prepare_avd()
        call.assert_not_called()

    def test_blockers_or_invalid_startup_results_stop_before_first_case(self):
        for state, code, extra in (("locked", "0", ""), ("system_window", "0", ""), ("asleep", "0", ""),
                                   ("SECRET", "0", ""), ("ready", "0", ""), ("confirmed", "-1", "INSTRUMENTATION_FAILED: SECRET"),
                                   ("ready", "-1", "INSTRUMENTATION_RESULT: fullscreen=ready")):
            self.device = DeviceStub()
            self.simulate_avd(state, code, extra)
            report, output = self.fail_run("home_list")
            self.assertIn("fullscreen:", output)
            if state == "system_window":
                self.assertIn("system_window", output)
            self.assertFalse(report["complete"])
            self.assertFalse(report["cases"])
            self.assertFalse(self.device.cleared)
            self.assertFalse(self.device.installed)
            self.assertNotIn("SECRET", json.dumps(report))
            self.args.report.unlink()

    def test_two_matching_home_timeouts_stop_before_third_case_and_uninstall(self):
        original = self.device.call

        def call(operation, *args, **kw):
            if args[:2] != ("am", "instrument"):
                return original(operation, *args, **kw)
            name = args[args.index("case") + 1]
            flags = dict(startup_timeout=1, launch_gestures=0, home_window=0, home_nav=1, home_en=1, current_resumed=1,
                         window_focus=0, current_focus=0, interactive=1, keyguard=1, resumed=0,
                         visible=12, attached=int(name == "home_list"), unknown=1)
            return "".join(f"INSTRUMENTATION_RESULT: measure_{k}={v}\n" for k, v in flags.items()) + (
                f"INSTRUMENTATION_RESULT: result=FAIL {name} 0\nINSTRUMENTATION_CODE: 0")

        self.device.call = call
        report, output = self.fail_run(*gate.REQUIRED)
        self.assertEqual(["home_list", "home_tiles"], [row["name"] for row in report["cases"]])
        self.assertFalse(report["complete"])
        self.assertEqual("startup", report["failure"]["stage"])
        self.assertEqual("home_tiles", report["active_case"])
        self.assertIn("startup / home_tiles: Two consecutive startup failures.", output)
        self.assertIn("Unmet checks: window has no focus.", output)
        self.assertIn("window_focus=0", output)
        self.assertIn("interactive=1 keyguard=1", output)
        self.assertNotIn("visible=12", output)
        self.assertNotIn("unknown=", output)
        self.assertEqual([gate.PACKAGE] * 2, self.device.cleared)
        self.assertFalse(self.device.installed)
        with self.assertRaises(ValueError):
            gate.verify(report, TAG_COMMIT)

    def test_no_shortcut_for_unrelated_incomplete_or_nonconsecutive_failures(self):
        flags = dict(startup_timeout=1, launch_gestures=0, home_window=1, home_nav=0, home_en=0, current_resumed=1)
        case = dict(status="failed", metrics=flags)
        self.assertEqual((1, 0, 0, 1), gate.startup_failure(case))
        reason = gate.startup_reason(gate.startup_failure(case), flags)
        self.assertIn("Compose navigator missing", reason)
        self.assertIn("English test profile not initialized", reason)
        self.assertIn("activity not resumed", gate.startup_reason((1, 1, 1, 0), {}))
        for key in flags:
            missing = flags.copy()
            del missing[key]
            self.assertIsNone(gate.startup_failure(dict(case, metrics=missing)))
        for changes in (dict(startup_timeout=0), dict(launch_gestures=1), dict(home_en=2),
                        dict(home_window=-1), dict(home_nav=1, home_en=1)):
            self.assertIsNone(gate.startup_failure(dict(case, metrics=flags | changes)))
        self.assertIsNone(gate.startup_failure(dict(case, status="passed")))

        def run(name):
            if name == "home_strip":
                return gate.parse(name, record(name))
            values = flags | {"home_window": 0} if name == "home_list" else flags
            return dict(case, name=name, metrics=values)

        self.device.run = run
        report, output = self.fail_run("home_list", "home_tiles", "home_strip", "home_compact")
        self.assertTrue(report["complete"])
        self.assertEqual(4, len(report["cases"]))
        self.assertNotIn("Two consecutive startup failures", output)
        self.assertIn("validation: home_list", output)

    def test_menu_diagnostics_only_identify_public_commands(self):
        import re
        driver = (ROOT / "tools/e2e/Driver.kt").read_text("utf-8")
        codes = driver.split("val safeChoiceIds = listOf(", 1)[1].split(")", 1)[0]
        self.assertEqual(list(gate.CHOICE_IDS), re.findall(r'"([^"]+)"', codes))

        def diagnose(target, selected, receiver):
            metrics = {"option_expected_id": gate.CHOICE_IDS.index(target),
                       "option_current_id": gate.CHOICE_IDS.index(selected), "option_received_id": receiver,
                       "option_expected_present": 0, "option_focus": 1, "option_page": 2, "option_dialog": 0,
                       "option_receiver": 0, "option_private": 999999}
            raw = "".join(f"INSTRUMENTATION_RESULT: measure_{k}={v}\n" for k, v in metrics.items())
            return gate.parse("iptv_checks", raw + "INSTRUMENTATION_STATUS: diagnostic=IllegalStateException "
                              "SECRET during option ready at Driver.kt:123\nINSTRUMENTATION_CODE: 0")["error"]

        message = diagnose("refresh", "add", 0)
        self.assertIn("during option ready", message)
        self.assertIn("expected=refresh received=other current=add", message)
        self.assertIn("focus=1 dialog=0 expected_present=0 receiver=0", message)
        for hidden in ("SECRET", "private", "999999", "page=2"):
            self.assertNotIn(hidden, message)
        self.assertIn("received=retry", diagnose("cancel", "cancel", gate.CHOICE_IDS.index("retry")))
        for code in (-1, len(gate.CHOICE_IDS), 123456789):
            self.assertNotIn("received=", diagnose("cancel", "replace", code))

    def test_android_failure_preserves_case_and_only_known_checkpoint_and_frames(self):
        raw = ("INSTRUMENTATION_STATUS: diagnostic=IllegalStateException SECRET during seek_last_frame "
               "at Driver.kt:78 SECRET.kt:23 PlayerCases.kt:131\n"
               "INSTRUMENTATION_RESULT: shortMsg=SECRET%0A::warning::Injected\n"
               "INSTRUMENTATION_RESULT: measure_left_steps=3\n"
               "INSTRUMENTATION_RESULT: result=FAIL player_seek 4\nINSTRUMENTATION_CODE: 0")
        original = self.device.call

        def call(operation, *args, **kw):
            return raw if args[:2] == ("am", "instrument") else original(operation, *args, **kw)

        self.device.call = call
        report, output = self.fail_run("player_seek")
        self.assertTrue(report["complete"])
        self.assertIn("instrumentation / player_seek: IllegalStateException during seek_last_frame", output)
        self.assertIn("Driver.kt:78 PlayerCases.kt:131", output)
        self.assertNotIn("SECRET", json.dumps(report))
        self.assertEqual("failed", report["cases"][0]["status"])
        self.assertEqual({"left_steps": 3}, report["cases"][0]["metrics"])
        explicit = raw.replace("SECRET during", "seek_intermediate_frame during")
        self.assertIn("seek_intermediate_frame", gate.parse("player_seek", explicit)["error"])
        bad = raw.replace("seek_last_frame", "option SECRET").replace("IllegalStateException", "SECRET")
        self.assertEqual("Android failure during option at Driver.kt:78 PlayerCases.kt:131",
                         gate.parse("player_seek", bad)["error"])

    def test_timeout_and_cleanup_error_keep_first_unfinished_case(self):
        original = self.device.call

        def call(operation, *args, **kw):
            if args[:2] == ("am", "instrument") and args[-2] == "home_tiles":
                saved = json.loads(self.args.report.read_text())
                self.assertEqual("home_tiles", saved["active_case"])
                self.assertEqual("instrumentation", saved["stage"])
                raise subprocess.TimeoutExpired(["SECRET"], 120, stderr=b"SECRET")
            if operation == "uninstall" and args[0] == gate.PACKAGE:
                raise subprocess.CalledProcessError(7, "SECRET", output=b"SECRET")
            return original(operation, *args, **kw)

        self.device.call = call
        report, output = self.fail_run("home_list", "home_tiles")
        self.assertIn("instrumentation / home_tiles: timeout", output)
        self.assertFalse(report["complete"])
        self.assertEqual("home_tiles", report["active_case"])
        self.assertEqual(["home_list"], [row["name"] for row in report["cases"]])
        self.assertEqual("timeout", report["failure"]["reason"])
        self.assertEqual([{"stage": "cleanup_launcher", "reason": "ADB exit 7"}], report["cleanup_errors"])
        self.assertEqual({gate.PACKAGE}, self.device.installed)
        self.assertNotIn("SECRET", json.dumps(report))

    def test_install_failure_before_first_case(self):
        with patch.object(self.device, "call", side_effect=subprocess.CalledProcessError(2, "SECRET")):
            report, output = self.fail_run("home_list")
        self.assertIn("install_target: ADB exit 2", output)
        self.assertIsNone(report["active_case"])
        self.assertFalse(report["complete"])
        self.assertEqual([], report["cases"])

    def test_nonzero_adb_exit_does_not_promote_partial_android_pass(self):
        original = self.device.call

        def call(operation, *args, **kw):
            if args[:2] == ("am", "instrument"):
                partial = record("home_list") + "INSTRUMENTATION_ABORTED: SECRET"
                raise subprocess.CalledProcessError(1, "SECRET", output=partial.encode())
            return original(operation, *args, **kw)

        self.device.call = call
        report, output = self.fail_run("home_list")
        self.assertIn("instrumentation / home_list: ADB exit 1", output)
        self.assertNotIn("SECRET", json.dumps(report))
        self.assertFalse(report["complete"])
        self.assertEqual([], report["cases"])
        self.assertEqual("failed", report["android_result"]["status"])
        self.assertIn("aborted", report["android_result"]["error"])

    def test_cleanup_can_fail_after_every_android_case_passed(self):
        original = self.device.call

        def call(operation, *args, **kw):
            if operation == "uninstall":
                raise OSError("SECRET")
            return original(operation, *args, **kw)

        self.device.call = call
        report, output = self.fail_run("home_list")
        self.assertIn("cleanup_launcher: I/O failed", output)
        self.assertFalse(report["complete"])
        self.assertEqual("passed", report["cases"][0]["status"])
        self.assertEqual(2, len(report["cleanup_errors"]))

    def test_smb_server_crash_keeps_android_result(self):
        @contextmanager
        def share(_):
            yield 12345, {}
            raise EOFError("SECRET")

        self.device.adb = ["adb", "-s", self.args.serial]
        with patch.dict("sys.modules", wire=SimpleNamespace(share=share)), \
                patch.object(self.device, "shell", side_effect=["Success", "1"]):
            report, output = self.fail_run("smb_wire")
        self.assertIn("smb_shutdown / smb_wire: host connection closed", output)
        self.assertEqual("smb_wire", report["active_case"])
        self.assertEqual("passed", report["android_result"]["status"])
        self.assertFalse(report["complete"])
        self.assertEqual([], report["cases"])

    def test_verify_annotates_metric_rule_and_rejects_untrusted_names(self):
        self.args.command = "verify"
        row = dict(gate.parse("home_list", record("home_list")), elapsed_ms=1200)
        row["metrics"]["hold_steps"] = 1
        report = {"commit": TAG_COMMIT, "complete": True, "apk_sha256": "c" * 64, "cases": [row],
                  "stage": "SECRET", "active_case": "SECRET", "failure": {"reason": "SECRET"}}
        self.args.report.write_text(json.dumps(report))
        _, output = self.fail_run("home_list")
        self.assertIn("validation: home_list: expected catalog_items=2000 and hold_steps >= 3", output)
        row["name"] = "SECRET\n::warning::forged"
        self.args.report.write_text(json.dumps(report))
        _, output = self.fail_run("home_list")
        self.assertIn("unexpected scenario list", output)
