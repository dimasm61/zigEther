#!/usr/bin/env bash
# Builds the two native libraries for the SoftEtherZig TV client and drops them
# into app/src/main/jniLibs/armeabi-v7a/ (Gradle just packages that folder).
#
#   1. libsoftether.so - SoftEtherZig engine (zig, ReleaseSmall, API 21)
#   2. libsejni.so     - JNI bridge (NDK clang, API 21)
#
# Usage: scripts/build_native.sh [Debug|ReleaseSmall|ReleaseFast] [armv7|arm64]
#   armv7 (default) - Sony Bravia W80C, Neffos, DEXP, Samsung A40 (32-bit)
#   arm64           - modern 64-bit-only devices (Android 12+); the TV build
#                     stays 32-bit so the APK keeps its size
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
MODE="${1:-ReleaseSmall}"
ABIARG="${2:-armv7}"
NDK="${ANDROID_NDK_HOME:-/opt/android-sdk/ndk/26.1.10909125}"
API=21
case "$ABIARG" in
  armv7) ABI=armeabi-v7a; ZTARGET=arm-linux-androideabi; CLANG_PREFIX=armv7a-linux-androideabi; SYSINC=arm-linux-androideabi ;;
  arm64) ABI=arm64-v8a;     ZTARGET=aarch64-linux-android; CLANG_PREFIX=aarch64-linux-android;   SYSINC=aarch64-linux-android ;;
  *) echo "unknown ABI '$ABIARG' (use armv7 or arm64)" >&2; exit 2 ;;
esac
OUT="$ROOT/app/src/main/jniLibs/$ABI"
HOST_TAG=linux-x86_64
SYSROOT="$NDK/toolchains/llvm/prebuilt/$HOST_TAG/sysroot"
CLANG="$NDK/toolchains/llvm/prebuilt/$HOST_TAG/bin/${CLANG_PREFIX}$API-clang"
STRIP="$NDK/toolchains/llvm/prebuilt/$HOST_TAG/bin/llvm-strip"

mkdir -p "$OUT"

# The vendored SoftEtherZig clone needs a few Android patches (build flags,
# API-21 libc shims, VpnService.protect on 32-bit ARM). They live in
# patches/softetherzig-android.patch; apply them if not applied yet.
if [ -d "$ROOT/softetherzig/.git" ]; then
  if git -C "$ROOT/softetherzig" apply --check --reverse "$ROOT/patches/softetherzig-android.patch" 2>/dev/null; then
    echo "==> softetherzig patches already applied"
  elif git -C "$ROOT/softetherzig" apply --check "$ROOT/patches/softetherzig-android.patch" 2>/dev/null; then
    echo "==> applying patches/softetherzig-android.patch"
    git -C "$ROOT/softetherzig" apply "$ROOT/patches/softetherzig-android.patch"
  else
    # Local edits on top of the patch (development): assume it is applied.
    echo "==> WARN: patch neither applies cleanly nor reverses; assuming the tree is already patched" >&2
  fi
fi

echo "==> libsoftether.so ($MODE, $ABI, API $API)"
# ANDROID_API_LEVEL must stay unset: build.zig has a dangling-pointer bug there.
(
  cd "$ROOT/softetherzig"
  env -u ANDROID_API_LEVEL ANDROID_NDK_HOME="$NDK" \
    zig build shared-lib -Dtarget="$ZTARGET" -Dopt="$MODE"
)
cp "$ROOT/softetherzig/zig-out/lib/libsoftether.so" "$OUT/libsoftether.so"

echo "==> libsejni.so"
"$CLANG" -O2 -fPIC -shared \
  -o "$OUT/libsejni.so" \
  "$ROOT/native/sejni.c" \
  -I"$ROOT/softetherzig/include" \
  -I"$SYSROOT/usr/include" \
  -I"$SYSROOT/usr/include/$SYSINC" \
  -L"$OUT" -lsoftether -llog \
  -Wl,-soname,libsejni.so \
  -Wl,-z,max-page-size=16384

"$STRIP" --strip-unneeded "$OUT/libsejni.so"

echo "==> sizes"
ls -l "$OUT"
