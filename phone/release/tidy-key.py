"""Writes the key from $KEY to a file, however it was pasted: tidy-key.py key.pem

A phone can lose line breaks or add some while copying. Says what is wrong
without ever showing the key.
"""

import os
import re
import subprocess
import sys

HELP = "Paste the whole of sally-signing.pem, from the first -----BEGIN line to the last -----END line."


def stop(why):
    sys.exit(f"::error::SALLY_SIGNING_KEY {why} {HELP}")


def openssl(*words):
    done = subprocess.run(["openssl", *words], capture_output=True)
    return done.stdout if done.returncode == 0 else None


text = os.environ.get("KEY", "")
if not text.strip():
    stop("is missing from the phone-release environment.")

found = re.findall(r"-----BEGIN ([A-Z ]+)-----(.*?)-----END \1-----", text, re.S)
parts = {name.strip(): re.sub(r"\s+", "", body) for name, body in found}
if set(parts) != {"PRIVATE KEY", "CERTIFICATE"}:
    stop("doesn't hold one private key and one certificate.")

path = sys.argv[1]
with open(os.open(path, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600), "w") as out:
    for name, body in parts.items():
        lines = "\n".join(body[at:at + 64] for at in range(0, len(body), 64))
        out.write(f"-----BEGIN {name}-----\n{lines}\n-----END {name}-----\n")

mine = openssl("pkey", "-in", path, "-pubout")
theirs = openssl("x509", "-in", path, "-noout", "-pubkey")
if not mine or not theirs:
    os.remove(path)
    stop("is damaged, so a part may be missing.")
if mine != theirs:
    os.remove(path)
    stop("holds a private key and a certificate that don't belong together.")
print("The signing key is whole.")
