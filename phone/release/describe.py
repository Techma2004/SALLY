"""Writes the update.json that the app reads: describe.py sally.apk"""

import hashlib
import json
import os
import re
import subprocess
import sys
from pathlib import Path

apk = Path(sys.argv[1])
aapt = Path(os.environ["ANDROID_HOME"]) / "build-tools" / "35.0.0" / "aapt2"
facts = subprocess.check_output([aapt, "dump", "badging", apk], text=True)
code, version = re.search(r"versionCode='(\d+)' versionName='([\d.]+)'", facts).groups()
data = apk.read_bytes()
news = (Path(__file__).parents[1] / "whats-new.txt").read_text().splitlines()

print(json.dumps({
    "code": int(code),
    "version": version,
    "file": f"sally-{version}.apk",
    "size": len(data),
    "sha256": hashlib.sha256(data).hexdigest(),
    "news": [line for line in news if line.strip()],
}, indent=2))
