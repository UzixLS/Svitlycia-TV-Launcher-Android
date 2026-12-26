# Offline FFmpeg audio decoder

Svitlycia uses [Jellyfin's Media3 decoder 1.8.0+1](https://central.sonatype.com/artifact/org.jellyfin.media3/media3-ffmpeg-decoder/1.8.0%2B1) for software audio decoding. The artifact coordinates are `org.jellyfin.media3:media3-ffmpeg-decoder:1.8.0+1`. Its two declared AndroidX dependencies, `media3-exoplayer` and `media3-decoder`, are both 1.8.0.

The AAR contains `libffmpegJNI.so` for `armeabi-v7a`, `arm64-v8a`, `x86` and `x86_64`. Its manifest declares minSdk 21 and adds no permissions. Playback uses the libraries packaged in the app. It does not need a download, an external FFmpeg executable or a network service.

The [Jellyfin build script](https://github.com/jellyfin/jellyfin-androidx-media/blob/84ef4b7201a9e1edfc699c31acbc505511a4af1f/build.sh) enables AC-3, E-AC-3, DTS (DCA), TrueHD, MLP, AAC, MPEG audio, FLAC, ALAC, A-law and mu-law decoders. Availability in a player also depends on the container extractor, track selection, [Media3 MIME mapping](https://github.com/androidx/media/blob/b7bbc6e2bc3e45ff3ed99884c114c50f03bba5c9/libraries/decoder_ffmpeg/src/main/java/androidx/media3/decoder/ffmpeg/FfmpegLibrary.java) and the device's PCM output. For example, Media3 maps DTS and DTS-HD to DCA and has no separate MLP entry. This list makes no guarantee about surround passthrough, object metadata or video support.

## Provenance and checks

| Component | Exact revision | License |
| --- | --- | --- |
| [Jellyfin packaging v1.8.0+1](https://github.com/jellyfin/jellyfin-androidx-media/releases/tag/v1.8.0%2B1) | [84ef4b7201a9e1edfc699c31acbc505511a4af1f](https://github.com/jellyfin/jellyfin-androidx-media/tree/84ef4b7201a9e1edfc699c31acbc505511a4af1f) | GNU GPL v3 per Maven POM |
| [AndroidX Media3 FFmpeg module](https://github.com/androidx/media/tree/b7bbc6e2bc3e45ff3ed99884c114c50f03bba5c9/libraries/decoder_ffmpeg) | `b7bbc6e2bc3e45ff3ed99884c114c50f03bba5c9` | Apache License 2.0 |
| [FFmpeg 6.0 branch](https://github.com/FFmpeg/FFmpeg/tree/d388c347d41e4eb516dec05910551c5461e65615) | `d388c347d41e4eb516dec05910551c5461e65615` | LGPL 2.1 or later by default, see [component terms](https://github.com/FFmpeg/FFmpeg/blob/d388c347d41e4eb516dec05910551c5461e65615/LICENSE.md) |

Use these SHA-256 values for the [Maven Central release files](https://repo.maven.apache.org/maven2/org/jellyfin/media3/media3-ffmpeg-decoder/1.8.0+1/).

| File | SHA-256 |
| --- | --- |
| `media3-ffmpeg-decoder-1.8.0+1.aar` | `75404bcf0143c31c88c8904d2384652940af97a0178efd399d7682494615fbff` |
| `media3-ffmpeg-decoder-1.8.0+1.pom` | `5c3c78433aa9a57ac0dc0375b359795308cb1c6229a5ae3569c06016a9c59fb1` |
| `media3-ffmpeg-decoder-1.8.0+1-sources.jar` | `d67b5d0cc152fd548adc7f17148530c379688a0a5963d9b29cf36bc36b93f32b` |

GitHub marks Jellyfin's release commit verified. The submodule references at that commit identify the two source revisions above. The published sources JAR contains six Java sources and three native or build files matching the AndroidX revision byte for byte. It omits the FFmpeg tree. The release AAR and POM matched Maven Central's published hashes. These checks do not establish a byte-for-byte rebuild or independently authenticate the Maven signing key.

## Source and redistribution

Svitlycia uses the decoder AAR unchanged. Keep upstream notices and the licenses for Jellyfin, AndroidX and FFmpeg. For downloadable releases, provide the matching Svitlycia source and decoder source alongside the APK, with equivalent access at no extra charge. See [GNU GPL v3 sections 1 and 6](https://www.gnu.org/licenses/gpl-3.0.html#section6) and [FFmpeg licensing](https://ffmpeg.org/legal.html). Check the applicable codec patent rules for the distribution region separately.

The companion archive `Svitlycia-0.1.19-decoder-source.zip` contains the following files.

- Jellyfin's release build scripts, workflow and GPL text at the root.
- The AndroidX decoder, its build configuration and Apache license under `media/`.
- FFmpeg source, headers, assembly, configuration scripts and original license notices under `ffmpeg/`.
- A small Svitlycia Gradle project under `standalone/` for rebuilding the decoder against the two published Media3 dependencies.
- A per-file `SHA256SUMS` manifest.

The archive excludes unrelated AndroidX modules, sample media, FFmpeg test reference data and the binary Gradle wrapper JAR. The AndroidX dependencies are available from Google's Maven repository. No third-party build script is executed as part of extracting the source.

## Rebuilding from the companion archive

Use a fresh extraction in a Linux x86-64 directory with no spaces. The [upstream release workflow](https://github.com/jellyfin/jellyfin-androidx-media/blob/84ef4b7201a9e1edfc699c31acbc505511a4af1f/.github/workflows/extension-publish.yaml) uses Ubuntu 24.04, JDK 17, Android NDK 26.1.10909125 and CMake 3.31.1. Install Android SDK platform 35, Gradle 9.0.0, GNU Make and the usual Linux build tools. Set `ANDROID_HOME` to that SDK. Gradle needs access to its dependencies during setup or an already populated cache.

Run the following from the archive root.

```sh
sha256sum --check --quiet SHA256SUMS
chmod +x build.sh media/libraries/decoder_ffmpeg/src/main/jni/build_ffmpeg.sh ffmpeg/configure
./build.sh
gradle -p standalone assembleRelease
```

The first build step configures FFmpeg and produces static libraries for the four ABIs. The Gradle project compiles the original Java and JNI sources against Media3 1.8.0 and produces an AAR under `standalone/build/outputs/aar/`. The standalone build is provided for rebuilding and modification. Its output has not been compared against the signed Maven artifact.

To test a modified copy, point the app's Gradle dependency at the rebuilt AAR with `implementation(files("libs/decoder.aar"))`, keeping the AndroidX Media3 dependencies at 1.8.0. Rebuild and sign the APK with your own development key. Use a separate test installation to avoid replacing an existing signed installation.
