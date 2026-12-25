# QuietTV

QuietTV is a remote-first Android TV home screen and an ordinary TV app. It lists videos, photos and audio on connected removable storage. The file browser and player are built in. There are no thumbnail crawlers, recommendations, external player dependencies or bundled media.

[Памятка для пульта на русском](docs/remote.ru.md)

## First use

1. Open QuietTV from the TV app drawer. Grant the media categories you want to see. Access to the devices is read-only. QuietTV never formats, renames or deletes media.
2. Select **Add to favorites**. OK toggles an app and Left/Right moves a favorite. The icons and names come from Android. These settings are local to the current Android user.
3. Pick a file with the D-pad and OK. Drive headings are labels. Change between list and tiles under **Settings → Drives and files**. The top bar opens the app drawer, the TV notification panel when supported, and settings. The menu key is a shortcut to settings.
4. Optionally select QuietTV as your Home app in Android settings. Availability depends on firmware. Installing the APK does not select a default or disable the previous launcher. You can switch back in the same system settings.

The settings cover system, light and dark themes, background colors or a picture, font size, Russian, Ukrainian and English, filters, visible drives, list or tile view, and external media controls. A chosen background is scaled and saved privately so it remains usable after the source drive is removed. A separate import activity finishes after reading the picture, releasing the system picker's temporary access to the original. Choosing a color or the default theme background removes the private copy.

The optional controls for other players require notification access granted in Android settings. QuietTV observes media sessions and does not read or retain notification text.

### Backgrounds

Open **Settings → Background**. The built-in browser groups indexed images by device and folder, including internal storage and drives hidden from the movie list. An inline preview follows the highlighted filename. OK opens a larger view and Apply confirms the selection. Leaving without applying does not save a copy. Back returns to the previous level. The system document picker is also available. **Background color** offers 20 named swatches. Use the arrows to preview, OK to apply or Back to cancel. A previously saved color outside the palette appears separately until it is replaced. QuietTV adjusts contrast when needed to keep text readable.

### Optional app shortcuts

Open **Settings → Quick launch buttons**, select the option to assign a button, press a supported shortcut, and choose a launchable application. Select an existing assignment to replace or remove it. Eligible Android key ranges are F1–F12, BUTTON_1–16, VIDEO_APP_1–8, FEATURED_APP_1–4 and DEMO_APP_1–4. Some remotes do not deliver these events to applications. Assignments are empty by default and stored in the local Android user profile.

On the QuietTV home screen, shortcuts work with no additional permissions. In other apps, the user may optionally turn on **QuietTV buttons** in Android accessibility settings. Android supplies hardware key events to this service. It filters assigned shortcuts only and skips locked screens. It requests no screen content, text, gestures, overlays or network access. No key presses are logged. Navigation, power, volume and other ordinary controls remain with Android. Availability depends on firmware policy and other input services. Disable the service in the same Android settings to return to home-only shortcuts.

## Remote

| Where | Keys |
| --- | --- |
| Home | Arrows to navigate, OK to open. In a grid, Right after the last column goes to the first cell of the next row. Page Up/Down or P+/− jump by a page on compatible remotes. Holding Up/Down accelerates. |
| Folders | OK expands a folder inline. The first nested item closes it. Back collapses one level and restores the folder focus. Only one sibling can be open at a time. At the drive root, Back closes open folders and selects the first entry in display order, including a folder. Another Back returns to favorites. |
| Video | OK plays or pauses. Left/Right seek 10 seconds. Hold to accelerate. Up opens available audio and subtitle tracks. After one video, return to its file. |
| Audio | OK plays or pauses. Left/Right tap for previous/next, hold to seek. Playback continues to the end of the current folder without entering subfolders. |
| Photos | Left/Right navigate photos in the same folder. OK toggles the name. No slideshow. |
| Any viewer | Back returns to the original item and scroll position. Playback stops when leaving the app. |

Opening a visible folder keeps its vertical position while neighboring items animate into place. A grid can move the folder horizontally when an earlier section collapses. If its child does not fit, focus stays on the folder. Move Down or Right to enter the contents. Back from deep in a long directory brings its off-screen parent into view.

A fresh launch starts at the top. Navigation state is not persisted across launches. Interrupted videos and audio longer than 30 minutes can resume automatically for **less than 24 hours** after stopping. At exactly 30 minutes audio always starts from the beginning. Finishing a file clears its bookmark. The player checks provider URI, relative file ID, size, modification time and duration. No progress badges are shown.

### Audio and subtitle tracks

Press **Up** during playback to open the audio and subtitle menu. Use Up/Down and OK to select a track. The list identifies each by number, language and available metadata. It distinguishes separate files, unsupported formats and disabled subtitles. Playback remains on the current timeline.

The catalog matches companions against the longest unambiguous movie name in their directory, allowing release-name separators and suffixes such as a language. A known audio duration must be close to the movie duration. A differently named AC-3, DTS or similar movie track can match a single long movie if both durations are known and close. Audio files remain independently playable. Signed delays such as `+250ms` and `DELAY -100 ms` apply only when the file accompanies a movie.

SRT, VTT, SSA and ASS text tracks can accompany a video in the same directory or up to two levels below it. Android may hide these files from media apps. **Settings → Drives and files → Subtitle folders** optionally opens Android's system folder picker. Choose a directory on a removable volume. The app persists read access only and searches that directory plus two levels under it for text tracks up to 16 MiB. Select the same folder in settings to disconnect it. This requires Android's external storage document provider. The movie list remains usable without the grant.

### Large multipart AVI files

QuietTV checks for a stream superindex in the AVI header. For local MediaStore files containing both RIFF AVI and RIFF AVIX, it can read standard [OpenDML 1.02](https://www.jmcgowan.com/odmlff2.pdf) indexes through a separate read-only file descriptor. The stock extractor still supplies the track formats. Valid 64-bit indexes let the player seek across segments of the same file and keep its place when a segment ends. Ordinary AVI files use the Media3 path. For an interleaved legacy index, QuietTV detects when the audio packet chosen for a seek lies just before a picture keyframe with an earlier timestamp. It starts at that keyframe so video numbering cannot fall back an entire group of pictures. This check uses the in-memory seek table.

The indexed path supports one video stream, multiple audio streams and at most 1.4 million indexed packets, with bounded memory. It requires valid standard chunk indexes and lengths. It does not open other files or follow external references. An unsupported or untrusted index falls back to the original extractor, which may only read the first RIFF segment.

### Local Matroska timelines

When Media3 reports an unseekable Matroska file with a known duration, QuietTV can use a separate read-only MediaStore descriptor to inspect the segment and its first two clusters. A finite, structurally valid segment with increasing timestamps enables a sparse in-memory map. The extraction thread refines the nearest earlier cluster on demand. Each lookup limits positional reads and scans at most 12 MiB for cluster headers. If the file cannot be validated, sequential playback remains available. A sparse or irregular cluster layout can make seeking slower. The regular seek path remains in use for files with a usable index.

When the final cue falls at least 25 seconds short of the declared length, a background check can verify the last video and audio packet times after the player first reaches READY. It reads at most 2 MiB of header and 6 MiB of tail through an independent read-only descriptor. Navigation and the initial start never wait for this check. A verified short timeline uses the later of the video and the selected audio endpoints, so choosing a longer audio track can extend playback. Uncertain checks and movies with external audio keep the original duration.

## Platform limits

- Android 8.0+ (API 26). An Android TV device with a D-pad is the intended target. CPU architecture, decoders, containers, selected tracks and firmware determine playable formats.
- Each mounted, removable Android storage volume supplies a section. Android may expose multiple partitions of one disk or an SD card. The public storage API does not provide a reliable physical disk to volume map. Hide unwanted volumes in **Drives and files**. Empty folders and empty volumes are hidden. When all visible volumes are empty, one status remains. Reading, lack of access and failures are separate states.
- The system [MediaStore index](https://developer.android.com/training/data-storage/shared/media) supplies the file tree. Scanning takes time. Unindexed files, restricted folders and unsupported filesystems may be missing. Limited photo permission can restrict the result further. The optional Other category lists only individually readable, indexed files. Arbitrary documents and applications cannot be opened from the drive browser.
- The app drawer lists launchable TV and ordinary Android activities, excluding QuietTV. Mobile-only apps may need a mouse. The firmware may not provide the notification panel or system document picker. External sessions and their commands depend on the other player. Access to them is optional.
- No network file shares are included yet. A future SMB source will need its own credentials UI, transport and a seekable data source for playback.

## Build and verification

Use JDK 21 (the Android Studio JBR works), Android SDK platform 36.1 and Build Tools 36.0.0. Set `ANDROID_HOME` to the SDK and point `JAVA_HOME` to the JDK for your current terminal. Verify with `java -version` and `gradlew --version`. Android Gradle Plugin 9.0.1 provides built-in Kotlin. The checked-in wrapper pins Gradle 9.1.0 and its distribution checksum.

```powershell
.\gradlew.bat :app:assembleLocal :app:testDebugUnitTest :app:lintLocal
```

On macOS or Linux use `./gradlew`. The non-debuggable local build is `app/build/outputs/apk/local/app-local.apk`. Use `:app:assembleDebug` for debugging. Both variants use the local developer signing key. Unit test reports and Android Lint reports are under `app/build/reports`.

For an optional local install use `adb -s <verified-device> install -r app/build/outputs/apk/local/app-local.apk`. Verify the target and use a trusted connection. No privileged Android permissions, root or changes to the existing Home app are required.

Both developer builds use Android's standard developer key unless a compatible private developer key already exists at `.local/debug.keystore`. Retain that key securely to upgrade existing debug installations without losing their preferences. Neither keys nor caches are part of the repository. Distribute production builds only after configuring your own release signing process.

### Working offline

The first online build resolves the wrapper distribution, plugins, and dependencies from the normal Gradle, Google and Maven Central repositories. After a successful build, repeat it with `--offline` using the same Gradle user home.

If the JBR cannot reach remote Maven repositories, an optional file-only configuration is included. Use a trusted cached Gradle 9.1.0 distribution and place verified, complete Maven repository trees (including metadata) under `.local/maven/google` and `.local/maven/central`. The following command resolves dependencies from those trees and requires no running proxy. If the wrapper distribution is missing, use the matching installed Gradle 9.1.0 binary, or prepopulate the wrapper cache with its checksum-verified distribution. The Android SDK platform and build tools must already be installed.

```powershell
.\gradlew.bat --offline --init-script tools/local-maven.init.gradle :app:assembleLocal :app:testDebugUnitTest :app:lintLocal
```

A separate debug-only test build may be compiled with `./gradlew :app:assembleDebug '-Pquiettv.silentTest=true'` to verify local video playback without decoding audio, requesting audio focus or touching bookmarks. This is off by default. Launch intents cannot enable it. Rebuild normally before evaluating sound and history.

The player checks the exact RIFF/AVI signature before loose elementary-stream detection. Its Media3 1.8 adapter handles MPEG Layer II headers, word-aligned stream names and AC-3, MP2 or MP3 audio frames split across AVI chunks or grouped in a single large chunk. For MPEG-4 Part 2 in AVI, QuietTV checks the actual hardware decoder output. If a separate B picture overtakes its reference with a decoder-order timestamp, the output receives the appropriate original timestamp for display. Software decoders and already ordered output pass through unchanged. This applies to indexed AVI and OpenDML. Packed streams containing more than one picture per chunk retain the original timing once detected. These changes apply in memory. The normal renderer can fall back to the [bundled offline audio decoder](docs/DECODER.md). Video decoding still depends on the device. The [isolated playback tests](tools/playback/README.md) check video frames, track controls and decoded PCM without sending samples to an audio output. The [wallpaper probe](tools/wallpaper/README.md) tests the picker with synthetic images and no media permissions.

The [isolated navigation probe](tools/probe/README.md) measures frame commits and folder movement on an Android TV test device. Its manifest, generated content and measurement hooks are outside the app source sets.

## Structure

- `data` owns the catalog-source contract, removable storage, MediaStore, Android app discovery, notification access, external playback sessions and private wallpaper storage.
- `home` builds independently rendered section rows. The flattened catalog applies sorting, filtering, expansion and focus rules. Navigation uses stable content keys. CatalogLayout plans a bounded window, CatalogNavigator handles focus and anchoring, and CatalogViewport draws visible files through CatalogPainter. Accessible names and actions follow the same cells.
- `player` owns foreground playback, photo decoding, track choices, the transport state machine and bookmark lifetime. Its input is a folder-local queue of entries.
- `prefs` owns user configuration. No app IDs, media names, storage identifiers or network addresses are built into the product.
- `app/src/test` covers the catalog, long lists, nested folders, queue boundaries, keyboard events, history expiry, rotation/sampling constraints and favorites.

## License

GNU General Public License, version 3 only. See [LICENSE](LICENSE). Android SDK, AndroidX, Kotlin, Gradle and other dependencies retain their respective licenses.
