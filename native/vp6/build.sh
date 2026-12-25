#!/usr/bin/env bash
# Build the VP6F and legacy media module for one Android ABI. See docs/VP6.md.
set -euo pipefail
abi=${1:?pass an Android ABI}
: "${ANDROID_NDK_ROOT:?set the NDK location}"
: "${FFMPEG_ROOT:?set the pristine FFmpeg source directory}"
case "$abi" in
  armeabi-v7a) triple=armv7a-linux-androideabi26; arch=arm ;;
  arm64-v8a) triple=aarch64-linux-android26; arch=aarch64 ;;
  x86) triple=i686-linux-android26; arch=x86 ;;
  x86_64) triple=x86_64-linux-android26; arch=x86_64 ;;
  *) exit 2 ;;
esac
# High 10 AVC needs the tuned ARM pixel and transform kernels on TV devices.
# Android NDK Clang assembles these without a separate host assembler.
case "$arch" in
  arm|aarch64) asm=(--enable-asm --as="clang --target=$triple") ;;
  *) asm=(--disable-asm) ;;
esac
case "$(uname -s)" in
  Linux) host=linux-x86_64 ;;
  Darwin) host=darwin-x86_64 ;;
  MINGW*|MSYS*) host=windows-x86_64 ;;
  *) exit 2 ;;
esac
src=$(cd "$(dirname "$0")" && pwd)
build=${VP6_OUTPUT:-"$src/build"}
tools="$ANDROID_NDK_ROOT/toolchains/llvm/prebuilt/$host"
if [[ "$host" = windows-x86_64 ]]; then
    export PATH="/usr/bin:/ucrt64/bin:$tools/bin:$PATH"
else
    export PATH="$tools/bin:$PATH"
fi
mkdir -p "$build/$abi" "$build/lib/$abi"
cd "$build/$abi"
if [[ ! -f ffbuild/config.mak ]]; then
    "$FFMPEG_ROOT/configure" --arch="$arch" --target-os=android --enable-cross-compile \
        --cc="clang --target=$triple" --cxx="clang++ --target=$triple" \
        --ar=llvm-ar --nm=llvm-nm --ranlib=llvm-ranlib --strip=llvm-strip \
        --host-cc="${HOST_CC:-cc}" \
        --disable-autodetect --disable-debug --disable-doc --disable-programs \
        --disable-everything --disable-network "${asm[@]}" --enable-avformat \
        --disable-avdevice --disable-avfilter --disable-swscale --enable-swresample \
        --enable-small --enable-pic --enable-static --disable-shared \
        --enable-decoder=vp6f,vp6,wmv1,wmv2,wmv3,vc1,msmpeg4v1,msmpeg4v2,msmpeg4v3,flv,wmav1,wmav2,wmapro,adpcm_ms,mp1,mp2,mp3,mpeg1video,mpeg2video,mpeg4,h264,vorbis \
        --enable-bsf=extract_extradata --enable-demuxer=asf,avi,flv,mpegps,ogg --enable-parser=ac3,mpegaudio,mpeg4video,mpegvideo,vc1,h264,aac \
        --extra-cflags="-ffunction-sections -fdata-sections"
fi
# Clang expands __FILE__ in libavutil assertions. Map the source path, including
# MSYS2's conversion to a Windows drive letter, before compiling any C file.
ffpath="$FFMPEG_ROOT"
if [[ "$host" = windows-x86_64 ]]; then ffpath=$(cygpath -m "$ffpath"); fi
make -j"${JOBS:-3}" CC="clang --target=$triple -ffile-prefix-map=$ffpath=ffmpeg" \
    libavformat/libavformat.a libavcodec/libavcodec.a libswresample/libswresample.a libavutil/libavutil.a
clang --target="$triple" -O2 -Wall -Wextra -Werror -fPIC -fvisibility=hidden \
    -I. -I"$FFMPEG_ROOT" -shared -Wl,--no-undefined -Wl,--gc-sections \
    -Wl,--exclude-libs,ALL -Wl,-z,max-page-size=16384 -Wl,-z,relro,-z,now \
    -Wl,-soname,libquietvp6.so -Wl,--build-id=sha1 \
    "$src/vp6.c" "$src/legacy_video.c" "$src/legacy_demux.c" \
    libavformat/libavformat.a libavcodec/libavcodec.a libswresample/libswresample.a libavutil/libavutil.a -landroid -lm -latomic \
    -o "$build/lib/$abi/libquietvp6.so"
llvm-strip --strip-unneeded "$build/lib/$abi/libquietvp6.so"
