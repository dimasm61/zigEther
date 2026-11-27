#!/usr/bin/env bash
# Build both products from one tree and run the API-floor lint gate.
#
#   scripts/build_all.sh            # debug APKs + lint (default)
#   scripts/build_all.sh release    # release APKs as well (needs keystore/)
#
# GRADLE may point at a gradle binary; ANDROID_HOME must be set.
# The legacy lint run is the gate that keeps shared code legal on API 17:
# NewApi/InlinedApi are errors and anything not in app/lint-baseline.xml fails.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
GRADLE="${GRADLE:-gradle}"
MODE="${1:-debug}"

cd "$ROOT"

TASKS=(assembleModernDebug assembleLegacyDebug lintModernDebug lintLegacyDebug)
if [ "$MODE" = "release" ]; then
    TASKS=(assembleModernRelease assembleLegacyRelease lintModernDebug lintLegacyDebug)
fi

echo "==> $GRADLE ${TASKS[*]}"
"$GRADLE" "${TASKS[@]}" --no-daemon --console=plain

echo
echo "==> APKs"
ls -l app/build/outputs/apk/*/*/*.apk 2>/dev/null || true
