#!/usr/bin/env bash
# Builds the native executables Unchain runs on the device, from source:
#
#   * FFmpeg + FFprobe (LGPL-2.1-or-later configuration: no --enable-gpl, no --enable-nonfree,
#     and --disable-network so FFmpeg can only ever touch local files). The playlist demuxers
#     are removed too: a downloaded "video" must not be able to make FFmpeg open other files.
#   * LAME and Opus, linked into libavcodec
#   * QuickJS, the JavaScript runtime yt-dlp-ejs needs for YouTube
#
# Output: native/out/jniLibs/<abi>/lib*.so  (executables are renamed to lib*.so so that
# Android extracts them into the only directory an app may exec() from).
#
# FFmpeg stores its configure command line inside the binaries, so no directory of the build
# machine may appear in it: tools are found through PATH, everything is configured for a
# made-up prefix and staged with DESTDIR. The script fails if a local path slips through.
#
# Usage: native/build.sh [abi ...]      default: arm64-v8a armeabi-v7a x86_64
set -euo pipefail

ROOT="$(cd "$(dirname "$0")" && pwd)"
WORK="${UNCHAIN_NATIVE_WORK:-$ROOT/work}"
OUT="$ROOT/out/jniLibs"
SOURCES="$WORK/downloads"

NDK_VERSION="28.2.13676358"
SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:?set ANDROID_HOME}}"
NDK="${ANDROID_NDK_HOME:-$SDK/ndk/$NDK_VERSION}"
TOOLCHAIN="$NDK/toolchains/llvm/prebuilt/linux-x86_64"
API=26
PREFIX=/unchain
JOBS="$(nproc)"
# Android 15+ devices may use 16 KB memory pages.
PAGE_FLAGS="-Wl,-z,max-page-size=16384"

FFMPEG_VERSION=9.1
FFMPEG_SHA256=1a4d394ae63d190a526cd052eb4415c156b5c5e2df37efab41a7de0b8fde2433
LAME_VERSION=3.100
LAME_SHA256=ddfe36cab873794038ae2c1210557ad34857a4b6bdc515785d1da9e175b1da1e
OPUS_VERSION=1.6.1
OPUS_SHA256=6ffcb593207be92584df15b32466ed64bbec99109f007c82205f0194572411a1
QUICKJS_VERSION=2026-06-04
QUICKJS_SHA256=b376e839b322978313d929fd20663b11ba58b75df5a46c126dd19ea2fa70ad2a

export SOURCE_DATE_EPOCH="${SOURCE_DATE_EPOCH:-0}"

[ -d "$TOOLCHAIN" ] || { echo "NDK not found at $NDK (sdkmanager 'ndk;$NDK_VERSION')" >&2; exit 1; }
export PATH="$TOOLCHAIN/bin:$PATH"

fetch() { # url file sha256
    mkdir -p "$SOURCES"
    if [ ! -f "$SOURCES/$2" ]; then
        curl --fail --location --silent --show-error -o "$SOURCES/$2.part" "$1"
        mv "$SOURCES/$2.part" "$SOURCES/$2"
    fi
    echo "$3  $SOURCES/$2" | sha256sum --check --quiet
}

fetch "https://ffmpeg.org/releases/ffmpeg-$FFMPEG_VERSION.tar.xz" "ffmpeg.tar.xz" "$FFMPEG_SHA256"
fetch "https://downloads.sourceforge.net/project/lame/lame/$LAME_VERSION/lame-$LAME_VERSION.tar.gz" "lame.tar.gz" "$LAME_SHA256"
fetch "https://downloads.xiph.org/releases/opus/opus-$OPUS_VERSION.tar.gz" "opus.tar.gz" "$OPUS_SHA256"
fetch "https://bellard.org/quickjs/quickjs-$QUICKJS_VERSION.tar.xz" "quickjs.tar.xz" "$QUICKJS_SHA256"

unpack() { # archive destination
    rm -rf "$2"
    mkdir -p "$2"
    tar -xf "$SOURCES/$1" -C "$2" --strip-components=1
}

build_abi() {
    local abi="$1" triple arch cpu extra_ffmpeg=()
    case "$abi" in
        arm64-v8a)   triple=aarch64-linux-android;    arch=aarch64; cpu=armv8-a ;;
        armeabi-v7a) triple=armv7a-linux-androideabi; arch=arm;     cpu=armv7-a ; extra_ffmpeg+=(--enable-neon) ;;
        x86_64)      triple=x86_64-linux-android;     arch=x86_64;  cpu=x86-64  ; extra_ffmpeg+=(--disable-x86asm) ;;
        *) echo "unsupported ABI $abi" >&2; exit 1 ;;
    esac

    local build="$WORK/$abi" stage="$WORK/$abi/stage"
    local installed="$stage$PREFIX"
    local cc="${triple}${API}-clang"
    local host="$triple"
    [ "$abi" = armeabi-v7a ] && host=arm-linux-androideabi
    rm -rf "$stage"
    mkdir -p "$installed" "$OUT/$abi"

    echo "== [$abi] LAME"
    unpack lame.tar.gz "$build/lame"
    (cd "$build/lame"
        CC="$cc" AR=llvm-ar RANLIB=llvm-ranlib CFLAGS="-O2 -fPIC" \
            ./configure --host="$host" --prefix="$PREFIX" --disable-shared --enable-static \
            --disable-frontend --disable-decoder >/dev/null
        make -s -j"$JOBS" >/dev/null && make -s install DESTDIR="$stage" >/dev/null)

    echo "== [$abi] Opus"
    unpack opus.tar.gz "$build/opus"
    (cd "$build/opus"
        CC="$cc" AR=llvm-ar RANLIB=llvm-ranlib CFLAGS="-O2 -fPIC" \
            ./configure --host="$host" --prefix="$PREFIX" --disable-shared --enable-static \
            --disable-doc --disable-extra-programs >/dev/null
        make -s -j"$JOBS" >/dev/null && make -s install DESTDIR="$stage" >/dev/null)

    echo "== [$abi] FFmpeg"
    unpack ffmpeg.tar.xz "$build/ffmpeg"
    (cd "$build/ffmpeg"
        # -I and -L are relative to this directory for the reason explained at the top.
        PKG_CONFIG_LIBDIR="$installed/lib/pkgconfig" PKG_CONFIG_SYSROOT_DIR="$stage" ./configure \
            --prefix="$PREFIX" \
            --target-os=android --enable-cross-compile --arch="$arch" --cpu="$cpu" \
            --cc="$cc" --cxx="$cc++" --pkg-config=pkg-config --pkg-config-flags=--static \
            --ar=llvm-ar --nm=llvm-nm --ranlib=llvm-ranlib --strip=llvm-strip \
            --enable-shared --disable-static --enable-pic \
            --disable-doc --disable-debug --disable-ffplay --disable-avdevice \
            --disable-network --disable-autodetect \
            --disable-demuxer=hls,concat --disable-protocol=concat,concatf,subfile \
            --enable-zlib --enable-libmp3lame --enable-libopus \
            --extra-cflags="-I../stage$PREFIX/include" \
            --extra-ldflags="-L../stage$PREFIX/lib $PAGE_FLAGS" \
            --extra-libs="-lm" \
            "${extra_ffmpeg[@]}" >"$build/ffmpeg-configure.log" \
            || { tail -50 ffbuild/config.log >&2; exit 1; }
        make -s -j"$JOBS" >/dev/null 2>"$build/ffmpeg-make.log" \
            || { tail -50 "$build/ffmpeg-make.log" >&2; exit 1; }
        make -s install DESTDIR="$stage" >/dev/null)

    cp "$installed/bin/ffmpeg" "$OUT/$abi/libffmpeg.so"
    cp "$installed/bin/ffprobe" "$OUT/$abi/libffprobe.so"
    for lib in avcodec avfilter avformat avutil swresample swscale; do
        cp "$installed/lib/lib$lib.so" "$OUT/$abi/lib$lib.so"
    done

    echo "== [$abi] QuickJS"
    unpack quickjs.tar.xz "$build/quickjs"
    (cd "$build/quickjs"
        # qjsc runs on the build machine and emits the portable REPL bytecode qjs links in.
        make -s -j"$JOBS" qjsc >/dev/null 2>&1
        ./qjsc -s -c -o repl.c -m repl.js
        "$cc" -O2 -fwrapv -D_GNU_SOURCE "-DCONFIG_VERSION=\"$QUICKJS_VERSION\"" $PAGE_FLAGS \
            -o qjs qjs.c repl.c quickjs.c quickjs-libc.c cutils.c libregexp.c libunicode.c dtoa.c \
            -lm -ldl)
    cp "$build/quickjs/qjs" "$OUT/$abi/libqjs.so"

    llvm-strip --strip-unneeded "$OUT/$abi"/*.so

    if grep -alF -e "$WORK" -e "$ROOT" -e "$NDK" "$OUT/$abi"/*.so >&2; then
        echo "a directory of this machine ended up in the binaries listed above" >&2
        exit 1
    fi
}

abis=("$@")
[ ${#abis[@]} -gt 0 ] || abis=(arm64-v8a armeabi-v7a x86_64)
for abi in "${abis[@]}"; do build_abi "$abi"; done

echo
echo "Done:"
du -sh "$OUT"/*
