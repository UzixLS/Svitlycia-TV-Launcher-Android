# Read-only SMB playback check

This is a developer test for a local build on a dedicated Android TV test device. It is separate from the launcher and has no production entry point. Instrumentation temporarily takes over the target process. Run while the TV is idle with no active viewing or unfinished edits.

## Preparation

Use a trusted checkout. Install the matching local APK on the test device. Create a test SMB source called Lab in Svitlycia pointing at a read-only test folder. Do not put credentials into the source alias or manifest. The test only resolves entries listed in a private UTF-8 JSON Lines manifest kept outside Git. Each entry has an integer id, a share-relative path with original case and optionally an expected file size in bytes.

~~~json
{"id":1,"path":"Examples/Example.mp4"}
{"id":2,"path":"Examples/Track.m4a"}
~~~

Run the following from the repository root, substituting paths for the new disposable project and the private manifest.

~~~text
python tools/media-probe/prepare.py HEAD ../quiettv-check ../examples.jsonl
cd ../quiettv-check
./gradlew :app:assembleLocalAndroidTest
~~~

On Windows use gradlew.bat. Build using the same local signing identity and dependency setup as the installed local app. The script references the local development key when present. The private test APK contains hashed path segments and numeric IDs. Hashes of guessable names can be matched, so keep the APK and build folder private.

## Run

In these commands replace SERIAL with the serial of the authorized test device. Check that the test package ID is unused. Install the instrumentation APK only. The main APK must already be installed with a matching signature and version.

~~~text
adb -s SERIAL shell pm list packages -u org.quiettv.launcher.codecprobe
adb -s SERIAL install -t app/build/outputs/apk/androidTest/local/app-local-androidTest.apk
adb -s SERIAL shell am instrument -w -e alias Lab -e profile scan org.quiettv.launcher.codecprobe/org.quiettv.launcher.player.BatchProbe
adb -s SERIAL shell am instrument -w -e alias Lab -e profile full -e ids 1,2 -e span 1800 -e pause 1 org.quiettv.launcher.codecprobe/org.quiettv.launcher.player.BatchProbe
adb -s SERIAL uninstall org.quiettv.launcher.codecprobe
~~~

Only remove the test package you installed. Discard its build directory and manifest when finished. No broad storage permissions or extra services are required.

## Interpretation

- **scan** resolves the catalog and records visibility, file type and sidecar counts. **quick** checks the start. **full** uses the built-in player at the start, halfway point and near the end. Use **span** for window length in milliseconds and **timeout** for the opening limit. Request a longer **span** to distinguish slow starts after a seek from missing video.
- Each metrics line with event done is a result. The application history is disabled for this harness. ImageReader releases frames unopened and the PCM sink consumes data without sending it to the audio device. This cannot verify audible quality, synchronization by ear, or HDMI output.
- Compare frames with expected cadence, blocks with the presence of audio, and landing and position with the requested timestamp. A few rendered frames or a successful open alone do not prove compatibility. Check for faults in the original file and repeat failures. The optional AV1 capability report uses the public MediaCodecList API.
- Numeric IDs allow resuming a partial batch. Do not run simultaneous tests. Keep results local. The fixture uses private fields of this build to substitute a silent renderer while preserving the player's normal track decisions. A fixture error requires review after player refactoring.
