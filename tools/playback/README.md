# USB playback and track selection

Use these probes to investigate a local file, reproduce a track-selection issue or compare playback across a set of files. They run in a separate app on Android 13 or later. A privileged caller such as the ADB shell starts each activity. The app has no home-screen entry.

A black overlay covers the secure video surface. The audio sink counts decoded PCM buffers and discards them. The probes disable audio focus, playback history, passthrough and offload. They do not save frames, audio or subtitle text. Use a dedicated test device and unprotected media you have permission to test.

## Prepare one test build

Follow the [build guide](../../docs/BUILD.md) and start in a trusted Git checkout. Choose a new directory and leave the checkout in place during the build. Use the debug variant for all three probes so `run-as` can read the batch results.

```sh
python -B tools/playback/prepare.py HEAD ../svitlycia-playback
cd ../svitlycia-playback
sh gradlew :app:assembleDebug
```

In Windows PowerShell use `.\gradlew.bat` instead of `sh gradlew`. Replace `SERIAL` with the test device serial. Check that the exact package is absent before installing. The final command grants the test app read access to videos on the device.

```sh
adb -s SERIAL shell pm list packages -u org.quiettv.launcher.playbackprobe
adb -s SERIAL install -t app/build/outputs/apk/debug/app-debug.apk
adb -s SERIAL shell pm grant org.quiettv.launcher.playbackprobe android.permission.READ_MEDIA_VIDEO
```

For separate sound files or an audio batch, grant `android.permission.READ_MEDIA_AUDIO` to the same test app. For the image batch, grant `android.permission.READ_MEDIA_IMAGES`. The test package has its own settings and does not inherit the launcher's folder grants.

Replace `VOLUME` with the removable drive's MediaStore volume name and `ID` with a numeric MediaStore video ID. Use the full volume-specific URI, without a query string or fragment. Run one activity at a time. To read its log, get the process ID with the first command and substitute that number for `PID` in the second.

```sh
adb -s SERIAL shell pidof org.quiettv.launcher.playbackprobe
adb -s SERIAL logcat -d --pid=PID -s QuietTVProbe:I QControls:I QAudit:I
```

## Check a single video

```sh
adb -s SERIAL shell am start -W -n org.quiettv.launcher.playbackprobe/org.quiettv.launcher.player.PlaybackProbeActivity -d content://media/VOLUME/video/media/ID
```

`PlaybackProbeActivity` opens the video directly. Use the controls probe below to include separate audio tracks discovered by the catalog.

Under `QuietTVProbe`, look for the selected streams, decoders, first video frame and advancing frame and PCM counters. After five seconds of playback, a seekable video with more than three seconds left gets a forward seek of up to 60 seconds. Look for a fresh `firstFrame sought=true` event, progress near the target and increasing counters after that event. The periodic `first` flag resets at the seek. The activity stops at the end of the file, on failure or after 25 seconds.

## Check the remote and alternate tracks

```sh
adb -s SERIAL shell am start -W -n org.quiettv.launcher.playbackprobe/org.quiettv.launcher.player.ControlsProbeActivity -d content://media/VOLUME/video/media/ID
```

Use a video indexed on the removable drive, with selectable audio and enough runtime to change tracks. The activity sends D-pad events through the player window and checks the highlighted row, selected track, on-screen confirmation and new audio and video output. It visits the alternatives, restores the initial audio track and toggles captions when available. It also seeks on external tracks if enough time remains.

Read `QControls` for `done=1` or a specific `stop` reason. A track that was already active has `changed=false` and needs no confirmation. An external track reporting `seek=unavailable` has no seek coverage.

Append `--ez transport true` to run the transport check instead. It waits for duration inspection, seeks forward, compares the reported duration before and after switching audio where possible, and dispatches Back. Check frame and PCM growth and the `viewerExit=back` message.

## Sample a volume

Use the lowercase drive UUID for `DRIVE`, without the `usb:` prefix. Substitute the numeric test IDs for `11,12`. A run name accepts 1–48 letters, digits, underscores or hyphens. After the run, read the matching JSON Lines file from the test package.

```sh
adb -s SERIAL shell am start -W -n org.quiettv.launcher.playbackprobe/org.quiettv.launcher.player.ScanActivity --es volume DRIVE --es run sample01 --es group all --es only 11,12 --ei timeout 10000
adb -s SERIAL shell run-as org.quiettv.launcher.playbackprobe cat files/sample01.jsonl
```

Wait for `done run=sample01` under `QAudit` before reading the completed report. Repeating a run skips IDs already recorded, including failed attempts. Use a new name when changing the options or retrying a failure. To test the entire group on that volume, omit `--es only`.

| `--es group` | Files selected |
| --- | --- |
| `all` | Videos and audio files |
| `plain` | Non-AVI videos in folders without audio files |
| `avi` | AVI videos in folders without audio files |
| `paired` | Videos and audio files in folders containing audio files |
| `images` | Photos, decoded at a sampled size |

The scan runs sequentially. For a seekable item longer than four seconds it samples the start, middle and near the end. It also tries supported alternate audio tracks and restores the original when possible. The timeout applies to each phase, in milliseconds. Review every `probes` entry for `ok`, the requested and actual positions, fresh frames, PCM blocks and active track. Also check top-level errors, early endings and skipped phases. Compare tested IDs against the intended catalog to find missing entries.

### Investigate a boundary or a short track

| Extra | What to check |
| --- | --- |
| `--ei beforeEndMs 60000` | Start the last sample up to one minute before the end. The default is 12 seconds. Both are capped at one eighth of the duration. |
| `--ez followEnd true` | After the last seek, continue to the end or deadline. Compare the full interval with fresh frames and PCM blocks in the last 12 seconds. |
| `--ez trackEnds true` | Inspect the final Matroska packet timestamps. Only `eof=true` confirms that inspection reached the physical end. |
| `--el boundary OFFSET` | For one multipart AVI, use the verified byte offset of the next RIFF AVIX header. Check the mapped time and fresh frames and PCM before, across and after the split, without a second seek. |

### Measure playback cadence

For a single seekable video, use a fresh run name and append `--el fpsAt 196000 --el period 12000`. This seeks to 196 seconds, allows 1.2 seconds to settle and measures for 12 seconds in place of the remaining scan. Both arguments are milliseconds. Choose a period of 2.5–45 seconds and leave at least the sample length plus four seconds before the end.

Use `--ei sound 0` for the first audio track, another zero-based index for an alternative, or `--ei sound -1` for video only. Use `--ez pause true` to measure the position while paused and then resume.

The `counts` array reports changes in queued input, rendered output, dropped buffers and skipped buffers, in that order. Compare elapsed and played time, PCM progression, `ptsUs` and scheduled `releaseNs`. For a regression check, use an MPEG-4 Part 2 AVI with B pictures and repeat the same window with an alternative audio track, video only and an H.264 control. Look for `reversedPts=0`, speed 1, near-zero `pausedProgressMs` when requested and a frame count consistent with the video's cadence.

These measurements cannot establish audible quality, synchronization by ear, actual HDMI presentation or the integrity of the entire file. When the device exposes presentation timestamps for the probe's surface, compare them separately at a fixed display mode. Exclude startup, seeks, duplicate timestamps and pending fences.

## Clean up

Collect the measurements you need before removing the test package. Uninstalling it also removes its private reports.

```sh
adb -s SERIAL uninstall org.quiettv.launcher.playbackprobe
```

For network sources, see the [SMB playback probe](../media-probe/README.md).
