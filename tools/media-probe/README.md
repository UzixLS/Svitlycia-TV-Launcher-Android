# Read-only SMB playback checks

This Android instrumentation runner checks whether Svitlycia can find and play a set of files on a configured SMB share. It runs inside the installed local build's process. Use a dedicated test device and profile with no active playback or unsaved changes. Instrumentation takes control of the launcher process for the duration of a run.

For a USB drive, use the separate [local playback probes](../playback/README.md).

## Prepare the target and test cases

1. Follow the [build guide](../../docs/BUILD.md) and install the `local` build from a trusted checkout on the test device. Use the same commit, application ID and signing key for the target of the instrumentation build.
2. In Svitlycia, add a read-only [SMB source](../../docs/SMB.md) named `Lab`. Its name must be unique, ignoring case. Use a share containing only authorized test media. Keep credentials out of the name and test manifest.
3. Outside the checkout, create a private UTF-8 JSON Lines file named `examples.jsonl`. Use one object per line. Each entry needs a unique positive integer `id` and a path relative to the configured folder. Match the exact case of each path segment. An optional `size` in bytes rejects a file whose length has changed.

```jsonl
{"id":1,"path":"Examples/Example.mp4"}
{"id":2,"path":"Examples/Track.m4a","size":1048576}
```

Replace these examples with your own paths and sizes. The runner resolves each path by listing its parent folders. It checks the launcher's visibility filters and can include matching audio and subtitle files from the same directory.

## Build the instrumentation APK

Start in the checkout, using a new destination directory. The script packages the IDs, expected sizes and hashes of individual path segments in a test asset. Guessable names can still be identified. Keep the manifest, generated project and test APK private.

```sh
python -B tools/media-probe/prepare.py HEAD ../svitlycia-smb-check ../examples.jsonl
cd ../svitlycia-smb-check
sh gradlew :app:assembleLocalAndroidTest
```

In Windows PowerShell use `.\gradlew.bat` instead of `sh gradlew`. The script references the checkout's optional local debug key if present. Otherwise use the same Android debug signing setup as the installed local build.

## Run

Replace `SERIAL` with the test device serial. Confirm that the target app is installed and the exact instrumentation package ID is unused. Install only the generated test APK at this step.

```sh
adb -s SERIAL shell pm list packages -u org.quiettv.launcher.codecprobe
adb -s SERIAL install -t app/build/outputs/apk/androidTest/local/app-local-androidTest.apk
adb -s SERIAL shell am instrument -w -e alias Lab -e profile scan org.quiettv.launcher.codecprobe/org.quiettv.launcher.player.BatchProbe
adb -s SERIAL shell am instrument -w -e alias Lab -e profile full -e ids 1,2 -e span 1800 -e pause 1 org.quiettv.launcher.codecprobe/org.quiettv.launcher.player.BatchProbe
```

Run one batch at a time. Set the profile with `-e profile NAME`.

| Profile | Coverage |
| --- | --- |
| `scan` | Resolves the catalog and records visibility, file type, size and companion track counts. No decoding. |
| `quick` | Samples the start of each video or audio file. |
| `full` | Also tries alternate audio tracks and, when seekable, samples the middle and near the end. |

With no `ids` argument, `scan` processes all entries. Playback profiles default to the first 20. Use `-e first N` to skip N entries and `-e limit N` to set a batch size. A comma-separated `-e ids 2,1` overrides both and runs in the supplied order.

| Option | Default | Meaning |
| --- | --- | --- |
| `-e lookup` | 25000 | Directory lookup budget in milliseconds |
| `-e timeout` | 12000 | Startup or seek timeout per window in milliseconds |
| `-e span` | 1500 | Observation window in milliseconds once playback starts |
| `-e switches` | 4 | Maximum alternate audio tracks to try in `full` |
| `-e pause 1` | Off | Check pause and resume in `full` |
| `-e codec 1` | Off | Include the device's advertised AV1 decoder capabilities |

## Read the results

Each `metrics` object with `event=done` is a result for one ID. Review `status`, `stage`, individual `windows` and track changes. The final instrumentation exit code alone cannot establish that every file passed.

- `missing`, `hidden`, `filtered` and `changed` identify catalog or input issues. `alias` means the runner could not unambiguously resolve the configured source.
- In `full`, `seek=short` means playback ended early or there was insufficient duration for both windows. `seek=unavailable` means the source had no usable seek information. Check which windows actually ran.
- Compare `landing` and `pos` against `target`. Compare `frames` with expected cadence, `blocks` with available audio and `maxGap` with steady frame intervals. A `surface` result means the reader saw no fresh video frame despite a render callback. Retry with a longer observation window and compare the file's actual track end times before attributing a failure to a codec.
- An `abort` event, `fixture` error or watchdog timeout requires investigation. The runner uses private player fields to attach the silent renderer. After changing player internals, check that binding before interpreting failures. To resume an interrupted batch, pass the remaining IDs explicitly.

The test disables position history. The image reader releases frames without inspecting pixels, and the audio sink discards PCM buffers. Successful decoding alone cannot verify speaker output, perceived synchronization or HDMI frame pacing.

## Clean up

Uninstall only the instrumentation package you installed. Remove the test share configuration when finished and keep results outside the repository.

```sh
adb -s SERIAL uninstall org.quiettv.launcher.codecprobe
```
