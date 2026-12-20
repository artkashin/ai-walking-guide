"""Verify the update path on a disposable Android emulator without personal data."""
import re
import subprocess
import time
from xml.etree import ElementTree

APP = "com.artkashin.aiwalkingguide"


def adb(*args):
    return subprocess.check_output(["adb", *args], text=True, timeout=100)


def find(label, tap=False):
    for _ in range(10):
        adb("shell", "uiautomator", "dump", "/sdcard/ui.xml")
        root = ElementTree.fromstring(adb("exec-out", "cat", "/sdcard/ui.xml"))
        labels = []
        for element in root.iter():
            value = element.get("content-desc") or element.get("text") or ""
            labels.append(value)
            if label in value:
                if tap:
                    a, b, c, d = map(int, re.findall(r"\d+", element.get("bounds")))
                    adb("shell", "input", "tap", str((a+c)//2), str((b+d)//2))
                print("Verified", label, flush=True)
                return
        time.sleep(1)
    raise RuntimeError((label, [s for s in labels if s][:30]))


def start():
    print(adb("shell", "am", "start", "-W", "-n", APP + "/.MainActivity"))
    find("Ещё", tap=True)


print(adb("install", "old/app-debug.apk"))
start()
adb("shell", "am", "force-stop", APP)
adb("shell", "run-as", APP, "mkdir", "-p", "files")
adb("shell", "run-as", APP, "touch", "files/update-proof")
print(adb("install", "-r", "new/ai-walking-guide-live.apk"))
start()
print(adb("shell", "run-as", APP, "ls", "files/update-proof"))
find("GPT-Live", tap=True)
find("Прогулка в прямом эфире")
find("Одноразовый код")
for permission in ("CAMERA", "RECORD_AUDIO"):
    assert "android.permission." + permission + ": granted=true" not in adb("shell", "dumpsys", "package", APP)
print("PASS: main 115 updated in place. App data marker preserved, Live screen opened with no media permissions.")
