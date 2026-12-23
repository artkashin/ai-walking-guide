#!/usr/bin/env bash
# Run only on a fresh CI emulator, never on a connected user phone.
set -euo pipefail
[[ "${GITHUB_ACTIONS:-}" == true ]]
serial=$(adb -e get-serialno)
[[ "$serial" =~ ^emulator-[0-9]+$ ]]
export ANDROID_SERIAL="$serial"
echo "Verifying update on $serial"
set -x
pkg=com.artkashin.aiwalkingguide
tools=$(find "$ANDROID_HOME/build-tools" -name apksigner | sort -V | tail -1)
tools=$(dirname "$tools")
cert='567eee187a41bf0750b57390fe966dbde17d34c5af77454e955e8f549c07f116'
for apk in previous.apk next.apk; do
  "$tools/apksigner" verify --print-certs "$apk" | grep -Fx "Signer #1 certificate SHA-256 digest: $cert"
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
adb install --no-streaming previous.apk
launch previous.apk
adb shell pm grant "$pkg" android.permission.POST_NOTIFICATIONS
adb install --no-streaming -r next.apk
launch next.apk
grep -F 'android.permission.POST_NOTIFICATIONS: granted=true' installed.txt
echo 'PASS: signed upgrade and launch with notification permission preserved'
