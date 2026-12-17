#!/usr/bin/env bash
# Boots the "icc-sim" emulator and sets it up like the ICC as far as an emulator can be:
#   - 128 dpi (wm density), the time zone (UTC unless --tz)
#   - display 1: a 1280x400 overlay display for the climate strip
#   - display 2: a 1280x400 overlay display standing in for the driver display surface
#   - the simulator app installed and started (the bridge on 127.0.0.1:8899 inside the emulator)
#   - "adb forward tcp:8899 tcp:8899" so scripts on the computer can talk to the bridge too
#   - debug.nova.icc_sim=1, which makes a debug build of Driftwood treat the emulator as an ICC
#   - optionally (--adb-tcp) adbd on TCP port 9250 inside the emulator, like the port Driftwood expects
#
#   scripts/start.sh [--tz Europe/Amsterdam] [--no-boot] [--adb-tcp] [--wipe] [--headless] [--apk path/to/driftwood.apk]
#
# --no-boot: the emulator is already running (just set it up). --apk: also install that APK (for example a debug build
# of Driftwood). Overlay displays (Settings > Developer options > Simulate secondary displays) are what API 27 has;
# they show as floating windows on top of the main screen.
set -euo pipefail

HERE="$(cd "$(dirname "$0")" && pwd)"
KIT="$(cd "$HERE/.." && pwd)"
NAME="icc-sim"
TZ_NAME="UTC"
BOOT=1
ADB_TCP=0
WIPE=0
HEADLESS=0
EXTRA_APK=""
while [ $# -gt 0 ]; do
  case "$1" in
    --tz) TZ_NAME="$2"; shift ;;
    --no-boot) BOOT=0 ;;
    --adb-tcp) ADB_TCP=1 ;;
    --wipe) WIPE=1 ;;
    --headless) HEADLESS=1 ;;
    --apk) EXTRA_APK="$2"; shift ;;
    -h|--help) sed -n '2,17p' "$0"; exit 0 ;;
    *) echo "unknown option: $1" >&2; exit 2 ;;
  esac
  shift
done

SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
if [ -z "$SDK" ]; then
  for d in "$HOME/Android/Sdk" "$HOME/Library/Android/sdk" "$HOME/android-sdk"; do
    [ -d "$d" ] && SDK="$d" && break
  done
fi
[ -n "$SDK" ] && [ -d "$SDK" ] || { echo "Set ANDROID_HOME to your Android SDK folder." >&2; exit 1; }
ADB_BIN="$SDK/platform-tools/adb"; [ -x "$ADB_BIN" ] || ADB_BIN="$(command -v adb)" || { echo "adb not found" >&2; exit 1; }
EMULATOR="$SDK/emulator/emulator"; [ -x "$EMULATOR" ] || EMULATOR="$(command -v emulator || true)"

if [ "$BOOT" = 1 ]; then
  [ -n "$EMULATOR" ] || { echo "emulator not found (sdkmanager --install emulator)" >&2; exit 1; }
  args=(-avd "$NAME" -timezone "$TZ_NAME" -no-snapshot-save -no-boot-anim)
  [ "$WIPE" = 1 ] && args+=(-wipe-data)
  [ "$HEADLESS" = 1 ] && args+=(-no-window)
  echo "Starting emulator: ${args[*]}"
  LOG="${TMPDIR:-/tmp}/icc-sim-emulator.log"
  nohup "$EMULATOR" "${args[@]}" >"$LOG" 2>&1 &
  echo "emulator log: $LOG"
fi

# Every adb call names the emulator (-s), so a phone, or the extra 127.0.0.1:19250 entry left by --adb-tcp,
# doesn't make adb fail with "more than one device". ANDROID_SERIAL picks one by hand.
echo "Waiting for the emulator..."
SERIAL="${ANDROID_SERIAL:-}"
if [ -z "$SERIAL" ]; then
  for _ in $(seq 1 150); do
    SERIAL="$("$ADB_BIN" devices | awk 'NR > 1 && $2 == "device" && $1 ~ /^emulator-/ { print $1; exit }')"
    # after an earlier --adb-tcp run the emulator may only be reachable through the console redirect
    [ -n "$SERIAL" ] || SERIAL="$("$ADB_BIN" devices | awk 'NR > 1 && $2 == "device" && $1 == "127.0.0.1:19250" { print $1; exit }')"
    [ -n "$SERIAL" ] && break
    sleep 2
  done
fi
[ -n "$SERIAL" ] || { echo "No emulator found (set ANDROID_SERIAL to pick a device)." >&2; exit 1; }
echo "Device: $SERIAL"
ADB=("$ADB_BIN" -s "$SERIAL")
"${ADB[@]}" wait-for-device
until [ "$("${ADB[@]}" shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = "1" ]; do sleep 2; done
sleep 3

sh_() { "${ADB[@]}" shell "$@"; }

echo "Density 128, portrait"
sh_ wm density 128 || true
sh_ settings put system accelerometer_rotation 0 || true
sh_ settings put system user_rotation 0 || true

echo "Time zone $TZ_NAME"
# -timezone above sets it at boot; this also covers --no-boot (needs root on "default" images, ignored otherwise)
"${ADB[@]}" root >/dev/null 2>&1 && "${ADB[@]}" wait-for-device || true
sh_ setprop persist.sys.timezone "$TZ_NAME" 2>/dev/null || true

echo "Displays: 1 = climate strip (1280x400), 2 = driver display surface (1280x400)"
sh_ settings put global overlay_display_devices "1280x400/128\;1280x400/128"
sleep 2
sh_ dumpsys display | grep -E "mDisplayId=|mBaseDisplayInfo=DisplayInfo\{\"Overlay" | head -6 || true

echo "Driftwood: treat this emulator as an ICC (debug builds only)"
sh_ setprop debug.nova.icc_sim 1

APK="$KIT/sim-app/build/outputs/apk/debug/icc-sim-debug.apk"
if [ ! -f "$APK" ]; then
  echo "Building the simulator app..."
  "$HERE/build.sh" -q
fi
echo "Installing the simulator app"
"${ADB[@]}" install -r -g "$APK"
sh_ am start -n org.oceanlive.iccsim/.ControlActivity >/dev/null
sleep 2
"${ADB[@]}" forward tcp:8899 tcp:8899 >/dev/null
echo "Bridge check (from the computer):"
if command -v nc >/dev/null 2>&1; then
  reply=""
  for _ in $(seq 1 10); do
    reply="$(ICC_BRIDGE_WAIT=1 "$HERE/bridge.sh" GETI 557844999 2>/dev/null || true)"
    [ -n "$reply" ] && break
    sleep 2
  done
  if [ -n "$reply" ]; then echo "  GETI 557844999 -> $reply"
  else echo "  no reply after 20 s: open the ICC Simulator app in the emulator and check it says the bridge is running"; fi
else
  echo "  nc not found; install it to talk to the bridge (scripts/bridge.sh GETI 557844999)"
fi

if [ -n "$EXTRA_APK" ]; then
  echo "Installing $EXTRA_APK"
  "${ADB[@]}" install -r -g "$EXTRA_APK"
fi

if [ "$ADB_TCP" = 1 ]; then
  # On the car adbd answers on 127.0.0.1:9250. Here adbd is moved to TCP 9250 inside the emulator; the computer then
  # reaches it through the emulator console's port redirect. Untested on every emulator version: see the README.
  # The console port comes from the serial (emulator-NNNN), taken before adbd restarts and the entry goes away.
  PORT_CONSOLE=""
  case "$SERIAL" in emulator-*) PORT_CONSOLE="${SERIAL#emulator-}" ;; esac
  if [ "$SERIAL" = "127.0.0.1:19250" ]; then
    echo "adbd is already on TCP 9250 (reached through 127.0.0.1:19250)"
  else
    echo "adbd on TCP 9250 inside the emulator"
    "${ADB[@]}" tcpip 9250 || true
    sleep 3
    if [ -n "$PORT_CONSOLE" ] && command -v nc >/dev/null 2>&1; then
      TOKEN="$(cat "$HOME/.emulator_console_auth_token" 2>/dev/null || true)"
      { [ -n "$TOKEN" ] && printf 'auth %s\n' "$TOKEN"; printf 'redir add tcp:19250:9250\nquit\n'; } |
        nc -w 2 127.0.0.1 "$PORT_CONSOLE" >/dev/null || true
      "$ADB_BIN" connect 127.0.0.1:19250 || true
    else
      echo "  no console port (serial $SERIAL) or no nc: add the redirect by hand (emulator console: redir add tcp:19250:9250)"
    fi
  fi
  echo "If adb lost the emulator: adb connect 127.0.0.1:19250 (needs the console redirect above)."
fi

echo
echo "Ready. Control panel: the ICC Simulator app. Bridge: 127.0.0.1:8899 (also forwarded to this computer)."
