#!/usr/bin/env python3
"""Package the current checkout's committed sources and pinned runtime dependencies.

Run from the root of the *target* checkout. The script and all download pins
can come from a different, trusted checkout. No Gradle code runs here.
"""

import argparse
import base64
import concurrent.futures
import hashlib
import http.client
import os
from pathlib import Path
import re
import subprocess
import tempfile
import time
from urllib.parse import urlsplit
from zipfile import ZIP_DEFLATED, ZipFile, ZipInfo


JELLYFIN = "84ef4b7201a9e1edfc699c31acbc505511a4af1f"
AUDIO_FFMPEG = "d388c347d41e4eb516dec05910551c5461e65615"
MEDIA = "b7bbc6e2bc3e45ff3ed99884c114c50f03bba5c9"
GRAPHICS = "8a05a22af450d589ef911d772a001a49dcb05b71"
FFMPEG_814 = "8155bdaf6640bfcec206d543a152832d1737a225eb64edf7d9e4f912f0f04bac"

# Fail closed on changes to app/build.gradle.kts's dependencies block.
# Recheck releaseRuntimeClasspath before updating this digest and the source
# pins below. The only omitted binary is Guava's empty listenablefuture shim.
GRADLE_DEPENDENCIES = "e3708ed2acbc61f18c9113dc56fdeb74b70f7014c1941724d0e3d37ff235d3a0"
MAVEN_SOURCES = """
androidx.activity:activity-compose:1.10.1 d90a2c22431fcd2bdad4b2f3637c831ec8ea124376f46a9a341e98c969e0f9e0
androidx.activity:activity-ktx:1.10.1 e3201cf6c56fade2fc70e2f70408260992b83ddf0ccf4b69221a98ae26c02d74
androidx.activity:activity:1.10.1 3764981c7fdc58dd1a4e1321eebafb31b052768ee85096592eb29620a67b89d3
androidx.annotation:annotation-experimental:1.4.1 783a221a7c1093ff8932053998a69a24489f7930806a32b55366108146d29c1d
androidx.annotation:annotation-jvm:1.10.0 4f093265c2f99d314a5e161d748100588c49663b098a8a031aa173315c530ef7
androidx.arch.core:core-common:2.2.0 563d430880d847890029234386ef03adb95403c34f3c9dec3a7002e2f4007ae4
androidx.arch.core:core-runtime:2.2.0 4adaab3a8ab711634d566d2e239e199af8b5ac92c1de85540dc34c7040754e96
androidx.autofill:autofill:1.0.0 05d18219a30b897f96b2eed2480329ce48da34cfba6416ecfde1289674a1f35f
androidx.collection:collection-jvm:1.5.0 bcc6197ec5fb349e86ae3ba6c94b164d3a9ac5a03d9f9c235d7c4eb24e5878b3
androidx.collection:collection-ktx:1.5.0 335a9cd93dcb4afab7c4daa34d5d4e24b38443ccef4ae5fffdfd6cf4f718b01e
androidx.compose.animation:animation-android:1.9.0 405fd93c11445e842b03bc862efd23edf7186a1ec08077299adf44328af66520
androidx.compose.animation:animation-core-android:1.9.0 3954eebe794b5070d395b2ad8f7d5ca9ed54158e48480964a4788e876ebdeea6
androidx.compose.foundation:foundation-android:1.9.0 d0e54de471b18a9259527613687ab454f7195e4a0f74f0ef09d6bfb814a53586
androidx.compose.foundation:foundation-layout-android:1.9.0 0eb54d12eea32a1fdeb120417f7ea3f8def0e9707673bc752e2dab508b7023d8
androidx.compose.material3:material3-android:1.3.2 e58d105a4fcf1f65a6b2838ca8a6fe40b5784b5dba9ddcf27aabcdfc92b3e4e2
androidx.compose.material:material-icons-core-android:1.7.8 14db888d2f698178799a4c18a58bb134b3e98063c6748c443b339044e0145432
androidx.compose.material:material-icons-extended-android:1.7.8 77b7e782a519a3e074fc91e09d59334ac1b815edd87d2e89c0c9ca7c95678e93
androidx.compose.material:material-ripple-android:1.9.0 7ec7d1d2136078edeadd3b01ab10af49b79f3d8b9b498a0ecf49416ebda7d252
androidx.compose.runtime:runtime-android:1.9.0 258b1d76ff1de5bb1edea83bf1181fafdd93495fc2737eb25a5e34ff2a744217
androidx.compose.runtime:runtime-annotation-android:1.9.0 7295f7ea24a5d238eca4cfa6e5aa009436870b1607cd554d39e4981de976c374
androidx.compose.runtime:runtime-saveable-android:1.9.0 cf443b19a239099c7431cb4b04106e936e5c04d5867c553a70071350fc98c07f
androidx.compose.ui:ui-android:1.9.0 55558bf2fb922b7f5614877590e0ef8a9c2b890478512274609fa83b1a269271
androidx.compose.ui:ui-geometry-android:1.9.0 8b4ab7f4776d1e1d78fbdde46637bfe51f01e365d13d5253b905bf3f0361b0e0
androidx.compose.ui:ui-graphics-android:1.9.0 b988250c2f60bf85cedc8a45692b8350be3b1d5a1ca455bdc6811c4c6aaadb5e
androidx.compose.ui:ui-text-android:1.9.0 3e798b64144ddaa89b29b40c7d3b02dfed972e4337432ed309c2b8bf89a06bd3
androidx.compose.ui:ui-unit-android:1.9.0 59140e3bd9540ff99f40c92874f54e5cfc92735c3c0a68acc7a01e0d0b07e525
androidx.compose.ui:ui-util-android:1.9.0 8a3779a18972952ce0834057c39bbe75c4d703c3a334fb687bc0fce81ab6b892
androidx.concurrent:concurrent-futures:1.1.0 cc06fb6045a6c066f50e237a3c2126bc88c16d358a57b3612ba633c9f530b0a0
androidx.core:core-ktx:1.15.0 5bedb726f4388be868bb5e35d5f726e1c5745d3ea285fd5138288571182860c1
androidx.core:core-viewtree:1.0.0 7026f2086f667720c43d4ca6bc58ab016d122ae0a404ca94e5fef6a7090e0984
androidx.core:core:1.15.0 f56a83aa404e6bba2065b7bacfb18b38f070c8861068fed656dd04570644a0e3
androidx.customview:customview-poolingcontainer:1.0.0 0715571baa86e8f7683fcc1d59fe2881c5e8603af9ff212c82423ae098d34c62
androidx.customview:customview:1.0.0 87c910a3c3c5d1e4881ebcc7a8f7fced04fdad6ff1f8e5ff7f100adf62df1787
androidx.emoji2:emoji2:1.4.0 5db44eec9cee653ba403f0e88a02ce41ab6301a0b7dd7cb35fc32f9747f2228b
androidx.exifinterface:exifinterface:1.4.1 6451ce7b1d935c8d295bc704ae4cc9c1c1ef890ccf61dca65dccd17980990997
androidx.graphics:graphics-path:1.0.1 9f1b5995b9577a8876525c3411ebb2a49f9ef0e875f6aec3059e807596dc6ca6
androidx.interpolator:interpolator:1.0.0 fa13ada71fe7bd9461f622f418e7c16a18e85da7708fb505c75229a9b8830345
androidx.lifecycle:lifecycle-common-java8:2.9.3 895e71679cd319db8140664d650af6695b0530f5896be9b8ecccd24cc4f6674f
androidx.lifecycle:lifecycle-common-jvm:2.9.3 5764b2618dfb88b98668e5e84bec8e5af0e0c168d714687a0a3b3591f669846c
androidx.lifecycle:lifecycle-livedata-core:2.9.3 c01b92cdc3d62ca3621ab3ffa98346253c4f6ccfa855bb57d53b654241a01a82
androidx.lifecycle:lifecycle-process:2.9.3 3591d371c62f87ff407b3bc303689b33e1fd813aa5a799d02abbec92b8a4f2b0
androidx.lifecycle:lifecycle-runtime-android:2.9.3 df2a5880a320144ece50e794a75fa45a87802d92a033fd3d283503c07a718b67
androidx.lifecycle:lifecycle-runtime-compose-android:2.9.3 60f77ad98798c212db32fc534e3e481f7f517b002ab293a31ba36f749dc7e8d1
androidx.lifecycle:lifecycle-runtime-ktx-android:2.9.3 c5df5b7bfa9c6d61ef14047bd9de207db688188c0d5d7b5f5c4ad6613806b1fc
androidx.lifecycle:lifecycle-viewmodel-android:2.9.3 7fc71221f470885593b974fe086e5b14ee24669a94c010254de1c64fb4c2218d
androidx.lifecycle:lifecycle-viewmodel-compose-android:2.9.3 e35a34887df735b4c00eee74d2d1e6c3b1a69dcf602fadeebf5e37b631c830b3
androidx.lifecycle:lifecycle-viewmodel-ktx:2.9.3 f15c9fbd9ade832f04d2deed9cdc1732697e63b8c34ffae0ada712197abcc6ec
androidx.lifecycle:lifecycle-viewmodel-savedstate-android:2.9.3 743019a7d172beaa5823675df52affcef66ccc4ef8716e4494fd46bf5a315a13
androidx.media3:media3-common:1.8.0 800866952af08b1f1c39b2a56f906a46f3a0e7ca4ae5e92310ea5388beef7a38
androidx.media3:media3-container:1.8.0 5ba407ec41e4157508a42c9affe3abb3148a25d39a94463b301f055f0ace5889
androidx.media3:media3-database:1.8.0 1baca4ff0a32e76d08b92ed5d33e0278aa34a9e9c537edbc2fd39573e8ec46a3
androidx.media3:media3-datasource:1.8.0 5f482f1d2105ea5f191ef103f1cf38234ae222822401675155eec65487edc8d7
androidx.media3:media3-decoder:1.8.0 6834b71546783fa550631175d721ac679c8dbc61bf06cec678a8a682b61b3957
androidx.media3:media3-exoplayer-hls:1.8.0 69cedd88d58eea3973fa5c695fb9fcbe342bb42ddda361603e172b1cb72a62b0
androidx.media3:media3-exoplayer:1.8.0 12d5ee2a00b7824788f38ab990a99034411912603895e5454d084d65c31687af
androidx.media3:media3-extractor:1.8.0 6c3abb55bedb41cc40779845fde6f62cece850496e51f12e226ef973443faedd
androidx.media3:media3-session:1.8.0 681eab1444fa20be00cc24b2c590d00eb070f8b0196b21c9328971b17eb2f5b4
androidx.media3:media3-ui:1.8.0 b6b857c044dea4d85b8b9d8c261d9ee4f89c91bbb0be1c59b2a0efc909981fd4
androidx.media:media:1.7.0 a8d1d2cf78fcbe0c0bf4adedb1b88468e0a02bf4fa28af376f88fc916e2091e6
androidx.profileinstaller:profileinstaller:1.4.0 7b8637080b47188656fd54dab66e9270334242d277d2a8e3c46691c3afa152a0
androidx.recyclerview:recyclerview:1.3.0 f48a2e95d0e2946cb5c61d46e0aafe2be37753b3afc16ae661a611b8e6869dd2
androidx.savedstate:savedstate-android:1.3.1 6749d720e67c3bcfef3380ba4b98ccafb6a9a57d9298d8abaa17242351a53224
androidx.savedstate:savedstate-compose-android:1.3.1 e5e73c5468cb23da524156e64051417342e21c9bcfdefc1ae3a939a54c7ad5f5
androidx.savedstate:savedstate-ktx:1.3.1 b1e8d78600a68fb3c0029793146ac07ea0335819f813554e85c568caa35cb5e4
androidx.startup:startup-runtime:1.2.0 4b0fbeeb2255823f16a70315c64159d41ed6a752d823ff68e0132fd749c36f82
androidx.tracing:tracing:1.2.0 3daf3a210e213f1675e6ea9ae2a9c0b9c837b42805835b65d999eca58fbddc90
androidx.versionedparcelable:versionedparcelable:1.1.1 135016af471acf4cd9583d36ceb779710c6b46812ccaaef7c526d5d60eae6b0b
com.google.code.gson:gson:2.15.0 e689856e33f12904741d481825ee582fa160f751c741836601bc16666dbc7249
com.google.errorprone:error_prone_annotations:2.50.0 f7f5b870d5f18bcdcd9d8dc44d6ae3593cc299d32f888aeb29fefe87661473d7
com.google.guava:failureaccess:1.0.2 dd3bfa5e2ec5bc5397efb2c3cef044c192313ff77089573667ff97a60c6978e0
com.google.guava:guava:33.3.1-android 1933a9fb7ee8535749600d7298fa9511589631010e90907db8459797c31238ca
com.hierynomus:asn-one:0.6.0 4a1c44c43d335d93f22d95c096e088bc4a4a11a45fd0f0df1d2e02a245708487
com.hierynomus:smbj:0.15.0 725551143172e86e3323153870f327bd9aff9282923935f5245f817a3137608b
com.squareup.okhttp3:okhttp-android:5.4.0 d7aca53404544a763b9e0ac356ebf1976f9d313e20734dd738f53ed400dbe378
com.squareup.okio:okio-jvm:3.17.0 5603dfecfe4c71b36d6a591616be345fdd9d41a0a63553a3bd883d5ab6ee09a6
net.engio:mbassador:1.3.2 cac49d28a65502b5b8c9fd433162e4a280f3f00d9fad52cf2aed0993e89d7840
net.lingala.zip4j:zip4j:2.12.0 c952a7ba2c4504662d716a65ad2f2f36977b3df111d87a85f46492ed31a70167
org.bouncycastle:bcprov-jdk18on:1.85.2 b37ac84b1d5435ab7b8d166c16ab9f75e09f68f8ec50479bae433939b241b03f
org.jellyfin.media3:media3-ffmpeg-decoder:1.8.0+1 d67b5d0cc152fd548adc7f17148530c379688a0a5963d9b29cf36bc36b93f32b
org.jetbrains.kotlin:kotlin-stdlib:2.2.21 664f515359444a92267a13266101431a630f99d6b8d04407a92b1a0e558d33ee
org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2 e903e0f46b8c5337816f2492ac3f9f543cb21ebf6b80fd0dbfe8cf38d1f3ebcf
org.jetbrains.kotlinx:kotlinx-coroutines-core-jvm:1.10.2 cd86e9635cc7ac1b7d9854ed589e3041fb11cc67d2273e7d312278ba5628e2c8
org.jetbrains.kotlinx:kotlinx-serialization-core-jvm:1.7.3 d084ce9bf130919d4b899db09896531440d1e330919187c7932d7fe0fa5257b8
org.jetbrains:annotations:23.0.0 ff2309b42f7584520497bb48bc609aca04c9886cf48708f14be83f00423ec144
org.jspecify:jspecify:1.0.0 adf0898191d55937fb3192ba971826f4f294292c4a960740f3c27310e7b70296
org.slf4j:slf4j-api:2.0.18 192e007cf7f2be41d40574e44521fc0b7ce55e01f13dbe0fa8707c8ae3329075
"""

# Include the complete FFmpeg decoder module without unrelated upstream test media.
MEDIA_SOURCES = """
LICENSE cfc7749b96f63bd31c3c42b5c471bf756814053e847c10f3eb003417bc523d30
libraries/decoder_ffmpeg/README.md 483cee4d879afbc17a83e33af04c220f3293ea8d3241f04a52bd2616f19f0f45
libraries/decoder_ffmpeg/build.gradle eeabc679d8a65d225facfc54661fe4244ff854980fdd18eeb081753a0ddecdad
libraries/decoder_ffmpeg/proguard-rules.txt 49fb967a8749fee4dadc2d8b829e919e5ae5034180e4d856df82df95d4659154
libraries/decoder_ffmpeg/src/main/AndroidManifest.xml b7b6e92543a6bddffe23364606b48aa9954ae76b5926e3ea6c1fb81dc86853a3
libraries/decoder_ffmpeg/src/main/java/androidx/media3/decoder/ffmpeg/ExperimentalFfmpegVideoRenderer.java 07bf6355389c2d55198e8f04277ccb15041f31ef71975c5ef1257722f28a0b65
libraries/decoder_ffmpeg/src/main/java/androidx/media3/decoder/ffmpeg/FfmpegAudioDecoder.java 3e29133f941d3f94af40496d05fb18b96754e0066c23a95951baee276524e1e5
libraries/decoder_ffmpeg/src/main/java/androidx/media3/decoder/ffmpeg/FfmpegAudioRenderer.java 340a614e99c0725a38a6c978539fe36fe28a99414da53534a9914e6242a55234
libraries/decoder_ffmpeg/src/main/java/androidx/media3/decoder/ffmpeg/FfmpegDecoderException.java 9e73968d0802b2d7f8add911ec4dc5a6e621777e997eca74332e173c5463ad7a
libraries/decoder_ffmpeg/src/main/java/androidx/media3/decoder/ffmpeg/FfmpegLibrary.java d7d00601c1864f742c3e0d73f7e9b77d9946f2a9dbe5a6e8e255272bc54d2356
libraries/decoder_ffmpeg/src/main/java/androidx/media3/decoder/ffmpeg/package-info.java 1d75d02151fcec7a1c0036ee4a216e885ae91e1f85e8c9ddfbd72b4def6709be
libraries/decoder_ffmpeg/src/main/jni/CMakeLists.txt 8044f1d53d8f115e5fee59255931ca2886698f7cd7b6a8b03f38539b998b5f3d
libraries/decoder_ffmpeg/src/main/jni/build_ffmpeg.sh 337c88b9240b67e290c361a59c39cb2812c5bfeb5c04833b5f63b227d07c9dc2
libraries/decoder_ffmpeg/src/main/jni/ffmpeg_jni.cc d60f46f794883a16cb200f454b004b224d9ec230ff73cb3aa9ee6a8c913fa407
libraries/decoder_ffmpeg/src/test/AndroidManifest.xml fece2eb597d515c0bc1816f22a1d05973980ab8cabfd2c48fe6f7c348c8a0f00
libraries/decoder_ffmpeg/src/test/java/androidx/media3/decoder/ffmpeg/DefaultRenderersFactoryTest.java 8c891cf9c4f6db7ed3b5cb23487ac7aae05e91083be6bfed73fb2947251fb3a2
"""

# Google's Maven sources JAR omits the native graphics path implementation.
# Hash each decoded source, as Gitiles generates fresh archive timestamps.
GRAPHICS_SOURCES = """
build.gradle dc6b0dfaa8393825da05eac9f6cd2ace91e7a85e6bcf6e80adb256caa25a339a
proguard-rules.pro d4d4d6a8c93c1188c22a83a9e160f7d51edc9244a28cc4c55d06f537ee7e537d
src/main/androidx/graphics/androidx-graphics-graphics-path-documentation.md 7697ae330b7ee368f0d1f230a22c9d5a55d7036068a7878a40ee28c2de95ea84
src/main/cpp/CMakeLists.txt 87a8967586e828d2b1cc6c5745d09f30466036bffbcd780b378c75239d90b173
src/main/cpp/Conic.cpp 49b3da93aa43480cf9cd481590be48705cb9340c52e5d09635efbd0ece07be83
src/main/cpp/Conic.h cd315ad7c8d030c72e96893e9a0feec463d72d2066209a203dedcf0925398a6f
src/main/cpp/Path.h 4ee841338063d8c6f71ff4c655ecf52559f6c6df9af79835388dae1ebcd8b982
src/main/cpp/PathIterator.cpp 3705946b43bf894e013f46ccc940f9923f43285340f8fc2128f95c59238ec7f8
src/main/cpp/PathIterator.h a16e99b0273fb7205607eb0cf51fc7be518a55f3446a304f92ecab353e77be6f
src/main/cpp/libandroidx.graphics.path.map bc338abd36eeb27059572903ad167cf4231a36ca92be4eae3574501aa83f0d8c
src/main/cpp/math/TVecHelpers.h 1b0d6b06c5bbd6b438f9d8440ac78cf93fb8a713761badc59a4412b6457c1014
src/main/cpp/math/compiler.h d53e85383580e5dbf81cbcb24426b0fe1bf419b4837540242dbdca3f1df4cf66
src/main/cpp/math/vec2.h 09e1a8eb3f8fdf9c1071500f1a4933f67caeb6d0f765d5c44ba968370de9fcb1
src/main/cpp/pathway.cpp 4be68d6fdb6376e95560f7c49a79aa0cd97218d758cf11ea3230ac9124485800
src/main/cpp/scalar.h b1d2bba80a4c9272d84473b6f09f700972b016f7579842d3a87bdbbdb2af1edc
src/main/java/androidx/graphics/path/ConicConverter.kt 893e703254f470e8d871d8526e3866d72eef2b92d9dd2062d003c77c1cc1a5c1
src/main/java/androidx/graphics/path/PathIterator.kt 3f5844485df19b8c0e19c74ef1d0bdcbb742d3ca9048e76d7f30e8d89682a64a
src/main/java/androidx/graphics/path/PathIteratorImpl.kt d9e22763b3a66d547d595c7ea4d949b28656a8f27297c68022dd76806cf7555c
src/main/java/androidx/graphics/path/PathSegment.kt 8115fe1671249e3580562f44e3c41346f462ce5c69d9afd8ec48b5dfd0234eaa
"""


def sources():
    """Yield release paths, direct HTTPS URLs and SHA-256 digests of the files."""
    yield ("native/ffmpeg-8.1.4.tar.xz", "https://ffmpeg.org/releases/ffmpeg-8.1.4.tar.xz",
           FFMPEG_814)
    yield ("audio/jellyfin.tar.gz",
           f"https://codeload.github.com/jellyfin/jellyfin-androidx-media/tar.gz/{JELLYFIN}",
           "615cd659c90c3c7f81176dba751457cafd7477a918a8809c61213de591fefa7c")
    yield ("audio/ffmpeg.tar.gz", f"https://codeload.github.com/FFmpeg/FFmpeg/tar.gz/{AUDIO_FFMPEG}",
           "f89916923b8b935d1f0aaf8b77d21cb0c507c270d66c00d0f256a62cc7ff22ec")
    for line in MEDIA_SOURCES.strip().splitlines():
        path, digest = line.split()
        url = f"https://raw.githubusercontent.com/androidx/media/{MEDIA}/{path}"
        yield f"audio/media/{path}", url, digest
    for line in GRAPHICS_SOURCES.strip().splitlines():
        path, digest = line.split()
        url = (f"https://android.googlesource.com/platform/frameworks/support/+/{GRAPHICS}"
               f"/graphics/graphics-path/{path}?format=TEXT")
        yield f"graphics/graphics-path/{path}", url, digest
    for line in MAVEN_SOURCES.strip().splitlines():
        coordinate, digest = line.split()
        group, artifact, version = coordinate.split(":")
        repo = ("https://dl.google.com/dl/android/maven2" if group.startswith("androidx.")
                else "https://repo.maven.apache.org/maven2")
        filename = f"{artifact}-{version}-sources.jar"
        url = f"{repo}/{group.replace('.', '/')}/{artifact}/{version}/{filename}"
        yield f"maven/{group}/{filename}", url, digest


def download(url: str, expected: str) -> bytes:
    # HTTPSConnection uses the system trust store, no credentials or redirects.
    endpoint = urlsplit(url)
    limit = 24 * 1024 * 1024
    for attempt in range(5):
        conn = http.client.HTTPSConnection(endpoint.netloc, timeout=60)
        delay = 2 ** (attempt + 1)
        try:
            conn.request("GET", endpoint.path + ("?" + endpoint.query if endpoint.query else ""),
                         headers={"User-Agent": "Svitlycia-Source-Release/1.0"})
            with conn.getresponse() as response:
                if response.status in (408, 429, 500, 502, 503, 504):
                    retry = response.getheader("Retry-After", "")
                    if retry.isdecimal():
                        delay = max(delay, min(120, int(retry)))
                    raise OSError(f"HTTP {response.status}")
                if response.status != 200:
                    raise RuntimeError(f"HTTP {response.status} for {url}")
                data = response.read(limit + 1)
                if len(data) > limit:
                    raise RuntimeError(f"Download too large for {url}")
                if response.length:
                    raise OSError("Truncated response")
            if endpoint.query == "format=TEXT":
                data = base64.b64decode(data, validate=True)
            if hashlib.sha256(data).hexdigest() != expected:
                raise RuntimeError(f"SHA-256 mismatch for {url}")
            return data
        except (OSError, http.client.HTTPException) as exc:
            if attempt == 4:
                raise RuntimeError(f"Could not download {url}: {exc}") from exc
        finally:
            conn.close()
        time.sleep(delay)


def git(*args: str) -> str:
    # A shallow but complete checkout suffices. Forbid lazy fetching missing objects.
    env = dict(os.environ, GIT_ALLOW_PROTOCOL="", GIT_NO_LAZY_FETCH="1", TZ="UTC")
    return subprocess.check_output(
        ["git", "--no-replace-objects", "-c", "core.autocrlf=false", *args],
        cwd=Path.cwd(), env=env, text=True,
    ).strip()


def export_source(target: Path, base: str) -> str:
    if git("rev-parse", "--show-prefix"):
        raise RuntimeError("Run from the root of the target checkout")
    commit = git("rev-parse", "--verify", "HEAD^{commit}")
    git("archive", "--format=zip", f"--prefix={base}/", f"--output={target}", commit)
    with ZipFile(target) as source:
        if source.comment != commit.encode("ascii"):
            raise RuntimeError("Git archive revision mismatch")

        def read(name: str) -> bytes:
            return source.read(f"{base}/{name}")

        gradle = read("app/build.gradle.kts").decode()
        block = gradle.partition("\ndependencies {")[2]
        digest = hashlib.sha256("".join(block.split()).encode()).hexdigest()
        if digest != GRADLE_DEPENDENCIES:
            raise RuntimeError(f"Review runtime dependencies and update source pins ({digest})")

        sums = {}
        for line in read("native/vp6/SHA256SUMS").decode().splitlines():
            checksum, path = line.split()
            sums[path] = checksum
        for abi in ("arm64-v8a", "armeabi-v7a", "x86", "x86_64"):
            path = f"app/src/main/jniLibs/{abi}/libquietvp6.so"
            if hashlib.sha256(read(path)).hexdigest() != sums.get(path):
                raise RuntimeError(f"Invalid native checksum for {abi}")
        if FFMPEG_814 not in read("docs/VP6.md").decode():
            raise RuntimeError("Review native FFmpeg source version")
        decoder = read("docs/DECODER.md").decode()
        if not all(rev in decoder for rev in (MEDIA, JELLYFIN, AUDIO_FFMPEG)):
            raise RuntimeError("Review audio module source revisions")
    return commit


def guide(commit: str, base: str) -> str:
    return f"""# Runtime sources for {base}

This archive accompanies {base}-source.zip at Git revision {commit}.
The source ZIP has the app, Gradle wrapper, JNI bridge, native build scripts,
license texts and third-party notices under app/src/main/assets/licenses/.
See docs/BUILD.md in that ZIP for the build toolchain and packaging steps.

Run 'sha256sum --check SHA256SUMS' in this directory after extraction.
SOURCES.tsv lists the exact download URLs. Gitiles files are decoded from
base64 before hashing. The SDK, NDK, JDK and Gradle caches are separate.

## Native libraries

* libquietvp6.so: set SOURCE_DIR to the absolute path of this archive's
  native directory and follow docs/VP6.md in the app source ZIP.
* libandroidx.graphics.path.so: graphics/graphics-path includes the module
  build files, CMake files, C++ and Kotlin from AndroidX Graphics Path 1.0.1
  at {GRAPHICS}.
* libffmpegJNI.so: audio contains Jellyfin's build and packaging scripts
  ({JELLYFIN}), AndroidX Media3's decoder_ffmpeg
  module ({MEDIA}) and the audio-specific
  FFmpeg source tree ({AUDIO_FFMPEG}).

The audio decoder uses a different FFmpeg revision from libquietvp6.so.
To unpack it, start in this directory on Linux:

    mkdir -p build
    tar -xzf audio/jellyfin.tar.gz --strip-components=1 -C build
    mkdir -p build/ffmpeg
    tar -xzf audio/ffmpeg.tar.gz --strip-components=1 -C build/ffmpeg

Jellyfin's Gradle settings reference other modules of the public Media3
repository. Fetch that exact build tree, then use the bundled decoder:

    git -C build clone --no-checkout https://github.com/androidx/media.git media
    git -C build/media checkout --detach {MEDIA}
    cp -R audio/media/libraries/decoder_ffmpeg build/media/libraries/
    chmod +x build/media/libraries/decoder_ffmpeg/src/main/jni/build_ffmpeg.sh

Follow docs/DECODER.md for toolchain setup. Run the build.sh and Gradle
commands there from the build directory, skipping the clone and submodule
commands. The guide explains how to replace the decoder AAR and relink.

## Runtime libraries

The maven directory contains upstream sources JARs organized by group,
including transitive runtime libraries. Metadata-only dependencies and
Guava's empty listenablefuture compatibility artifact have no runtime code.
"""


def export_dependencies(target: Path, commit: str, base: str) -> None:
    pins = list(sources())
    print(f"Checking {len(pins)} pinned source files for {commit}", flush=True)
    with ZipFile(target, "x") as archive:
        archive.comment = commit.encode("ascii")
        sums = []

        def write(path: str, data: bytes) -> None:
            # Stable order, permissions and timestamps, including on Windows.
            info = ZipInfo(f"{base}-dependencies/{path}")
            info.create_system = 3
            info.external_attr = (0o100755 if path.endswith(".sh") else 0o100644) << 16
            if not path.endswith((".tar.gz", ".tar.xz", ".jar")):
                info.compress_type = ZIP_DEFLATED
            archive.writestr(info, data)
            sums.append(f"{hashlib.sha256(data).hexdigest()}  {path}\n")

        with concurrent.futures.ThreadPoolExecutor(max_workers=4) as pool:
            jobs = [pool.submit(download, url, sha) for _, url, sha in pins]
            for (path, _, _), job in zip(pins, jobs, strict=True):
                write(path, job.result())
        origins = "path\turl\n" + "".join(f"{p}\t{u}\n" for p, u, _ in pins)
        write("SOURCES.tsv", origins.encode())
        write("README.md", guide(commit, base).encode())
        write("SHA256SUMS", "".join(sums).encode())


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("output", type=Path)
    parser.add_argument("base", metavar="base-name")
    args = parser.parse_args()
    base = args.base
    if not re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9._+-]{0,100}", base):
        parser.error("Expected a release name without directories")
    output = args.output.resolve()
    output.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=output) as temp:
        source = Path(temp) / f"{base}-source.zip"
        dependencies = Path(temp) / f"{base}-dependencies.zip"
        commit = export_source(source, base)
        export_dependencies(dependencies, commit, base)
        for path in (source, dependencies):
            print(f"{path.name}: {path.stat().st_size} bytes")
            path.replace(output / path.name)


if __name__ == "__main__":
    main()
