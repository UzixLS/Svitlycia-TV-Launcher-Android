# Playing older files

Svitlycia uses one Media3 playback session. The container adapters, decoder choices and timestamps can vary by input. Pause, resume, playback speed, the audio clock, track controls and the return to the selected item use the same code as other videos.

## Dispatch

The read-only input must have a known length and support random access. The custom routes accept a selected content URI or the launcher's existing SMB reader. The native code gets a synchronous byte callback. No URI, file name, share credential or playlist is passed to FFmpeg. File protocols and network support are disabled in this build. The regular reader continues to serve IPTV and other inputs.

| Recognized structure | Selected path |
| --- | --- |
| ASF with unencrypted WMV3 video | libavformat ASF demuxer and software video |
| AVI with MP42, MPEG-4 v3 (DIV3 family), On2 VP6 or MPEG-4 Part 2 with Microsoft ADPCM | libavformat AVI demuxer and software video |
| FLV with a Sorenson Spark video tag | libavformat FLV demuxer, keyframe locator for unindexed streams and software video |
| MPEG-1 program stream with a sequence header, including padded Video CD sectors | libavformat MPEG-PS and software video |
| MPEG-2 program stream with small video and MPEG audio | Restricted software route for low-resolution files |
| FLV with VP6F | [VP6 Flash adapter](VP6.md) |
| FLV with AVC | Media3 FLV extractor with optional validated keyframe search |
| Classic QuickTime or Video for Windows AVC in Matroska | Targeted header adaptation for the existing MP4 or Matroska reader |
| OGM with MPEG-4 Part 2 | FFmpeg Ogg demuxer, software video, MP3 or Vorbis audio |
| VFW in Matroska with MPEG-4 Part 2 or WMV3 | Media3 Matroska reader and bounded CodecPrivate / first picture checks before software video |
| AVI with lowercase H.264 compression tags | Normalize the in-memory BITMAPINFOHEADER for Media3 |
| Local Matroska with a three-byte AVC length field | Validate configuration, sample layout and per-block bounds before using Media3's three-byte reader |
| SDR High 10 or High 4:4:4 Predictive AVC | Software candidate after supported platform renderers |
| DVD VOB with a discontinuous clock | Media3 program stream reader with a conditional sequential timeline |

The allow-list in LegacySignature.kt checks stream headers and codec IDs. The FFmpeg configuration may include additional decoder dependencies. Those do not automatically enable other inputs. Encrypted streams are outside these routes. The adapters never modify the original media.

For high bit depth AVC, require a matching SPS in bounded Annex B initialization data and a local file or SMB session. Ordinary AVC, HEVC and live channels use the standard playback path. The software decoder uses at most three threads and accepts planar YUV 4:2:0 or 10-bit 4:2:0 and 4:4:4. It converts SDR to the 8-bit RGB output surface. HDR transfer functions and protected content are excluded. Both dimensions must be at most 2048 pixels. The speed of software decoding depends on resolution and CPU capacity.

OGM support covers the recognized MPEG-4 video plus MP3 or Vorbis tracks. Embedded OGM text streams and DVD menus are outside the adapter. A raw CDXA disc is eligible only inside its RIFF envelope with matching duplicated mode-2 fields and an MPEG-1 sequence header. No disc is mounted.

## Resource limits and seeking

LegacyCursor keeps progressive reads in the existing Media3 buffering path. Its auxiliary handle serves bounded random reads such as a header or index. The extractor runs on the media loader. The native bridge bounds read and seek work, stream counts, packet sizes, picture dimensions and initialization data. Selected audio codecs such as WMA, MPEG audio and Microsoft ADPCM are decoded to PCM for the normal renderer. Video frames go through the surface renderer with presentation timestamps and bounded queues. The native module uses the same four Android ABIs and [build and licensing procedure](VP6.md) as VP6F.

With a known positive duration, a seek repositions the demuxer and flushes decoder state. Split audio frames can be invalid directly after a seek. The reader tolerates two consecutive invalid compressed audio packets and reports persistent errors. MPEG-1 sequence parameters can appear only in the first GOP. Keep these parameters and start decoding at a nearby key frame before displaying the requested position.

For DVD material, a clock reset can look like a 33-bit wrap, or a very short positive duration with an impossible data rate. Before switching to a sequential timeline, validate aligned sectors, the file length and DVD navigation (PCI and DSI) records. Use the same offset for video and audio when a linked navigation record confirms a clock reset. An arbitrary jump would require knowing all earlier discontinuities. A standalone VOB may lack a reliable global time map. These files omit unsupported random access and resume. There is no DVD menu, navigation VM or decryption.

When Media3 reports video tracks but none can be played or selected, a file with video stops with an explicit compatibility warning. The regular MP4 parser may omit an av01 entry without its codec initialization box. Svitlycia checks complete visual sample descriptions in the parser’s existing header buffer so that this case is distinguishable from an audio-only MP4. Audio-only files, live streams, delayed track discovery and working fallback renderers are excluded.

Other limitations include malformed headers, missing indexes, split or incomplete files, and unadvertised subtitle or audio formats. A valid start does not imply reliable seeking. Embedded streams with independent end times can legitimately leave an audio-only tail.

SD AVC in AVI may use decode-order timestamps even when the codec outputs pictures in display order. For an observed hardware decoder family, the adapter uses the original time slots when output buffer timestamps are permuted. It resets on flush, unknown timestamps and large gaps. This does not change timestamps of ordinary AVC in MP4 or Matroska, nor the existing MPEG-4 Part 2 VOP handling. The Matroska exception above is limited to a plain AVC track with unambiguous three-byte prefixes. Protected tracks, lacing on that video track and ambiguous packets are excluded.

## Indexes and timing

### AVI

For multipart AVI on a local drive, the player can read OpenDML indexes across RIFF/AVIX segments. The index must describe one video track and no more than 1.4 million packets. Multiple audio tracks are supported. If an index is invalid or references an external source, the standard extractor may stop at the end of the first segment.

The AVI reader checks the container signature before trying elementary stream formats. It handles MPEG Layer II headers, word-aligned stream names and AC-3, MP2 or MP3 audio frames split across chunks. For MPEG-4 Part 2, the player can correct timestamps when a hardware decoder emits B pictures in display order with decode-order timestamps. Packed streams containing multiple pictures per chunk retain their original timing.

### Matroska

If Media3 knows the duration of a local file but cannot seek, the player checks the segment and its first two clusters. A finite, structurally valid segment with increasing timestamps allows a sparse in-memory map. A seek scans at most 12 MiB for cluster headers. Files with irregular cluster spacing may take longer to seek.

When the last cue falls at least 25 seconds short of the declared length, a background check can verify the video and audio endpoints. It reads at most 2 MiB at the start and 6 MiB at the end of the file. The later endpoint takes precedence. Uncertain results and movies with external audio keep the original duration.

### Decoder selection

On devices where the preferred AVC decoder is `c2.amlogic.avc.decoder`, the player can prioritize a compatible software decoder for unprotected SD video up to 21 fps. The original candidates remain available if initialization fails. HD video, protected content and streams with an unknown frame rate keep their default order.

## Testing playback

Run the unit tests for LegacySignature, LegacyCursor, LegacyVideoTiming, High10Avc, DvdTimeline, ClassicMov, VfwAvc, ThreeByteAvc, AviAvcFrames, SparkKey and FlvAvc together with the existing media tests. Rebuild the native libraries when changing the C sources and verify the checked-in SHA-256 values.

For device checks, use an [isolated playback build](../tools/playback/README.md) or the [batch test harness](../tools/media-probe/README.md) with a read-only source and no history updates. Feed the regular playback chain into an image reader that closes each frame and a PCM sink that consumes bytes without audio output. Record first frame, count, timing, position, audio bytes, container and decoder errors. Seek to half the declared duration and near the end. Treat missing positions or missing expected streams separately from a successful start. For discontinuous VOBs, follow the clock, frame count and audio across a known boundary. Repeat on ordinary AVC, MPEG-4 Part 2, VP6F and other existing paths. Decoder counters alone cannot verify perceptual audio/video synchronization.
