#!/usr/bin/env bash
# Opens Driftwood Setup on an Android 8.1 emulator named "car" without internet and looks at its Wi-Fi menu.
#   bash emulator-check.sh <folder for the screens>
set -uo pipefail
cd "$(dirname "$0")"
OUT=$1; mkdir -p "$OUT"
ADB="$ANDROID_HOME/platform-tools/adb"; P=org.oceanlive.novasetup
"$ANDROID_HOME/emulator/emulator" -avd car -no-window -no-audio -no-boot-anim -no-snapshot -gpu swiftshader_indirect -skin 1080x1920 > "$OUT/emulator.txt" 2>&1 &
timeout 120 "$ADB" wait-for-device
for _ in $(seq 150); do [ "$("$ADB" shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = 1 ] && break; sleep 2; done
"$ADB" shell settings put global window_animation_scale 0
"$ADB" shell wm density 160
shot() { "$ADB" exec-out screencap -p > "$OUT/$1.png"; "$ADB" shell uiautomator dump /sdcard/u.xml > /dev/null 2>&1; "$ADB" shell cat /sdcard/u.xml > "$OUT/$1.xml" 2>/dev/null; }
bad() { echo "FAIL: $1"; "$ADB" logcat -d > "$OUT/log.txt"; exit 1; }
alive() { [ -n "$("$ADB" shell pidof $P | tr -d '\r')" ] || bad "Setup isn't running: $1"; }
sees() { grep -qi "$2" "$OUT/$1.xml" || bad "$1 doesn't say \"$2\""; }
"$ADB" install -r build/outputs/apk/debug/setup-debug.apk || bad "install"
"$ADB" shell svc data disable; "$ADB" shell svc wifi disable; sleep 6
"$ADB" logcat -c

# 1. asked for the location permission, and refused: it says what to do
"$ADB" shell am start -W -n $P/.SetupActivity; sleep 3
shot 1-question; sees 1-question "allow"
"$ADB" shell input keyevent 4; sleep 1
"$ADB" shell am force-stop com.android.packageinstaller; "$ADB" shell am start -W -n $P/.SetupActivity; sleep 2
shot 2-refused; alive "after the question"

# 2. allowed: the list, or already online by the emulator's own Wi-Fi
"$ADB" shell am force-stop $P; "$ADB" shell pm grant $P android.permission.ACCESS_COARSE_LOCATION
"$ADB" shell settings put secure location_providers_allowed +network; "$ADB" shell svc wifi disable; sleep 4
"$ADB" shell am start -W -n $P/.SetupActivity; sleep 1
shot 3-offline; alive "offline"; sees 3-offline "isn't online"; sees 3-offline "Wi-Fi settings"
for i in 4 5 6 7; do sleep 4; shot $i-later; alive "later"; done

# 3. turned round and left: still there
"$ADB" shell settings put system accelerometer_rotation 0; "$ADB" shell settings put system user_rotation 1; sleep 3; shot 8-turned; alive "turned"
"$ADB" shell input keyevent 3; sleep 2; "$ADB" shell am start -W -n $P/.SetupActivity; sleep 2; shot 9-back; alive "back again"
"$ADB" logcat -d > "$OUT/log.txt"
grep -A12 "FATAL EXCEPTION" "$OUT/log.txt" | grep -q "$P" && bad "it crashed"
echo "Setup opens offline and shows its Wi-Fi menu"
"$ADB" emu kill || true
