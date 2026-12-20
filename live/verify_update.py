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
            if label in value or label == element.get("class"):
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


adb("shell", "wm", "size", "1080x2340")
adb("shell", "wm", "density", "320")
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

# Exercise the real WebView/Android bridge against a disposable local-only endpoint.
# No project key, OpenAI connection, or actual microphone input is used.
from http.server import BaseHTTPRequestHandler, HTTPServer
import json
import threading

received = threading.Event()


class Mock(BaseHTTPRequestHandler):
    def do_POST(self):
        offer = json.loads(self.rfile.read(int(self.headers["Content-Length"])))["sdp"]
        if (self.path == "/session" and self.headers.get("Authorization") == "Bearer emulatorcode1234"
                and "m=audio " in offer and "m=application " in offer):
            received.set()
        self.send_response(401)
        self.send_header("Content-Length", "0")
        self.end_headers()


with HTTPServer(("127.0.0.1", 8787), Mock) as server:
    threading.Thread(target=server.serve_forever, daemon=True).start()
    adb("reverse", "tcp:8787", "tcp:8787")
    adb("shell", "pm", "grant", APP, "android.permission.RECORD_AUDIO")
    find("android.widget.EditText", tap=True)
    adb("shell", "input", "text", "emulatorcode1234")
    if "mInputShown=true" in adb("shell", "dumpsys", "input_method"):
        adb("shell", "input", "keyevent", "KEYCODE_BACK")
    find("Согласен на платный", tap=True)
    find("Начать ·", tap=True)
    find("Код неверный")
    assert received.is_set()
    print("PASS: Android WebView sent WebRTC offer over adb reverse, rejected invalid code and stayed offline.")
    adb("reverse", "--remove", "tcp:8787")
    server.shutdown()
