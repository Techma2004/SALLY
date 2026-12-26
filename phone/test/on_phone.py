"""Taps through the real app on an emulator, against the pretend Mika.

    python3 phone/test/on_phone.py sally.apk

Needs adb and one running emulator. "adb reverse" makes the pretend Mika on
this computer answer on the emulator's own 127.0.0.1, where the app looks.
"""

import sys
import threading
import time

from emulator import APP, adb, fields, give, hide_keyboard, launch, log_is_clean, picture, screen, see, shell, tap, write
from stand_in import KEY, Mika

mika = Mika()
threading.Thread(target=mika.serve_forever, daemon=True).start()
adb("reverse", "tcp:8765", "tcp:8765")
shell("settings put system screen_off_timeout 1800000")
adb("logcat", "-c")
adb("install", "-r", sys.argv[1])

launch()
see("What should we get done?", 90)
picture("1-start")

give("Good morning")
see("no AI model")
picture("2-no-model")

tap("Connect Mika")
see("Other ways to connect")
picture("3-connect")
key = len(fields()) - 1
write(key, "wrong-key-000")
hide_keyboard()
tap("Test and connect")
see("accept the access token")
_, x, y, _ = fields()[key]
shell(f"input tap {x} {y}")
shell("input keyevent 123 " + " ".join(["67"] * 20))
shell(f"input text '{KEY}'")
hide_keyboard()
tap("Test and connect")
see("Connected to Mika")
picture("4-connected")
shell("input keyevent 4")
time.sleep(1)

give("/task Find the news")
if any("allow" in item[0].lower() and "notif" in item[0].lower() for item in screen()):
    tap("Allow", exact=True)
see("Here is what I found")
assert len(mika.starts) == 1, mika.starts
picture("5-result")

give("/task Send Ada a message that I am late")
see("reach another person")
picture("6-asks-first")
time.sleep(3)
assert len(mika.starts) == 1, "It started before the answer"
tap("Allow once")
end = time.time() + 30
while len(mika.starts) < 2 and time.time() < end:
    time.sleep(0.3)
assert "allowed this job once" in mika.starts[1], mika.starts

give("/task Look and ask me")
see("Which one do you mean?")
picture("7-question")
tap("The second", last=True)
end = time.time() + 20
while not mika.answers and time.time() < end:
    time.sleep(0.3)
assert mika.answers == ["The second"], mika.answers

# In the background: Sally goes on, and says when she needs you.
give("/task Look slow and ask later")
see("Working")
shell("input keyevent 3")
end = time.time() + 40
while "Sally needs you" not in shell("dumpsys notification --noredact") and time.time() < end:
    time.sleep(1)
notices = shell("dumpsys notification --noredact")
assert "Sally needs you" in notices, "No notification"
assert "Sally is following your jobs" in notices, "Not kept running"
shell("cmd statusbar expand-notifications")
time.sleep(1.5)
picture("8-notification")
shell("cmd statusbar collapse")

# Android closes the app. Afterwards it asks about the same job.
started = len(mika.starts)
shell(f"am force-stop {APP}")
time.sleep(1)
launch()
see("Which one do you mean?", 60)
assert len(mika.starts) == started, "The job was sent twice"
tap("The first", last=True)

# Mika goes away, and comes back.
give("/task Find something slow")
see("Working")
adb("reverse", "--remove", "tcp:8765")
see("Not sure", 60)
picture("9-lost")
adb("reverse", "tcp:8765", "tcp:8765")
tap("Check again")
end = time.time() + 40
while sum("Find something slow" in goal for goal in mika.starts) != 1 or len(
    [task for task in mika.tasks.values() if task["status"] == "running"]
) > 0:
    assert time.time() < end, "The slow job never ended"
    time.sleep(1)
assert len(mika.starts) == started + 1, "The job was sent twice"

tap("Tasks", last=True)
time.sleep(1.5)
picture("10-tasks")
shell("cmd uimode night yes")
time.sleep(2)
picture("11-tasks-dark")

log_is_clean(KEY, "wrong-key-000")
files = shell(f"run-as {APP} ls 2>&1", check=False)
assert "not debuggable" in files, files
print(f"All good. Jobs Mika got: {len(mika.starts)}")
