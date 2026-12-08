#!/usr/bin/env bash
# Build the Outkast-derived Tor client for Unchain's Android ABIs.
set -euo pipefail

ARTI_DIR="$(cd "$(dirname "$0")" && pwd)"
NATIVE_DIR="$(dirname "$ARTI_DIR")"
NDK_VERSION=28.2.13676358
ANDROID_SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:?set ANDROID_HOME}}"
export ANDROID_NDK_HOME="${ANDROID_NDK_HOME:-$ANDROID_SDK/ndk/$NDK_VERSION}"
if [ ! -f "$ANDROID_NDK_HOME/source.properties" ] ||
    ! grep -Fxq "Pkg.Revision = $NDK_VERSION" "$ANDROID_NDK_HOME/source.properties"; then
    echo "Install Android NDK $NDK_VERSION and point ANDROID_NDK_HOME at it." >&2
    exit 1
fi

cd "$ARTI_DIR"
if [ "$#" -eq 0 ]; then
    set -- arm64-v8a armeabi-v7a x86_64
fi
abi_args=()
for abi in "$@"; do
    abi_args+=(--target "$abi")
done

export CARGO_TARGET_DIR="${CARGO_TARGET_DIR:-$NATIVE_DIR/work/arti}"
export SOURCE_DATE_EPOCH="${SOURCE_DATE_EPOCH:-0}"
cargo ndk "${abi_args[@]}" --platform 26 --output-dir "$NATIVE_DIR/out/jniLibs" build --release --locked
