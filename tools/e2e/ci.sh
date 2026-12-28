#!/usr/bin/env bash
# Run only on a fresh Linux runner. A missing accelerator or timeout is a failed check.
set -euo pipefail

stage=inputs
report="${2:-}"
pid=''
rc=0
trap '
    rc=$?
    if (( rc != 0 )); then
        # These labels are fixed by this script. Emulator logs can contain ADB key material.
        echo "::error title=Android E2E::$stage failed (exit $rc)."
        if [[ -n $report && ! -e $report ]]; then
            echo "{\"complete\":false,\"stage\":\"$stage\",\"exit_code\":$rc,\"cases\":[]}" > "$report" || true
        fi
    fi
    if [[ -n $pid ]] && kill -0 "$pid" 2>/dev/null; then
        timeout 10 adb -s "$serial" emu kill >/dev/null 2>&1 || kill "$pid" || true
    fi
    exit "$rc"
' EXIT

: "${ANDROID_HOME:?}" "${RUNNER_TEMP:?}" "${EXPECTED:?}"
suite="$(cd "$(dirname "$0")" && pwd)"
project="$(cd "$1" && pwd)"
test -n "$report"
test "$(git -C "$project" rev-parse HEAD)" = "$EXPECTED"
test -s "$project/tools/e2e/Driver.kt"
test -s "$project/tools/e2e/gate.py"
lab=$(mktemp -d "$RUNNER_TEMP/svitlycia.XXXXXXXX")
export ANDROID_AVD_HOME="$lab/avds"
export PATH="$ANDROID_HOME/cmdline-tools/latest/bin:$ANDROID_HOME/platform-tools:$ANDROID_HOME/emulator:$PATH"
mkdir "$ANDROID_AVD_HOME"
image='system-images;android-34;default;x86_64'
serial=emulator-5554

stage=sdk
sdkmanager --sdk_root="$ANDROID_HOME" --install platform-tools emulator "$image" </dev/null
test -s "$ANDROID_HOME/system-images/android-34/default/x86_64/system.img" || {
    echo 'Missing Android 34 x86_64 image. Check Android SDK licenses.' >&2
    exit 1
}
stage=media-tools
command -v ffmpeg >/dev/null
python3 -m venv "$lab/python"
python="$lab/python/bin/python"
"$python" -m pip install --disable-pip-version-check --quiet --only-binary=impacket impacket==0.13.1
stage=acceleration
test -c /dev/kvm
# Give only this job's user access to KVM on the disposable hosted VM.
if [[ ! -w /dev/kvm ]]; then
    sudo chown "$(id -u)" /dev/kvm
fi
emulator -accel-check
stage=avd
printf 'no\n' | avdmanager create avd --name Svitlycia --package "$image"
cat >> "$ANDROID_AVD_HOME/Svitlycia.avd/config.ini" <<'EOF'
hw.lcd.width=1280
hw.lcd.height=720
hw.lcd.density=160
hw.initialOrientation=landscape
hw.dPad=yes
hw.keyboard=yes
hw.mainKeys=yes
hw.camera.back=none
hw.camera.front=none
EOF

stage=prepare-tests
python3 -B "$suite/prepare.py" --source "$project" "$lab/app"
stage=test-apks
"$project/gradlew" -p "$lab/app" --no-daemon --max-workers=2 :app:assembleLocal :target:assembleDebug
stage=adb
adb start-server
devices=$(adb devices)
if grep -q '^emulator-5554[[:space:]]' <<< "$devices"; then
    echo "Expected a fresh runner" >&2
    exit 1
fi
stage=emulator-boot
emulator -avd Svitlycia -accel on -gpu swiftshader -cores 2 -memory 2048 -port 5554 \
    -no-window -no-snapshot -no-boot-anim -no-audio -no-metrics > "$lab/emulator.log" 2>&1 &
pid=$!
for _ in {1..100}; do
    if ! kill -0 "$pid" 2>/dev/null; then break; fi
    if [[ $(timeout 4 adb -s "$serial" shell getprop sys.boot_completed 2>/dev/null | tr -d '\r') == 1 ]]; then
        stage=unlock-screen
        timeout 10 adb -s "$serial" shell wm dismiss-keyguard
        stage=device-tests
        "$python" -B "$suite/gate.py" run --project "$lab/app" --expected "$EXPECTED" --report "$report" --serial "$serial"
        exit 0
    fi
    sleep 3
done
echo "Android did not boot in the allowed time" >&2
exit 1
