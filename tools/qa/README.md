# TV regression checks

Run the standard Gradle unit tests and Android Lint from the project root. Key regression suites are `MediaAccessTest`, `GestureCatalogTest`, `BackupCodecTest`, `IptvStoreTest` and `IptvCheckpointTest`. Run the following device checks with a separate application ID, a verified idle test device and a synthetic profile. Never attach a viewer's sources, select a default handler, or collect actual media in test artifacts. Stop only the lab processes, remove their packages and release the lab's own port forwarding at the end.

## Distinguishable seekable files

Use Python 3.10+ and FFmpeg with lavfi and libx264. Pick a **new directory** on a local disk that supports sparse files.

```sh
python -B tools/qa/sparse_movies.py ../qa-sparse
ffprobe -v error -show_entries stream=codec_name,width,height,nb_frames,duration ../qa-sparse/A/Duo.mp4
ffprobe -v error -show_entries stream=codec_name,width,height,nb_frames,duration ../qa-sparse/B/Duo.mp4
```

The pair uses synthetic H.264 frames, 320 × 180, 24 fps, 90 seconds and no sound. Each file has three independent 30-second chunks beginning at 64 KiB, 4 GiB + 256 KiB and 5 GiB. Logical length is 5,385,486,336 bytes per file. Inspect the reported allocation. Avoid copying or archiving the files because a tool can expand sparse ranges.

1. Serve just that directory over an isolated, read-only SMB2/3 fixture on the computer's loopback interface. Bind an unused port only. For Android use `adb -s <verified-device> reverse --no-rebind tcp:<lab-port> tcp:<lab-port>` after checking `reverse --list`. Add the test share to the isolated launcher. Use folders A and B, each containing a file named Duo.mp4. Populate both favorites and recent shortcuts. Verify alternate A/B selection via the shortcuts as well as directly from the folders.
2. Hold OK, select **Open with** and use a separate test viewer with no storage or network permissions. Verify a single temporary Android read grant for the opaque URI. Check that the URI contains no source path and that the display name is Duo.mp4. Write, prefix, sibling and child access must not be granted. A canceled chooser returns to the context menu. If the share becomes unavailable before confirmation the recipient must not open.
3. On the granted read descriptor use `Os.lseek` and `Os.read` for exactly 64 bytes at each marker in the order **3, 0, 2, 4, 1, 3, 0**. At the zero-based index i in `MARKS` expect the byte pair **[1, i]** for A or **[2, i]** for B, repeated 32 times. Positions 0 and 3 differ by exactly 2³². Check the stat size, an independent cursor, a read at EOF and a decoded video frame at 64 seconds. Compare A and B on the same hardware. Decoder color conversion can vary by device.
4. After Back, verify selection, revocation of the read grant, refusal to reopen, and refusal to read a fresh offset on a descriptor retained before dismissal. Test the normal built-in path separately. Confirm video advancement after a seek using a new frame and timestamp changes.
5. For a mutation control, use an isolated copy of the `MediaAccess` reader only. Mask its read position to the low 32 bits and rerun `MediaAccessTest`. The distinct-region check must fail. Discard that copy. The shipping build must use the unchanged 64-bit path.

## Navigation and updates

* Open a stable chooser with at least four test recipients. Send three separate Down key presses in a burst, then three Up presses. Repeat at least 20 times. Check each highlighted row against the last delivered event, including when a key arrives between rendering a row and running its scroll effect. The fourth row and first row must alternate. Also check isolated arrows, held arrows and removal of the current row. Never issue OK in the script without checking the actual recipient.
* Supply 1,250 synthetic files with a three-item section limit. In list, tiles and both horizontal views select the third item. Insert one entry before it. Its stable key must remain selected and visible. Go to another section and return. The three-item limit must apply again. Open Expand, remove the limit and press Back once. The first entry must be focused.
* Open a folder with two child folders, then open the first child before the outer animation settles. Test with 90 ms between OK events. Let the view settle. The close row, both files and the next folder must occupy distinct positions. Scroll through the boundary and back. Check the final Y of each retained cell against the layout.
* Hold OK. After 90 ms replace the selected file at the same path with an entry of a different size and modification time. Releasing after 950 ms must leave the new target unopened, without its context menu. As a control, change a different item while holding OK. The selected item's menu must still open. Repeat with a TV Provider row whose target has changed.
* For other media and wallpaper checks use the isolated [playback](../playback/README.md), [navigation](../probe/README.md), [wallpaper](../wallpaper/README.md) and [batch playback](../media-probe/README.md) instructions.

## Storage and recovery

Check [backup](../../docs/BACKUP.md) mapping with two identically titled channels under one publisher, including one disabled channel. The numeric row must never silently select the other channel. A valid publisher ID must survive omission of an unsafe optional label. Check cancellation and wrong-password handling on synthetic archives only.

For [IPTV](../../docs/IPTV.md), simulate an initial success followed by an unavailable server. Retry the same address, rename the playlist, and change its refresh interval. The last successful channels should remain. Change the address and fail its first refresh. There must be no playable channel, stale verification result or success date from the previous source, including after restart. Never poll a public playlist as part of this test.
