#!/bin/sh
# Rebuilds Syncthing (v2.1.7, MPL-2.0) for Android arm64 with cgo (the system libc's resolver for DNS; the official
# static build couldn't look names up on Android) and puts it here as arm64-v8a/libbanana_syncthing_bin.so (the
# menu's banana-syncthing runs it from the APK's native library folder; Core.java's BANANA_SYNCTHING_BIN). Needs the
# Go toolchain (1.26.2 or newer) and the Android NDK's clang:
#   sh build.sh [path to syncthing checkout] [path to NDK]
set -e
SRC=${1:-/tmp/syncthing-2.1.7}
NDK=${2:-${ANDROID_HOME:-$HOME/Android/Sdk}/ndk/27.3.13750724}
BIN="$NDK/toolchains/llvm/prebuilt/windows-x86_64/bin"
[ -d "$BIN" ] || BIN="$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin"
HERE=$(cd "$(dirname "$0")" && pwd)
OUT="$HERE/syncthing/arm64-v8a/libbanana_syncthing_bin.so"
if [ ! -d "$SRC" ]; then
	curl -L https://github.com/syncthing/syncthing/archive/refs/tags/v2.1.7.tar.gz | tar xz -C "$(dirname "$SRC")"
fi
cd "$SRC"
# the web GUI's files, packed into lib/api/auto/gui.files.go by go generate
go generate github.com/syncthing/syncthing/lib/api/auto
GOOS=android GOARCH=arm64 CGO_ENABLED=1 \
CC="$BIN/aarch64-linux-android26-clang${EXE:-}" \
CXX="$BIN/aarch64-linux-android26-clang++${EXE:-}" \
STAMP=$(date +%s) \
	go build -tags noupgrade -trimpath -ldflags "-checklinkname=0 -s -w \
	-extldflags=-Wl,-z,max-page-size=16384 \
	-X github.com/syncthing/syncthing/lib/build.Version=v2.1.7 \
	-X github.com/syncthing/syncthing/lib/build.Stamp=$STAMP \
	-X github.com/syncthing/syncthing/lib/build.User=banana \
	-X github.com/syncthing/syncthing/lib/build.Host=android \
	-X github.com/syncthing/syncthing/lib/build.Tags=noupgrade" \
	-o "$OUT" ./cmd/syncthing
ls -l "$OUT"
