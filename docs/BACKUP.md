# Back up and restore settings

Open **Menu → Launcher settings → Backup**. A backup transfers your Svitlycia profile to another device or restores it after a reset.

**Keep the ZIP private.** It can contain saved SMB passwords, private IPTV links, a background photo and the names of favorite or hidden items. Choose password protection if anyone else might have access to the file.

Svitlycia opens media on USB drives and SMB shares for reading only. Export is a separate action that writes a new ZIP to Downloads or to a destination you select in Android’s document picker. The launcher never writes the ZIP through its SMB media connection.

## Create a backup

1. Select **Create a ZIP backup**.
2. Select **New file in Downloads** on Android 10 or later, or **Choose a file** to use Android’s document picker.
3. Select **Protect with a password** and enter the same password twice. To skip password protection, select **No password** and confirm **Create ZIP without a password**.
4. If you selected **Choose a file**, pick a location and create a new file when Android prompts you.
5. Wait for **Backup created**. Copy the file to a safe place outside the device before a factory reset.

The password must contain at least eight Unicode characters, include a non-space character and fit within 256 UTF-16 code units. Use a long, unique passphrase. Svitlycia cannot recover it.

The Downloads option creates a file under `Download/Svitlycia/`. The app publishes the file only after writing it successfully. The system picker requires a provider that can create a new, empty document and report its size. Some cloud providers cannot do this. If writing fails, try a new file in another location. A document created by the picker may remain empty or incomplete after a failed export.

## Restore a backup

1. Select **Restore from ZIP**. Choose **Backups in Downloads** for files created by this installation, including earlier exports kept across an update. After reinstalling or transferring a backup, use **Choose a file**.
2. Select the ZIP. Svitlycia asks for a password only if it detects encryption.
3. Review **In this backup** and **Unavailable on this device**. Check any missing apps, channels, drives or permissions.
4. If the file includes SMB or IPTV sources, enable **Allow connections** only if you trust those sources. The app can contact them after restoration.
5. Select **Replace settings** to replace the current profile, or **Cancel** to keep it.

Svitlycia checks the archive and prepares a separate local profile before switching profiles. If preparation fails, the current profile stays active. A successful restore clears **Recently opened** on the receiving device. Its existing 24-hour playback positions are separate and stay in place.

## What transfers

| Included | Excluded |
| --- | --- |
| Appearance, text size, language, section order, layouts, item limits and thumbnail choices | Installed apps, Android permissions, default Home assignment and accessibility service access |
| Saved background image, favorites, hidden items, file filters, drive identifiers and quick launch buttons | Original media files, viewing history, playback positions and cached images |
| App channel choices and saved shortcuts | Program catalogs and executable launch intents |
| SMB profiles and credentials, IPTV URLs, refresh intervals and availability filter settings | Downloaded station lists, availability results, unfinished checks and Android Keystore keys |

Export reads stored settings without testing the network sources. If a saved connection cannot be read, export fails so you can resolve the problem before moving devices.

Drive settings follow the original volume identifier. App channels use the publisher’s stable identifier when available. For a channel with only a numeric Android TV row ID, Svitlycia requires a unique title from the same publisher on both devices, including disabled channels. It omits ambiguous rows and filters unsuitable title hints such as URLs. Older archives may lack evidence of another channel with the same title. Check the restored selection on the new device.

Shortcuts use source identifiers and fingerprints. Matching a file depends on its source, relative path, type, size and modification time. Replacing a file while preserving all of that metadata cannot be detected. Playlist shortcuts can survive changes to known temporary URL parameters for a uniquely identified station. Ambiguous stations require an exact match. An app card must still be published by the app. A shortcut that cannot be matched remains unavailable.

## ZIP format

A standard ZIP contains UTF-8 `settings.json` and, for a photo background, `wallpaper.png`. [Zip4j](https://github.com/srikanth-lingala/zip4j) encrypts each protected entry with WinZip-compatible AES-256. Entry names, sizes and timestamps may remain visible. Use a compatible archive tool such as 7-Zip. A wrong password and damaged encrypted data can produce the same error.

To edit a copy on a computer, extract it to a private location and preserve the JSON version, keys and value types. For example, `preferences.language` accepts `"en"`, `"uk"`, `"ru"` or `""` for the system language. Repack the individual files at the archive root using Store or Deflate. For password protection, select AES-256 for every entry. The importer rejects directories, extra files, duplicate names, ZIP64, ZipCrypto and mixed encryption.

Svitlycia accepts backup format versions 1 through 5. Keep the original version number when editing a copy. If the receiving device reports an unsupported format, update the app on that device before trying again.

The archive limit is 16 MiB. The JSON limit is 4 MiB. The optional PNG must fit within 1920 × 1080 pixels and 12 MiB. Other limits include 64 profiles of each network type, 512 favorites, 512 individually hidden items, 512 hidden apps, 512 app channel choices, 256 hidden drives and 1,024 entries per section setting. See [BackupCodec.kt](../app/src/main/java/org/quiettv/launcher/backup/BackupCodec.kt) for field validation and [ProfileMapping.kt](../app/src/main/java/org/quiettv/launcher/backup/ProfileMapping.kt) for matching rules.
