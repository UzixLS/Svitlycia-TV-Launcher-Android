# Svitlycia TV Launcher

<img src="app/src/main/res/drawable-nodpi/svitlycia_mark.png" width="128" height="128" alt="Svitlycia TV Launcher">

Svitlycia is a remote-first Android TV home screen and an ordinary TV app. It lists videos, photos and audio on connected removable storage and optional read-only SMB shares. The file browser and player are built in. Optional sections include Android TV app channels and [IPTV playlists](docs/IPTV.md). Local and network files play without a separate player.

[Памятка для пульта на русском](docs/remote.ru.md) · [Backup and restore](docs/BACKUP.md)

## Open a file with another app

Hold **OK** on video, audio or an image on USB or SMB, including Favorites and Recently opened, then choose **Open with**. The chosen **ACTION_VIEW** handler receives one temporary read grant. A normal press, the Android default app, built-in playback positions and launcher history are unchanged. IPTV, folders, companion files and app feeds are excluded.

The non-exported provider binds a fresh URI to the selected package and UID, validates the Android grant and exposes a seekable read-only proxy descriptor from API 26. The viewer can request file size, type and a sanitized filename. The URI carries neither the source address nor the title. No persistent, write, tree or prefix grant is issued. Returning to Svitlycia revokes access, with an additional 12-hour limit. The receiving app controls its own buffers and may retain data it has read. Choose a trusted viewer that supports Android content URIs.

## Upgrading from QuietTV

Version 0.1.19 introduces the name **Svitlycia TV Launcher** and a new icon. The header uses **Svitlycia** or **Світлиця**. The Android package remains `org.quiettv.launcher`. Install the update over the previous version using the same signing key to keep the current profile, Android permissions and Home assignment. Keep the existing app installed. Old ZIP backups remain readable, including password-protected files. No conversion or migration of media is required.

The package, service components, Keystore entries, encrypted storage identifiers, IPTV request headers, JNI symbols and development flags keep their existing technical identifiers. A different signing key requires a separate migration and cannot update a production installation in place.

## Accent and theme

Under **Settings → Accent color**, the default selection follows the theme. It uses embroidery red with white text in the light theme and window yellow with dark text in the dark theme. System mode follows Android. Choosing a specific color, such as Red, keeps that hue in both themes. Version 0.1.20 preserves the saved choice, the background, and the original playback controls.

## Section limits and navigation

**Settings → Sections → choose a section → Item limit** controls how many items appear before the Expand action. Favorites, drives, network shares, playlists and app channels each start without a limit. Choose a value from 1 to 9,999 per section with the left and right arrows, then confirm with OK. Folders and IPTV groups each count as one top-level item. Their children and the Expand action never count against the limit. The limit can be changed independently of the layout. With hidden items, the last few visible tiles fade toward Expand. The selected tile stays legible. Expand selects the first hidden item. Entering a folder opens the complete section so that the folder remains accessible. Leaving the section collapses it, while returning from a file or card keeps the selection. Navigation aims for the screen center within the available scroll range. In a horizontal row, left and right move along it and up and down go straight to adjacent sections. Rows keep complete tiles visible.

**Settings → IPTV playlists → Free playlists** lists five optional sources from [IPTV-org](https://github.com/iptv-org/iptv) and [Free-TV](https://github.com/Free-TV/IPTV). Each remains disabled until selected and explicitly enabled. Stations and availability vary over time and by region. See [IPTV](docs/IPTV.md) for details.

## Item menu and shortcuts

Hold OK or Enter on a file, folder, app, app card, station or IPTV group to open its menu. An ordinary tap opens the item on release. The menu shows only relevant actions. App settings use Android's own application details screen. For an unfinished video with a valid bookmark, **Watch from the beginning** keeps the old bookmark until the new session is ready and has rendered its first frame.

**Add to favorites** creates one shortcut in a mixed section. **Move** accepts arrows and page keys. OK confirms and Back cancels. Removing a favorite removes only its shortcut. **Show in folder** selects the source entry, opening its ancestors and lifting the section limit temporarily. If an ancestor has been hidden, restore it in **Settings → Hidden items** first. Hiding an item in its source preserves existing favorites. **All apps** and **Favorite apps** remain independent. Missing sources retain their shortcuts, which are resolved again against the current catalogue. A title alone never chooses what to open. Renamed or replaced files, changed feeds and changed network sources may require pinning the item again.

Holding a direction in the catalogue gradually increases the rate over 4.5 seconds. The first step is immediate and releasing the button drops the accumulated fraction. Separate page keys retain their original steps.

## Portable settings

Use **Settings → Backup** to export or restore a [configuration ZIP](docs/BACKUP.md) with optional AES-256 password protection. An unprotected ZIP can expose saved SMB credentials and private IPTV URLs. Applications, Android permissions and viewing history are excluded.

## First use

1. Open Svitlycia TV Launcher from the TV app drawer. Grant the media categories you want to see. Access to the devices is read-only. Svitlycia never formats, renames or deletes media.
2. Open **All apps**, hold OK on an app and select **Add to favorites**. In the favorite app editor, OK toggles an app and Left/Right changes its order. The icons and names come from Android. These settings are local to the current Android user.
3. Pick a file with the D-pad and OK. Drive headings are labels. Choose the position and layout of each section under **Settings → Sections**. The top bar opens the app drawer, the TV notification panel when supported, and settings. The Menu key opens the quick menu.
4. Optionally select Svitlycia TV Launcher as your Home app in Android settings. Availability depends on firmware. Installing the APK does not select a default or disable the previous launcher. You can switch back in the same system settings.

The settings cover system, light and dark themes, background colors or a picture, font size, Russian, Ukrainian and English, filters, visible drives, individual section views and external media controls. A chosen background is scaled and saved privately so it remains usable after the source drive is removed. A separate import activity finishes after reading the picture, releasing the system picker's temporary access to the original. Choosing a color or the default theme background removes the private copy.

Open **Launcher settings → Other media players**, turn on **Show media controls** and grant **Notification access** to Svitlycia in Android settings. Return Home while the other player keeps a controllable media session. **Now playing** appears above the content sections. Svitlycia observes media sessions and does not read or retain notification text.

### Sections and local network folders

**Settings → Sections** shows favorites, visible removable volumes, saved shares and enabled app channels. Select a row with Up/Down, move it up with Left or down with Right, and press OK to choose List, Tiles, Horizontal row or Compact row. The menu also has explicit move actions. Each section keeps its own presentation. A previously ordered USB volume retains its slot when disconnected. Upgrades keep the old file layout as the default until you choose another view for each section. The toolbar and optional current player remain above the ordered sections.

In a horizontal row, Left/Right moves through the row, holding speeds up, and Up/Down leaves the row immediately. Folders expand to the right in the same row. The first nested item closes the folder. Returning from playback keeps the selected item. Home or a fresh launch starts at the top.

**Settings → Network folders → Add network folder** accepts a manually entered address such as `nas/Video`, `smb://nas/Video/Movies` or `\\nas\Video`. Port 445 is the default. Use `host:port/share` for a custom port. Enter the username and password separately when guest access is disabled. Choose **Test and save**. Open the saved name to edit, refresh or remove the connection. When a server cannot be reached, the launcher offers retry and the option to save without testing. Bad credentials require correction.

The Android app declares INTERNET for SMB. No discovery, account service or telemetry runs. Only manually added hosts are contacted for SMB access. Use a read-only account on a trusted network. Guest access depends on server policy. Each saved profile has an Android Keystore key. Its address, login and password are encrypted in private storage. The friendly title and random identifier are visible to the app without decryption. Save a new password if changing the host, port or login. Removing a connection deletes its saved credentials and leaves the server untouched.

The app reads the root of each configured network folder, then requests one directory at a time as you open it. An empty child initially displays a message and is hidden when closed until refresh. An empty or unreachable share retains its own section. Network audio tracks and text subtitles must be beside the movie. See [SMB transport and distribution](docs/SMB.md) for dialects, limits and companion sources.

### Optional app channels

**Settings → App channels** explains the Android TV listings permission. Press **Allow access to TV listings** to request it. Leaving the menu without pressing the button never requests access. When allowed, Svitlycia lists available Android TV preview channels with the number of usable cards. Select individual channels with OK. Empty channels can be selected and ordered. They appear at home once the publisher supplies cards. All start disabled. Channels use horizontal rows by default. Change their view and position in **Settings → Sections**.

Only published rows visible through Android's TV Provider are available. Apps supply the content and decide when to update it. An account's subscriptions and watch history are not automatically accessible. Some devices restrict listing access. The launcher observes changes only in the foreground while a channel is enabled or the picker is open. It keeps channel choices locally. Opening a card can add its sanitized title and an action fingerprint to Recently opened. Channel URLs and artwork stay out of that history. Svitlycia never autoplays preview video. OK requests a specific video in its publishing app. Unsupported links are skipped. The publisher must still be installed and able to handle the link. Disable individual channels in the picker or revoke access in Android app permissions.

### Compact rows and thumbnails

**Settings → Sections → select a section → Compact row** fits six cards on a TV screen. The current title also appears in the heading. Longer names can still be truncated. The other horizontal mode remains available. In the compact mode Left and Right scroll, Up and Down leave the row, OK opens an item and Back returns. Favorites keep their application icons.

**Thumbnails** is an independent switch for each drive, share and app channel. It starts off. All four views support it. Selected sections load only visible items when the dashboard is active. Folder, status and unsupported entries keep their icons. Network media files are read through a size-limited SMB session. Artwork is kept in a 16 MiB memory cache without writing it to a drive or share. See [thumbnail transport, limits and sources](docs/THUMBNAILS.md).

### Backgrounds

Open **Settings → Background**. The built-in browser groups indexed images by device and folder, including internal storage and drives hidden from the movie list. An inline preview follows the highlighted filename. OK opens a larger view and Apply confirms the selection. Leaving without applying does not save a copy. Back returns to the previous level. The system document picker is also available. **Background color** offers 20 named swatches. Use the arrows to preview, OK to apply or Back to cancel. A previously saved color outside the palette appears separately until it is replaced. Svitlycia adjusts contrast when needed to keep text readable.

### Optional app shortcuts

Open **Settings → Quick launch buttons**, select the option to assign a button, press a supported shortcut, and choose a launchable application. Select an existing assignment to replace or remove it. Eligible Android key ranges are F1–F12, BUTTON_1–16, VIDEO_APP_1–8, FEATURED_APP_1–4 and DEMO_APP_1–4. Some remotes do not deliver these events to applications. Assignments are empty by default and stored in the local Android user profile.

On the Svitlycia home screen, shortcuts work with no additional permissions. In other apps, the user may optionally turn on **Svitlycia buttons** in Android accessibility settings. Android supplies hardware key events to this service. It filters assigned shortcuts only and skips locked screens. The shortcut service reads no screen content or text, requests no gestures or overlays, and makes no network connections. No key presses are logged. Navigation, power, volume and other ordinary controls remain with Android. Availability depends on firmware policy and other input services. Disable the service in the same Android settings to return to home-only shortcuts.

## Remote

| Where | Keys |
| --- | --- |
| Home | Arrows to navigate, OK to open. In a grid, Right after the last column goes to the first cell of the next row. Page Up/Down or P+/− jump by a page on compatible remotes. Holding Up/Down accelerates. |
| Folders | OK expands a folder inline. The first nested item closes it. Back collapses one level and restores the folder focus. Only one sibling can be open at a time. At the drive root, Back closes open folders and selects the first entry in display order, including a folder. Another Back returns to the first section. |
| Video | OK plays or pauses. Left/Right seek 10 seconds. Hold to accelerate. Up opens available audio and subtitle tracks. After one video, return to its file. |
| Audio | OK plays or pauses. Left/Right tap for previous/next, hold to seek. Playback continues to the end of the current folder without entering subfolders. |
| Photos | Left/Right navigate photos in the same folder. OK toggles the name. No slideshow. |
| Any viewer | Back returns to the original item and scroll position. Playback stops when leaving the app. |

Opening a visible folder keeps its vertical position while neighboring items animate into place. A grid can move the folder horizontally when an earlier section collapses. If its child does not fit, focus stays on the folder. Move Down or Right to enter the contents. Back from deep in a long directory brings its off-screen parent into view.

A fresh launch starts at the top. Navigation state is not persisted across launches. Interrupted videos and audio longer than 30 minutes can resume automatically for **less than 24 hours** after stopping. At exactly 30 minutes audio always starts from the beginning. Finishing a file clears its bookmark. The player checks provider URI, relative file ID, size, modification time and duration. No progress badges are shown.

### Audio and subtitle tracks

Press **Up** during playback to open the audio and subtitle menu. Use Up/Down and OK to select a track. The list identifies each by number, language and available metadata. It distinguishes separate files, unsupported formats and disabled subtitles. Playback remains on the current timeline.

The catalog matches companions against the longest unambiguous movie name in their directory, allowing release-name separators and suffixes such as a language. A known audio duration must be close to the movie duration. A differently named AC-3, DTS or similar movie track can match a single long movie if both durations are known and close. Audio files remain independently playable. Signed delays such as `+250ms` and `DELAY -100 ms` apply only when the file accompanies a movie.

On removable storage, SRT, VTT, SSA and ASS text tracks can accompany a video in the same directory or up to two levels below it. Android may hide these files from media apps. **Settings → Drives and files → Subtitle folders** optionally opens Android's system folder picker. Choose a directory on a removable volume. The app persists read access only and searches that directory plus two levels under it for text tracks up to 16 MiB. Select the same folder in settings to disconnect it. This requires Android's external storage document provider. The movie list remains usable without the grant.

### Older Flash Video files

Files containing On2 VP6F video and MP3 or AAC audio open in the built-in player from USB and saved SMB folders. They use the standard controls, including seeking and resume. See the [legacy container guide](docs/LEGACY.md) for the other supported combinations including Sorenson Spark, and [native build instructions](docs/VP6.md) for the bundled FFmpeg components.

### Large multipart AVI files

Svitlycia checks for a stream superindex in the AVI header. For local MediaStore files containing both RIFF AVI and RIFF AVIX, it can read standard [OpenDML 1.02](https://www.jmcgowan.com/odmlff2.pdf) indexes through a separate read-only file descriptor. The stock extractor still supplies the track formats. Valid 64-bit indexes let the player seek across segments of the same file and keep its place when a segment ends. Ordinary AVI files use the Media3 path. For an interleaved legacy index, Svitlycia detects when the audio packet chosen for a seek lies just before a picture keyframe with an earlier timestamp. It starts at that keyframe so video numbering cannot fall back an entire group of pictures. This check uses the in-memory seek table.

The indexed path supports one video stream, multiple audio streams and at most 1.4 million indexed packets, with bounded memory. It requires valid standard chunk indexes and lengths. It does not open other files or follow external references. An unsupported or untrusted index falls back to the original extractor, which may only read the first RIFF segment.

### Local Matroska timelines

When Media3 reports an unseekable Matroska file with a known duration, Svitlycia can use a separate read-only MediaStore descriptor to inspect the segment and its first two clusters. A finite, structurally valid segment with increasing timestamps enables a sparse in-memory map. The extraction thread refines the nearest earlier cluster on demand. Each lookup limits positional reads and scans at most 12 MiB for cluster headers. If the file cannot be validated, sequential playback remains available. A sparse or irregular cluster layout can make seeking slower. The regular seek path remains in use for files with a usable index.

When the final cue falls at least 25 seconds short of the declared length, a background check can verify the last video and audio packet times after the player first reaches READY. It reads at most 2 MiB of header and 6 MiB of tail through an independent read-only descriptor. Navigation and the initial start never wait for this check. A verified short timeline uses the later of the video and the selected audio endpoints, so choosing a longer audio track can extend playback. Uncertain checks and movies with external audio keep the original duration.

## Platform limits

- Android 8.0+ (API 26). An Android TV device with a D-pad is the intended target. CPU architecture, decoders, containers, selected tracks and firmware determine playable formats.
- Each mounted, removable Android storage volume supplies a section. Android may expose multiple partitions of one disk or an SD card. The public storage API does not provide a reliable physical disk to volume map. Hide unwanted volumes in **Drives and files**. Empty folders and empty volumes are hidden. When all visible volumes are empty, one status remains. Reading, lack of access and failures are separate states.
- For removable storage, the system [MediaStore index](https://developer.android.com/training/data-storage/shared/media) supplies the file tree. Scanning takes time. Unindexed files, restricted folders and unsupported filesystems may be missing. Limited photo permission can restrict the result further. The optional Other category lists only individually readable, indexed files. Arbitrary documents and applications cannot be opened from the drive browser.
- The app drawer lists launchable TV and ordinary Android activities, excluding Svitlycia. Mobile-only apps may need a mouse. The firmware may not provide the notification panel or system document picker. External sessions and their commands depend on the other player. Access to them is optional.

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

For unprotected SD AVC with a known frame rate up to 21 fps, Svitlycia can prefer a supported software decoder when the first candidate is c2.amlogic.avc.decoder. On this family of codecs, input samples can arrive at regular intervals while whole sequences of output frames disappear. The policy is local to the individual format. Secure, HD, normal-cadence and unknown-rate streams retain their usual decoder order. Every original candidate remains available for initialization fallback.

The player checks the exact RIFF/AVI signature before loose elementary-stream detection. Its Media3 1.8 adapter handles MPEG Layer II headers, word-aligned stream names and AC-3, MP2 or MP3 audio frames split across AVI chunks or grouped in a single large chunk. For MPEG-4 Part 2 in AVI, Svitlycia checks the actual hardware decoder output. If a separate B picture overtakes its reference with a decoder-order timestamp, the output receives the appropriate original timestamp for display. Software decoders and already ordered output pass through unchanged. This applies to indexed AVI and OpenDML. Packed streams containing more than one picture per chunk retain the original timing once detected. These changes apply in memory. The normal renderer can fall back to the [bundled offline audio decoder](docs/DECODER.md). Hardware video support still depends on the device. The [isolated playback tests](tools/playback/README.md) check video frames, track controls and decoded PCM without sending samples to an audio output. The [wallpaper probe](tools/wallpaper/README.md) tests the picker with synthetic images and no media permissions.

See the [QA plan](tools/qa/README.md) for a pair of distinguishable, identically named sparse movies and remote-control regression checks.

The [isolated navigation probe](tools/probe/README.md) measures frame commits and folder movement on an Android TV test device. Its manifest, generated content and measurement hooks are outside the app source sets.

## Structure

- `data` owns the catalog-source contract, removable storage, MediaStore, Android app discovery, notification access, external playback sessions and private wallpaper storage.
- `home` builds independently rendered section rows. The flattened catalog applies sorting, filtering, expansion and focus rules. Navigation uses stable content keys. CatalogLayout plans a bounded window, CatalogNavigator handles focus and centering, and CatalogViewport draws visible files through CatalogPainter. Accessible names and actions follow the same cells.
- `player` owns foreground playback, photo decoding, track choices, the transport state machine and bookmark lifetime. Its input is a folder-local queue of entries.
- `thumbnails` manages visible image requests, cancellation, in-memory caching and read-only previews.
- `channels` validates TV Provider links and resolves the source application. The home screen owns the permission flow and foreground subscription.
- `network` owns the encrypted connection profiles and asynchronous folder state. `smb` supplies the read-only transport, catalog and offset reader.
- `prefs` owns user configuration. No app IDs, media names, storage identifiers or network addresses are built into the product.
- `app/src/test` covers the catalog, long lists, nested folders, queue boundaries, keyboard events, history expiry, rotation/sampling constraints and favorites.

## License

GNU General Public License, version 3 only. See [LICENSE](LICENSE). Android SDK, AndroidX, Kotlin, Gradle and other dependencies retain their respective licenses.
