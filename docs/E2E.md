# Android end-to-end tests

Every [release](RELEASES.md) runs the same required scenarios before signing. An Android instrumentation runner sends D-pad down, repeat and up events to the real launcher activity. Each scenario starts with empty app data. Tests observe committed Compose menus, painted selections, player counters, presentation timestamps, saved preferences and activity transitions. A second APK receives app launches and read-only media grants.

## Local run

Use a **disposable Android 14 x86_64 emulator** with a working AVC and AAC decoder, an unlocked landscape display and an active screen. Start with a clean checkout, the [Android build tools](BUILD.md), Python 3.12 with venv support, FFmpeg with libx264 and `adb` on your PATH. All clips and pictures are generated locally. No accounts, remote playlists, HOME assignment or storage grants are needed.

Run from the repository root in Bash. Choose your emulator serial from `adb devices`. On a local emulator, dismiss Android’s first fullscreen tutorial if it appears.

```bash
set -e
lab=$(mktemp -d)
rev=$(git rev-parse HEAD)
python3 -m venv "$lab/python"
py="$lab/python/bin/python"
"$py" -m pip install --only-binary=impacket impacket==0.13.1
"$py" -B tools/e2e/prepare.py "$lab/project"
./gradlew -p "$lab/project" :app:assembleLocal :target:assembleDebug
"$py" -B tools/e2e/gate.py run --project "$lab/project" --serial emulator-5554 \
  --expected "$rev" --report "$lab/e2e.json"
"$py" -B tools/e2e/gate.py verify --expected "$rev" --report "$lab/e2e.json"
```

For a dedicated physical test device use its serial and append `--device-only` to **run**. This mode exercises 31 of the 32 required scenarios and omits the emulator's host-loopback route. Its report always fails release verification. It requires no SMB service or port forwarding. Keep the device free during the run. The two test packages are `org.quiettv.launcher.e2e` and `org.quiettv.launcher.e2e.target`. The runner refuses existing installations, clears only its own launcher between cases and removes both installations on exit. After a host crash, check the installed package IDs before removing leftovers. Use a new report path for each run.

## Coverage

| Required cases | User action and observed result |
| --- | --- |
| `home_list`, `home_tiles`, `home_strip`, `home_compact` | Open nested folders, hold an arrow in a 2,000-item catalog, stop on release and check the painted item. Expand and collapse a limited section, change sections, close folders with Back, then return Home. |
| `home_refresh` | Insert and remove identically named entries, page through the list, disconnect and reconnect drives. Verify item identity and visible focus. |
| `home_context` | Hold OK, inspect details, pin a folder, hide just the source, open the pinned folder and restore the hidden item. |
| `home_favorites` | Pin two videos with the same title, cancel and confirm a move, play the intended file and locate it from history without starting playback again. |
| `home_history` | Open folders from the recent section and menu, return to the same entry, remove individual records and verify storage. |
| `home_settings` | Change text size, theme, language, section layout and item limit. Verify persistence and the scroll position after returning from a submenu. |
| `home_apps` | Pin and launch an installed test app, bind a remote button, launch it with that button and remove the binding. |
| `home_open_with` | Cancel a chooser, replace the selected source while the chooser is open, then let the test viewer inspect and seek a single file. Verify that write access fails. |
| `home_feeds` | Scroll a row of posters, open menus and update the feed. Keep the selected image, dispatch media controls and withdraw the feed. |
| `smb_reconnect` | A real loopback socket interrupts SMBJ negotiation. Save offline, retry with a simulated directory listing, navigate the nested folder and remove the source. |
| `smb_wire` | Add a guest share through Settings, browse a real SMB2 listing and play the generated movie over SMBJ. Check delayed seeks, client bytes and server read offsets. |
| `player_seek`, `player_playing` | Tap and hold arrows with and without Android repeats, check acceleration, intermediate frames and final position, pause, Back, audio progress and resume. |
| `player_completion` | Interrupt a movie, resume, choose Watch from start, reach the end and check that the bookmark is gone and the next video stays closed. |
| `player_folder_sequence` | Hold OK on a closed network folder. Check the empty result, then play two movies in natural order. Skip the subfolder and return to the closed folder. |
| `player_smb_sequence` | Include subfolders in a network folder with no movies at the top level. Select video, load Disc 2 before Disc 10 and check the transition between batches. Require input focus on the first committed Home frame and open the menu with one long OK. Repeat with a delayed second folder and cancel with Back before it returns. |
| `player_tree_sequence` | Choose video in a mixed folder, play direct files before nested files and press Back. Select audio from the pinned folder and return to that shortcut. Reject a pending selection if the drive changes or disappears. |
| `player_file_sequence` | Start at the second movie, skip a hidden neighbour, play the last movie beyond the section limit and return to the starting file. Verify the history order, restart from the older entry and return to it after the list reorders. |
| `player_audio_sequence` | Check that photos have no sequence commands. Start at the second song, advance automatically and press Back to select that song again. |
| `player_tracks`, `player_audio`, `player_photos` | Change AAC tracks, seek and reopen the track menu. Seek in audio, skip tracks, let a track advance automatically and browse two decoded photos in both directions. |
| `player_error` | Retry a missing file. Then fail on the second movie of a sequence, check that it stays out of history and press OK to retry that same movie. |
| `player_decoder`, `player_software` | Inject one renderer failure after real AVC frames. With hardware and a suitable software decoder, require automatic software recovery. With software alone, require an error and successful manual retry. Check fresh frames, audio buffers and position. The second case filters out hardware candidates. |
| `iptv_checks`, `iptv_live` | Add a local playlist, check its editor and verify both availability passes. Compare the displayed playlist and counts with the service after saving, a failed refresh and recovery. Confirm removal. Play HLS, switch to MPEG-TS and check the return selection and absence of live bookmarks. |
| `backup_plain`, `backup_password` | Export a ZIP, change settings, preview and cancel a restore, then confirm it. Reject a truncated archive or an incorrect password. Check encrypted entries and the persisted profile. |

### What the measurements mean

- Menu navigation waits for the current Compose page to own focus and for native dialogs to close. A single OK must reach the requested row in that page's real key handler. The next screen can already own focus when the key is released. Text input waits for the actual dialog window, fields and confirmation button before submitting once.
- The player uses real Media3 extractors and codecs with output volume set to zero. A held seek must move the time bar and produce a frame beyond the first ten-second jump **before** key-up. The final player position, frame time and drawn target must agree within 1.5 seconds. The tests observe frame metadata with decoder counters. Physical display latency, speaker output and the IR receiver need separate [device testing](../tools/qa/README.md).
- Sequence tests identify each short video by its encoded width and check the closing frame timestamp for each file. Audio checks require output buffers from both tracks. The two network folder scenarios supply local directory listings and media to the real catalog and player. Only `smb_wire` requires the host SMB2 server.
- The SMB2 server exports one generated file for one test, read-only on a random host loopback port. The emulator reaches it over its built-in `10.0.2.2` route. The test adds 370 ms before discontinuous reads and 55 ms before sequential reads. The other player cases use APK assets behind the same SMB reader and data source. IPTV uses a device-local HTTP server, a finite HLS sample and test-only socket routing. Background scheduling, public provider behavior and authenticated network shares need separate checks.
- The disposable build substitutes USB catalog events, source app listings, feed data, media-session commands and the document picker. ZIP bytes pass through a private content provider. Tests send an explicit HOME intent, fill Android text fields directly and exercise the real dialog buttons. They leave the default launcher, shared storage, software keyboard and system permissions alone.

## Release gate and diagnostics

The GitHub workflow builds the release APK and runs Android tests in parallel on separate Ubuntu runners. The emulator uses KVM, API 34, software graphics and two virtual CPUs. The suite comes from the default branch and the application comes from the planned commit, including for version tags. The first run may download an SDK image, Gradle dependencies and test tools. The tests themselves need no external media or credentials.

Before testing, `ci.sh` uses `--ci-avd` to prepare its own fresh API 34 emulator. The host checks the AVD name, serial, API and emulator properties before waking the screen and asking Android to dismiss the keyguard. A separate instrumentation process opens the real fullscreen Home activity. It can acknowledge the system tutorial only if the focused Android system window contains the title and description of the immersive prompt and exactly one enabled OK button. No other dialog receives input. The report records `fullscreen: ready` when no action was needed or `fullscreen: confirmed` after the tutorial. The test profile is cleared before the first case. This preparation never counts toward the 32 required cases and does not run on a physical device.

The **verify** job checks the exact commit, complete ordered scenario list, pass statuses, gesture counts and mandatory player and SMB evidence before signing. A missing test, report, emulator or artifact blocks the release. Test code and fixtures live in [tools/e2e](../tools/e2e/) outside production source sets. Source edits that invalidate a required observation point fail during preparation.

Check the Android E2E error annotations in Actions first. Open the `android-e2e-<attempt>` artifact and inspect `e2e.json`.

- If `fullscreen` preparation fails, check for `locked`, `asleep`, a persistent tutorial or another window. Unknown overlays block the run. The job reports categories without dumping screen content.
- Each case waits up to 15 seconds for the current resumed Home window to have focus, its Compose navigator to be available and the test language to be English. Two consecutive timeouts with the same missing conditions before the first gesture stop the suite with an incomplete report. Check the per-condition measurements and whether Android replaced the first activity.
- For Android failures, look for a failed entry in `cases`. It can include the last wait, test line, last key duration, DOWN/UP handling and focus state. A completed run can still contain failed cases. For menu failures, compare `expected`, `received` and `current` with `focus`, `dialog` and `receiver`. Only predefined commands have names. `other` covers missing and private IDs. An Android key marked as handled alone does not establish which command ran.
- If the run stopped early, `stage` and `active_case` identify the interrupted step. Check `failure`, any `cleanup_errors` and, for an interrupted SMB test, `android_result`. Failures before device tests record the setup step and exit code when the shell can still write a report.

Reproduce in a fresh workspace. After fixing the issue, run the full suite again.

For offline checks of failure handling and the release workflow, run `python3 -B -m unittest discover -s tools/e2e` and `python3 -B -m unittest discover -s tools/release`.
