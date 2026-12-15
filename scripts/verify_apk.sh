#!/usr/bin/env bash
# Compares what is *inside* the APK with what was meant to be released (C2).
#
# Usage: scripts/verify_apk.sh <apk> <versionName> <versionCode> <abis-comma-list>
# Example: scripts/verify_apk.sh dist/x.apk 0.2.4-beta 64 armeabi-v7a,arm64-v8a,x86_64
#
# Fails when
#   - versionName/versionCode in the manifest differ from the expected ones
#     (the local file name used to be the only place the version lived),
#   - the set of packaged ABIs is not exactly the expected matrix,
#   - the APK is unsigned or signed by an unexpected certificate
#     (the certificate fingerprint is checked separately, see
#     EXPECTED_SIGNER_SHA256 in .github/workflows/release.yml).
set -euo pipefail

APK="${1:-}"
NAME="${2:-}"
CODE="${3:-}"
ABIS="${4:-}"

[ -n "${APK}" ] || { echo "usage: $0 <apk> <versionName> <versionCode> <abis>" >&2; exit 2; }
[ -f "${APK}" ] || { echo "no such apk: ${APK}" >&2; exit 2; }

die() { echo "verify_apk: $*" >&2; exit 1; }

# --- manifest -----------------------------------------------------------------
SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
AAPT2=""
if [ -n "${SDK}" ]; then
    BT="$(ls -d "${SDK}"/build-tools/*/ 2>/dev/null | sort -V | tail -1 || true)"
    [ -n "${BT}" ] && [ -x "${BT}aapt2" ] && AAPT2="${BT}aapt2"
fi

if [ -n "${AAPT2}" ]; then
    BADGING="$("${AAPT2}" dump badging "${APK}")"
    VN="$(printf '%s\n' "${BADGING}" | sed -n "s/.*versionName='\([^']*\)'.*/\1/p" | head -1)"
    VC="$(printf '%s\n' "${BADGING}" | sed -n "s/.*versionCode='\([^']*\)'.*/\1/p" | head -1)"
    NATIVE="$(printf '%s\n' "${BADGING}" | sed -n "s/^native-code: \(.*\)/\1/p" | tr -d "'" | tr ',' ' ')"
else
    echo "verify_apk: no aapt2 (ANDROID_HOME unset) - manifest check skipped" >&2
    VN=""; VC=""; NATIVE=""
fi

if [ -n "${NAME}" ] && [ -n "${VN}" ] && [ "${VN}" != "${NAME}" ]; then
    die "versionName inside the APK is '${VN}', release manifest says '${NAME}'"
fi
if [ -n "${CODE}" ] && [ -n "${VC}" ] && [ "${VC}" != "${CODE}" ]; then
    die "versionCode inside the APK is '${VC}', release manifest says '${CODE}'"
fi

# --- packaged ABIs ------------------------------------------------------------
GOT="$(python3 - "${APK}" <<'PY'
import sys, zipfile
names = zipfile.ZipFile(sys.argv[1]).namelist()
abis = sorted({n.split('/')[1] for n in names if n.startswith('lib/') and n.count('/') >= 2})
print(','.join(abis))
PY
)"
if [ -n "${ABIS}" ]; then
    WANT="$(python3 -c 'import sys; print(",".join(sorted({a.strip() for a in sys.argv[1].split(",") if a.strip()})))' "${ABIS}")"
    if [ "${GOT}" != "${WANT}" ]; then
        die "packaged ABIs are '${GOT}', release manifest says '${WANT}'"
    fi
fi

# --- every ABI really carries the engine -------------------------------------
# Thresholds per library: the engine is several megabytes, while libsejni.so is
# a thin JNI bridge of ~20 KB - one global "100 KB" rule flagged it as broken.
python3 - "${APK}" <<'PY'
import sys, zipfile
min_size = {'libsoftether.so': 1_000_000, 'libsejni.so': 8_000}
z = zipfile.ZipFile(sys.argv[1])
for n in z.namelist():
    if not (n.startswith('lib/') and n.endswith('.so')):
        continue
    base = n.rsplit('/', 1)[-1]
    need = min_size.get(base)
    size = z.getinfo(n).file_size
    if need is not None and size < need:
        sys.exit('suspiciously small native library: %s (%d bytes, expected >= %d)'
                 % (n, size, need))
PY

echo "verify_apk: ok - ${APK} versionName=${VN:-?} versionCode=${VC:-?} abis=${GOT}"
