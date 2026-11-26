#!/usr/bin/env bash
# Creates the self-signed release key + keystore/keystore.properties.
# Run once; the key must be kept, otherwise upgrades cannot be installed over
# an existing installation.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
KS_DIR="$ROOT/keystore"
KS="$KS_DIR/zigether.jks"
PROPS="$KS_DIR/keystore.properties"
ALIAS="softethertv"

mkdir -p "$KS_DIR"

if [ -f "$KS" ]; then
  echo "keystore already exists: $KS"
  exit 0
fi

PASS="$(head -c 24 /dev/urandom | base64 | tr -dc 'A-Za-z0-9' | head -c 20)"

keytool -genkeypair -v \
  -keystore "$KS" \
  -alias "$ALIAS" \
  -keyalg RSA -keysize 2048 -validity 10950 \
  -storepass "$PASS" -keypass "$PASS" \
  -dname "CN=zigEther, OU=home, O=dimasm61, L=home, C=RU" \
  >/dev/null

cat > "$PROPS" <<EOF
storeFile=keystore/zigether.jks
storePassword=$PASS
keyAlias=$ALIAS
keyPassword=$PASS
EOF

chmod 600 "$PROPS"
echo "created $KS and $PROPS"
