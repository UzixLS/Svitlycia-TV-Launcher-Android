# IPTV playlists

Open **Menu → Launcher settings → IPTV playlists**. Each enabled playlist has its own Home section. You can change its order, layout and [thumbnail settings](THUMBNAILS.md) under **Launcher settings → Sections**.

## Add a playlist

- **Add playlist** lets you enter a name and a trusted HTTP or HTTPS URL for an M3U or M3U8 playlist. Select **Save**.
- **Free playlists** shows five optional catalogs. [IPTV-org](https://github.com/iptv-org/iptv) provides **In Russian**, **In Ukrainian**, **Documentaries** and **Education**. [Free-TV](https://github.com/Free-TV/IPTV) provides **World channels**. Choose a catalog, review the publisher and select **Enable playlist**.

All five suggestions start disabled. Svitlycia bundles their URLs and waits until you enable one before it downloads that catalog, schedules updates or adds a Home section. Third-party stations can change or be unavailable in your region. Use only sources you are authorized to watch.

Select a saved playlist to refresh or edit it. **Disable playlist** removes a suggested subscription, its downloaded channels and its schedule. A manually added playlist stays independent even if its URL is identical. Replacing a suggested playlist’s URL converts that subscription into a personal playlist.

## Watch a channel

Select a group or station with **OK**. When the track menu is closed, use these controls.

| Button | Action |
| --- | --- |
| Right, Up, P+ or Page Up | Next station in the current group, wrapping at the end |
| Left, Down, P− or Page Down | Previous station, wrapping at the beginning |
| OK while playing | Open the track menu when offered, otherwise show the playback panel |
| OK while paused | Reconnect to the live stream |
| OK after an error | Retry the station |
| Play/Pause, if available | Pause or reconnect to live playback |
| Back | Close the track menu or leave the player |

Live channels have no seek controls or resume bookmark. A successfully opened station can appear in **Recently opened** if **Remember opened items** is enabled.

## Refresh and availability

The default refresh interval is one day. **Refresh schedule** also offers manual updates or intervals of 1, 6, 12, 72 and 168 hours. **Refresh now** starts a new cycle. Android may defer background work to save power or wait for a connection. After a reboot or force-stop, open Svitlycia to resume scheduling.

**Hide unavailable channels** starts off. With checks off, the displayed count tells you how many entries loaded. Enabling checks makes a short request to each station in order. A second pass retries only the failures, in the same order. A station that fails twice stays hidden until the next refresh or until you switch the filter off. Items you hide manually stay hidden independently.

Checks use bandwidth and can count toward a provider’s connection limits. Leave them disabled if the provider restricts probing. Svitlycia pauses its background checks during live playback. An interrupted request does not count as a failure. The app saves progress at pass boundaries, on cancellation and periodically during checks. A restart may repeat the last few requests.

During the first check, the new list is available without final results. Later checks keep the last completed list on screen until both passes finish. If downloading a playlist fails, the last successful list for that URL remains available. Changing the name or interval preserves it. **Replace URL** clears the old channels, results and refresh date, even if only the query string changes. The section keeps its position and layout. Existing shortcuts remain tied to the previous source.

## Privacy and transport

Prefer HTTPS. A playlist served over HTTPS can explicitly list individual stations that use unencrypted HTTP. The launcher blocks downgrades on HTTPS redirects and nested HLS links. It rejects URLs with embedded usernames or passwords and does not forward cookies, authorization headers or referrers.

For a private network playlist, enter its literal LAN IP address. Access to local streams is limited to that same IP, scheme and port. Public playlists cannot direct requests to local servers. Channel logos always require public HTTPS. The app stores the saved list and any pending update separately in private storage, encrypted with Android Keystore keys. [Backup ZIPs](BACKUP.md) include saved playlist URLs and settings. Protect them if the URLs contain tokens.

## Supported inputs and limits

- M3U playlists accept UTF-8 and fall back to Windows-1251. Limits are 6 MiB per download, 20,000 stations and 10 MiB of normalized station data. An HLS manifest supplied as the playlist itself becomes one channel.
- Playback detects HLS by inspecting the first response. It supports HLS and continuous MPEG transport streams. HLS manifests are limited to 1 MiB and individual media transfers to 64 MiB. A continuous transport stream has no duration limit.
- Each availability check has a 12-second budget. For HLS the check reads the manifest, up to one variant manifest and a small media sample. It does not retrieve decryption keys or decode the full stream. A successful check cannot guarantee codec support or smooth playback. Login pages, expired links, broken variants and timeouts can cause a station to be hidden.
- DRM, interactive sign-in, custom request headers, scripted playlist commands and UDP streams are unsupported.

See the [IPTV source](../app/src/main/java/org/quiettv/launcher/iptv/) and [offline tests](../app/src/test/java/org/quiettv/launcher/iptv/) for parsing, request validation, refresh and recovery behavior.
