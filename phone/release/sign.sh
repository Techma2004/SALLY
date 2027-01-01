#!/bin/bash
# phone/release/sign.sh key.pem unsigned.apk signed.apk
# The key file holds the private key and its certificate, as make-key.sh writes it.
set -euo pipefail
umask 077
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
openssl pkcs8 -topk8 -nocrypt -in "$1" -outform DER -out "$work/key.pk8"
openssl x509 -in "$1" -out "$work/cert.pem"
tools="$ANDROID_HOME/build-tools/35.0.0"
"$tools/apksigner" sign --key "$work/key.pk8" --cert "$work/cert.pem" --out "$3" "$2"
"$tools/apksigner" verify --print-certs "$3" | grep "certificate SHA-256"
