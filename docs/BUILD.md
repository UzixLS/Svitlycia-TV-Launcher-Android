# Build Svitlycia TV Launcher

A fresh checkout contains the Gradle wrapper, Android app, tests and native playback libraries for four Android ABIs. The standard build needs a JDK, the Android SDK and internet access for the first dependency download. You can build and run the JVM tests without a connected TV, signing credentials or an NDK.

## Set up the SDK

1. Install JDK 21. Android Studio’s bundled JBR 21 works. Set `JAVA_HOME` to that JDK and `ANDROID_HOME` to the Android SDK directory.
2. Install **Android SDK Platform 36.1** and **Android SDK Build-Tools 36.0.0** in Android Studio’s SDK Manager. For command-line setup, run the following with [sdkmanager](https://developer.android.com/tools/sdkmanager) on your path.

```sh
sdkmanager "platforms;android-36.1" "build-tools;36.0.0"
```

Accept the SDK licenses when prompted. Platform 36.1 is the compile SDK. The app targets API 36 and runs on API 26 or later.

## Build and test

Run the commands from the directory containing `settings.gradle.kts`.

**Linux or macOS**

```sh
./gradlew --version
./gradlew :app:assembleLocal :app:testDebugUnitTest :app:lintLocal
```

**Windows PowerShell**

```powershell
.\gradlew.bat --version
.\gradlew.bat :app:assembleLocal :app:testDebugUnitTest :app:lintLocal
```

The APK is at **`app/build/outputs/apk/local/app-local.apk`**. Unit test reports and Android Lint output are under `app/build/reports/`. For a debugger-enabled build, run `:app:assembleDebug` and use `app/build/outputs/apk/debug/app-debug.apk`.

If a downloaded source ZIP lost the executable bit, run `chmod +x gradlew` on Linux or macOS. If the SDK cannot be found, check the environment variables in the same terminal that runs Gradle. Check that the installed platform directory is named `android-36.1`.

The [Gradle wrapper](../gradle/wrapper/gradle-wrapper.properties) downloads Gradle 9.1.0 and checks the distribution SHA-256. The wrapper JAR should match the [published Gradle checksum](https://gradle.org/release-checksums/) `76805e32c009c0cf0dd5d206bddc9fb22ea42e84db904b764f3047de095493f3`. The [root build](../build.gradle.kts) uses [Android Gradle Plugin 9.0.1](https://developer.android.com/build/releases/agp-9-0-0-release-notes) with built-in Kotlin and the Compose compiler plugin 2.2.10. Java compilation targets 17.

The first build resolves plugins and libraries from the [configured repositories](../settings.gradle.kts). After a successful build, repeat the same Gradle command with `--offline` to reuse the wrapper distribution and dependency cache. A fresh offline machine needs those files and the SDK packages in advance.

### Optional offline repositories

If you maintain local mirrors, the [offline init script](../tools/local-maven.init.gradle) can resolve plugins and dependencies solely from two Maven trees. Put a trusted copy of Google Maven under `.local/maven/google` and Maven Central under `.local/maven/central`. Include plugin markers, metadata and transitive dependencies. The wrapper still needs its Gradle 9.1.0 distribution in the cache. With that distribution and the SDK already installed, run the following from the project root.

```sh
./gradlew --offline --init-script tools/local-maven.init.gradle :app:assembleLocal :app:testDebugUnitTest :app:lintLocal
```

## Install on Android TV

Copy `app/build/outputs/apk/local/app-local.apk` to the TV and open it with a trusted file manager. If Android asks, allow that file manager to install apps for this installation. You can turn the permission off again afterward.

Alternatively, if you already use [Android Debug Bridge](https://developer.android.com/tools/adb), select the authorized TV and replace `SERIAL` with its identifier.

```sh
adb devices
adb -s SERIAL install -r app/build/outputs/apk/local/app-local.apk
```

Open **Svitlycia TV Launcher** from the app drawer. You can use it as an ordinary TV app. On devices that support changing the Home app, you can optionally select Svitlycia in Android settings. Installation leaves your current Home selection unchanged.

## Test on a device

For the mandatory release checks and local D-pad, playback and backup scenarios, see [Android end-to-end tests](E2E.md).

For navigation, USB, network playback and background image checks, see the [Android TV test plan](../tools/qa/README.md). Use a separate test profile and media you control. The diagnostic apps live outside the main app’s source sets.

To test local video without audio output, audio focus or bookmark updates, use `./gradlew :app:assembleDebug '-Pquiettv.silentTest=true'`. Only the debug variant accepts this flag. Rebuild without the flag to check playback sound and resume positions.

## Signing and updates

The `local` variant uses release settings with debugging disabled. Both `local` and `debug` use the Android debug signing configuration. If `.local/debug.keystore` exists, the build uses it as the debug keystore. Keep private keys outside version control.

All variants use the package ID `org.quiettv.launcher`. An update must have a compatible signing identity. Back up your [settings](BACKUP.md) before changing signing keys or uninstalling the app. For distribution, configure your own [release signing](https://developer.android.com/studio/publish/app-signing). The repository contains no release keys. See [Android releases](RELEASES.md) for signing setup, nightly builds and version drafts on GitHub Actions.

## Dependencies and sources

The [app build file](../app/build.gradle.kts) lists the direct dependencies. To see the resolved Android runtime libraries and their transitive versions, run `./gradlew :app:dependencies --configuration localRuntimeClasspath`. On Windows use `.\gradlew.bat` for the wrapper.

| Component | Source and role |
| --- | --- |
| [AndroidX](https://android.googlesource.com/platform/frameworks/support/) and [Kotlin coroutines](https://github.com/Kotlin/kotlinx.coroutines) | Compose UI, lifecycle, system integration and background work |
| [AndroidX Graphics Path 1.0.1](https://android.googlesource.com/platform/frameworks/support/+/androidx-main/graphics/graphics-path/) | The transitive AndroidX library that supplies `libandroidx.graphics.path.so` |
| [AndroidX Media3 1.8.0](https://github.com/androidx/media/tree/1.8.0) | ExoPlayer, media sessions, UI and HLS playback |
| [Jellyfin Media3 FFmpeg decoder](DECODER.md) | Software audio decoder. Gradle fetches the AAR from Maven Central. |
| [Native media module](VP6.md) | The repository includes `libquietvp6.so` for `armeabi-v7a`, `arm64-v8a`, `x86` and `x86_64`. The linked FFmpeg sources and rebuild instructions are described separately. |
| [SMBJ and companion libraries](SMB.md) | Read-only SMB network folders |
| [OkHttp Android 5.4.0](https://repo.maven.apache.org/maven2/com/squareup/okhttp3/okhttp-android/5.4.0/) and [Okio JVM 3.17.0](https://repo.maven.apache.org/maven2/com/squareup/okio/okio-jvm/3.17.0/) | HTTPS requests for artwork and IPTV |
| [Zip4j 2.12.0](https://repo.maven.apache.org/maven2/net/lingala/zip4j/zip4j/2.12.0/) and [Gson 2.15.0](https://repo.maven.apache.org/maven2/com/google/code/gson/gson/2.15.0/) | ZIP backups and JSON processing |

## If you redistribute a build

Svitlycia is licensed under [GPL-3.0-only](../LICENSE). Keep the [third-party notices and license texts](../app/src/main/assets/licenses/) with the distribution. The AndroidX, Kotlin, OkHttp, Okio, Zip4j and Gson components use Apache 2.0. See the [SMB dependency table](SMB.md) for individual licenses.

Make the corresponding source available alongside downloadable binaries. Include the matching app revision, build scripts, dependency sources, notices and instructions to rebuild and relink the native code. There are two independent FFmpeg builds. The [native component build instructions](VP6.md) cover the libraries in this repository. An APK also contains the [Jellyfin audio decoder](DECODER.md) with its own FFmpeg revision. The decoder’s Maven sources JAR omits that FFmpeg tree.

See [GPL section 6](../LICENSE), [LGPL section 6](../app/src/main/assets/licenses/FFmpeg-LGPL-2.1.txt) and the [FFmpeg licensing guidance](https://ffmpeg.org/legal.html).
