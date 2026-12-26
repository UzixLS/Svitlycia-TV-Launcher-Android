# Wallpaper picker checks

This standalone test app exercises the picker with synthetic images from a private content provider. It has no home-screen entry, storage grants or network access. The launcher's saved wallpaper and preferences stay untouched.

## Build and launch

Follow the [build guide](../../docs/BUILD.md). From a trusted Git checkout, create a new directory and keep the checkout available while building the copy. In Windows PowerShell replace `sh gradlew` with `.\gradlew.bat`.

```sh
python -B tools/wallpaper/prepare.py HEAD ../svitlycia-wallpaper
cd ../svitlycia-wallpaper
sh gradlew :app:assembleLocal
```

Use `WORKTREE` in place of `HEAD` to overlay the working copies of `Options.kt`, `PictureBrowser.kt`, `Wallpaper.kt` and the localized `background.xml` files on the latest commit.

Replace `SERIAL` with the test device serial. Install only if the probe package is absent. The activity requires a privileged caller such as the ADB shell.

```sh
adb -s SERIAL shell pm list packages -u org.quiettv.launcher.wallpaperprobe
adb -s SERIAL install app/build/outputs/apk/local/app-local.apk
adb -s SERIAL shell am start -W -n org.quiettv.launcher.wallpaperprobe/org.quiettv.launcher.home.WallpaperProbeActivity
adb -s SERIAL shell pidof org.quiettv.launcher.wallpaperprobe
```

Repeat the launch with `--ez light true --ei scale 2` to check the light theme at the largest text size. Use the returned process ID for `PID` when reading the log.

```sh
adb -s SERIAL logcat -d --pid=PID -s QuietTVWallpaper:I
```

## Check the preview and confirmation

| Action | Expected result |
| --- | --- |
| Move between **Cards** and **Empty** | The folder list opens no image. Enter **Empty**, try **Retry**, then press **Back**. The system file picker is outside this fixture and selecting it stops the test. |
| Open **Cards** and highlight 1, then 2 | Preview follows focus without OK. Card 1 has yellow at the top left and cyan at the bottom right. The EXIF rotation on card 2 moves yellow to the top right and produces a 540 × 960 image. |
| Highlight 3, then 4 | All three bands of the 7680 × 4320 pattern fit the 1920 × 1080 preview. The corrupt JPEG on card 4 offers retry with OK and still accepts Back. |
| Move from 5 to 6 during the 800 ms delay | Card 5 must never replace a newer selection. Hold Down and use the page keys. The final preview must match the focused row. |
| Press OK on a valid image, then Back | The picker returns to that row. Leave the folder and exit. Check for `cancel unchanged=true`. |
| Relaunch, choose a valid image and select **Apply** | Check for `applied matches=true`. The test reopens the saved image and compares its dimensions and one reference pixel. |

Remove the temporary package after the checks.

```sh
adb -s SERIAL uninstall org.quiettv.launcher.wallpaperprobe
```
