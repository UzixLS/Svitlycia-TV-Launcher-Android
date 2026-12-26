#!/usr/bin/env bash
# Usage: bash tools/release/sign-apk.sh <unsigned.apk> <signed.apk> <versionName>
# Run in a trusted, isolated signing step after :app:assembleRelease.
set +x
set -euo pipefail
umask 077

fail() {
    printf 'Release signing failed: %s\n' "$1" >&2
    exit 1
}

[[ $# == 3 ]] || fail 'Expected an unsigned APK, output APK and version name.'
input=$1
output=$2
version=$3
[[ $version =~ ^[0-9][0-9A-Za-z._+-]*$ ]] || fail 'Invalid version name.'
[[ $input != -* && -f $input && ! -L $input ]] || fail 'Missing input APK.'
[[ $output == *.apk && ! -e $output && ! -L $output ]] || fail 'Expected a new APK output path.'

# Only apksigner sign needs the two passwords. Never pass either in its argument list.
for name in ANDROID_KEYSTORE_BASE64 ANDROID_KEYSTORE_PASSWORD ANDROID_KEY_ALIAS \
            ANDROID_KEY_PASSWORD ANDROID_CERT_SHA256; do
    [[ -n ${!name:-} ]] || fail "Missing $name."
    export -n "${name?}"
done
[[ ${ANDROID_KEY_ALIAS,,} != androiddebugkey ]] || fail 'Debug keys are not permitted.'
[[ $ANDROID_CERT_SHA256 =~ ^[[:xdigit:]]{64}$ ||
   $ANDROID_CERT_SHA256 =~ ^([[:xdigit:]]{2}:){31}[[:xdigit:]]{2}$ ]] ||
    fail 'Expected a SHA-256 certificate fingerprint.'
expected=${ANDROID_CERT_SHA256//:/}
sdk=${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}
tools=$sdk/build-tools/36.0.0
[[ -n $sdk && -x $tools/apksigner && -x $tools/aapt2 ]] || fail 'Android Build Tools 36.0.0 required.'
[[ ${RUNNER_TEMP:-} == /* && -d $RUNNER_TEMP ]] || fail 'Runner temporary directory required.'

# Check the actual manifest. A local APK shares the release package and version,
# but is already signed with a development key.
badging=$("$tools/aapt2" dump badging "$input" 2>/dev/null) || fail 'Cannot read APK metadata.'
package=${badging%%$'\n'*}
[[ $package == "package: name='org.quiettv.launcher' "* &&
   " $package " == *" versionName='$version' "* ]] || fail 'Package or version mismatch.'
[[ $badging != *$'\n'application-debuggable* ]] || fail 'Debuggable APK rejected.'
if "$tools/apksigner" verify "$input" >/dev/null 2>&1; then
    fail 'Expected an unsigned release APK.'
fi

work=$(mktemp -d -- "$RUNNER_TEMP/svitlycia-sign.XXXXXXXX") || fail 'Cannot create private workspace.'
trap 'rm -rf -- "$work"' EXIT
trap 'exit 1' HUP INT TERM
store=$work/keystore
staged=$work/release.apk
printf '%s' "$ANDROID_KEYSTORE_BASE64" | tr -d '\r\n' | base64 --decode >"$store" 2>/dev/null ||
    fail 'Invalid keystore encoding.'
unset ANDROID_KEYSTORE_BASE64
case $(od -An -N4 -tx1 -- "$store" | tr -d '[:space:]') in
    feedfeed) type=JKS ;;
    30*) type=PKCS12 ;;
    *) fail 'Expected a JKS or PKCS12 keystore.' ;;
esac

# API 26+ accepts v2 signatures. Disable JAR signatures and the detached v4 sidecar.
ANDROID_KEYSTORE_PASSWORD="$ANDROID_KEYSTORE_PASSWORD" ANDROID_KEY_PASSWORD="$ANDROID_KEY_PASSWORD" \
    "$tools/apksigner" sign --ks "$store" --ks-type "$type" --ks-key-alias "$ANDROID_KEY_ALIAS" \
    --ks-pass env:ANDROID_KEYSTORE_PASSWORD --key-pass env:ANDROID_KEY_PASSWORD \
    --debuggable-apk-permitted false --v1-signing-enabled false --v2-signing-enabled true \
    --v3-signing-enabled true --v4-signing-enabled false --in "$input" --out "$staged" \
    </dev/null >/dev/null 2>&1 || fail 'Could not sign the release APK.'
unset ANDROID_KEYSTORE_PASSWORD ANDROID_KEY_PASSWORD ANDROID_KEY_ALIAS
rm -f -- "$store"

# Match the certificate fingerprint, not the public key digest also printed here.
report=$("$tools/apksigner" verify --verbose --print-certs "$staged" 2>/dev/null) ||
    fail 'APK signature verification failed.'
grep -Fxq 'Number of signers: 1' <<<"$report" || fail 'Expected exactly one signer.'
grep -Fxq 'Verified using v2 scheme (APK Signature Scheme v2): true' <<<"$report" ||
    fail 'Missing APK Signature Scheme v2.'
dn=$(sed -n 's/^Signer #1 certificate DN: //p' <<<"$report")
[[ -n $dn && ${dn,,} != *'android debug'* ]] || fail 'Missing or debug signing identity.'
digest=$(sed -n 's/^Signer #1 certificate SHA-256 digest: //p' <<<"$report")
[[ ${digest,,} == "${expected,,}" ]] || fail 'Unexpected signing certificate.'

# Expose only a verified APK. Never replace an existing release file.
mv -nT -- "$staged" "$output" && [[ ! -e $staged ]] || fail 'Cannot publish the signed file locally.'
printf '%s\n' 'Release APK signed and verified.'
