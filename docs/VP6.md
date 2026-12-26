# Native playback and FFmpeg sources

The [Android build](BUILD.md) packages four prebuilt copies of `libquietvp6.so` from [app/src/main/jniLibs](../app/src/main/jniLibs/). The module supports VP6 Flash Video and selected [older containers and codecs](LEGACY.md). The [Media3 audio extension](DECODER.md) is a separate library with its own FFmpeg revision.

## Source for the bundled libraries

The JNI bridge and [build script](../native/vp6/build.sh) are in [native/vp6](../native/vp6/). They use the unmodified **[FFmpeg 8.1.4 source archive](https://ffmpeg.org/releases/ffmpeg-8.1.4.tar.xz)**.

| File | SHA-256 |
| --- | --- |
| `ffmpeg-8.1.4.tar.xz` | `8155bdaf6640bfcec206d543a152832d1737a225eb64edf7d9e4f912f0f04bac` |

You can also download the [detached signature](https://ffmpeg.org/releases/ffmpeg-8.1.4.tar.xz.asc) and [release key](https://ffmpeg.org/ffmpeg-devel.asc) directly. Check the key fingerprint against [FFmpeg’s release verification instructions](https://ffmpeg.org/download.html) before verifying the signature.

## Rebuild or relink the native module

Use a fresh checkout for this procedure. The final copy step replaces the four libraries in that checkout.

1. Install Android NDK r27d (`27.3.13750724`) using the SDK Manager. Use Bash, GNU Make, tar with xz support, a host C compiler and GNU core utilities. On Windows, use an MSYS2 UCRT64 shell. Choose absolute paths without spaces.
2. Place the original `ffmpeg-8.1.4.tar.xz` in a separate directory. Set `SOURCE_DIR` to the absolute path of that directory. Set `ANDROID_NDK_ROOT` to the NDK installation. For a side-by-side SDK install, use `export ANDROID_NDK_ROOT="$ANDROID_HOME/ndk/27.3.13750724"`.
3. Run this from the Svitlycia repository root. The first checksum verifies the **existing** libraries against the repository manifest. The second verifies the upstream source archive.

```bash
set -eu
sha256sum --check native/vp6/SHA256SUMS
(
  cd "$SOURCE_DIR"
  echo '8155bdaf6640bfcec206d543a152832d1737a225eb64edf7d9e4f912f0f04bac  ffmpeg-8.1.4.tar.xz' | sha256sum --check -
)
work=$(mktemp -d)
tar -xf "$SOURCE_DIR/ffmpeg-8.1.4.tar.xz" -C "$work"
export FFMPEG_ROOT="$work/ffmpeg-8.1.4"
export VP6_OUTPUT="$work/build"
for abi in armeabi-v7a arm64-v8a x86 x86_64
do
  bash native/vp6/build.sh "$abi"
done
for abi in armeabi-v7a arm64-v8a x86 x86_64
do
  cp "$VP6_OUTPUT/lib/$abi/libquietvp6.so" "app/src/main/jniLibs/$abi/"
done
```

To test a change to FFmpeg, edit the extracted source after verifying it and before running the build loop. Use an empty `VP6_OUTPUT` directory when changing the toolchain or configure flags. The script reuses an existing `ffbuild/config.mak`. You can set `JOBS` to limit parallel Make jobs and `HOST_CC` to choose a host compiler.

Follow [Build and test](BUILD.md#build-and-test) to package the replacement libraries. Binary hashes can vary across toolchains. If you publish modified libraries, update [SHA256SUMS](../native/vp6/SHA256SUMS) and provide the matching modified source and build instructions.

## What the library does

The script statically links selected parts of `libavcodec`, `libavformat`, `libswresample` and `libavutil` into one Android shared object per ABI. It targets Android API 26 with 16 KiB ELF segment alignment. FFmpeg receives bytes through read-only callbacks. The build disables network access and file protocols and leaves optional GPL and nonfree components disabled.

- [vp6.c](../native/vp6/vp6.c) decodes VP6F packets and draws frames on the Android surface.
- [legacy_demux.c](../native/vp6/legacy_demux.c) handles selected ASF, AVI, FLV, MPEG program stream and Ogg inputs.
- [legacy_video.c](../native/vp6/legacy_video.c) handles the additional software video codecs.

For VP6F in FLV, the [container reader](../app/src/main/java/org/quiettv/launcher/player/FlvVp6.kt) checks the first video tag for codec ID 4. It handles the VP6 crop byte and MP3 or AAC audio. Media3 keeps the playback clock, tracks and controls. The launcher prefers a suitable Android decoder. If none is available, or if all candidates fail to initialize before the first frame, the player can use the native decoder for unencrypted VP6F. The retry after initialization failure is limited to once per open.

The module accepts VP6F frames up to 2048 pixels per side and video packets up to 4 MiB. The [seek map](../app/src/main/java/org/quiettv/launcher/player/FlvVp6Seek.kt) needs a known file length and usable timing information. Long gaps between keyframes can slow down seeking. The reader does not run Flash programs or support VP6 with alpha.

## Licensing

The JNI code uses [GPL-3.0-only](../LICENSE). The linked FFmpeg components use [LGPL-2.1-or-later](../app/src/main/assets/licenses/FFmpeg-LGPL-2.1.txt). Keep the [FFmpeg notice](../app/src/main/assets/licenses/VP6.txt), upstream source, license texts and relinking instructions available with the libraries. See [FFmpeg’s licensing guidance](https://ffmpeg.org/legal.html).

If you publish a copy of the prebuilt libraries, including in a source repository, offer the matching sources from the same download location. Include the upstream tarball, the [native source directory](../native/vp6/), this guide, license texts and any local modifications. Identify the exact revision. For an APK, also provide the [other components used by the app](BUILD.md#if-you-redistribute-a-build).
