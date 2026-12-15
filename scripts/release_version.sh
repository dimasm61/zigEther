#!/usr/bin/env bash
# One version calculation for the release workflow and local builds (C2).
#
# Usage:
#   scripts/release_version.sh                 # current checkout
#   scripts/release_version.sh v0.2.4-beta     # a release tag
#
# Prints two lines: versionName, versionCode.
#   versionName = tag without the leading "v" (or "<gradle versionName>-g<sha>[-dirty]")
#   versionCode = git rev-list --count HEAD  (monotonic, same as build.gradle's -P)
#
# The tag is only ever used as *data*: it is matched against a strict pattern
# and never spliced into a shell expression, which is what made the old
# `version: ${GITHUB_REF_NAME#v}` interpolation a code path.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
REF="${1:-${GITHUB_REF_NAME:-}}"

if [ -n "${REF}" ]; then
    case "${REF}" in
        v[0-9]*) NAME="${REF#v}" ;;
        *) echo "not a version tag: ${REF}" >&2; exit 2 ;;
    esac
    # semver-ish: digits, dots, and an optional -prerelease/+build suffix
    case "${NAME}" in
        *[!0-9A-Za-z.+-]*) echo "invalid characters in version: ${NAME}" >&2; exit 2 ;;
    esac
    case "${NAME}" in
        [0-9]*.[0-9]*) : ;;
        *) echo "version is not <major>.<minor>[.<patch>]: ${NAME}" >&2; exit 2 ;;
    esac
else
    VN="$(sed -n "s/^[[:space:]]*versionName[[:space:]]*'\([^']*\)'.*/\1/p" \
        "$ROOT/app/build.gradle" | head -1)"
    NAME="${VN:-0.1}"
    if git -C "$ROOT" rev-parse --git-dir >/dev/null 2>&1; then
        SHA="$(git -C "$ROOT" rev-parse --short=7 HEAD 2>/dev/null || echo nogit)"
        DIRTY=""
        if ! git -C "$ROOT" diff --quiet 2>/dev/null; then
            DIRTY="-dirty"
        fi
        NAME="${NAME}-g${SHA}${DIRTY}"
    fi
fi

CODE="$(git -C "$ROOT" rev-list --count HEAD 2>/dev/null || echo 1)"
printf '%s\n%s\n' "${NAME}" "${CODE}"
