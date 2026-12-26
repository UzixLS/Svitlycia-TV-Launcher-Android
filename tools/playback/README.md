# Isolated playback probes

Use Android 13+ and local unprotected files you are authorized to play. Confirm the target and user consent before each session. The probes run on device and keep no copy of any media. The launch permission is limited to privileged callers such as the ADB shell.

1. From the Git checkout run `python -B tools/playback/prepare.py HEAD ../quiettv-playback`. For comparison use a separate output directory with revision `8d8c5f4`. Keep the original checkout available for any local build dependencies.
2. Build the disposable copy with `gradlew :app:assembleLocal` following the main README. Verify the separate package ID `org.quiettv.launcher.playbackprobe` is free on the chosen device. Install only that copy for this test.
3. Grant this temporary package `android.permission.READ_MEDIA_VIDEO` and launch its explicit activity from the shell. Read only the probe process's diagnostic tag.
4. After the test verify package identity and remove the temporary probe. Do not select or replace the HOME app.

```sh
adb -s <verified-device> shell am start -W -n org.quiettv.launcher.playbackprobe/org.quiettv.launcher.player.PlaybackProbeActivity -d content://media/<volume>/video/media/<id>
adb -s <verified-device> logcat -d --pid=<probe-pid> -s QuietTVProbe:I
```

The test uses the app's player with a covered secure video surface and a PCM sink that consumes buffers without playback. Audio focus, bookmarks, passthrough and audio offload are disabled. It verifies decoding, not speaker output or perceived synchronization. Inspect the selected tracks, decoder counters, time progression, decoded PCM byte count and first video frame before and after the seek. At a seek, the probe clears the first-frame flag. Require a new `firstFrame sought=true` event after the seek, progress at the expected position and increasing render counters. The periodic `first` value describes only the current phase. A 25-second timeout ends the sample automatically. Probe code and its temporary manifest are outside the application's source sets.

## Track controls

For the additional probes build the prepared copy from the current revision with `:app:assembleDebug` to allow reading the private result log via `run-as`. Grant the test package access to the authorized media categories on the chosen volume. Include audio access for a movie with separate sound files. The app does not inherit the normal player's optional folder grants or saved settings.

```sh
adb -s <verified-device> shell am start -W -n org.quiettv.launcher.playbackprobe/org.quiettv.launcher.player.ControlsProbeActivity -d content://media/<volume>/video/media/<id>
adb -s <verified-device> logcat -d --pid=<probe-pid> -s QControls:I
```

The activity delivers D-pad events through its window, observes the rendered menu, selects available sound tracks, seeks when an external sound file is selected, restores the original and toggles captions if present. A confirmation requires fresh decoded output. No recording or screenshot is required.

For a movie with an unusual declared length, append `--ez transport true` to the controls command. This tests forward seeking, reports the duration after a track change and after restoring the original when alternatives exist, and requests Back through the activity dispatcher. Confirm fresh video and PCM after seeking and check for the viewer exit message.

## Batch sampling

```sh
adb -s <verified-device> shell am start -W -n org.quiettv.launcher.playbackprobe/org.quiettv.launcher.player.ScanActivity --es volume <volume> --es run <name> --es group <group> --ei timeout 10000
adb -s <verified-device> logcat -d --pid=<probe-pid> -s QAudit:I
adb -s <verified-device> shell run-as org.quiettv.launcher.playbackprobe cat files/<name>.jsonl
```

Use a new alphanumeric run name for each set of conditions. Repeating the same command skips completed media IDs in that log. The optional argument `--es only <id>,<id>` restricts the run. Use `all` for video and sound, or split the work into `plain` (non-AVI without nearby audio), `avi` (AVI without nearby audio), and `paired` (all video and audio in directories containing audio). Use `images` separately to decode sampled bitmaps.

Playback is sequential. The covered surface and diagnostic sink collect quantitative evidence without exporting images, subtitle text, file paths or sound. For a seekable item over four seconds the probe samples the start, middle and near the end. At midstream it selects each supported alternate audio track and then restores the original. Check each sample's progress, frame and PCM counts, active track, support level and error indicators. Retry timeouts with a longer limit. The limit applies per phase. A sample does not establish that an entire file is intact, and device-specific audio routing or A/V sync should be checked separately. Compare the probe's catalog against a read-only inventory when reporting coverage.

Always remove just the matching temporary package when finished. Do not copy user content into the test project or its reports.

For a short audio track near the end of a movie, `--ei beforeEndMs 60000` requests a sample one minute before the end instead of the default twelve seconds. Both respect a one-eighth duration cap. The optional `--ez trackEnds true` adds a bounded inspection of Matroska packet timestamps. Only a result with `eof=true` confirms that the last packets in the file were inspected. Older reference revisions without the cluster parser skip this inspection.

For a multipart AVI use a run limited to one file. Supply the verified byte offset of the next RIFF AVIX header with `--el boundary <offset>`. The diagnostic copy finds its timestamp from the video index, seeks just before it and measures frame and PCM output continuously across and after the boundary. An unmapped boundary fails the test. The additional output distinguishes a direct seek into the next part from uninterrupted playback across the split.

To distinguish a direct late seek from continuous playback, combine `--ei beforeEndMs 60000` and `--ez followEnd true` on a short list of file IDs. The probe stays on the same timeline after that last seek until playback ends or the deadline expires. It records fresh frames and PCM blocks over the interval and separately during the final 12 seconds.

### Steady playback timing

Run ScanActivity with one video ID, a fresh run name and the additional extras `--el fpsAt 196000 --el period 12000`. These select the seek target and sample duration in milliseconds. Use `--ei sound 0` for the first audio track, another zero-based index to select a different track, or `--ei sound -1` for video only. Add `--ez pause true` to pause after the seek, measure the stationary position and resume playback. Use a target at least four seconds plus the requested sample length before the end. The probe waits for startup and seek, allows 1.2 seconds to settle, then measures for 2.5–45 seconds instead of doing the remaining scan.

The JSON counts array contains changes in queued input, rendered output, dropped and skipped output buffers. Compare decoded PCM blocks, elapsed and played milliseconds, and the intervals between `ptsUs` and `releaseNs`. A nominally correct render count can hide time running backwards between frames. On devices exposing `dumpsys SurfaceFlinger --latency` for the probe's video SurfaceView, compare actual presentation intervals too. Collect overlapping samples over the steady interval, remove duplicates and pending fences, and exclude startup and seek. Scheduled releases and actual display events are different measurements.

For a regression test, choose a local AVI with separate MPEG-4 Part 2 I/P and B pictures. Repeat the same seek with the default sound and one alternative track. Check `reversedPts == 0`, positive PCM progression, near-zero `pausedProgressMs`, speed 1 and a stable frame count consistent with the video's declared rate. Compare with video only and an H.264 file. Keep the display mode fixed. Review the actual presentation intervals separately to catch duplicate frames or uneven display pacing.
