# D-pad navigation and folder animation

Measure how quickly a selection reaches a committed frame and how the contents of a folder move when it opens or closes. The probe builds a separate Android app with artificial folders and labels. It requests no media permissions and cannot become the default home screen.

## Run a sample

Use a hardware-accelerated Android TV test device or emulator running Android 10 (API 29) or later. Follow the [build guide](../../docs/BUILD.md) and start in a trusted Git checkout. The preparation script creates a new directory from a commit. Keep the checkout available while building the copy.

```sh
python -B tools/probe/prepare.py HEAD ../svitlycia-navigation
cd ../svitlycia-navigation
sh gradlew :app:assembleLocal
```

In Windows PowerShell use `.\gradlew.bat` in place of `sh gradlew`. Replace `SERIAL` with the test device serial. Check that the exact probe package is absent before installing. Use an isolated test device because the test activity accepts explicit launches.

```sh
adb -s SERIAL shell pm list packages -u org.quiettv.launcher.probe
adb -s SERIAL install app/build/outputs/apk/local/app-local.apk
adb -s SERIAL shell am start -S -W -n org.quiettv.launcher.probe/org.quiettv.launcher.MainActivity --ez grid false --ei count 500
adb -s SERIAL shell pidof org.quiettv.launcher.probe
```

Use the returned process ID for `PID`. Wait for `done` or a line beginning with `fail` in the run's messages.

```sh
adb -s SERIAL logcat -d --pid=PID -s QTVProbe:I
```

| Launch option | Coverage |
| --- | --- |
| `--ez grid true` | Tiles instead of a list |
| `--ez light true` | Light theme instead of dark |
| `--ei count 3` | Short folder |
| `--ei count 10000` | Maximum folder size. Runs with at least 500 items include a series of single and repeated key events |
| `--ez extended true --ei count 503` | Additional positions near the edge and middle, nested folders, changes of direction and Back |

Start a fresh run for each combination. The standard sequence opens A, navigates to B, opens it, goes back and reopens it. Check that focus moves to a child of the selected folder and returns to the parent after Back.

## Repeat a catalog stress test

Use the same isolated build. This command requests 100 cycles with two synthetic drives. Each cycle opens a folder, holds a direction, removes and reconnects the second drive, checks the selected item, then presses Back. Set `--ez grid true` for tiles. Increase `cycles` for longer runs (maximum 10,000).

```sh
adb -s SERIAL shell am start -S -W -n org.quiettv.launcher.probe/org.quiettv.launcher.MainActivity --ei count 1000 --ei cycles 100
```

Filter the probe log for `stress`. Expect `done` and no `fail`. Compare process PSS and heap usage after warm-up across multiple checkpoints. A rising sample alone can reflect pending garbage collection. Keep the probe foreground while it runs.

## Interpret the log

- `eventToCommitMs` measures the time from synthetic key dispatch on the UI thread to the frame-commit callback for the new selection. Remote transmission, ADB latency and physical display scan-out are outside this interval. Compare runs on the same display and build type. Count `coalesced` events separately.
- `commits` contains marker coordinates for submitted frames. A six-pixel magenta stripe marks the target row. PixelCopy reads a one-pixel-wide vertical strip of the synthetic window. `pixels` contains the observed row coordinates. No image is saved.
- `stable=true` means the stripe stayed at its initial Y coordinate for all sampled frames. The launcher can intentionally recenter the selection. If `stable=false`, compare the trajectory, final focus and expected layout. A missing marker can mean the row left the viewport. The probe assumes the regular header height in each theme.
- A hold starts with one key-down, waits 305 ms, sends 49 repeats about 40 ms apart and ends with one key-up. All events share the same down time. `noMove` indicates an event without a selection change, such as a fractional step during acceleration. Exclude it from latency samples. Use a physical remote to check device-specific timing and reversals.

Remove the probe you installed when finished.

```sh
adb -s SERIAL uninstall org.quiettv.launcher.probe
```

See the [regression checklist](../qa/README.md) for section limits, nested folders and changes during a long press.
