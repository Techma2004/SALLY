"""What people read and phones look up about a version.

describe.py sally.apk    writes the update.json that the app reads
describe.py --page       writes the text of the release page
"""

import hashlib
import json
import os
import re
import subprocess
import sys
from pathlib import Path

here = Path(__file__).parent
notes = json.loads((here / "notes.json").read_text())


def lines(note):
    """One version's notes in one list, for apps from before 0.5.0."""
    return note["added"] + [f"Fixed: {line}" for line in note["fixed"]] + [note["untried"]]


def page():
    parts = [(here / "release-notes.md").read_text().strip(), "## What's new"]
    for note in notes:
        parts.append(f"### {note['version']}")
        for title in ("added", "fixed"):
            if note[title]:
                parts.append(f"**{title.capitalize()}**\n\n" + "\n".join(f"- {line}" for line in note[title]))
        parts.append(f"_{note['untried']}_")
    return "\n\n".join(parts)


def update(apk):
    aapt = Path(os.environ["ANDROID_HOME"]) / "build-tools" / "35.0.0" / "aapt2"
    facts = subprocess.check_output([aapt, "dump", "badging", apk], text=True)
    code, version = re.search(r"versionCode='(\d+)' versionName='([\d.]+)'", facts).groups()
    data = apk.read_bytes()
    note = next((one for one in notes if one["version"] == version), None)
    return json.dumps({
        "code": int(code),
        "version": version,
        "file": f"sally-{version}.apk",
        "size": len(data),
        "sha256": hashlib.sha256(data).hexdigest(),
        "news": lines(note) if note else [],
        "notes": notes,
    }, indent=2, ensure_ascii=False)


print(page() if sys.argv[1] == "--page" else update(Path(sys.argv[1])))
