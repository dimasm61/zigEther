#!/usr/bin/env bash
# Makes the self-signed CLIENT certificate used to test SoftEther's
# "Client certificate" authentication (authtype=3).
#
#   ./scripts/make_client_cert.sh [output-dir]
#
# Produces:
#   client-cert.pem  - public part, paste this into the hub user settings
#   client-key.pem   - unencrypted PKCS#8 key, import this in the client app
#
# Notes:
#  * The key MUST be unencrypted: libsoftether calls PEM_read_bio_PrivateKey()
#    without a passphrase callback (src/mayaqua/network/tls.zig), an encrypted
#    key fails to parse.
#  * Self-signed is enough: SoftEther stores the exact certificate for the user
#    and compares it with the one presented in the TLS handshake.
#  * Keep the key out of the repo - it is a secret.
set -euo pipefail

OUT="${1:-$HOME/softetherzig-certs}"
DAYS="${DAYS:-3650}"
CN="${CN:-zig-client}"

mkdir -p "$OUT"
cd "$OUT"

openssl req -x509 -newkey rsa:2048 -nodes \
    -keyout client-key.pem -out client-cert.pem \
    -days "$DAYS" \
    -subj "/CN=$CN/O=zigEther" \
    -addext "extendedKeyUsage=clientAuth" \
    -addext "keyUsage=digitalSignature,keyEncipherment" 2>/dev/null

chmod 600 client-key.pem
echo "cert: $OUT/client-cert.pem"
echo "key : $OUT/client-key.pem"
openssl x509 -in client-cert.pem -noout -subject -dates
printf 'key matches cert: '
[ "$(openssl x509 -in client-cert.pem -noout -pubkey | openssl md5)" = \
  "$(openssl pkey -in client-key.pem -pubout | openssl md5)" ] && echo yes || echo NO
