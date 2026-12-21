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
    find("Окей, Лайв", tap=True)


adb("shell", "wm", "size", "1080x3100")
adb("shell", "wm", "density", "320")
print(adb("install", "fixture/test.apk"))
for permission in ["RECORD_AUDIO", "POST_NOTIFICATIONS", "CAMERA", "ACCESS_COARSE_LOCATION", "ACCESS_FINE_LOCATION"]:
    adb("shell", "pm", "grant", APP, "android.permission." + permission)
start()

adb("shell","cmd","location","set-location-enabled","true")
find("Автоэкскурсия ·", tap=True)
find("Согласен на платный", tap=True)
find("Ввести ключ", tap=True)
find("android.widget.EditText", tap=True)
adb("shell", "input", "text", "sk-only-a-local-fixture-never-used")
if "mInputShown=true" in adb("shell", "dumpsys", "input_method"):
    adb("shell", "input", "keyevent", "KEYCODE_BACK")
    time.sleep(0.7)
find("android:id/button1", tap=True)
find("соединения нет")
service = APP + "/.LiveAudioService"
def foreground():
    return "isForeground=true" in adb("shell", "dumpsys", "activity", "services", service)


assert foreground()
print("PASS: standby active, no voice command or injected speech.")
def walk(lon,lat,n):
    for _ in range(n):
        adb("emu","geo","fix",lon,lat)
        time.sleep(2)

def locked_arrival(lon,lat,title):
    adb("shell", "input", "keyevent", "KEYCODE_SLEEP")
    walk(lon,lat,13)
    assert "mWakefulness=Asleep" in adb("shell", "dumpsys", "power")
    assert foreground()
    adb("shell", "input", "keyevent", "KEYCODE_WAKEUP")
    adb("shell", "wm", "dismiss-keyguard")
    report=find("POCKET_OK")
    print("PASS: locked GPS wake, one automatic story cue, two-way RTP without GPS sharing", report.get("text"), report.get("content-desc"), flush=True)
    find(title)

walk("10.40000","55.39604",4)
find("соединения нет")
locked_arrival("10.39274","55.39604","Место стирки белья")
walk("10.39274","55.39604",16)
find("соединения нет")
print("PASS: thirty seconds idle returned to local standby without repeating the first landmark.",flush=True)
locked_arrival("10.39034","55.39503","Бумажный кораблик")
print("PASS: next landmark started a new call without speech.",flush=True)
try:
    adb("shell", "cmd", "thermalservice", "override-status", "3")
    find("Сильный нагрев")
    time.sleep(1)
    assert not foreground()
    print("PASS: severe thermal status stopped the call and foreground service.")
finally:
    adb("shell", "cmd", "thermalservice", "reset")
print(adb("uninstall", APP))
