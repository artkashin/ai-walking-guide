#!/usr/bin/env bash
set -euo pipefail
app=com.artkashin.aiwalkingguide
launch() {
  adb shell am start -W -n "$app/.MainActivity" | tee launch.txt
  grep -q 'Status: ok' launch.txt
}
if [[ -d before ]]; then
  adb install before/AI-Walking-Guide-*.apk
  launch
  adb shell pm grant "$app" android.permission.RECORD_AUDIO
  adb shell dumpsys package "$app" > old.txt
  grep -F 'android.permission.RECORD_AUDIO: granted=true' old.txt
  adb shell am force-stop "$app"
else
  echo '::notice::No retained APK for the previous release. Checking a fresh install.'
fi
adb install -r after/AI-Walking-Guide-*.apk
adb shell dumpsys package "$app" > new.txt
grep -F 'versionName=' new.txt
if [[ -d before ]]; then
  grep -F 'android.permission.RECORD_AUDIO: granted=true' new.txt
  diff <(grep -F 'firstInstallTime=' old.txt) <(grep -F 'firstInstallTime=' new.txt)
  python3 - <<'PY'
import re
def version(path):
    return int(re.search(r'versionCode=(\d+)',open(path).read())[1])
a,b=version('old.txt'),version('new.txt')
assert b>a,(a,b)
print('In-place upgrade verified',a,b)
PY
fi
launch
tap() {
  for i in {1..6}; do
    sleep 1
    adb shell uiautomator dump /sdcard/guide.xml >/dev/null || continue
    adb exec-out cat /sdcard/guide.xml > screen.xml
    if point=$(python3 - "$1" <<'PY'
import re,sys,xml.etree.ElementTree as ET
for node in ET.parse("screen.xml").iter("node"):
    if any(sys.argv[1] in node.get(attr, "").splitlines() for attr in ("text","content-desc")):
        x,y,r,b=map(int,re.findall(r'-?\d+',node.get("bounds")))
        if r>x and b>y:
            print((x+r)//2,(y+b)//2)
            sys.exit(0)
sys.exit(1)
PY
    ); then
      read -r x y <<< "$point"
      adb shell input tap "$x" "$y"
      return 0
    fi
  done
  cat screen.xml
  return 1
}
tap 'Настройки'
tap 'Очки M02S'
tap '← Настройки'
grep -Fq 'Использовать очки M02S' screen.xml
tap 'Дополнительно'
tap 'Диагностика M02S'
sleep 2
adb shell uiautomator dump /sdcard/m02s.xml
adb exec-out cat /sdcard/m02s.xml > screen.xml
grep -Fq 'Найти очки' screen.xml
grep -Fq 'Живое видео с очков' screen.xml
# The rest of the full-width labels may need a scroll on a compact display.
cp screen.xml labels.xml
for i in 1 2 3; do
  if grep -Fq 'Фото с очков и микрофон телефона' labels.xml; then break; fi
  read -r width height < <(adb shell wm size | tail -1 | tr -d '\r' | awk '{print $NF}' | tr x ' ')
  adb shell input swipe $((width/2)) $((height*3/4)) $((width/2)) $((height/3)) 450
  sleep 1
  adb shell uiautomator dump /sdcard/m02s.xml
  adb exec-out cat /sdcard/m02s.xml >> labels.xml
done
grep -Fq 'Микрофон очков напрямую' labels.xml
grep -Fq 'Видео и микрофон очков' labels.xml
grep -Fq 'Фото и микрофон очков' labels.xml
grep -Fq 'Только микрофон очков' labels.xml
grep -Fq 'Фото с очков и микрофон телефона' labels.xml
echo 'M02S opened from Settings with all six checks'
adb shell input keyevent BACK
tap '← Настройки'
tap '← На главную'
sleep 1
adb shell uiautomator dump /sdcard/home.xml
adb exec-out cat /sdcard/home.xml > home.xml
grep -Fq 'Гид рядом' home.xml
grep -Fq 'Начать прогулку' home.xml
adb shell am force-stop "$app"
