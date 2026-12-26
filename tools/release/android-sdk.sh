#!/usr/bin/env bash
# GitHub's Ubuntu runners install the SDK without putting sdkmanager on PATH.
set -euo pipefail

[[ $1 == build || $1 == sign ]] || exit 2
sdk=${ANDROID_HOME:-${ANDROID_SDK_ROOT:-/usr/local/lib/android/sdk}}
export ANDROID_HOME="$sdk" ANDROID_SDK_ROOT="$sdk"
tools="$sdk/build-tools/36.0.0"

missing_packages() {
    missing=()
    if [[ $1 == build && ! -s "$sdk/platforms/android-36.1/android.jar" ]]; then
        missing+=("platforms;android-36.1")
    fi
    if [[ ! -x "$tools/aapt2" || ! -x "$tools/apksigner" || ! -s "$tools/lib/apksigner.jar" ]]; then
        missing+=("build-tools;36.0.0")
    fi
}

missing_packages "$1"
if (( ${#missing[@]} )); then
    manager="$sdk/cmdline-tools/latest/bin/sdkmanager"
    [[ -x "$manager" ]] || { echo "Missing Android SDK manager at $manager" >&2; exit 1; }
    "$manager" --sdk_root="$sdk" --install "${missing[@]}" </dev/null
    missing_packages "$1"
    if (( ${#missing[@]} )); then
        echo "Missing Android packages after installation: ${missing[*]}. Check SDK licenses." >&2
        exit 1
    fi
fi
printf 'ANDROID_HOME=%s\nANDROID_SDK_ROOT=%s\n' "$sdk" "$sdk" >>"$GITHUB_ENV"
