# Svitlycia on your TV

[Home](../README.md) · [Install](BUILD.md) · [Remote guide in Russian](remote.ru.md)

You can open Svitlycia from the app drawer. To make the Home button open it, choose Svitlycia as the Home app in Android settings if your TV supports that choice. You can switch back there too.

Press **Menu** or select the three dots **⋮** next to the clock. You’ll find **All applications**, **Recently opened**, **Launcher settings** and **Android settings**. The bell opens the system notification panel on TVs that offer one.

## Use the remote

| Button | On the home screen | During a movie |
| --- | --- | --- |
| **OK** | Open the highlighted item | Play or pause |
| **Hold OK** | Show actions for this item | Use a short press to pause |
| **← →** | Move along a row of tiles | Seek 10 seconds. Hold to move faster |
| **↑ ↓** | Move between rows or sections | Press **↑** for audio and subtitles |
| **Back** | Close a menu or move up one folder | Close track selection or return to the file |
| **Menu** | Open the quick menu | Show or hide the track menu |

Folders expand in place. In a list the contents appear below the folder. In tiles and horizontal rows they start to its right. **Close folder** is the first item inside. **Back** closes one level at a time. At the top level of a drive, Back selects the first entry, then returns to the top of the home screen.

Hold an arrow to scroll faster, or use **P+** and **P−** to jump by a page on compatible remotes.

## Connect a drive or network folder

**USB.** Plug in a drive and allow Android to show the kinds of media you want to open. Svitlycia reads the media index maintained by Android. A large drive can take time to appear. If something is missing, open **Launcher settings → Drives and files**. Check **Media access**, **Visible drives** and the **Videos**, **Photos** and **Audio** filters. Multiple partitions can appear separately. Android may hide unindexed files or limit access to selected photos.

**SMB.** On a trusted network, share a folder from your computer or NAS using SMB 2 or 3. Use a read-only account.

1. Open **Launcher settings → Network folders → Add network folder**.
2. Enter an address such as `nas/Video`, `smb://nas/Video/Movies` or `\\nas\Video`. If needed, use `host:port/share` for a nonstandard port.
3. If the share requires credentials, clear **Guest access** and enter the username and password separately. Select **Test and save**.

Each share has its own section. Svitlycia reads subfolders as you open them. An empty subfolder disappears when you leave it and can be found again on refresh. If a server is offline, the section stays on screen. Press **OK** to retry, or select the share in **Network folders** to edit or remove it. Removing a connection leaves the files on the server untouched. See [SMB access and limits](SMB.md).

## Play a file

- **Videos** play once. At the end you return to the selected file. If you leave early, open the video again within 24 hours to resume it. To start over, hold **OK** on the file and choose **Watch from the beginning**.
- **Audio** plays from the selected track to the end of the folder, skipping subfolders. Tap **← →** to change tracks or hold to seek. Only recordings longer than 30 minutes can resume within 24 hours. Leaving the player stops playback.
- **Photos** open one at a time. Use **← →** to browse the folder and **OK** to show or hide the filename.

### Play in order

Hold **OK** on a USB or SMB folder, video or song, including shortcuts in **Favorites** and **Recently opened**.

- **Play files in this folder** starts with the first file in that folder.
- **Play including subfolders** plays the files in the current folder first, then visits each subfolder in order, including its children. For example, Season 2 comes before Season 10.
- **Play from here** starts with the selected file and continues to the end of its folder, without entering subfolders.

Video and music play separately. Choose **Video** or **Music** when both are available or a network folder has unexplored subfolders. The player skips photos, hidden items and separate movie soundtracks. An item limit on the home screen does not shorten the queue.

The first file follows the usual resume rules. Each new file starts from the beginning. **Back** stops playback and returns to the item you started from. SMB folders load one at a time. Empty folders are skipped. If the share becomes unavailable, playback stops. If an individual file fails to play, press **OK** to retry it or **Back** to leave.

### Soundtracks and subtitles

Press **↑** during a movie and choose a track in **Audio and subtitles**. Press **OK** to apply it or **Back** to cancel. Choose **Off** to disable subtitles.

For separate tracks, put the movie and its companion files in the same folder and give them a common name, such as `Trip.mkv`, `Trip.en.srt` and `Trip.en.ac3`. A separate soundtrack should match the movie's duration. A filename can include a signed delay such as `+250ms`.

If text subtitles on USB are missing, try **Launcher settings → Drives and files → Subtitle folders → Add folder**. Select the directory in Android’s folder picker. Svitlycia reads that directory and two levels below it for SRT, VTT, SSA and ASS files. Select the folder again to release access. This feature depends on the system picker.

### Use another player once

Hold **OK** on a USB or SMB media file and choose **Open with**. Select an installed app. This also works from Favorites or Recently opened. The choice leaves your default player and built-in resume position unchanged.

The selected app gets temporary read access to that file and can see its name and size. Returning to Svitlycia revokes access. Choose a trusted viewer because it can keep bytes already read. The grant excludes other files, subtitles, separate soundtracks and SMB credentials. IPTV and app channel cards open through their usual players.

If playback fails, check the device's format and resolution limits. See [container and seeking support](LEGACY.md) and [audio decoding](DECODER.md).

## Arrange the home screen

**Favorites.** Hold **OK** on a folder, file, channel or app and choose **Add to favorites**. To find apps, open **⋮ → All applications**. Hold **OK** on a favorite and choose **Move**. Use the arrows, then press **OK** to confirm or **Back** to cancel. **Remove from favorites** removes the shortcut only. **Show in folder** selects the original file. If the source is disconnected, reconnect it first.

**Hidden items.** Choose **Hide** on an item in its original section. Its favorite still works. To bring the item back, open **Launcher settings → Hidden items** and press **OK**. If a parent folder is hidden, restore it too.

**Recently opened.** Access the latest 40 distinct items through **⋮ → Recently opened**. Selecting a file here shows it in its folder. Press **OK** again to play it. Opening an application alone does not add a history entry. Go to **Launcher settings → Sections → Recently opened** to show the section on Home, stop recording or clear the list. Clearing this list leaves resume positions intact.

**Sections.** In **Launcher settings → Sections**, move a section up with **←** or down with **→**. Press **OK** to choose **List**, **Tiles**, **Horizontal row** or **Compact row**. In either row layout, **↑ ↓** goes directly to the adjacent section. Turn on [thumbnails](THUMBNAILS.md) separately for each supported section.

**Long sections.** Set an **Item limit** of 1 to 9,999. A whole folder or IPTV group takes one slot. Choose **Expand** to jump to the first hidden item. A section stays expanded when you return from a movie and collapses when you leave the section.

**Readability.** In **Launcher settings**, choose **Text size**, **Theme** and **Accent color**. For a photo background, choose **Background → Choose picture**. Highlight a file to preview it, then press **OK** and choose **Apply**. Svitlycia keeps a private copy so you can unplug the drive. **Use theme background** removes this copy.

## Add channels and controls

- **App channels.** Go to **Launcher settings → App channels → Allow access to TV listings**. Choose the feeds to show. The publishing app supplies the cards and opens each video. Empty channels appear when the app adds content. Availability depends on Android TV and the publisher.
- **IPTV.** Add a trusted M3U or M3U8 link in **Launcher settings → IPTV playlists**, or enable one of the suggested lists. See [live controls, refresh schedules and channel checks](IPTV.md).
- **Now playing.** In **Launcher settings → Other media players**, turn on **Show media controls** and grant **Notification access** in Android settings. Return Home while another app has a controllable media session. The player supplies the available actions. The built-in player needs no notification access.
- **Remote shortcuts.** Under **Launcher settings → Quick launch buttons → Assign a button**, press a dedicated app button and choose its target. Some remotes reserve these keys. To use the same assignments outside Svitlycia, optionally enable **Svitlycia buttons** in Android accessibility settings. This service receives key events, handles only assigned shortcuts and does not read the screen or record keystrokes.

## Move your settings

Open **Launcher settings → Backup** to [export or restore a ZIP](BACKUP.md). Choose password protection if the profile contains private IPTV links or SMB credentials. The backup excludes media libraries, installed apps, Android permissions, recent items and resume positions.
