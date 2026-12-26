"""Updates the app from inside the app, and checks that everything is still there.

    python3 phone/test/on_phone_update.py old.apk new.apk impostor.apk

Run it after on_phone.py, which leaves chats, jobs and a connected Mika in the
old app. All three were built to look for updates at 127.0.0.1:8770. The
impostor is the new version, signed by somebody else.
"""

import functools
import http.server
import json
import subprocess
import sys
import tempfile
import threading
import time
from pathlib import Path

from emulator import APP, adb, back, launch, log_is_clean, picture, screen, see, settings, shell, tap
from stand_in import KEY, Mika
from stand_in_model import KEY as MODEL_KEY

OLD, NEW, IMPOSTOR = map(Path, sys.argv[1:4])
DESCRIBE = Path(__file__).parents[1] / "release" / "describe.py"
VERSION = json.loads(subprocess.check_output([sys.executable, DESCRIBE, NEW]))["version"]
site = Path(tempfile.mkdtemp())


class Quiet(http.server.SimpleHTTPRequestHandler):
    asked = []

    def log_message(self, *args):
        self.asked.append(dict(self.headers))


def offer(apk, **changes):
    told = json.loads(subprocess.check_output([sys.executable, DESCRIBE, NEW]))
    told["sha256"] = subprocess.check_output(["sha256sum", apk], text=True).split()[0]
    told["size"] = apk.stat().st_size
    (site / told["file"]).write_bytes(apk.read_bytes())
    (site / "update.json").write_text(json.dumps(told | changes))


def installed():
    return shell(f"dumpsys package {APP} | grep versionName").strip().split("=")[1]


mika = Mika()
threading.Thread(target=mika.serve_forever, daemon=True).start()
web = http.server.ThreadingHTTPServer(("127.0.0.1", 8770), functools.partial(Quiet, directory=site))
threading.Thread(target=web.serve_forever, daemon=True).start()
adb("reverse", "tcp:8765", "tcp:8765")
shell("cmd uimode night no")
was = installed()
assert was != VERSION
shell(f"am force-stop {APP}")
adb("logcat", "-c")
launch()
see("Find something slow")

# No connection, a damaged file, and somebody else's app.
settings("App updates")
see(f"You have Sally {was}")
tap("Check for updates")
see("can't reach the update page")
adb("reverse", "tcp:8770", "tcp:8770")
offer(NEW, sha256="0" * 64)
tap("Check for updates")
see(f"Sally {VERSION} is here")
picture("u1-found")
tap("Download,")
see("arrived damaged")
offer(IMPOSTOR)
tap("Check for updates")
tap("Download,")
see("isn't signed with Sally's own key")
picture("u2-impostor")

# The real one. Android asks for the right to install once, then each time.
offer(NEW)
tap("Check for updates")
tap("Download,")
see("Downloaded and checked")
picture("u3-ready")
shell(f"appops set {APP} REQUEST_INSTALL_PACKAGES deny")
tap("Install", exact=True)
see("Allow from this source")
picture("u4-allow")
back()
see("tap Install again")
shell(f"appops set {APP} REQUEST_INSTALL_PACKAGES allow")
tap("Install", exact=True)
see("update this app", 40)
picture("u5-android-asks")
assert installed() == was, "It installed before Android asked"
tap("Cancel", exact=True)
see("waits here")
tap("Install", exact=True)
see("update this app", 40)
tap("Update", exact=True)
end = time.time() + 90
while installed() != VERSION:
    assert time.time() < end, "The update never went in"
    time.sleep(1)
time.sleep(3)
for request in Quiet.asked:
    assert request.get("User-Agent") == "Sally", request

# Everything is still there, and Mika and the model are still connected.
launch()
see("Find something slow", 90)
settings("App updates")
see(f"You have Sally {VERSION}")
tap("Check for updates")
see("You have the newest version")
back()
tap("Settings", exact=True)
see("pretend-big at 127.0.0.1")
back()
tap("Workers", last=True)
tap("Connection")
tap("Test connection")
see("stand-in answers")
back()
tap("Tasks", last=True)
see("Send Ada a message")
picture("u6-after")

# Android refuses to go back to the older version.
refused = subprocess.run(["adb", "install", "-r", OLD], capture_output=True, text=True)
assert "INSTALL_FAILED_VERSION_DOWNGRADE" in refused.stdout + refused.stderr, refused

# A copy in a file, and back again after the app was emptied.
tap("Chat", last=True, exact=True)
settings("Backup")
tap("Save a copy")
see("sally-", 40)
picture("u7-file")
tap("Save", exact=True)
see("Saved. Keep the file", 40)
copies = shell("find /sdcard/Download -name 'sally-*.json'").split()
assert copies, "No file"
text = shell(f"cat '{copies[0]}'")
assert "Send Ada a message" in text and KEY not in text and MODEL_KEY not in text
shell(f"pm clear {APP}")
launch()
see("What should we get done?", 90)
settings("Backup")
tap("Bring back a copy")
tap("Choose the file")
time.sleep(2)
if not any("sally-" in item[0] for item in screen()):
    tap("Show roots")
    tap("Downloads", last=True)
tap("sally-")
see("Find something slow", 60)
settings("App updates")
picture("u8-back")
log_is_clean(KEY, MODEL_KEY)
print(f"Updated {was} to {VERSION}, and everything was still there.")
