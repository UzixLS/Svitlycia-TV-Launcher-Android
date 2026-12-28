"""Run a fixed set of scenarios, then independently verify the report for the requested commit."""
import argparse
import hashlib
import json
from pathlib import Path
import re
import subprocess
import time

PACKAGE = "org.quiettv.launcher.e2e"
TARGET = PACKAGE + ".target"
# This minimum is read from the trusted release workflow's branch, not from a version tag.
REQUIRED = (
    "home_list", "home_tiles", "home_strip", "home_compact", "home_refresh",
    "home_context", "home_favorites", "home_history", "home_settings", "home_apps", "home_open_with", "home_feeds",
    "smb_reconnect", "smb_wire", "player_seek", "player_playing", "player_tracks", "player_audio",
    "player_photos", "player_error", "player_completion",
    "player_folder_sequence", "player_smb_sequence", "player_tree_sequence",
    "player_file_sequence", "player_audio_sequence",
    "player_decoder", "player_software", "iptv_checks", "iptv_live",
    "backup_plain", "backup_password",
)


class GateError(ValueError):
    """Only for messages built from trusted constants and checked case names."""


def require(ok, message):
    if not ok:
        raise GateError(message)


def reason(error):
    # Never echo command arguments, captured output, host paths or provider messages.
    if isinstance(error, GateError):
        return str(error)
    if isinstance(error, (subprocess.TimeoutExpired, TimeoutError)):
        return "timeout"
    if isinstance(error, subprocess.CalledProcessError):
        return f"ADB exit {error.returncode}" if type(error.returncode) is int else "ADB failed"
    if isinstance(error, EOFError):
        return "host connection closed"
    if isinstance(error, OSError):
        return "I/O failed"
    return "unexpected failure"


def annotate(message):
    text = message.replace("%", "%25").replace("\r", "%0D").replace("\n", "%0A")
    print(f"::error::Android E2E {text}", flush=True)


def android_error(text):
    # The APK's strings are untrusted. Only keep known checkpoints from the
    # release suite, never the device-dependent arguments of a dynamic label.
    match = re.search(r"^INSTRUMENTATION_STATUS: diagnostic=(\w+) (.*?) during (.*?) at (.*)$", text, re.M)
    if match:
        kind, code, point, trace = match.groups()
        parts = [kind if kind in ("IllegalStateException", "IllegalArgumentException", "AssertionError",
                                 "TimeoutCancellationException", "NullPointerException") else "Android failure"]
        suite = Path(__file__).parent
        checkpoints = {"startup", "decoder_manual", "decoder_fallback", "option confirmation"}
        assertions = set()
        for path in suite.glob("*.kt"):
            source = path.read_text("utf-8")
            checkpoints.update(re.findall(r'\buntil\("([a-zA-Z0-9 _-]{1,60})"\s*[,)]', source))
            assertions.update(re.findall(r'\{ "([a-z_]+)" \}', source))
        if code in assertions:
            parts.append(code)
        if point not in checkpoints:
            point = next((p for p in ("option", "focus before key", "selection moving to", "home focus",
                                      "visible selection", "sequence decoded") if point.startswith(p + " ")), None)
        if point:
            parts.append("during " + point)
        lines = re.findall(r"(?:^| )((?:Driver|HomeCases|HomeFixtures|PlayerCases|SequenceCases|"
                           r"SourceCases|Documents|MediaFixtures)\.kt:[1-9][0-9]{0,4})(?= |$)", trace)
        if lines:
            parts.append("at " + " ".join(lines[:3]))
        return " ".join(parts)
    if re.search(r"^INSTRUMENTATION_(?:FAILED|ABORTED)", text, re.M):
        return "Instrumentation failed or aborted"
    if re.search(r"^INSTRUMENTATION_(?:RESULT|STATUS): (?:shortMsg|longMsg|Error)=", text, re.M):
        return "Android reported an instrumentation error"
    return "Missing or unsuccessful Android result"


# Match the test APK's fixed codes. No label, path, playlist ID or user input
# crosses the instrumentation boundary, even if an arbitrary choice has focus.
CHOICE_IDS = (
    "other", "BACKUP", "export", "import", "pick", "protect", "plain", "savePlain", "retry",
    "cancel", "consent", "replace", "ok", "downloads", "IPTV", "add", "name", "link",
    "interval", "0", "hide", "save", "refresh", "edit", "remove", "confirm", "presets", "enable",
)


def menu_state(metrics):
    parts = []
    for field in ("expected", "received", "current"):
        code = metrics.get(f"option_{field}_id")
        if type(code) is int and 0 <= code < len(CHOICE_IDS):
            parts.append(f"{field}={CHOICE_IDS[code]}")
    for field in ("focus", "page", "dialog", "expected_present", "expected_selected", "receiver"):
        flag = metrics.get("option_" + field)
        if type(flag) is int and flag in (0, 1):
            parts.append(f"{field}={flag}")
    return " [menu: " + " ".join(parts) + "]" if parts else ""


def parse(name, text):
    results = re.findall(r"^INSTRUMENTATION_RESULT: result=(.*)$", text, re.M)
    codes = re.findall(r"^INSTRUMENTATION_CODE: (.*)$", text, re.M)
    metrics = dict(re.findall(r"^INSTRUMENTATION_RESULT: measure_([a-z_]+)=(-?\d+)$", text, re.M))
    record = {"name": name, "status": "failed", "metrics": {k: int(v) for k, v in metrics.items()}}
    passed = re.fullmatch(r"PASS ([a-z_]+) ([1-9]\d*)", results[0]) if len(results) == 1 else None
    wrong = re.search(
        r"^INSTRUMENTATION_(?:FAILED|ABORTED|(?:RESULT|STATUS): (?:shortMsg|longMsg|Error|diagnostic)=)",
        text, re.M,
    )
    count = len(re.findall(r"^INSTRUMENTATION_RESULT: measure_", text, re.M))
    if passed and passed[1] == name and codes == ["-1"] and not wrong and len(metrics) == count:
        record.update(status="passed", gestures=int(passed[2]))
    else:
        record["error"] = android_error(text) + menu_state(record["metrics"])
    return record


def verify_decoder(metrics, name):
    def metric(key):
        require(key in metrics, f"{name}: missing {key}")
        return metrics[key]

    def flag(key):
        value = metric("decoder_" + key)
        require(value in (0, 1), f"{name}: invalid decoder_{key} flag")
        return value

    hw, sw = flag("hardware"), flag("software")
    fallback = hw * flag("software_supported")
    require(hw + sw == 1 and flag("injected") == metric("decoder_errors") == 1
            and flag("fallback_expected") == fallback
            and flag("manual_retry") == flag("error_ui") == 1 - fallback
            and flag("software_after") == (sw or fallback),
            f"{name}: inconsistent decoder failure, fallback or retry flags")
    require(min(metric("decoder_frames_before"), metric("decoder_frames_after")) >= 3
            and metric("decoder_audio_buffers") > 0
            and 0 <= metric("decoder_resume_error_ms") < 2500,
            f"{name}: expected 3 frames on each side, audio output and resume error below 2500 ms")


def verify(report, expected):
    require(re.fullmatch(r"[a-f0-9]{40}", expected), "Expected a full commit SHA")
    require(report["commit"] == expected, "The tested revision does not match the release")
    require(report["complete"] is True, "Run incomplete")
    require(re.fullmatch(r"[a-f0-9]{64}", report["apk_sha256"]), "Missing instrumentation APK hash")
    validate_cases(report["cases"], REQUIRED)


def validate_cases(rows, required):
    require(required and [case["name"] for case in rows] == list(required),
            "Empty, partial, duplicated or unexpected scenario list")
    for case in rows:
        name = case["name"]
        require(case.get("status") == "passed" and type(case.get("gestures")) is int and case["gestures"] > 0,
                f"{name}: required scenario did not pass")
        measure = case.get("metrics")
        require(type(case.get("elapsed_ms")) is int and case["elapsed_ms"] > 0 and
                isinstance(measure, dict) and all(type(value) is int for value in measure.values()),
                f"{name}: invalid measurements")
        if name in ("player_decoder", "player_software"):
            verify_decoder(measure, name)
            if name == "player_software":
                require(measure["decoder_software"] == 1, f"{name}: software-only scenario used hardware")
        if name in ("home_list", "home_tiles", "home_strip", "home_compact"):
            require(measure.get("catalog_items") == 2000 and measure.get("hold_steps", 0) >= 3,
                    f"{name}: expected catalog_items=2000 and hold_steps >= 3")
        if name == "player_completion":
            require(0 <= measure.get("resume_error_ms", -1) < 1500 and
                    0 <= measure.get("restart_ms", -1) <= 2500 and
                    14500 <= measure.get("ended_ms", -1) <= 15100,
                    f"{name}: expected resume error < 1500 ms, restart <= 2500 ms, end at 14500-15100 ms")
        if name in ("player_folder_sequence", "player_smb_sequence", "player_tree_sequence", "player_file_sequence"):
            require(2500 <= measure.get("part_two_ms", -1) <= 3050 and
                    3500 <= measure.get("part_ten_ms", -1) <= 4050,
                    f"{name}: expected part_two_ms=2500-3050 and part_ten_ms=3500-4050")
        if name in ("player_folder_sequence", "player_smb_sequence"):
            require(measure.get("folders_read") == (3 if name == "player_smb_sequence" else 1),
                    f"{name}: incorrect network traversal")
        if name == "player_smb_sequence":
            require(measure.get("frame_focus") == 1, f"{name}: catalog lacks focus on first Home frame")
            require(measure.get("reopen_press") == 1, f"{name}: missing single long OK after playback")
            require(measure.get("cancelled_folder") == 1, f"{name}: unverified Back while loading a folder")
        if name in ("player_tree_sequence", "player_audio_sequence"):
            require(min(measure.get("first_audio_buffers", 0), measure.get("next_audio_buffers", 0)) > 0,
                    f"{name}: missing audio transition")
        if name == "player_file_sequence":
            require(measure.get("recorded_movies") == 2, f"{name}: expected recorded_movies=2")
        if name == "player_error":
            require(measure.get("second_missing", 0) > 0 and measure.get("retried_movie_frames", 0) >= 3,
                    f"{name}: missing failed second movie or retry")
        if name == "smb_wire":
            require(measure.get("smb_bytes", 0) > 65536 and measure.get("smb_requests", 0) > 1
                    and measure.get("smb_offset", 0) > 65536, f"{name}: missing SMB2 client or server evidence")
        if name in ("player_seek", "player_playing", "smb_wire"):
            require(min(measure.get("delayed_reads", 0), measure.get("buffering_deferrals", 0)) > 0,
                    f"{name}: did not exercise slow reads")
            for side in ("left", "right"):
                require(measure.get(side + "_frames", 0) > 0 and measure.get(side + "_steps", 0) >= 4
                        and measure.get(side + "_held_ms", 0) >= 2000
                        and measure.get(side + "_travel_ms", 0) > 45_000
                        and measure.get(side + "_settle_ms", -1) >= 0
                        and 0 <= measure.get(side + "_pts_error_ms", -1) < 1500,
                        f"{name}: {side} seek needs output, >=4 steps in >=2 s, >45 s travel, "
                        "reported settling time and PTS error below 1500 ms")


class Device:
    def __init__(self, serial):
        self.adb = ["adb", "-s", serial]

    def call(self, *args, timeout=30):
        result = subprocess.run(self.adb + list(args), capture_output=True, timeout=timeout, check=True)
        return result.stdout.decode("utf-8", errors="replace").replace("\r", "").strip()

    def shell(self, *args):
        return self.call("shell", *args)

    def exists(self, package):
        return "package:" + package in self.shell("pm", "list", "packages", "-u", package).splitlines()

    def identity(self, package):
        require(package in (PACKAGE, TARGET), "Unexpected package")
        fields = self.shell("dumpsys", "package", package)
        found = re.search(r"firstInstallTime=[^\n]+", fields)
        require(found, "Missing package installation identity")
        return found[0]

    def check_avd(self):
        require(self.adb[-1] == "emulator-5554" and
                self.call("emu", "avd", "name").splitlines()[:1] == ["Svitlycia"] and
                self.shell("getprop", "ro.build.version.sdk") == "34" and
                any(self.shell("getprop", key) == "1" for key in ("ro.kernel.qemu", "ro.boot.qemu")),
                "Expected the disposable Svitlycia API 34 emulator")

    def prepare_avd(self):
        # Only the CI AVD can acknowledge Android's one-time fullscreen tutorial.
        self.check_avd()
        self.shell("input", "keyevent", "KEYCODE_WAKEUP")
        self.shell("wm", "dismiss-keyguard")
        text = self.call("shell", "am", "instrument", "-w", "-e", "case", "prepare_avd",
                         PACKAGE + "/" + PACKAGE + ".Runner", timeout=45)
        states = re.findall(r"^INSTRUMENTATION_RESULT: fullscreen=(.*)$", text, re.M)
        codes = re.findall(r"^INSTRUMENTATION_CODE: (.*)$", text, re.M)
        known = ("ready", "confirmed", "wrong_device", "asleep", "locked", "tutorial_click_failed",
                 "tutorial_open", "no_window", "system_window", "other_window", "unstable_focus", "setup_error")
        require(len(states) == 1 and states[0] in known, "Missing fullscreen preparation result")
        state = states[0]
        require(state in ("ready", "confirmed") and codes == ["-1"] and not re.search(
            r"^INSTRUMENTATION_(?:FAILED|ABORTED|(?:RESULT|STATUS): (?:shortMsg|longMsg|Error|diagnostic)=)",
            text, re.M), f"AVD fullscreen preparation failed ({state})")
        print(f"AVD fullscreen preparation: {state}", flush=True)
        return state

    def run(self, name, *extras):
        require(name in REQUIRED, "Unexpected Android test")
        response = self.call("shell", "am", "instrument", "-w", "-e", "case", name, *extras,
                             PACKAGE + "/" + PACKAGE + ".Runner", timeout=120)
        case = parse(name, response)
        if case["status"] == "failed":
            flags = startup_failure(case)
            detail = startup_reason(flags, case["metrics"]) if flags else case["error"]
            annotate(f"instrumentation / {name}: " + detail)
        return case


def wire_run(device, project, checkpoint=None):
    from wire import share
    require(re.fullmatch("emulator-[0-9]+", device.adb[-1]) and any(
        device.shell("getprop", prop) == "1" for prop in ("ro.kernel.qemu", "ro.boot.qemu")
    ), "SMB2 loopback routing requires an Android emulator")
    with share(project) as (port, counts):
        if checkpoint:
            checkpoint("instrumentation", "smb_wire")
        case = device.run("smb_wire", "-e", "port", str(port))
        if checkpoint:
            checkpoint("smb_shutdown", "smb_wire", case)
    case["metrics"].update(counts)
    return case


HOME_CHECKS = {
    "home_window": "window has no focus",
    "home_nav": "Compose navigator missing",
    "home_en": "English test profile not initialized",
    "current_resumed": "activity not resumed",
}


def startup_failure(case):
    """Only compare the initial Home predicate, never error strings or later waits."""
    metrics = case["metrics"]
    if case["status"] != "failed" or metrics.get("startup_timeout") != 1 or metrics.get("launch_gestures") != 0:
        return None
    flags = tuple(metrics.get(key) for key in HOME_CHECKS)
    if not all(type(bit) is int and bit in (0, 1) for bit in flags) or all(flags):
        return None
    return flags


def startup_reason(flags, metrics):
    missing = ", ".join(label for label, bit in zip(HOME_CHECKS.values(), flags) if not bit)
    fields = ("window_focus", "current_focus", "resumed", "same_activity", "attached", "visible",
              "interactive", "keyguard", "home_window_seen", "home_nav_seen", "home_en_seen", "launch_destroyed")
    state = " ".join(f"{key}={metrics[key]}" for key in fields
                     if type(metrics.get(key)) is int and metrics[key] in (0, 1))
    return f"First Home timed out before input. Unmet checks: {missing}. {state}".rstrip()


def run(device, project, report_path, expected, *, device_only=False, progress=None, ci_avd=False):
    project = project.resolve()
    cases = tuple(name for name in REQUIRED if not device_only or name != "smb_wire")
    require(cases, "No test cases")
    require(re.fullmatch(r"[a-f0-9]{40}", expected) and
            (project / "revision").read_text(encoding="ascii") == expected, "Unexpected test build")
    require(not report_path.exists(), "Use a fresh report file")
    packages = {
        TARGET: project / "target/build/outputs/apk/debug/target-debug.apk",
        PACKAGE: project / "app/build/outputs/apk/local/app-local.apk",
    }
    report = {} if progress is None else progress
    report.update(commit=expected, complete=False, cases=[], stage="preflight", active_case=None,
                  apk_sha256=hashlib.sha256(packages[PACKAGE].read_bytes()).hexdigest())
    owned = {}

    def save():
        report_path.write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")

    def checkpoint(stage, name=None, partial=None):
        report.update(stage=stage, active_case=name)
        if partial is not None:
            report["android_result"] = partial
        save()

    def fail(error):
        report["failure"] = {"stage": report["stage"], "case": report["active_case"], "reason": reason(error)}
        if report["stage"] == "instrumentation" and isinstance(error, subprocess.SubprocessError):
            output = getattr(error, "stdout", None)
            if isinstance(output, bytes) and b"INSTRUMENTATION_" in output:
                # Even an apparent PASS is incomplete if the host command failed.
                detail = android_error(output.decode("utf-8", errors="replace").replace("\r", ""))
                report["android_result"] = {"name": report["active_case"], "status": "failed", "error": detail}
        save()

    for package in packages:
        try:
            already_installed = device.exists(package)
        except Exception as error:
            fail(error)
            raise
        require(not already_installed, f"Test package already installed: {package}")

    try:
        if ci_avd:
            checkpoint("check_avd")
            require(not device_only, "CI setup cannot run in device-only mode")
            device.check_avd()
        for package, path in packages.items():
            checkpoint("install_target" if package == TARGET else "install_launcher")
            require("Success" in device.call("install", str(path), timeout=120), "Package installation failed")
            owned[package] = device.identity(package)
        if ci_avd:
            checkpoint("fullscreen")
            report["fullscreen"] = device.prepare_avd()
        previous_startup = None
        for name in cases:
            checkpoint("reset", name)
            require(device.identity(PACKAGE) == owned[PACKAGE], "Different test installation")
            require(device.shell("pm", "clear", PACKAGE) == "Success", "Cannot start with an empty profile")
            checkpoint("smb_start" if name == "smb_wire" else "instrumentation", name)
            start = time.monotonic()
            case = wire_run(device, project, checkpoint) if name == "smb_wire" else device.run(name)
            case["elapsed_ms"] = round((time.monotonic() - start) * 1000)
            report["cases"].append(case)
            report.pop("android_result", None)
            startup = startup_failure(case)
            if startup is not None and startup == previous_startup:
                checkpoint("startup", name)
                raise GateError("Two consecutive startup failures. " + startup_reason(startup, case["metrics"]))
            previous_startup = startup
            checkpoint("recorded")
            if case["status"] == "passed":
                print(f"{name} passed in {case['elapsed_ms']} ms", flush=True)
    except Exception as error:
        fail(error)
        raise
    finally:
        cleanup_errors = []
        for package in reversed(owned):
            stage = "cleanup_target" if package == TARGET else "cleanup_launcher"
            if "failure" not in report and not cleanup_errors:
                try:
                    checkpoint(stage)
                except OSError:
                    # A failed report write must not skip the uninstall.
                    cleanup_errors.append({"stage": stage, "reason": "Could not write cleanup checkpoint"})
            try:
                require(device.identity(package) == owned[package], "Different test installation")
                require("Success" in device.call("uninstall", package, timeout=60) and not device.exists(package),
                        "Could not remove test package")
            except Exception as error:
                cleanup_errors.append({"stage": stage, "reason": reason(error)})
        if cleanup_errors:
            report["cleanup_errors"] = cleanup_errors
            if "failure" not in report:
                error = GateError(cleanup_errors[0]["reason"])
                fail(error)
                raise error
            save()  # Keep the original error and its active case.
    if device_only:
        checkpoint("validation")
        validate_cases(report["cases"], cases)
        print(f"Checked {len(cases)} on-device cases. No emulator SMB route, ineligible for release.")
    else:
        report["complete"] = True
        checkpoint("finished")


def execute(args):
    # Keep progress from this process only. Never echo a downloaded report's
    # stage, error text or case names before validating the trusted manifest.
    progress = {"stage": "preflight"}
    try:
        if args.command == "run":
            run(Device(args.serial), args.project, args.report, args.expected,
                device_only=args.device_only, progress=progress, ci_avd=args.ci_avd)
            if args.device_only:
                return 0
        progress["stage"] = "validation"
        verify(json.loads(args.report.read_text(encoding="utf-8")), args.expected)
    except Exception as error:
        where = progress["stage"]
        if progress.get("active_case") in REQUIRED:
            where += " / " + progress["active_case"]
        annotate(f"{where}: {reason(error)}")
        return 1
    print(f"Verified {len(REQUIRED)} required scenarios for {args.expected}")
    return 0


if __name__ == "__main__":
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("command", choices=["run", "verify"])
    cli.add_argument("--expected", required=True)
    cli.add_argument("--report", type=Path, required=True)
    cli.add_argument("--project", type=Path)
    cli.add_argument("--serial")
    cli.add_argument("--ci-avd", action="store_true", help="Prepare the fresh CI emulator for fullscreen")
    cli.add_argument("--device-only", action="store_true", help="Physical device subset, never a release pass")
    args = cli.parse_args()
    if args.command == "run":
        if not args.serial or not args.project:
            cli.error("Pass --serial and --project for a run")
    elif args.device_only or args.ci_avd:
        cli.error("Device launch flags do not apply to a report")
    raise SystemExit(execute(args))
