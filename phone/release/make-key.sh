#!/bin/sh
# Makes Sally's lasting signing key: one file, sally-signing.pem, in this folder.
# Only the owner of the repository runs this, once. See README.md beside it.
set -eu
umask 077
[ ! -e sally-signing.pem ] || { echo "sally-signing.pem is already here. Keep it."; exit 1; }
MSYS_NO_PATHCONV=1 openssl req -x509 -newkey ec -pkeyopt ec_paramgen_curve:P-256 -nodes -sha256 -days 18250 \
  -subj "/CN=Sally" -keyout sally-signing.pem -out sally-cert.tmp 2>/dev/null
cat sally-cert.tmp >> sally-signing.pem
rm sally-cert.tmp
echo "Made sally-signing.pem. Keep it secret, and keep two copies."
