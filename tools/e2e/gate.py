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


def require(ok, message):
    if not ok:
        raise ValueError(message)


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
        errors = re.findall(r"^INSTRUMENTATION_STATUS: diagnostic=(.*)$", text, re.M)
        record["error"] = errors[0][:240] if errors else "Missing or unsuccessful Android result"
    return record


def verify_decoder(metrics):
    def flag(name):
        value = metrics["decoder_" + name]
        require(value in (0, 1), f"Invalid decoder flag: {name}")
        return value

    hw, sw = flag("hardware"), flag("software")
    fallback = hw * flag("software_supported")
    require(hw + sw == 1 and flag("injected") == metrics["decoder_errors"] == 1
            and flag("fallback_expected") == fallback
            and flag("manual_retry") == flag("error_ui") == 1 - fallback
            and flag("software_after") == (sw or fallback)
            and min(metrics["decoder_frames_before"], metrics["decoder_frames_after"]) >= 3
            and metrics["decoder_audio_buffers"] > 0
            and 0 <= metrics["decoder_resume_error_ms"] < 2500,
            "Missing proof of decoder failure and recovery")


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
        measure = case["metrics"]
        require(type(case.get("elapsed_ms")) is int and case["elapsed_ms"] > 0 and
                isinstance(measure, dict) and all(type(value) is int for value in measure.values()),
                f"{name}: invalid measurements")
        if name in ("player_decoder", "player_software"):
            verify_decoder(measure)
            if name == "player_software":
                require(measure["decoder_software"] == 1, "Software-only scenario used hardware")
        if name in ("home_list", "home_tiles", "home_strip", "home_compact"):
            require(measure.get("catalog_items") == 2000 and measure.get("hold_steps", 0) >= 3,
                    f"{name}: no long-list evidence")
        if name == "player_completion":
            require(0 <= measure.get("resume_error_ms", -1) < 1500 and
                    0 <= measure.get("restart_ms", -1) <= 2500 and
                    14500 <= measure.get("ended_ms", -1) <= 15100, "Incomplete video lifecycle")
        if name in ("player_folder_sequence", "player_smb_sequence", "player_tree_sequence", "player_file_sequence"):
            require(2500 <= measure.get("part_two_ms", -1) <= 3050 and
                    3500 <= measure.get("part_ten_ms", -1) <= 4050,
                    f"{name}: missing end frames from one or both movies")
        if name in ("player_folder_sequence", "player_smb_sequence"):
            require(measure.get("folders_read") == (3 if name == "player_smb_sequence" else 1),
                    f"{name}: incorrect network traversal")
        if name == "player_smb_sequence":
            require(measure.get("frame_focus") == 1, "Catalog lacks focus on first Home frame")
            require(measure.get("reopen_press") == 1, "Missing single long OK after playback")
            require(measure.get("cancelled_folder") == 1, "Unverified Back while loading a folder")
        if name in ("player_tree_sequence", "player_audio_sequence"):
            require(min(measure.get("first_audio_buffers", 0), measure.get("next_audio_buffers", 0)) > 0,
                    f"{name}: missing audio transition")
        if name == "player_file_sequence":
            require(measure.get("recorded_movies") == 2, "Incomplete sequence history")
        if name == "player_error":
            require(measure.get("second_missing", 0) > 0 and measure.get("retried_movie_frames", 0) >= 3,
                    "Missing failed second movie or retry")
        if name == "smb_wire":
            require(measure.get("smb_bytes", 0) > 65536 and measure.get("smb_requests", 0) > 1
                    and measure.get("smb_offset", 0) > 65536, "Missing SMB2 client or server evidence")
        if name in ("player_seek", "player_playing", "smb_wire"):
            require(min(measure.get("delayed_reads", 0), measure.get("buffering_deferrals", 0)) > 0,
                    f"{name}: did not exercise slow reads")
            for side in ("left", "right"):
                require(measure.get(side + "_frames", 0) > 0 and measure.get(side + "_steps", 0) >= 4
                        and measure.get(side + "_held_ms", 0) >= 2000
                        and measure.get(side + "_travel_ms", 0) > 45_000
                        and measure.get(side + "_settle_ms", -1) >= 0
                        and 0 <= measure.get(side + "_pts_error_ms", -1) < 1500,
                        f"{name}: missing evidence for {side} seek")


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
        return re.search(r"firstInstallTime=[^\n]+", fields)[0]

    def run(self, name, *extras):
        response = self.call("shell", "am", "instrument", "-w", "-e", "case", name, *extras,
                             PACKAGE + "/" + PACKAGE + ".Runner", timeout=120)
        return parse(name, response)


def wire_run(device, project):
    from wire import share
    require(re.fullmatch("emulator-[0-9]+", device.adb[-1]) and any(
        device.shell("getprop", prop) == "1" for prop in ("ro.kernel.qemu", "ro.boot.qemu")
    ), "SMB2 loopback routing requires an Android emulator")
    with share(project) as (port, counts):
        case = device.run("smb_wire", "-e", "port", str(port))
    case["metrics"].update(counts)
    return case


def run(device, project, report_path, expected, *, device_only=False):
    project = project.resolve()
    cases = tuple(name for name in REQUIRED if not device_only or name != "smb_wire")
    require(cases, "No test cases")
    require((project / "revision").read_text(encoding="ascii") == expected, "Unexpected test build")
    require(not report_path.exists(), "Use a fresh report file")
    packages = {
        TARGET: project / "target/build/outputs/apk/debug/target-debug.apk",
        PACKAGE: project / "app/build/outputs/apk/local/app-local.apk",
    }
    for package in packages:
        require(not device.exists(package), f"Test package already installed: {package}")
    report = {"commit": expected, "complete": False, "cases": [],
              "apk_sha256": hashlib.sha256(packages[PACKAGE].read_bytes()).hexdigest()}
    owned = {}

    def save():
        report_path.write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")

    save()
    try:
        for package, path in packages.items():
            require("Success" in device.call("install", str(path), timeout=120), f"Cannot install {package}")
            owned[package] = device.identity(package)
        for name in cases:
            require(device.identity(PACKAGE) == owned[PACKAGE], "Different test installation")
            require(device.shell("pm", "clear", PACKAGE) == "Success", "Cannot start with an empty profile")
            start = time.monotonic()
            case = wire_run(device, project) if name == "smb_wire" else device.run(name)
            case["elapsed_ms"] = round((time.monotonic() - start) * 1000)
            report["cases"].append(case)
            print(json.dumps(case, sort_keys=True), flush=True)
            save()
    finally:
        cleanup_errors = []
        for package in reversed(owned):
            try:
                require(device.identity(package) == owned[package], "Different test installation")
                require("Success" in device.call("uninstall", package, timeout=60) and not device.exists(package),
                        f"Cannot remove {package}")
            except (ValueError, TypeError, subprocess.SubprocessError) as error:
                cleanup_errors.append(str(error))
        require(not cleanup_errors, "Cleanup failed: " + ", ".join(cleanup_errors))
    if device_only:
        validate_cases(report["cases"], cases)
        print(f"Checked {len(cases)} on-device cases. No emulator SMB route, ineligible for release.")
    else:
        report["complete"] = True
        save()


if __name__ == "__main__":
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("command", choices=["run", "verify"])
    cli.add_argument("--expected", required=True)
    cli.add_argument("--report", type=Path, required=True)
    cli.add_argument("--project", type=Path)
    cli.add_argument("--serial")
    cli.add_argument("--device-only", action="store_true", help="Physical device subset, never a release pass")
    args = cli.parse_args()
    if args.command == "run":
        if not args.serial or not args.project:
            cli.error("Pass --serial and --project for a run")
        run(Device(args.serial), args.project, args.report, args.expected, device_only=args.device_only)
        if args.device_only:
            raise SystemExit(0)
    elif args.device_only:
        cli.error("A device-only report cannot be verified for release")
    verify(json.loads(args.report.read_text(encoding="utf-8")), args.expected)
    print(f"Verified {len(REQUIRED)} required scenarios for {args.expected}")
