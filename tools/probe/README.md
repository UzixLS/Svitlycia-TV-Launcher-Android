# Repeatable TV navigation check

Use an Android TV test device on API 29 or later. This probe is built outside the application source set. It uses a separate package, has no HOME category and no media permissions, and has no access to the actual catalog. The artificial folders contain labels only. No test manifests or measurement callbacks ship in a Svitlycia APK.

1. From this Git checkout create a fresh disposable directory with `python tools/probe/prepare.py HEAD ../quiettv-test`. For the historical baseline substitute revision `8d8c5f4`. The original repository must stay in place while the test directory builds. Both directories use the same local build configuration.
2. In the new directory use `gradlew :app:assembleLocal` for both versions. On Linux and macOS run `sh gradlew`. Consult the main README for offline builds.
3. Check that the selected emulator or TV has no unrelated `org.quiettv.launcher.probe` installation. Install the probe APK on that device only. Never replace a package of unknown origin.
4. Launch the explicit activity. Use `--ez grid true` for tiles, `--ez light true` for the light theme, and optionally `--ei count 10000` for a large folder or `--ei count 3` for a short one.

```sh
adb -s <verified-device> shell am start -S -W -n org.quiettv.launcher.probe/org.quiettv.launcher.MainActivity --ez grid false --ei count 500
adb -s <verified-device> logcat -d -s QTVProbe:I
```

5. Wait for the run marker `done`. Read the output from that process only. The first folder expands, single taps and held-key repeats move within it, page jumps reach the adjacent folder and OK opens it. On opening the second folder the before and after Y values must match. A six-pixel test stripe is placed at the top of the marker row. After each submitted frame, the fixture samples a one-pixel-wide strip of its own synthetic window with Android PixelCopy. The marker must be present at that same coordinate, and the focus must land inside that folder. Only numeric results are retained. The test UI never contains user media. Repeat with tiles, both themes and small and large inputs. Remove your own probe after the run.

`eventToCommitMs` starts immediately before dispatching a synthetic Android key event on the UI thread, and ends at the frame-commit callback for the corresponding Compose selection. It includes the app and rendering work, not IR transmission, ADB latency or panel scan-out. The synthetic held sequence tests individual repeats, not physical button timing. Rapid input can coalesce. Report omitted samples separately. Both versions should use the same build type and device. Keep recordings separate from timing runs.

Use `--ez extended true --ei count 503` with the current probe for the additional anchoring cases. The fixture positions the target near the upper edge or middle, then sends OK or Back through the real activity. The sequence exercises both directions, a non-first row and nested folders. Check every line with `stable=`.
