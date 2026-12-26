# FFmpeg audio decoder

The [Android build](BUILD.md) resolves `org.jellyfin.media3:media3-ffmpeg-decoder:1.8.0+1` from [Maven Central](https://central.sonatype.com/artifact/org.jellyfin.media3/media3-ffmpeg-decoder/1.8.0%2B1). Its AAR supplies `libffmpegJNI.so` for `armeabi-v7a`, `arm64-v8a`, `x86` and `x86_64`. Once installed, the player can decode audio locally without a separate app or FFmpeg executable.

[Jellyfin’s build script](https://github.com/jellyfin/jellyfin-androidx-media/blob/84ef4b7201a9e1edfc699c31acbc505511a4af1f/build.sh) enables AC-3, E-AC-3, DTS, TrueHD, MLP, AAC, MP3, FLAC, ALAC, A-law and μ-law. The container reader, [Media3 format mapping](https://github.com/androidx/media/blob/b7bbc6e2bc3e45ff3ed99884c114c50f03bba5c9/libraries/decoder_ffmpeg/src/main/java/androidx/media3/decoder/ffmpeg/FfmpegLibrary.java) and the device’s audio output also affect playback. For example, Media3 maps both DTS and DTS-HD to DCA and has no separate MLP mapping. Successful decoding does not guarantee surround passthrough or object metadata.

## Source revisions

The [Jellyfin release](https://github.com/jellyfin/jellyfin-androidx-media/releases/tag/v1.8.0%2B1) pins AndroidX Media3 and FFmpeg as Git submodules. This decoder uses the FFmpeg 6.0 branch. Svitlycia’s [native playback module](VP6.md) uses a separate FFmpeg source tree.

| Component | Revision | License |
| --- | --- | --- |
| [Jellyfin packaging](https://github.com/jellyfin/jellyfin-androidx-media/tree/84ef4b7201a9e1edfc699c31acbc505511a4af1f) | `84ef4b7201a9e1edfc699c31acbc505511a4af1f` | GPL v3 per Maven POM |
| [AndroidX Media3 extension](https://github.com/androidx/media/tree/b7bbc6e2bc3e45ff3ed99884c114c50f03bba5c9/libraries/decoder_ffmpeg) | `b7bbc6e2bc3e45ff3ed99884c114c50f03bba5c9` | Apache 2.0 |
| [FFmpeg](https://github.com/FFmpeg/FFmpeg/tree/d388c347d41e4eb516dec05910551c5461e65615) | `d388c347d41e4eb516dec05910551c5461e65615` | LGPL 2.1 or later for the enabled components |

The [Maven artifacts](https://repo.maven.apache.org/maven2/org/jellyfin/media3/media3-ffmpeg-decoder/1.8.0+1/) have the following SHA-256 digests.

| File | SHA-256 |
| --- | --- |
| `media3-ffmpeg-decoder-1.8.0+1.aar` | `75404bcf0143c31c88c8904d2384652940af97a0178efd399d7682494615fbff` |
| `media3-ffmpeg-decoder-1.8.0+1.pom` | `5c3c78433aa9a57ac0dc0375b359795308cb1c6229a5ae3569c06016a9c59fb1` |
| `media3-ffmpeg-decoder-1.8.0+1-sources.jar` | `d67b5d0cc152fd548adc7f17148530c379688a0a5963d9b29cf36bc36b93f32b` |

## Rebuilding the audio extension

This optional procedure builds the upstream AAR. Use a separate Linux x86-64 directory with no spaces. Follow the [upstream toolchain](https://github.com/jellyfin/jellyfin-androidx-media/blob/84ef4b7201a9e1edfc699c31acbc505511a4af1f/.github/workflows/extension-publish.yaml) with JDK 17, Git, Bash, GNU Make and the Android SDK. Set `ANDROID_HOME` to the SDK root and put `sdkmanager` on your path.

```sh
sdkmanager "platforms;android-35" "ndk;26.1.10909125" "cmake;3.31.1"
git clone --branch 'v1.8.0+1' --single-branch https://github.com/jellyfin/jellyfin-androidx-media.git
cd jellyfin-androidx-media
git submodule update --init media ffmpeg
git rev-parse HEAD
git submodule status
```

Compare the three revisions with the table above. Build the static FFmpeg libraries first so the AndroidX module can find them when Gradle configures CMake.

```sh
./build.sh
./gradlew -Pjellyfin.version=1.8.0+1 :androidx-media-lib-decoder-ffmpeg:assembleRelease
```

The AAR is under `media/libraries/decoder_ffmpeg/build/outputs/aar/`. Check that it contains the four `jni/<abi>/libffmpegJNI.so` entries. The hashes above apply to the published files. A local rebuild can produce different bytes.

To try a modified version, copy the AAR to `app/libs/decoder.aar` in your Svitlycia checkout. Replace the Jellyfin dependency in [app/build.gradle.kts](../app/build.gradle.kts) with the following lines, keeping the existing ExoPlayer dependency at Media3 1.8.0.

```kotlin
implementation(files("libs/decoder.aar"))
implementation("androidx.media3:media3-decoder:$media3")
```

Rebuild the app with its [normal toolchain](BUILD.md). If you distribute an APK, include the matching Jellyfin build scripts, Media3 sources, FFmpeg sources and [notices](../app/src/main/assets/licenses/FFmpeg-Audio.txt) with the corresponding source. The Maven sources JAR omits the FFmpeg tree.
