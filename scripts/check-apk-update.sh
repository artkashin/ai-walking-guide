#!/usr/bin/env bash
# Run only on a fresh CI emulator, never on a connected user phone.
set -euo pipefail
[[ "${GITHUB_ACTIONS:-}" == true ]]
serial=$(adb -e get-serialno)
[[ "$serial" =~ ^emulator-[0-9]+$ ]]
export ANDROID_SERIAL="$serial"
echo "Verifying update on $serial"
pkg=com.artkashin.aiwalkingguide
tools="$ANDROID_HOME/build-tools/35.0.0"
cert='567eee187a41bf0750b57390fe966dbde17d34c5af77454e955e8f549c07f116'
for apk in previous.apk next.apk; do
  "$tools/apksigner" verify --verbose --print-certs "$apk" | tee signer.txt
  grep -Fx "Signer #1 certificate SHA-256 digest: $cert" signer.txt
  "$tools/aapt" dump badging "$apk" > "$apk.txt"
  grep -F "package: name='$pkg'" "$apk.txt"
  sha256sum "$apk"
done
launch() {
  adb shell am start -W -n "$pkg/.MainActivity" | tee launch.txt
  grep -F 'Status: ok' launch.txt
  sleep 2
  adb shell pidof "$pkg"
  adb shell dumpsys package "$pkg" > installed.txt
  version=$(sed -n "s/^package: .*versionName='\([^']*\)'.*/\1/p" "$1.txt")
  test -n "$version"
  grep -F "versionName=$version" installed.txt
}
# The registration name is derived from the app-private installation UUID.
# Test it on an empty emulator. No ChatGPT login, token or account is required.
registration() {
  python3 - "${1:-registration}" <<'PY'
import sys
import re, subprocess, time, xml.etree.ElementTree as ET
def shell(*args):
    return subprocess.check_output(['adb','shell',*map(str,args)]).decode().strip()
def screen():
    for _ in range(5):
        time.sleep(0.7)
        if 'dumped to' in shell('uiautomator','dump','/sdcard/guide-settings.xml'):
            return ET.fromstring(shell('cat','/sdcard/guide-settings.xml'))
    raise RuntimeError('No UI hierarchy')
def tap(text):
    for _ in range(4):
        for node in screen().iter('node'):
            if text in (node.get('text'),node.get('content-desc')):
                x,y,r,b=map(int,re.findall(r'\d+',node.get('bounds')))
                shell('input','tap',(x+r)//2,(y+b)//2)
                return
    raise RuntimeError('Missing control '+text)
def capture(name):
    with open(name+'.png','wb') as out:
        subprocess.run(['adb','exec-out','screencap','-p'],stdout=out,check=True)
if sys.argv[1]=='walk':
    tap('Начать прогулку')
    raise SystemExit
home=screen()
if any(node.get('content-desc')=='Ещё' for node in home.iter('node')):
    tap('Ещё')
    tap('Настройки')
else:
    labels={node.get('text') for node in home.iter('node')}
    assert 'Начать прогулку' in labels and not labels.intersection({'Что рядом?','По маршруту','Что на фото?','Музей'})
    capture('home')
    tap('Настройки')
    settings=screen()
    assert not any(n.get('text') in ('Музей','Что на фото?') for n in settings.iter('node'))
    capture('settings')
    tap('ChatGPT')
w,h=map(int,re.findall(r'(\d+)x(\d+)',shell('wm','size'))[-1])
for _ in range(9):
    for node in screen().iter('node'):
        match=re.search(r'AI Walking Guide - [A-F0-9]{8}',node.get('text',''))
        if match:
            print(match.group())
            raise SystemExit
    shell('input','swipe',w//2,3*h//4,w//2,h//3,450)
raise RuntimeError('Missing ChatGPT installation label')
PY
}
adb install --no-streaming previous.apk
launch previous.apk
before_id=$(registration)
test -n "$before_id"
grep -F "firstInstallTime=" installed.txt > first.txt
adb shell am force-stop "$pkg"
adb shell pm grant "$pkg" android.permission.POST_NOTIFICATIONS
adb install --no-streaming -r next.apk
launch next.apk
diff first.txt <(grep -F "firstInstallTime=" installed.txt)
after_id=$(registration)
test "$before_id" = "$after_id"
echo "PASS: ChatGPT installation identifier preserved"
grep -F 'android.permission.POST_NOTIFICATIONS: granted=true' installed.txt
echo 'PASS: signed upgrade and launch with notification permission preserved'

# Exercise the release entry point, service handoff and hidden WebView without cloud credentials.
adb shell am force-stop "$pkg"
for permission in RECORD_AUDIO ACCESS_COARSE_LOCATION ACCESS_FINE_LOCATION BLUETOOTH_CONNECT BLUETOOTH_SCAN; do
  adb shell pm grant "$pkg" "android.permission.$permission"
done
launch next.apk
registration walk
service="$pkg/.GuideHubService"
pulse() {
  adb shell dumpsys activity service "$service" > hub-dump.txt
  sed -n 's/.*guideWebPulses=\([0-9][0-9]*\) wakeHeld=true.*/\1/p' hub-dump.txt
}
for _ in {1..15}; do
  first=$(pulse)
  if [[ -n "$first" && "$first" -gt 0 ]]; then break; fi
  sleep 1
done
if [[ -z "$first" || "$first" -le 0 ]]; then
  cat hub-dump.txt
  adb logcat -d -b crash | tail -60
  exit 1
fi
adb shell input keyevent KEYCODE_SLEEP
sleep 3
adb shell dumpsys power > power.txt
grep -E 'mWakefulness=(Asleep|Dozing)' power.txt
hidden=$(pulse)
sleep 12
second=$(pulse)
test -n "$hidden"
test "$second" -gt "$hidden"
echo "PASS: WebView responds during screen lock ($hidden -> $second)"
adb shell input keyevent KEYCODE_WAKEUP
adb shell wm dismiss-keyguard
sleep 2
test "$(pulse)" -ge "$second"
adb shell input keyevent KEYCODE_BACK
sleep 3
test -z "$(pulse)"
echo 'PASS: resumed same walk and released service on exit'
