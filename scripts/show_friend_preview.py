"""Show the real Android friend screen with fictional fixture photos on PhotoFriends_UI."""
import argparse
import os
from pathlib import Path
import re
import struct
import subprocess
import time
import xml.etree.ElementTree as ET

project = Path(__file__).resolve().parents[1]
parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("--serial", default="emulator-5580")
args = parser.parse_args()
if not re.fullmatch(r"emulator-\d+", args.serial):
    parser.error("Choose the isolated Android emulator.")
adb = [str(Path(os.environ["ANDROID_HOME"]) / "platform-tools/adb"), "-s", args.serial]
package = "org.jeelunbound.photofriends"

def run(*arguments, timeout=30):
    return subprocess.check_output([*adb, *arguments], timeout=timeout)

def nodes():
    run("shell", "uiautomator", "dump", "/sdcard/photo-mitra-ui.xml")
    return ET.fromstring(run("exec-out", "cat", "/sdcard/photo-mitra-ui.xml")).iter("node")

def find(test, timeout=20):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        for node in nodes():
            if test(node):
                return node
    return None

def tap(node):
    left, top, right, bottom = map(int, re.findall(r"\d+", node.get("bounds")))
    run("shell", "input", "tap", str((left + right) // 2), str((top + bottom) // 2))

def start():
    run("shell", "am", "start", "-S", "-W", "-n", package + "/.MainActivity")
    tab = find(lambda x: x.get("resource-id") == package + ":id/people_tab")
    if tab is None:
        raise RuntimeError("People tab missing")
    tap(tab)

def fixture_row():
    return find(lambda x: x.get("text", "").startswith("John · test portrait\n"), 5)

def detail():
    props = list(nodes())
    if not any(x.get("text") == "John · test portrait" for x in props):
        row = fixture_row()
        if row is None:
            raise RuntimeError("Fixture friend missing")
        tap(row)
    if find(lambda x: x.get("text") in ("Send 3 photos", "3 pending photos")) is None:
        raise RuntimeError("Expected all three real matched photos")

def capture(name, landscape):
    deadline = time.monotonic() + 25
    while time.monotonic() < deadline:
        visible = list(nodes())
        grid = any(x.get("resource-id") == package + ":id/friend_photo_preview" for x in visible)
        send = any(x.get("text") == "Send 3 photos" for x in visible)
        png = run("exec-out", "screencap", "-p")
        if not png.startswith(b"\x89PNG\r\n\x1a\n"):
            continue
        width, height = struct.unpack(">II", png[16:24])
        if grid and send and (width > height) == landscape:
            break
    else:
        raise RuntimeError("Native photo grid and Send button did not settle in the requested orientation")
    (project / "docs/screenshots" / (name + ".png")).write_bytes(png)
    print("Captured " + name, flush=True)

if run("emu", "avd", "name").decode().splitlines()[0] != "PhotoFriends_UI":
    raise RuntimeError("Wrong emulator")
for path in ["debug/androidApp-debug.apk", "androidTest/debug/androidApp-debug-androidTest.apk"]:
    run("install", "-r", str(project / "androidApp/build/outputs/apk" / path))
run("shell", "wm", "size", "reset")
run("shell", "wm", "density", "reset")
run("shell", "wm", "fixed-to-user-rotation", "enabled")
run("shell", "settings", "put", "system", "font_scale", "1.0")
run("shell", "wm", "user-rotation", "lock", "0")
run("shell", "cmd", "uimode", "night", "no")
run("shell", "input", "keyevent", "KEYCODE_WAKEUP")
run("shell", "wm", "dismiss-keyguard")
start()
if fixture_row() is None:
    result = run("shell", "am", "instrument", "-w", "-e", "class", package + ".FriendSharingJourneyTest#matchedFriendPhotosCanBeReviewedSharedAndRestored",
                 "-e", "keepSyntheticPreview", "true", package + ".test/androidx.test.runner.AndroidJUnitRunner", timeout=180)
    if b"OK (1 test)" not in result:
        raise RuntimeError(result.decode(errors="replace")[-1800:])
    start()
detail()
capture("friend-inbox-light", False)
try:
    run("shell", "cmd", "uimode", "night", "yes")
    start()
    detail()
    capture("friend-inbox-dark", False)
    run("shell", "cmd", "uimode", "night", "no")
    run("shell", "settings", "put", "system", "font_scale", "2.0")
    run("shell", "wm", "user-rotation", "lock", "1")
    start()
    detail()
    capture("friend-inbox-large-landscape", True)
finally:
    run("shell", "settings", "put", "system", "font_scale", "1.0")
    run("shell", "cmd", "uimode", "night", "no")
    run("shell", "wm", "user-rotation", "lock", "0")
    run("shell", "wm", "fixed-to-user-rotation", "enabled")
    start()
    detail()
