#!/usr/bin/env bash
# Builds libsejni.so (the JNI bridge, native/sejni.c) against the engine
# shared library for each target, and drops it next to libsoftether.so.
#
# Usage: scripts/build_sejni.sh <ndk-home> [...targets]
#   target = abi:api:flavor, default set:
#     armeabi-v7a:17:legacy  armeabi-v7a:21:modern  arm64-v8a:21:modern  x86_64:21:modern
#
# Engine include dir: softetherzig/include (source tree) when present,
# otherwise build/engine-include (created by scripts/fetch_engine_libs.sh).
# Requires fetch_engine_libs.sh to have run first (links against
# jniLibs/<abi>/libsoftether.so).
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
NDK="${1:?usage: build_sejni.sh <ndk-home> [targets...]}"
shift || true
TARGETS=("$@")
[ ${#TARGETS[@]} -eq 0 ] && TARGETS=(armeabi-v7a:17:legacy armeabi-v7a:21:modern arm64-v8a:21:modern x86_64:21:modern)

[ -d "$NDK" ] || { echo "NDK dir not found: $NDK" >&2; exit 1; }
HOST_TAG=linux-x86_64
SYSROOT="$NDK/toolchains/llvm/prebuilt/$HOST_TAG/sysroot"

if [ -d "$ROOT/softetherzig/include" ]; then
  INC="$ROOT/softetherzig/include"
  echo "==> engine headers: source tree ($INC)"
elif [ -f "$ROOT/build/engine-include/softether.h" ]; then
  INC="$ROOT/build/engine-include"
  echo "==> engine headers: fetched release ($INC)"
else
  echo "no engine headers: run fetch_engine_libs.sh or restore softetherzig/include" >&2
  exit 1
fi

STRIP="$NDK/toolchains/llvm/prebuilt/$HOST_TAG/bin/llvm-strip"

for t in "${TARGETS[@]}"; do
  IFS=: read -r abi api flavor <<<"$t"
  case "$abi" in
    armeabi-v7a) TRIPLE=arm-linux-androideabi;    CLANG_PREFIX=armv7a-linux-androideabi ;;
    arm64-v8a)   TRIPLE=aarch64-linux-android;    CLANG_PREFIX=aarch64-linux-android ;;
    x86_64)      TRIPLE=x86_64-linux-android;     CLANG_PREFIX=x86_64-linux-android ;;
    *) echo "unknown abi: $abi" >&2; exit 1 ;;
  esac
  CLANG="$NDK/toolchains/llvm/prebuilt/$HOST_TAG/bin/${CLANG_PREFIX}${api}-clang"
  LIBDIR="$ROOT/app/src/$flavor/jniLibs/$abi"
  [ -f "$LIBDIR/libsoftether.so" ] || { echo "no libsoftether.so in $LIBDIR — run fetch_engine_libs.sh first" >&2; exit 1; }

  # compile to a local fs first: writing a fresh ELF straight onto the CIFS
  # workspace share silently produced no file.
  tmp="$(mktemp -d)"
  "$CLANG" -O2 -fPIC -shared \
    -o "$tmp/libsejni.so" \
    "$ROOT/native/sejni.c" \
    -I"$INC" \
    -I"$SYSROOT/usr/include" \
    -I"$SYSROOT/usr/include/$TRIPLE" \
    -L"$LIBDIR" -lsoftether -llog \
    -Wl,-soname,libsejni.so \
    -Wl,-z,max-page-size=16384
  "$STRIP" --strip-unneeded "$tmp/libsejni.so"
  cp "$tmp/libsejni.so" "$LIBDIR/libsejni.so"
  rm -rf "$tmp"
  echo "    $LIBDIR/libsejni.so (API $api)"
done
echo "==> done"
