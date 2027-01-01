"""Makes web/src/emoji.json from the npm package emojibase-data (MIT).

    npm pack emojibase-data && tar xzf emojibase-data-*.tgz
    python3 phone/web/list_emoji.py package
"""

import json
import sys
from pathlib import Path

HOME = Path(sys.argv[1])
# Older phones show a box for anything newer.
NEWEST = 14
GROUPS = [
    ("Smileys", [0]), ("People", [1]), ("Animals and nature", [3]), ("Food and drink", [4]), ("Travel and places", [5]),
    ("Activities", [6]), ("Objects", [7]), ("Symbols", [8]), ("Flags", [9]),
]

groups = {number: at for at, (_, numbers) in enumerate(GROUPS) for number in numbers}
lists = [[] for _ in GROUPS]
for item in sorted(json.loads((HOME / "en/data.json").read_text()), key=lambda item: item.get("order", 0)):
    if item.get("group") in groups and item["version"] <= NEWEST:
        words = " ".join(dict.fromkeys([item["label"], *item.get("tags", [])]))
        lists[groups[item["group"]]].append([item["emoji"], words])

version = json.loads((HOME / "package.json").read_text())["version"]
out = Path(__file__).parents[2] / "web/src/emoji.json"
out.write_text(
    json.dumps(
        {
            "from": f"emojibase-data {version}", "licence": (HOME / "LICENSE").read_text().strip(),
            "groups": [{"name": name, "emojis": found} for (name, _), found in zip(GROUPS, lists)],
        },
        ensure_ascii=False, separators=(",", ":"),
    ) + "\n"
)
print(sum(map(len, lists)), "emojis,", out.stat().st_size, "bytes")
