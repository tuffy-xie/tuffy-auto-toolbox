#!/usr/bin/env bash
# Runs on a CI emulator only: installs the debug app and the stand-ins, then checks closing, reopening, reading and tapping.
# usage: phone_check.sh <width>x<height> <dpi> <locale>
set -euo pipefail
size=$1; dpi=$2; locale=$3; app=com.anapocket.auto
adb shell wm size; adb shell wm density
adb root >/dev/null 2>&1 || true; adb wait-for-device
if [[ "$locale" != en-US ]]; then
  adb shell "setprop persist.sys.locale $locale; stop; sleep 2; setprop sys.boot_completed 0; start"
  timeout 240 bash -c 'until [[ "$(adb shell getprop sys.boot_completed | tr -d "\r")" == 1 ]]; do sleep 2; done'; sleep 15
fi
adb shell settings put global window_animation_scale 1
adb shell settings put secure immersive_mode_confirmations confirmed
adb install -r -g app/build/outputs/apk/debug/app-debug.apk
adb install -r phonestub/build/outputs/apk/ana/debug/phonestub-ana-debug.apk
adb install -r phonestub/build/outputs/apk/steak/debug/phonestub-steak-debug.apk
adb shell appops set $app SYSTEM_ALERT_WINDOW allow
adb shell appops set $app ACCESS_RESTRICTED_SETTINGS allow || true
adb shell settings put secure enabled_accessibility_services $app/$app.AutoAccessibilityService
adb shell settings put secure accessibility_enabled 1
adb shell input keyevent KEYCODE_WAKEUP; adb shell wm dismiss-keyguard; adb shell input keyevent KEYCODE_HOME
sleep 8
send() { adb shell am broadcast -n $app/.DebugReceiver -a $app.DEBUG --es token "$1" --es cmd phone-check >/dev/null; }
send none; sleep 3   # the first broadcast only creates the per-install token
adb shell run-as $app rm -f files/phone_check.json
token=$(adb shell run-as $app cat shared_prefs/ana_debug.xml | sed -n 's/.*name="token">\([0-9a-f]*\)<.*/\1/p')
send "$token"
for _ in $(seq 1 80); do
  if result=$(adb shell run-as $app cat files/phone_check.json 2>/dev/null) && [[ "$result" == *'"ok"'* ]]; then break; fi
  result=; sleep 3
done
mkdir -p phone-check; echo "${result:-no result}" | tee "phone-check/$size-$dpi-$locale.json"
adb exec-out screencap -p > "phone-check/$size-$dpi-$locale.png" || true
adb logcat -d | grep -iE 'anapocket|AndroidRuntime' | tail -n 400 > "phone-check/$size-$dpi-$locale.log" || true
# Passing on another screen or in another language than asked for does not count.
python3 - "$result" "$size" "$dpi" "$locale" <<'PY'
import json, sys
r = json.loads(sys.argv[1]); width = int(sys.argv[2].split("x")[0]); lang, region = sys.argv[4].split("-")
assert r["width"] == width and abs(r["density"] * 160 - int(sys.argv[3])) < 1, "wrong screen"
assert r["language"].startswith(lang) and r["language"].endswith(region), "wrong language"
assert r["ok"], r["failures"]
PY
