#!/bin/sh
# Rebuilds the LinkSave CLI (luguiyi/LinkSave, GPL-3.0-or-later) for Android arm64 and puts it here as
# arm64-v8a/libbanana_linksave_bin.so (the menu's banana-linksave runs it from the APK's native library folder;
# Core.java's BANANA_LINKSAVE_BIN). Needs rustup with the aarch64-linux-android target and the Android NDK's clang:
#   rustup target add aarch64-linux-android
#   sh build.sh [path to LinkSave checkout] [path to NDK]
set -e
SRC=${1:-/tmp/linksave-src}
NDK=${2:-${ANDROID_HOME:-$HOME/Android/Sdk}/ndk/27.3.13750724}
BIN="$NDK/toolchains/llvm/prebuilt/windows-x86_64/bin"
[ -d "$BIN" ] || BIN="$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin"
HERE=$(cd "$(dirname "$0")" && pwd)
OUT="$HERE/linksave/arm64-v8a/libbanana_linksave_bin.so"
if [ ! -d "$SRC" ]; then
	git clone --depth 1 https://github.com/luguiyi/LinkSave.git "$SRC"
fi
# (the upstream rust-toolchain.toml pins 1.96; the installed stable 1.97 builds it too)
cd "$SRC"
RUSTUP_TOOLCHAIN=stable \
CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER="$BIN/aarch64-linux-android26-clang${EXE:-}" \
CC_aarch64_linux_android="$BIN/aarch64-linux-android26-clang${EXE:-}" \
AR_aarch64_linux_android="$BIN/llvm-ar.exe" \
	cargo build --profile linkslot --features tls-rustls --target aarch64-linux-android
cp target/aarch64-linux-android/linkslot/linksave "$OUT"
ls -l "$OUT"
