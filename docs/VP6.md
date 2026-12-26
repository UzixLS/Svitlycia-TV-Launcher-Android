# Native legacy playback

The same FFmpeg build serves the narrow legacy [container and codec combinations](LEGACY.md) and VP6 Flash. All candidates use the same Media3 playback session, player surface, audio clock and controls.

## VP6 Flash playback

Svitlycia ships an additional video decoder for On2 VP6 in a Flash Video file. This is the FLV video tag with codec ID 4. It does not execute Flash content. MPEG-4 AVC in FLV and unrelated containers keep their original Media3 path. Neither Flash Player nor a second media player is required.

The [FLV adapter](../app/src/main/java/org/quiettv/launcher/player/FlvVp6.kt) peeks at the first video tag and handles VP6F packets and the associated MP3 or AAC audio. It passes the crop byte as initialization data. The [seek map](../app/src/main/java/org/quiettv/launcher/player/FlvVp6Seek.kt) validates candidate keyframes near the target and falls back to earlier known positions. Byte probing uses the same read-only storage interface as the player, including the saved SMB profile. Seeking requires a known stream length and a duration from metadata or valid trailing tags. Very long gaps between keyframes can slow down a seek.

Media3 still controls the player, clock, playlist, subtitle and audio tracks, video surface and seeking. Media3 prefers an available Android VP6F decoder. The bundled renderer accepts only unencrypted VP6F when the platform offers no usable decoder or initialization fails before the first frame. [FFmpeg](https://ffmpeg.org/) decodes one packet at a time through the [JNI bridge](../native/vp6/vp6.c), which draws the visible frame to the player surface. Per-packet memory is bounded. Supported frame dimensions are 1 to 2048 pixels per side. The video tag payload is limited to 4 MiB. Software performance depends on resolution and CPU. VP6 with alpha and screen capture streams are outside this adapter. A separate extractor handles Sorenson Spark. Thumbnail generation is separate and still depends on Android codecs.

## Decoder portability

Check support per track, never by the device name. A supported platform decoder can use hardware or software. When Media3 exposes no suitable VP6F decoder, the bundled renderer works without the vendor codec. Confirm this by returning an empty list for the VP6F MIME type in a test-only MediaCodecSelector, while leaving audio selection unchanged. Test decoded frames and PCM from the normal source after startup and both directions of seek. Svitlycia enables Media3 decoder fallback for eligible Android audio and video tracks. A failed initialization tries the next suitable system candidate. For unencrypted VP6F video, if all candidates fail to initialize before a frame has been rendered, Svitlycia additionally prepares the same source and position on the same player with the native renderer. This happens at most once per open. The next open restores the original selector. There is no forced codec change on a network failure, damaged sample, DRM error or arbitrary failure in the middle of playback.

Verify both cases in an isolated instrumentation build. Advertise one, then two test VP6F candidates using a MediaCodecSelector. Make the test adapter factory reject those specific candidates before initialization. Check their order, one initialization error after exhausting candidates, one renderer switch, decoded frames, muted PCM, pause, resume and seek. Check that the player and source remain identical. Unit tests cover the retry gate, reset and exclusions.

The bundled FFmpeg audio extension is available for supported compressed tracks. Hardware passthrough, DRM, exact container support and the system video codec list remain device-dependent. A VP6F decoder cannot be reused as a general decoder for MPEG-4 Part 2, MPEG-2, AVC or HEVC. Additional software codecs need separate delayed-frame handling, tests for reordering, supported pixel formats, color, seeking and end-of-stream, plus memory and CPU measurements on low-power devices. Preserve a working hardware path for ordinary files.

## Rebuilding the shared objects

The four libraries in `app/src/main/jniLibs` allow an ordinary Gradle build without a native toolchain. To modify, relink or audit them use these upstream components.

- [FFmpeg 8.1.4 source](https://ffmpeg.org/releases/ffmpeg-8.1.4.tar.xz) from the [release site](https://ffmpeg.org/download.html), SHA-256 `8155bdaf6640bfcec206d543a152832d1737a225eb64edf7d9e4f912f0f04bac`.
- [Android NDK r27d](https://github.com/android/ndk/wiki/Unsupported-Downloads#r27d) (27.3.13750724), using its LLVM toolchain for Android API 26. The Windows archive used for this build matched the size and published SHA-1 in Google's repository manifest. Android SDK and Gradle are only needed for assembling the APK.
- Bash, GNU Make, tar, xz, a host C compiler and standard Unix utilities. The original build used MSYS2 with UCRT64 GCC on Windows. Use short paths without spaces. Use clean output directories if you change flags, NDK or FFmpeg versions.

From the project directory, set ANDROID_NDK_ROOT to the unzipped NDK. Set SOURCE_DIR to the directory containing the FFmpeg source archive, signature and key in the companion package. The release signature is verifiable with the [FFmpeg signing key](https://ffmpeg.org/ffmpeg-devel.asc). Confirm fingerprint `FCF986EA15E6E293A5644F10B4322F04D67658D8` against the published release instructions.

```sh
sha256sum "$SOURCE_DIR/ffmpeg-8.1.4.tar.xz"
tar -xf "$SOURCE_DIR/ffmpeg-8.1.4.tar.xz" -C "$SOURCE_DIR"
export FFMPEG_ROOT="$SOURCE_DIR/ffmpeg-8.1.4"
export VP6_OUTPUT="$PWD/native/vp6/build"
for abi in armeabi-v7a arm64-v8a x86 x86_64
do
  bash native/vp6/build.sh "$abi" || exit 1
  mkdir -p "app/src/main/jniLibs/$abi"
  cp "$VP6_OUTPUT/lib/$abi/libquietvp6.so" "app/src/main/jniLibs/$abi/"
done
./gradlew :app:assembleLocal :app:testDebugUnitTest :app:lintLocal
```

Check `ffbuild/config.mak` for the enabled decoders and `native/vp6/build.sh` for all compiler, linker and configure flags. The stripped libraries have a minimum ELF segment alignment of 16 KiB. No binary-identical rebuild across platforms is assumed. Use your own app signing identity on a separate test profile when exercising a modified build.

## Source and notices

The decoder uses unmodified [FFmpeg sources](https://ffmpeg.org/legal.html), LGPL 2.1 or later. The module links selected decoders, five callback-only demuxers and audio format conversion from static libavcodec, libavformat, libswresample and libavutil. Protocol handlers, native network support, programs and optional GPL and nonfree components are disabled. The Android NDK Clang assembler enables optimized FFmpeg routines on ARM. Both x86 targets build without assembly. The JNI library is built from the bridge source and these archives, with the FFmpeg symbols kept private. The Svitlycia combined distribution is GPLv3. See [notices](../app/src/main/assets/licenses/VP6.txt), [FFmpeg license](../app/src/main/assets/licenses/FFmpeg-LGPL-2.1.txt) and the project LICENSE. The independent [Jellyfin audio decoder](DECODER.md) is unchanged.

Distribute the matching Svitlycia source and `Svitlycia-0.1.22-vp6-source.zip` with the APK, alongside the audio, SMB and image source packages. The VP6 package contains the pristine upstream tarball with its detached signature and public key, the bridge, build script, licenses and file digests. The complete sources let recipients rebuild with a different library version and relink the JNI module.
