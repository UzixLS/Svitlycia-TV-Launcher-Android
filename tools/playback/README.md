# Isolated video probe

Use only a dedicated Android 13+ test device, a local unprotected test video you are authorized to play and its exact MediaStore content URI. The test targets one video and keeps no copy. The launch permission is limited to privileged callers such as the ADB shell.

1. From the Git checkout run `python -B tools/playback/prepare.py HEAD ../quiettv-playback`. For comparison use a separate output directory with revision `8d8c5f4`. Keep the original checkout available for any local build dependencies.
2. Build the disposable copy with `gradlew :app:assembleLocal` following the main README. Verify the separate package ID `org.quiettv.launcher.playbackprobe` is free on the chosen device. Install only that copy for this test.
3. Grant this temporary package `android.permission.READ_MEDIA_VIDEO` and launch its explicit activity from the shell. Read only the probe process's diagnostic tag.
4. After the test verify package identity and remove the temporary probe. Do not select or replace the HOME app.

```sh
adb -s <verified-device> shell am start -W -n org.quiettv.launcher.playbackprobe/org.quiettv.launcher.player.PlaybackProbeActivity -d content://media/<volume>/video/media/<id>
adb -s <verified-device> logcat -d --pid=<probe-pid> -s QuietTVProbe:I
```

The test uses the app's player with a covered secure video surface and a PCM sink that consumes buffers without playback. Audio focus, bookmarks, passthrough and audio offload are disabled. It verifies decoding, not speaker output or perceived synchronization. Inspect the selected tracks, decoder counters, time progression, decoded PCM byte count and first video frame before and after the seek. A 25-second timeout ends the sample automatically. Probe code and its temporary manifest are outside the application's source sets.
