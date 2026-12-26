# Android TV regression checks

Run the [JVM tests and Android Lint](../../docs/BUILD.md) from the repository root before testing on a device.

```sh
sh gradlew :app:testDebugUnitTest :app:lintLocal
```

In Windows PowerShell use `.\gradlew.bat` instead of `sh gradlew`. The following checks complement the automated suites. Use an idle test device or emulator and a synthetic profile. Keep test files and reports outside the checkout.

| Area | Automated coverage | Device check |
| --- | --- | --- |
| Navigation | `GestureCatalogTest`, `OptionPositionsTest`, `SectionLimitsTest` | [D-pad events and folder motion](../probe/README.md) |
| Files and playback | `MediaAccessTest`, `OpenWithTest`, `TransportKeysTest` | [USB playback](../playback/README.md) and [SMB playback](../media-probe/README.md) |
| Wallpaper | `PictureSelectionTest`, `WallpaperTest` | [Picker, orientation and slow reads](../wallpaper/README.md) |
| Restore and refresh | `BackupCodecTest`, `ProfileMappingTest`, `IptvStoreTest`, `IptvCheckpointTest` | [Storage and recovery](#storage-and-recovery) |

The manual scenarios below require test fixtures you supply. The generator provides two videos. It does not start a file server, install a receiver or modify the launcher.

## Two same-named videos larger than 4 GiB

Use Python 3.10 or later, FFmpeg with `lavfi` and `libx264`, and a local filesystem that supports sparse files. Choose a new directory.

```sh
python -B tools/qa/sparse_movies.py ../qa-sparse
ffprobe -v error -show_entries stream=codec_name,width,height,nb_frames,duration ../qa-sparse/A/Duo.mp4
ffprobe -v error -show_entries stream=codec_name,width,height,nb_frames,duration ../qa-sparse/B/Duo.mp4
```

Each video contains 2,160 silent H.264 frames at 320 × 180, 24 fps and 90 seconds. The three 30-second chunks start at 64 KiB, 4 GiB + 256 KiB and 5 GiB. Logical length is 5,385,486,336 bytes per file. Check the reported allocated space. Copying or archiving a sparse file can expand it to its full logical size.

### Open with

1. Serve only the generated directory through a read-only SMB 2 or 3 share bound to the host's loopback interface. Pick an unused port. If you use ADB forwarding, replace `SERIAL` and `PORT` below. Check existing mappings before creating a new one.

   ```sh
   adb -s SERIAL reverse --list
   adb -s SERIAL reverse --no-rebind tcp:PORT tcp:PORT
   ```

2. In the test launcher, add the share at `127.0.0.1:PORT/SHARE`. Replace `SHARE` with its test name. Open both videos in the built-in player and pin both to favorites. Alternate between A and B from their folders, favorites and recent items. In recent items, OK locates the file first.
3. Hold OK, select **Open with** and choose a test viewer without network or storage permissions. Confirm a single temporary Android read grant for the opaque URI shared in both the intent data and ClipData. The URI must contain no original path. Check for the display name `Duo.mp4` and the expected size. Write, read-write, prefix, persistable, sibling and child access must be unavailable.
4. Cancel the chooser and check that focus returns to the file menu. In a separate attempt make the share unavailable before confirming the viewer. The recipient must stay closed.
5. On a successful grant, use `Os.lseek` and `Os.read` to read 64 bytes at each marker in the order **3, 0, 2, 4, 1, 3, 0**. At marker index `i` the expected byte pair is `[1, i]` for A or `[2, i]` for B, repeated 32 times. Markers 0 and 3 share their low 32 bits and differ by exactly 4 GiB.

   | Marker | Offset |
   | --- | --- |
   | 0 | 16 MiB |
   | 1 | 2 GiB |
   | 2 | 4 GiB |
   | 3 | 4 GiB + 16 MiB |
   | 4 | File length minus 64 bytes |

6. Compare the descriptor size, two independent read positions, an EOF read and a decoded frame at 64 seconds. Compare A and B on the same hardware because decoder color conversion varies by device.
7. Return with Back. Check the highlighted file, revocation of the grant, refusal to reopen and refusal to read a fresh offset on a retained descriptor. Try the built-in player again. After seeking, verify both a new frame and advancing timestamps.

For a negative control, modify a disposable copy of `MediaInput.read` to truncate the read position to 32 bits. Rerun `MediaAccessTest`. The test `seekingFourGiBForwardChangesTheContentEvenAtTheSameLowAddress` must fail. Discard the modified copy.

## Navigation and live updates

| Scenario | Expected result |
| --- | --- |
| With four or more stable viewer choices, send three separate Down presses in a burst, then three Up presses. Repeat 20 times, including presses while the list scrolls. | Focus alternates between the fourth and first rows. Check the actual recipient before pressing OK. Repeat with isolated presses, held arrows and removal of the focused row. |
| In a 1,250-item section with a limit of three, select item three. Insert a row above it. Repeat in list, tiles and both horizontal views. | The original item remains visible and focused. Leave and return to check that the limit applies again. Expand, remove the limit and press Back once. Focus moves to the first item. |
| Open a folder with two child folders. Open the first child before the outer animation settles, with 90 ms between OK events. | The close row, both files and next folder settle into separate positions. Scroll through the boundary and back. Check the final Y of each retained cell against the layout. |
| Hold OK for 950 ms. After 90 ms replace the file at the same path with a different size and modification time. Repeat with a TV provider row whose target has changed. | Neither the replacement nor its menu opens. Changing a different item while holding OK must still open the selected item's menu. |
| Scroll a settings list, open a submenu and return with Back. Repeat after changing a value and after removing the selected item. | The selected entry and visible window are restored when possible. A remaining neighbor receives focus if the item disappears. |

## Storage and recovery

**[Backup and restore](../../docs/BACKUP.md).** Use synthetic archives. Test two identically titled channels under one publisher, including one disabled channel. A reused numeric row must never silently select the other channel. A valid publisher ID must survive omission of an unsafe optional label. Check cancellation, wrong-password retry and the restored settings after restart.

**[IPTV](../../docs/IPTV.md).** Use a controlled test provider. After an initial success, make the server unavailable. Retry the same address, rename the playlist and change the refresh interval. The last successful channels should remain. Change the address and fail its first refresh. Verify that no playable channel, verification result or success date from the previous source survives, including after restart.

## Clean up

Stop the fixture server, remove its test profile and uninstall only the test packages you installed. Remove just the forwarding rule you created.

```sh
adb -s SERIAL reverse --remove tcp:PORT
```
