#!/usr/bin/env bash
# Downloads the attested engine shared libraries (libsoftether.so) from the
# dimasm61/SoftEtherZig release pinned in ENGINE_VERSION, verifies them against
# that release's SHA256SUMS, and places them into the flavor jniLibs trees.
#
# Usage: scripts/fetch_engine_libs.sh [tag]     (default: contents of ENGINE_VERSION)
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

AUTH=()
if [ -n "${GITHUB_TOKEN:-}" ]; then AUTH=(-H "Authorization: Bearer $GITHUB_TOKEN"); fi
api() { curl -sS -L "${AUTH[@]}" -H "Accept: application/vnd.github+json" "$@"; }

echo "==> engine release: $REPO@$TAG"
rel_json="$(mktemp)"
plan="$(mktemp)"
trap 'rm -rf "$rel_json" "$plan" "$tmp"' EXIT
api "https://api.github.com/repos/$REPO/releases/tags/$TAG" > "$rel_json"

python3 - "$rel_json" > "$plan" <<'PY'
import json,sys
d=json.load(open(sys.argv[1]))
assets={a["name"]:a for a in d.get("assets",[])}
need=["libsoftether-armeabi-v7a-api17.so","libsoftether-armeabi-v7a-api21.so",
      "libsoftether-arm64-v8a-api21.so","libsoftether-x86_64-api21.so"]
missing=[n for n in need+["SHA256SUMS","softether.h"] if n not in assets]
if missing: sys.exit("missing assets in release: "+", ".join(missing))
for n in need: print(n, assets[n]["browser_download_url"])
print("softether.h", assets["softether.h"]["browser_download_url"])
print("SHA256SUMS", assets["SHA256SUMS"]["browser_download_url"])
PY

tmp="$(mktemp -d)"
while read -r name url; do
  curl -sS -L "${AUTH[@]}" -o "$tmp/$name" "$url"
done < "$plan"

( cd "$tmp" && grep -v ' SHA256SUMS$' SHA256SUMS | sha256sum -c - )
echo "==> checksums ok"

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
