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


adb("shell", "wm", "size", "1080x2620")
adb("shell", "wm", "density", "320")
print(adb("install", "fixture/test.apk"))
for permission in ["RECORD_AUDIO", "POST_NOTIFICATIONS", "CAMERA", "ACCESS_COARSE_LOCATION", "ACCESS_FINE_LOCATION"]:
    adb("shell", "pm", "grant", APP, "android.permission." + permission)
start()

adb("shell","cmd","location","set-location-enabled","true")
find("Передавать GPT-Live координаты GPS", tap=True)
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
print("PASS: standby microphone active before synthetic command.")
adb("shell", "input", "keyevent", "KEYCODE_SLEEP")
for _ in range(13):
    time.sleep(2)
    adb("emu","geo","fix","10.39274","55.39604")
assert "mWakefulness=Asleep" in adb("shell", "dumpsys", "power")
assert foreground()
adb("shell", "input", "keyevent", "KEYCODE_WAKEUP")
adb("shell", "wm", "dismiss-keyguard")
report=find("POCKET_OK")
print("PASS: voice wake with screen off, RTP audio and local landmark response", report.get("text"), report.get("content-desc"))
find("Бумажный кораблик")
find("GPS · ±")
print("PASS: user-enabled live GPS on a locked emulator.")
time.sleep(17)
find("соединения нет")
print("PASS: thirty seconds idle returned to local standby.")
try:
    adb("shell", "cmd", "thermalservice", "override-status", "3")
    find("Сильный нагрев")
    time.sleep(1)
    assert not foreground()
    print("PASS: severe thermal status stopped the call and foreground service.")
finally:
    adb("shell", "cmd", "thermalservice", "reset")
print(adb("uninstall", APP))
