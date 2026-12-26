# Thumbnails

Open **Menu → Launcher settings → Sections**, select a section and turn on **Thumbnails**. Choose separately for each removable drive, SMB share, IPTV playlist, app channel and **Recently opened**. Thumbnails start off. Favorites use their own icons.

Only visible items request previews. Moving past an item quickly can skip the request. Opening a menu or player stops new work. When you return, Svitlycia can reuse images from its 16 MiB memory cache. It waits at least 30 seconds before trying a failed image again. The launcher writes no thumbnail files to the source or a disk cache.

## What appears

| Item | Image source |
| --- | --- |
| Photo | A scaled copy with its aspect ratio preserved |
| Video | A nearby keyframe around one second into the video, on Android 8.1 or later |
| Audio | Artwork embedded in the file |
| App channel | The publishing app’s poster in **Compact row**, or its thumbnail in other layouts, with the other image as a fallback |
| IPTV station | A public HTTPS logo from its playlist |
| Recently opened | Artwork from the matching current item, when available |

Folders and items without usable artwork keep their icons. Android supplies video frames and embedded audio artwork. A file can play in the built-in player even when Android cannot extract its preview.

## Removable storage and network shares

Photo files and embedded covers up to 8 MiB can be decoded. Previews fit within 480 pixels on their longest edge. When reading video or audio over [SMB](SMB.md), the preview reader requests at most 3 MiB or 75% of the file, whichever is smaller. This includes read-ahead. Slow or heavily indexed files may keep their icons. The limit applies only to previews.

## App artwork and network privacy

An app channel can supply an Android resource, a readable exported content provider owned by the publishing app, or a public HTTPS image. Enabling remote artwork lets the image host or its CDN see the device’s network address and requested URL. A URL may contain parameters supplied by the publisher.

The image client uses Android’s TLS trust store, hostname verification and direct connections on port 443. It checks DNS answers and the connected peer, and validates up to three redirects individually. It rejects private network destinations and HTTP. Requests carry no cookies, authentication headers or referrer. Providers requiring a proxy, sign-in or special headers may show an icon instead.

App artwork and IPTV logos have a 3 MiB limit. The loader checks the declared image type when present, the file signature and the decoded dimensions. See the [loader and transport](../app/src/main/java/org/quiettv/launcher/thumbnails/) and [thumbnail tests](../app/src/test/java/org/quiettv/launcher/thumbnails/) for details. The [build guide](BUILD.md) lists networking dependencies and their licenses.
