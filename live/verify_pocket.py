"""Verify background audio on a disposable Android emulator without personal data."""
import re
import subprocess
import time
from xml.etree import ElementTree

APP = "com.artkashin.aiwalkingguide"


def adb(*args):
    return subprocess.check_output(["adb", *args], text=True, timeout=100)


def ui_dump():
    # A cold emulator can take a few seconds to expose its accessibility tree.
    for _ in range(5):
        adb("shell", "rm", "-f", "/sdcard/ui.xml")
        try:
            adb("shell", "uiautomator", "dump", "/sdcard/ui.xml")
            xml = adb("exec-out", "cat", "/sdcard/ui.xml")
            ElementTree.fromstring(xml)
            return xml
        except (ElementTree.ParseError, subprocess.CalledProcessError):
            time.sleep(1)
    raise RuntimeError("UI Automator failed to return an XML hierarchy")


def find(label, tap=False):
    for _ in range(7):
        root = ElementTree.fromstring(ui_dump())
        labels = []
        for element in root.iter():
            value = element.get("content-desc") or element.get("text") or ""
            labels.append(value)
            if (label.casefold() in value.casefold() or label == element.get("class")
                    or label == element.get("resource-id")):
                if tap:
                    a, b, c, d = map(int, re.findall(r"\d+", element.get("bounds")))
                    adb("shell", "input", "tap", str((a+c)//2), str((b+d)//2))
                print("Verified", label, flush=True)
                return element
        time.sleep(1)
    raise RuntimeError((label, [s for s in labels if s][:30]))


def start():
    print(adb("shell", "am", "start", "-W", "-n", APP + "/.MainActivity"))
    find("Ещё", tap=True)


adb("shell", "wm", "size", "1080x2620")
adb("shell", "wm", "density", "320")
print(adb("install", "fixture/test.apk"))
for permission in ["RECORD_AUDIO", "POST_NOTIFICATIONS", "CAMERA"]:
    adb("shell", "pm", "grant", APP, "android.permission." + permission)
start()
find("GPT-Live", tap=True)
find("Согласен на платный", tap=True)
find("Ввести ключ", tap=True)
find("android.widget.EditText", tap=True)
adb("shell", "input", "text", "sk-only-a-local-fixture-never-used")
if "mInputShown=true" in adb("shell", "dumpsys", "input_method"):
    adb("shell", "input", "keyevent", "KEYCODE_BACK")
    time.sleep(0.7)
find("android:id/button1", tap=True)
find("Гид слушает")
service = APP + "/.LiveAudioService"
def foreground():
    return "isForeground=true" in adb("shell", "dumpsys", "activity", "services", service)


assert foreground()
print("PASS: audio service promoted before local peer connected.")
adb("shell", "input", "keyevent", "KEYCODE_SLEEP")
time.sleep(34)
assert "mWakefulness=Asleep" in adb("shell", "dumpsys", "power")
assert foreground()
adb("shell", "input", "keyevent", "KEYCODE_WAKEUP")
adb("shell", "wm", "dismiss-keyguard")
report=find("POCKET_OK")
print("PASS: screen off audio packets and autonomous prompts", report.get("text"), report.get("content-desc"))
try:
    adb("shell", "cmd", "thermalservice", "override-status", "3")
    find("Сильный нагрев")
    time.sleep(1)
    assert not foreground()
    print("PASS: severe thermal status stopped the call and foreground service.")
finally:
    adb("shell", "cmd", "thermalservice", "reset")
print(adb("uninstall", APP))
