# Offline wallpaper picker probe

Run `python -B tools/wallpaper/prepare.py HEAD ../quiettv-wallpaper` after committing the picker. During development, use `WORKTREE` in place of `HEAD` to overlay the current picker files on the last commit. The directory must be new. Build that copy with `gradlew :app:assembleLocal` following the main project README.

The temporary package `org.quiettv.launcher.wallpaperprobe` has no HOME entry or storage grants. Only privileged callers such as the ADB shell may start its activity. The replacement catalog points at a private provider with synthetic test images. No user photos, media folders, network or saved launcher preferences are needed. Check that the temporary package ID is free before installing it on a test device.

```sh
adb -s <verified-device> shell am start -W -n org.quiettv.launcher.wallpaperprobe/org.quiettv.launcher.home.WallpaperProbeActivity
adb -s <verified-device> logcat -d --pid=<probe-pid> -s QuietTVWallpaper:I
```

Append `--ez light true --ei scale 2` to the launch command to test the light palette and largest text.

1. Move between Cards and Empty. No image opens in the folder list. Empty offers recovery and Back.
2. Enter Cards. Compare the preview against the focused name, without pressing OK. The first card has yellow at top left and cyan at bottom right. The second uses EXIF 90°, so yellow moves to top right. Its dimensions are 540 × 960.
3. Check that the third card decodes from 7680 × 4320 to 1920 × 1080 with all three vertical bands visible. Card four fails gracefully. OK retries and Back remains available.
4. Move from five to six during the simulated 800 ms read, then hold Down and use page keys. The final image must match the last focused row. A late read from card five must never replace it.
5. Press OK to confirm, then Back to return to the same selection. Leave the folder and exit. Look for `cancel unchanged=true`. Launch again, choose an image, explicitly apply and check `applied matches=true`. This writes only to the probe's private directory.

After verification, remove the temporary probe package from the test device. Its sources and synthetic assets stay outside the production source sets.
