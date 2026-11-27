#!/usr/bin/env bash
# Convenience entry point: ./make.sh <variant> [--release] [--docker]
# The real script lives in scripts/make_apk.sh; this wrapper only resolves the repo
# root so that `./make.sh list` works from a fresh checkout.
exec "$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/scripts/make_apk.sh" "$@"
