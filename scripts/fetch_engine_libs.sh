#!/usr/bin/env bash
# Downloads the engine shared libraries for the tag pinned in ENGINE_VERSION,
# verifies them against the *reviewed* digest list in engine-assets/<tag>.sha256
# and places them into the flavor jniLibs trees.
#
# Usage: scripts/fetch_engine_libs.sh [tag]     (default: contents of ENGINE_VERSION)
#
# T5: the old version read the release's own SHA256SUMS and checked the
# binaries against it. That detects corruption, not replacement - the manifest
# and the files arrived from the same place, and the C header (which decides
# what libsejni.so compiles against) was not covered at all. Now:
#   * the file list and every digest come from engine-assets/<tag>.sha256,
#     which scripts/pin_engine_assets.sh writes and a human commits after
#     reading the release;
#   * a missing lock file is a hard error: a new engine release means a new
#     reviewed list, never an automatic trust-on-download;
#   * the release's own SHA256SUMS is still checked, but only as a second
#     opinion against the pinned digests;
#   * every library must be the ELF machine its slot expects - an arm64 build
#     inside an armeabi-v7a slot would otherwise be packaged silently and fail
#     on the device.
#
# Layout produced (gradle packages whatever is present in each tree):
#   app/src/legacy/jniLibs/armeabi-v7a/libsoftether.so   <- api17 build
#   app/src/modern/jniLibs/armeabi-v7a/libsoftether.so   <- api21 build
#   app/src/modern/jniLibs/arm64-v8a/libsoftether.so
#   app/src/modern/jniLibs/x86_64/libsoftether.so
# Plus build/engine-include/softether.h — the C API header for libsejni builds
# (scripts/build_sejni.sh uses it when the engine source tree is not present).
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
REPO="dimasm61/SoftEtherZig"
TAG="${1:-$(tr -d '[:space:]' < "$ROOT/ENGINE_VERSION")}"
[ -n "$TAG" ] || { echo "no tag: pass one or fill ENGINE_VERSION" >&2; exit 1; }

LOCK="$ROOT/engine-assets/$TAG.sha256"
if [ ! -f "$LOCK" ]; then
    echo "no reviewed digest list for $TAG: engine-assets/$TAG.sha256 is missing." >&2
    echo "review the release, then run: scripts/pin_engine_assets.sh $TAG" >&2
    exit 1
fi

AUTH=()
if [ -n "${GITHUB_TOKEN:-}" ]; then AUTH=(-H "Authorization: Bearer $GITHUB_TOKEN"); fi

echo "==> engine release: $REPO@$TAG (pinned by engine-assets/$(basename "$LOCK"))"
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT

# The lock file is the only source of the file list and of the digests.
grep -v '^#' "$LOCK" | grep -v '^[[:space:]]*$' > "$tmp/pinned.sha256"
[ -s "$tmp/pinned.sha256" ] || { echo "empty digest list: $LOCK" >&2; exit 1; }

while read -r digest name; do
    [ -n "${name:-}" ] || continue
    url="https://github.com/$REPO/releases/download/$TAG/$name"
    curl -sS -L "${AUTH[@]}" -f -o "$tmp/$name" "$url" \
        || { echo "cannot download $name from $TAG" >&2; exit 1; }
done < "$tmp/pinned.sha256"

( cd "$tmp" && sha256sum -c pinned.sha256 )
echo "==> digests match the reviewed list"

# Second opinion: the release's own manifest must agree with the pinned
# digests. It vouches for nothing on its own - only the comparison counts.
if [ -f "$tmp/SHA256SUMS" ]; then
    ( cd "$tmp" && grep -v ' SHA256SUMS$' SHA256SUMS > sums.txt && sha256sum -c sums.txt ) \
        || { echo "the release SHA256SUMS disagrees with the pinned digests" >&2; exit 1; }
fi

# ABI check: a library must be the ELF machine its slot expects.
python3 - "$tmp" <<'PY'
import sys, os
want = {
    "libsoftether-armeabi-v7a-api17.so": (40, 1),   # EM_ARM, 32-bit
    "libsoftether-armeabi-v7a-api21.so": (40, 1),
    "libsoftether-arm64-v8a-api21.so": (183, 2),    # EM_AARCH64, 64-bit
    "libsoftether-x86_64-api21.so": (62, 2),        # EM_X86_64, 64-bit
}
root = sys.argv[1]
for name, (machine, klass) in want.items():
    path = os.path.join(root, name)
    if not os.path.exists(path):
        continue
    with open(path, "rb") as f:
        hdr = f.read(20)
    if hdr[:4] != b"\x7fELF":
        sys.exit("%s is not an ELF file" % name)
    if hdr[4] != klass:
        sys.exit("%s has ELF class %d, expected %d" % (name, hdr[4], klass))
    got = hdr[18] | (hdr[19] << 8)
    if got != machine:
        sys.exit("%s is ELF machine %d, expected %d" % (name, got, machine))
PY
echo "==> ABI matrix ok"

place() { # <asset-file> <jniLibs-dir-relative>
  mkdir -p "$ROOT/$2"
  cp "$tmp/$1" "$ROOT/$2/libsoftether.so"
  echo "    $1 -> $2/libsoftether.so"
}
place libsoftether-armeabi-v7a-api17.so app/src/legacy/jniLibs/armeabi-v7a
place libsoftether-armeabi-v7a-api21.so app/src/modern/jniLibs/armeabi-v7a
place libsoftether-arm64-v8a-api21.so  app/src/modern/jniLibs/arm64-v8a
place libsoftether-x86_64-api21.so     app/src/modern/jniLibs/x86_64

mkdir -p "$ROOT/build/engine-include"
cp "$tmp/softether.h" "$ROOT/build/engine-include/softether.h"
echo "    softether.h -> build/engine-include/softether.h"
echo "==> done"
