# QuietTV

QuietTV is a remote-first Android TV home screen and an ordinary TV app. It lists videos, photos and audio on connected removable storage. The file browser and player are built in. There are no thumbnail crawlers, recommendations, external player dependencies or bundled media.

[Памятка для пульта на русском](docs/remote.ru.md)

## First use

1. Open QuietTV from the TV app drawer. Grant the media categories you want to see. Access to the devices is read-only. QuietTV never formats, renames or deletes media.
2. Select **Add to favorites**. OK toggles an app and Left/Right moves a favorite. The icons and names come from Android. These settings are local to the current Android user.
3. Pick a file with the D-pad and OK. The top bar opens the app drawer, the TV notification panel when supported, and settings. The menu key is a shortcut to settings.
4. Optionally select QuietTV as your Home app in Android settings. Availability depends on firmware. Installing the APK does not select a default or disable the previous launcher. You can switch back in the same system settings.

The settings cover system, light and dark themes, background colors or a picture, font size, Russian, Ukrainian and English, filters, visible drives, list or tile view, and external media controls. A chosen background is scaled and saved privately so it remains usable after the source drive is removed. A separate import activity finishes after reading the picture, releasing the system picker's temporary access to the original. Choosing a color or the default theme background removes the private copy.

The optional controls for other players require notification access granted in Android settings. QuietTV observes media sessions and does not read or retain notification text.

## Remote

| Where | Keys |
| --- | --- |
| Home | Arrows to navigate, OK to open. In a grid, Right after the last column goes to the first cell of the next row. Page Up/Down or P+/− jump by a page on compatible remotes. Holding Up/Down accelerates. |
| Folders | OK expands a folder inline. The first nested item closes it. Back collapses one level and restores the folder focus. Only one sibling can be open at a time. |
| Video | OK plays or pauses. Left/Right seek 10 seconds. Hold to accelerate. Up opens available audio and subtitle tracks. After one video, return to its file. |
| Audio | OK plays or pauses. Left/Right tap for previous/next, hold to seek. Playback continues to the end of the current folder without entering subfolders. |
| Photos | Left/Right navigate photos in the same folder. OK toggles the name. No slideshow. |
| Any viewer | Back returns to the original item and scroll position. Playback stops when leaving the app. |

A fresh launch starts at the top. Navigation state is not persisted across launches. Interrupted videos and audio longer than 30 minutes can resume automatically for **less than 24 hours** after stopping. At exactly 30 minutes audio always starts from the beginning. Finishing a file clears its bookmark. The player checks provider URI, relative file ID, size, modification time and duration. No progress badges are shown.

## Platform limits

- Android 8.0+ (API 26). An Android TV device with a D-pad is the intended target. CPU architecture, decoders, containers, selected tracks and firmware determine playable formats.
- Each mounted, removable Android storage volume supplies a section. Android may expose multiple partitions of one disk or an SD card. The public storage API does not provide a reliable physical disk to volume map. Hide unwanted volumes in **Drives and files**. Empty folders and empty volumes are hidden. When all visible volumes are empty, one status remains. Reading, lack of access and failures are separate states.
- The system [MediaStore index](https://developer.android.com/training/data-storage/shared/media) supplies the file tree. Scanning takes time. Unindexed files, restricted folders and unsupported filesystems may be missing. Limited photo permission can restrict the result further. The optional Other category lists only individually readable, indexed files. Arbitrary documents and applications cannot be opened from the drive browser.
- The app drawer lists launchable TV and ordinary Android activities, excluding QuietTV. Mobile-only apps may need a mouse. The firmware may not provide the notification panel or system document picker. External sessions and their commands depend on the other player. Access to them is optional.
- No network file shares are included yet. A future SMB source will need its own credentials UI, transport and a seekable data source for playback.

## Build and verification

Use JDK 21 (the Android Studio JBR works), Android SDK platform 36.1 and Build Tools 36.0.0. Set `ANDROID_HOME` to the SDK and point `JAVA_HOME` to the JDK for your current terminal. Verify with `java -version` and `gradlew --version`. Android Gradle Plugin 9.0.1 provides built-in Kotlin. The checked-in wrapper pins Gradle 9.1.0 and its distribution checksum.

```powershell
.\gradlew.bat :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
```

On macOS or Linux use `./gradlew`. The output is `app/build/outputs/apk/debug/app-debug.apk`. Unit test reports and Android Lint reports are under `app/build/reports`.

For an optional local debug install use `adb -s <verified-device> install -r app/build/outputs/apk/debug/app-debug.apk`. Verify the target and use a trusted connection. No privileged Android permissions, root or changes to the existing Home app are required.

The debug build uses Android's standard developer key unless a compatible private developer key already exists at `.local/debug.keystore`. Retain that key securely to upgrade existing debug installations without losing their preferences. Neither keys nor caches are part of the repository. Distribute production builds only after configuring your own release signing process.

### Working offline

The first online build resolves the wrapper distribution, plugins, and dependencies from the normal Gradle, Google and Maven Central repositories. After a successful build, repeat it with `--offline` using the same Gradle user home.

If the JBR cannot reach remote Maven repositories, an optional file-only configuration is included. Use a trusted cached Gradle 9.1.0 distribution and place verified, complete Maven repository trees (including metadata) under `.local/maven/google` and `.local/maven/central`. The following command resolves dependencies from those trees and requires no running proxy. If the wrapper distribution is missing, use the matching installed Gradle 9.1.0 binary, or prepopulate the wrapper cache with its checksum-verified distribution. The Android SDK platform and build tools must already be installed.

```powershell
.\gradlew.bat --offline --init-script tools/local-maven.init.gradle :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
```

A separate debug-only test build may be compiled with `-Pquiettv.silentTest=true` to verify local video playback without decoding audio, requesting audio focus or touching bookmarks. This is off by default. Launch intents cannot enable it. Rebuild normally before evaluating sound and history.

## Structure

- `data` owns the catalog-source contract, removable storage, MediaStore, Android app discovery, notification access, external playback sessions and private wallpaper storage.
- `home` builds independently rendered section rows. The flattened catalog applies sorting, filtering, expansion and focus rules. Navigation uses content identity rather than recycled positions.
- `player` owns foreground playback, photo decoding, track choices, the transport state machine and bookmark lifetime. Its input is a folder-local queue of entries.
- `prefs` owns user configuration. No app IDs, media names, storage identifiers or network addresses are built into the product.
- `app/src/test` covers the catalog, long lists, nested folders, queue boundaries, keyboard events, history expiry, rotation/sampling constraints and favorites.

## License

GNU General Public License, version 3 only. See [LICENSE](LICENSE). Android SDK, AndroidX, Kotlin, Gradle and other dependencies retain their respective licenses.
