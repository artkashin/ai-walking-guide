"""Verify the update path on a disposable Android emulator without personal data."""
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


adb("shell", "wm", "size", "1080x3100")
adb("shell", "wm", "density", "320")
print(adb("install", "old/app-debug.apk"))
start()
adb("shell", "am", "force-stop", APP)
adb("shell", "run-as", APP, "mkdir", "-p", "files")
adb("shell", "run-as", APP, "touch", "files/update-proof")
# A disposable emulator only. Block Internet before using the synthetic project-key fixture.
adb("shell", "cmd", "connectivity", "airplane-mode", "enable")
adb("shell", "svc", "wifi", "disable")
assert adb("shell", "settings", "get", "global", "airplane_mode_on").strip() == "1"
print(adb("install", "-r", "previous/ai-walking-guide-live-phone.apk"))
uid = adb("shell", "pm", "list", "packages", "-U", APP).strip()
print(adb("install", "-r", "new/ai-walking-guide-live-phone.apk"))
start()
assert uid and uid == adb("shell", "pm", "list", "packages", "-U", APP).strip()
assert not re.search(r"(?im)^\s*(?:pkg)?flags=\[[^\]]*DEBUGGABLE", adb("shell", "dumpsys", "package", APP))
find("GPT-Live", tap=True)
find("Окей, Лайв")
find("Ввести ключ")
for permission in ("CAMERA", "RECORD_AUDIO"):
    assert "android.permission." + permission + ": granted=true" not in adb("shell", "dumpsys", "package", APP)
print("PASS: main 115 and first Live phone build updated in place without USB pairing or media permission at launch.")
adb("shell", "pm", "grant", APP, "android.permission.POST_NOTIFICATIONS")
adb("shell", "pm", "grant", APP, "android.permission.RECORD_AUDIO")
find("Согласен на платный", tap=True)
find("Ввести ключ", tap=True)
field = find("android.widget.EditText", tap=True)
assert field.get("password") == "true"
adb("shell", "input", "text", "1234567890123456")
# Dismiss the IME first and press Back only while the native dialog is present.
def hide_ime():
    if "mInputShown=true" in adb("shell", "dumpsys", "input_method"):
        adb("shell", "input", "keyevent", "KEYCODE_BACK")
        time.sleep(0.6)


hide_ime()
find("android:id/button2", tap=True)
for attempt in range(3):
    xml = ui_dump()
    if 'class="android.widget.EditText"' not in xml:
        break
    adb("shell", "input", "keyevent", "KEYCODE_BACK")
find("Ввести ключ", tap=True)
field = find("android.widget.EditText", tap=True)
assert "•" not in field.get("text","") and "1234567890123456" not in field.get("text","")
print("PASS: cancelled native password field cleared.")
adb("shell", "input", "text", "sk-synthetic-placeholder-offline-only")
hide_ime()
for attempt in range(3):
    find("android:id/button1", tap=True)
    time.sleep(0.8)
    xml = ui_dump()
    if 'class="android.widget.EditText"' not in xml:
        break
    hide_ime()
find("соединения нет")
find("Выключить ожидание", tap=True)
find("Ключ сохранён на телефоне")
print("PASS: offline recognizer ready without a paid request.")
adb("shell", "am", "force-stop", APP)
# Only a synthetic key exists in this disposable emulator. Check the no-backup
# record through the signed debuggable main build, then re-install Live.
print(adb("install", "-r", "old/app-debug.apk"))
def record():
    return subprocess.check_output(["adb", "exec-out", "run-as", APP, "cat",
                                    "no_backup/live-project.enc"], timeout=30)


encrypted = record()
fixture = b"sk-synthetic-placeholder-offline-only"
assert len(encrypted) == len(fixture) + 12 + 16 and fixture not in encrypted
print("PASS: separate no-backup record contains no plaintext fixture.")
print(adb("install", "-r", "new/ai-walking-guide-live-phone.apk"))
start()
find("GPT-Live", tap=True)
find("Ключ сохранён на телефоне")
adb("shell", "pm", "grant", APP, "android.permission.POST_NOTIFICATIONS")
adb("shell", "pm", "grant", APP, "android.permission.RECORD_AUDIO")
find("Согласен на платный", tap=True)
find("Включить ожидание", tap=True)
find("соединения нет")
find("Выключить ожидание", tap=True)
print("PASS: saved key decrypted after process death and signed update without prompting.")
find("Удалить ключ", tap=True)
find("Удалить ключ с телефона")
find("android:id/button2", tap=True)
find("Ключ сохранён на телефоне")
find("Удалить ключ", tap=True)
find("android:id/button1", tap=True)
find("Ввести ключ")
adb("shell", "am", "force-stop", APP)
start()
find("GPT-Live", tap=True)
find("Ввести ключ")
assert "Ключ сохранён на телефоне" not in ui_dump()
adb("shell", "am", "force-stop", APP)
print(adb("install", "-r", "old/app-debug.apk"))
assert "live-project.enc" not in adb("shell", "run-as", APP, "ls", "no_backup")
print("PASS: cancelled deletion retained key, confirmed deletion survived restart.")
print(adb("shell", "run-as", APP, "ls", "files/update-proof"))
print("PASS: signed main 115 restored with data marker intact.")
