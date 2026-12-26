"""Taps and looks on a running emulator, with nothing but adb."""

import re
import subprocess
import time
import xml.etree.ElementTree as ET
from pathlib import Path

APP = "app.sally.station"
PICTURES = Path("pictures")


def adb(*args, check=True):
    done = subprocess.run(["adb", *args], capture_output=True, timeout=120)
    if check and done.returncode:
        raise RuntimeError(f"adb {args}: {done.stderr.decode()}{done.stdout.decode()}")
    return done.stdout


def shell(command, check=True):
    return adb("shell", command, check=check).decode()


def screen():
    """What's on the screen: (text, x, y) for each thing that has words."""
    for _ in range(4):
        shell("uiautomator dump /sdcard/ui.xml", check=False)
        try:
            tree = ET.fromstring(shell("cat /sdcard/ui.xml", check=False))
            break
        except ET.ParseError:
            time.sleep(1)
    else:
        return []
    found = []
    for node in tree.iter("node"):
        x1, y1, x2, y2 = map(int, re.findall(r"-?\d+", node.get("bounds")))
        words = node.get("text") or node.get("content-desc") or ""
        kind = node.get("class", "")
        if x2 > x1 and y2 > y1 and (words or "EditText" in kind):
            found.append((words, (x1 + x2) // 2, (y1 + y2) // 2, kind))
    return found


def see(words, seconds=30):
    end = time.time() + seconds
    while True:
        now = screen()
        for item in now:
            if words.lower() in item[0].lower():
                return item
        if time.time() > end:
            picture("missing")
            raise AssertionError(f"Never saw {words!r}. On the screen: {[item[0] for item in now]}")
        time.sleep(0.5)


def tap(words, exact=False, last=False):
    see(words)
    items = [item for item in screen() if (item[0].lower() == words.lower() if exact else words.lower() in item[0].lower())]
    buttons = [item for item in items if "Button" in item[3]] or items
    _, x, y, _ = buttons[-1 if last else 0]
    shell(f"input tap {x} {y}")
    time.sleep(0.8)


def fields():
    return [item for item in screen() if "EditText" in item[3]]


def write(at, text):
    _, x, y, _ = fields()[at]
    shell(f"input tap {x} {y}")
    time.sleep(1)
    shell(f"input text '{text.replace(' ', '%s')}'")
    time.sleep(0.6)


def under(label):
    """Where the field below these words is."""
    see(label)
    y = next(y for words, _, y, _ in screen() if words == label)
    for _, x, below, _ in fields():
        if below > y:
            return x, below
    raise AssertionError(f"No field under {label!r}")


def fill(label, text):
    x, y = under(label)
    shell(f"input tap {x} {y}")
    time.sleep(1)
    shell("input keyevent 123 " + " ".join(["67"] * 50))
    shell(f"input text '{text}'")
    hide_keyboard()


def pick(at, option):
    """Chooses from the nth list on the screen. Android shows its choices in a window of its own."""
    _, x, y, _ = [item for item in screen() if "Spinner" in item[3]][at]
    shell(f"input tap {x} {y}")
    time.sleep(1.5)
    for _ in range(12):
        if any(item[0] == option for item in screen()):
            return tap(option, exact=True, last=True)
        shell("input swipe 540 1700 540 700 300")
        time.sleep(1)
    picture("missing")
    raise AssertionError(f"No {option!r} in the list")


def settings(page):
    """Opens a page in Settings. The drawer may still be open from the last time."""
    if any("Open your channels" in item[0] for item in screen()):
        tap("Open your channels")
    tap("Settings", exact=True)
    tap(page)


def back():
    shell("input keyevent 4")
    time.sleep(1)


def hide_keyboard():
    if "mInputShown=true" in shell("dumpsys input_method"):
        shell("input keyevent 4")
        time.sleep(0.8)


def picture(name):
    PICTURES.mkdir(parents=True, exist_ok=True)
    (PICTURES / f"{name}.png").write_bytes(adb("exec-out", "screencap", "-p"))


def launch():
    shell(f"am start -W -n {APP}/.MainActivity")


def give(text):
    write(0, text)
    tap("Send message")
    hide_keyboard()


def log_is_clean(*secrets):
    log = adb("logcat", "-d").decode(errors="replace")
    for secret in secrets:
        assert secret not in log.replace("input text", ""), "A key is in the log"
    crashes = [line for line in log.splitlines() if "FATAL EXCEPTION" in line or (APP in line and "ANR in" in line)]
    assert not crashes, crashes
    page = [line for line in log.splitlines() if "chromium" in line and "CONSOLE" in line and "rror" in line]
    assert not page, page
