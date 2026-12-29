#!/usr/bin/env bash
set -euo pipefail
app=com.artkashin.aiwalkingguide.m02s
adb install AI-Walking-Guide-M02S.apk
adb shell am start -W -n "$app/.PreviewActivity" | tee launch.txt
grep -q 'Status: ok' launch.txt
adb shell uiautomator dump /sdcard/m02s.xml
adb exec-out cat /sdcard/m02s.xml > screen.xml
grep -Fq "Найти очки" screen.xml
grep -Fq "HFP + BLE-фото" screen.xml
grep -Fq "Телефон + фото" screen.xml
grep -Fq "HFP + RTSP" screen.xml
adb shell am force-stop "$app"
