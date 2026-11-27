#!/usr/bin/env bash
# api16 tree: builds the two native libraries for Android 4.x.
#
#   1. libsoftether.so - SoftEtherZig engine (zig, ReleaseSmall)
#   2. libsejni.so     - JNI bridge (NDK clang)
# both compiled and linked against the sysroot of the requested API level, then
# audited: every GLOBAL undefined symbol must exist in that API's stub libs.
#
# Usage: scripts/build_native.sh [Debug|ReleaseSmall|ReleaseFast] [armv7|arm64] [api] [flavor]
#   armv7 (default) - armeabi-v7a: Lenovo A7600-H (4.4, API 19), BOYUE T80S (4.2, API 17)
#   arm64           - arm64-v8a (API 21+ only)
#   x86_64          - x86_64 (API 21+ only; emulator, Chromebooks, Intel tablets)
#   api (default)   - 21: the modern product; pass 17 for the legacy product
#   flavor          - modern | legacy (default: legacy for api < 21, modern otherwise);
#                     the .so lands in app/src/<flavor>/jniLibs/<abi>, so one gradle
#                     build carries a library built for its own API floor
#
# Env: ANDROID_NDK_HOME (any NDK whose sysroot has usr/lib/<triple>/<api>),
#      ZIG (zig binary), CPU (optional -Dcpu value for a non-default core, e.g.
#      baseline for ARMv6-class chips; see docs/custom-targets.md).
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
MODE="${1:-ReleaseSmall}"
ABIARG="${2:-armv7}"
API="${3:-21}"
FLAVOR_EXPLICIT="${4:-}"
ZIG="${ZIG:-zig}"
CPU="${CPU:-}"

case "$ABIARG" in
  armv7) ABI=armeabi-v7a; ZTARGET=arm-linux-androideabi;  CLANG_PREFIX=armv7a-linux-androideabi;  TRIPLE=arm-linux-androideabi ;;
  arm64) ABI=arm64-v8a;   ZTARGET=aarch64-linux-android;  CLANG_PREFIX=aarch64-linux-android;     TRIPLE=aarch64-linux-android ;;
  x86_64) ABI=x86_64;     ZTARGET=x86_64-linux-android;   CLANG_PREFIX=x86_64-linux-android;      TRIPLE=x86_64-linux-android ;;
  *) echo "unknown ABI '$ABIARG' (use armv7, arm64 or x86_64)" >&2; exit 2 ;;
esac

if { [ "$ABI" = "arm64-v8a" ] || [ "$ABI" = "x86_64" ]; } && [ "$API" -lt 21 ]; then
  echo "$ABI does not exist below API 21" >&2
  exit 2
fi

case "$(uname -s)" in
  Linux)  HOST_TAG=linux-x86_64 ;;
  Darwin) HOST_TAG=darwin-x86_64 ;;
  MSYS*|MINGW*|CYGWIN*)
    echo "this host is Windows ($(uname -s)): the Android libraries are built with zig and" >&2
    echo "the NDK's clang, which this script only drives on Linux and macOS." >&2
    echo "  build the libraries in WSL2 or Linux, then package on Windows with" >&2
    echo "    ./make.sh <variant> --skip-native    (assembling/signing APKs does work here)" >&2
    echo "  or run the whole build in a container: ./make.sh <variant> --docker (needs WSL2)" >&2
    exit 2 ;;
  *) echo "unsupported build host: $(uname -s)" >&2; exit 2 ;;
esac

# The NDK picks itself by API level: r26 has no sysroot below 21, r25 no sysroot
# below 19, r23 covers 16-32.  Any NDK whose sysroot carries the requested level
# is accepted, so ANDROID_NDK_HOME may point at a custom one.
find_ndk() {
  local cands=() ndk sdk
  [ -n "${ANDROID_NDK_HOME:-}" ] && cands+=("$ANDROID_NDK_HOME")
  # The SDK the project points at is the first place a normal sdkmanager install puts
  # the NDK; preflight accepts the same path, so the two must not disagree.
  for sdk in "${ANDROID_HOME:-}" "${ANDROID_SDK_ROOT:-}" \
             "$(sed -n 's/^sdk\.dir=//p' "$ROOT/local.properties" 2>/dev/null | head -1)" \
             "$HOME/android-sdk" "$HOME/Android/Sdk"; do
    [ -n "$sdk" ] || continue
    for ndk in "$sdk"/ndk/*; do [ -d "$ndk" ] && cands+=("$ndk"); done
  done
  cands+=("/opt/data/android/ndk-r23c" "/opt/android-sdk/ndk/23.2.8568313" \
          "/opt/android-sdk/ndk/25.2.9519653" "/opt/android-sdk/ndk/26.1.10909125")
  for ndk in /opt/android-sdk/ndk/* /opt/data/android/ndk-*; do
    [ -d "$ndk" ] && cands+=("$ndk")
  done
  for ndk in "${cands[@]}"; do
    [ -d "$ndk" ] || continue
    if [ -d "$ndk/toolchains/llvm/prebuilt/$HOST_TAG/sysroot/usr/lib/$TRIPLE/$API" ]; then
      printf '%s\n' "$ndk"
      return 0
    fi
  done
  return 1
}

if ! NDK="$(find_ndk)"; then
  echo "no NDK with API $API for $TRIPLE found." >&2
  echo "  set ANDROID_NDK_HOME, or install an NDK whose sysroot has usr/lib/$TRIPLE/$API" >&2
  echo "  the sysroot level depends on the NDK: r23 covers API 16-32, r25 covers 19+, r26 covers 21+" >&2
  echo "  (the legacy product is API 17, so it needs r23/r24): https://developer.android.com/ndk/downloads" >&2
  exit 1
fi

if [ -n "$FLAVOR_EXPLICIT" ]; then
  FLAVOR="$FLAVOR_EXPLICIT"
elif [ "$API" -lt 21 ]; then
  FLAVOR=legacy
else
  FLAVOR=modern
fi
OUT="$ROOT/app/src/$FLAVOR/jniLibs/$ABI"
SYSROOT="$NDK/toolchains/llvm/prebuilt/$HOST_TAG/sysroot"
CLANG="$NDK/toolchains/llvm/prebuilt/$HOST_TAG/bin/${CLANG_PREFIX}${API}-clang"
STRIP="$NDK/toolchains/llvm/prebuilt/$HOST_TAG/bin/llvm-strip"
LLVM_NM="$NDK/toolchains/llvm/prebuilt/$HOST_TAG/bin/llvm-nm"
LLVM_READELF="$NDK/toolchains/llvm/prebuilt/$HOST_TAG/bin/llvm-readelf"

[ -x "$CLANG" ] || { echo "clang wrapper not found: $CLANG" >&2; exit 1; }
mkdir -p "$OUT"

echo "==> NDK $NDK (API $API, $ABI, flavor $FLAVOR)"

# The vendored SoftEtherZig clone may carry Android patches in a git tree.
if [ -d "$ROOT/softetherzig/.git" ]; then
  if git -C "$ROOT/softetherzig" apply --check --reverse "$ROOT/patches/softetherzig-android.patch" 2>/dev/null; then
    echo "==> softetherzig patches already applied"
  elif git -C "$ROOT/softetherzig" apply --check "$ROOT/patches/softetherzig-android.patch" 2>/dev/null; then
    echo "==> applying patches/softetherzig-android.patch"
    git -C "$ROOT/softetherzig" apply "$ROOT/patches/softetherzig-android.patch"
  else
    echo "==> WARN: patch neither applies cleanly nor reverses; assuming the tree is already patched" >&2
  fi
fi

echo "==> libsoftether.so ($MODE, $ABI, API $API)"
# ANDROID_API_LEVEL drives both __ANDROID_API__ and the LinkerSysRoot lib dir in
# build.zig; the dangling-pointer bug that made this variable unusable is fixed
# in our patch, so it is safe (and required) to set it here.
ZIG_ARGS=(-Dtarget="$ZTARGET.$API" -Dopt="$MODE")
# Optional core tuning: zig's default for the armv7 triple is generic v7-A; a
# device without NEON (ARMv6/ARM1136 boards) needs an explicit baseline, and a
# build for a musl target needs the CPU too.  Empty = zig's default.
[ -n "$CPU" ] && ZIG_ARGS+=(-Dcpu="$CPU")
(
  cd "$ROOT/softetherzig"
  env ANDROID_API_LEVEL="$API" ANDROID_NDK_HOME="$NDK" \
    "$ZIG" build shared-lib "${ZIG_ARGS[@]}"
)
cp "$ROOT/softetherzig/zig-out/lib/libsoftether.so" "$OUT/libsoftether.so"

echo "==> libsejni.so"
# Build on a local filesystem, then copy in: writing a fresh ELF directly onto
# the (CIFS) workspace share silently produced no file.
TMPOUT="$(mktemp -d)"
trap 'rm -rf "$TMPOUT"' EXIT
"$CLANG" -O2 -fPIC -shared \
  -o "$TMPOUT/libsejni.so" \
  "$ROOT/native/sejni.c" \
  -I"$ROOT/softetherzig/include" \
  -I"$SYSROOT/usr/include" \
  -I"$SYSROOT/usr/include/$TRIPLE" \
  -L"$OUT" -lsoftether -llog \
  -Wl,-soname,libsejni.so \
  -Wl,-z,max-page-size=16384

"$STRIP" --strip-unneeded "$TMPOUT/libsejni.so"
cp "$TMPOUT/libsejni.so" "$OUT/libsejni.so"

# ---- symbol audit ---------------------------------------------------------
# GLOBAL UND must be resolvable from the stub libs of the target API; WEAK UND
# is fine (the loader ignores it).  This is the net that catches a new engine
# import silently raising the real floor.
audit() {
  local so="$1" extra="$2" stub defined missing
  stub="$SYSROOT/usr/lib/$TRIPLE/$API"
  defined="$(mktemp)"
  {
    for lib in libc.so liblog.so libdl.so libm.so libandroid.so; do
      [ -f "$stub/$lib" ] || continue
      "$LLVM_NM" -D --defined-only "$stub/$lib" 2>/dev/null | awk 'NF {print $NF}'
    done
    if [ -n "$extra" ]; then
      "$LLVM_NM" -D --defined-only "$extra" 2>/dev/null | awk 'NF {print $NF}'
    fi
  } | sed 's/@.*//' | sort -u > "$defined"

  missing="$("$LLVM_READELF" --dyn-syms -W "$so" \
    | awk '$5=="GLOBAL" && $7=="UND" {s=$8; sub(/@.*/,"",s); print s}' \
    | sort -u | comm -23 - "$defined")"

  if [ -n "$missing" ]; then
    echo "!! UND audit FAILED for $(basename "$so") (API $API):" >&2
    printf '   %s\n' $missing >&2
    echo "   -> add a weak shim in native/android_shim.c or raise the floor" >&2
    rm -f "$defined"
    return 1
  fi
  rm -f "$defined"
  echo "==> UND audit ok: $(basename "$so") vs API $API stubs"
}

audit "$OUT/libsoftether.so" ""
audit "$OUT/libsejni.so" "$OUT/libsoftether.so"

echo "==> sizes"
ls -l "$OUT"
