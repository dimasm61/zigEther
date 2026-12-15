#!/usr/bin/env bash
set -eu
cd "$(dirname "$0")/.."
out=$(mktemp -d); trap 'rm -rf "$out"' EXIT
src=app/src/main/java/io/github/dimasm61/zigether
javac -d "$out" scripts/tests/profile-store/*.java "$src"/{Profile,Profiles,PemFiles}.java
java -cp "$out" io.github.dimasm61.zigether.StoreContract "$out"
