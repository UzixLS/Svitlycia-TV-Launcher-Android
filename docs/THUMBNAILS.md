# Thumbnail behavior and distribution

Thumbnails are disabled by default and opt in per removable volume, SMB share or app channel. The foreground dashboard supplies visible entries in focus order. Leaving a section cancels its pending requests. Opening a menu or player also stops the work. Returning can reuse the 16 MiB memory cache. Failed requests wait 30 seconds before a new display attempt. No files are created on the media source.

## App artwork

Only the two Android TV Provider image fields are considered. A channel can offer its own exported content provider, its own Android resource or a public HTTPS URL on port 443. The compact view prefers the poster. Other views prefer the thumbnail. When a source is unavailable, the launcher keeps the app icon or video symbol. Enabling this feature may contact the image server or its CDN. The server sees the device's network address and the requested image URL. No authentication, cookies, referrer, telemetry, account credentials or disk cache are used.

Only public DNS destinations are accepted. Connections use the platform trust store with hostname verification, direct sockets and a second check of the peer before sending the request. Each of up to three redirects is validated independently. Private hosts, HTTP fallbacks, hidden credentials and mismatched providers are rejected. The loader limits received artwork to 3 MiB and checks the content type, image signature, dimensions and sampling. Websites requiring an account, proxy, headers or access to a private network may show an icon instead.

## Removable storage and SMB

Images are sampled from sources up to 8 MiB. The decoded thumbnail is scaled to at most 480 pixels on the long edge. Video frame extraction uses the Android scaled frame API from Android 8.1. Android 8.0 keeps the video icon. Embedded audio covers and supported video formats depend on platform extractors and decoders. This is separate from the in-app playback engine.

SMB file playback continues to support the original 64-bit seekable reader. An additional budget applies only to video and audio thumbnail requests. At most 3 MiB and at most 75% of each file can be requested, including transport read-ahead. For heavily indexed, unsupported or slow files the icon may remain.

## Dependencies

[OkHttp Android 5.4.0](https://repo.maven.apache.org/maven2/com/squareup/okhttp3/okhttp-android/5.4.0/) and [Okio JVM 3.17.0](https://repo.maven.apache.org/maven2/com/squareup/okio/okio-jvm/3.17.0/) are unmodified Apache-2.0 dependencies. See [notices](../app/src/main/assets/licenses/Thumbnails.txt) and the [license text](../app/src/main/assets/licenses/smb/Apache-2.0.txt). The separate Svitlycia-0.1.19-image-sources.zip contains source JARs, dependency metadata, the Apache license and checksums for the added dependencies. Supply it with the matching Svitlycia source and the SMB and decoder companion archives.
