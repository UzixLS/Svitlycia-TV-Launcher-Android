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

The test uses the app's player with a covered secure video surface and a PCM sink that consumes buffers without playback. Audio focus, bookmarks, passthrough and audio offload are disabled. It verifies decoding, not speaker output or perceived synchronization. Inspect the selected tracks, decoder counters, time progression, decoded PCM byte count and first video frame before and after the seek. A 25-second timeout ends the sample automatically. Probe code and its temporary manifest are outside the application's source sets.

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
