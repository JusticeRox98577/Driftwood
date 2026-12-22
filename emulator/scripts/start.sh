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
# When icc-sim is already running it is set up again as it is. --no-boot: never start one (just set up the running one;
# ANDROID_SERIAL picks one of several). --apk: also install that APK (for example a debug build of Driftwood).
# Overlay displays (Settings > Developer options > Simulate secondary displays) are what API 27 has; they show as
# floating windows on top of the main screen.
set -euo pipefail

HERE="$(cd "$(dirname "$0")" && pwd)"
KIT="$(cd "$HERE/.." && pwd)"
. "$HERE/device.sh"
NAME="$AVD_NAME"
TZ_NAME="UTC"
BOOT=1
ADB_TCP=0
WIPE=0
HEADLESS=0
EXTRA_APK=""
while [ $# -gt 0 ]; do
  case "$1" in
    --tz) [ $# -ge 2 ] || { echo "--tz needs a zone, like Europe/Amsterdam" >&2; exit 2; }; TZ_NAME="$2"; shift ;;
    --no-boot) BOOT=0 ;;
    --adb-tcp) ADB_TCP=1 ;;
    --wipe) WIPE=1 ;;
    --headless) HEADLESS=1 ;;
    --apk) [ $# -ge 2 ] || { echo "--apk needs a file" >&2; exit 2; }; EXTRA_APK="$2"; shift ;;
    -h|--help) sed -n '2,16p' "$0"; exit 0 ;;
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

# Prints the end of the emulator's log (when this script started one) and stops.
LOG=""
EMU_PID=""
SERIAL=""
give_up() {
  echo "$1" >&2
  if [ -n "$LOG" ] && [ -s "$LOG" ]; then echo "The end of $LOG:" >&2; tail -n 15 "$LOG" >&2; fi
  exit 1
}
# Stops when the emulator this script started has gone away (for example: no such AVD, no KVM, already running)
check_emulator() { [ -z "$EMU_PID" ] || kill -0 "$EMU_PID" 2>/dev/null || give_up "The emulator stopped."; }

if [ "$BOOT" = 1 ]; then
  # the same AVD can't run twice: use the one that is open
  SERIAL="$(find_icc_sim)"
  if [ -n "$SERIAL" ]; then
    [ "$WIPE" = 0 ] || { echo "$NAME is already running: close it first, then run this with --wipe again." >&2; exit 1; }
    echo "$NAME is already running: using it."
    BOOT=0
  fi
fi
if [ "$BOOT" = 1 ]; then
  [ -n "$EMULATOR" ] || { echo "emulator not found (sdkmanager --install emulator)" >&2; exit 1; }
  # a console port of its own, so its serial is known (another emulator may be running)
  PORT=5554
  DEVICES="$("$ADB_BIN" devices)"
  while [[ "$DEVICES" == *"emulator-$PORT"[!0-9]* ]]; do
    PORT=$((PORT + 2)); [ "$PORT" -le 5584 ] || { echo "Too many emulators are running." >&2; exit 1; }
  done
  SERIAL="emulator-$PORT"
  args=(-avd "$NAME" -port "$PORT" -timezone "$TZ_NAME" -no-snapshot-save -no-boot-anim)
  [ "$WIPE" = 1 ] && args+=(-wipe-data)
  [ "$HEADLESS" = 1 ] && args+=(-no-window)
  echo "Starting emulator: ${args[*]}"
  LOG="${TMPDIR:-/tmp}/icc-sim-emulator.log"
  nohup "$EMULATOR" "${args[@]}" >"$LOG" 2>&1 &
  EMU_PID=$!
  echo "emulator log: $LOG"
fi

# Every adb call names the emulator (-s), so a phone, or the extra 127.0.0.1:19250 entry left by --adb-tcp,
# doesn't make adb fail with "more than one device", and a phone is never changed.
[ -n "$SERIAL" ] || pick_running_emulator || exit 1
echo "Device: $SERIAL"
ADB=("$ADB_BIN" -s "$SERIAL")
echo "Waiting for the emulator to finish starting (5 minutes at most)..."
booted=0
for _ in $(seq 1 150); do
  check_emulator
  if [ "$("${ADB[@]}" shell getprop sys.boot_completed 2>/dev/null </dev/null | tr -d '\r')" = "1" ]; then booted=1; break; fi
  sleep 2
done
[ "$booted" = 1 ] || give_up "The emulator didn't finish starting in 5 minutes. If it is only slow, wait for it and run scripts/start.sh --no-boot."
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

# always built (quick when nothing changed), so the emulator never keeps an app older than this folder
APK="$KIT/sim-app/build/outputs/apk/debug/icc-sim-debug.apk"
echo "Building the simulator app..."
"$HERE/build.sh" -q
echo "Installing the simulator app"
"${ADB[@]}" install -r -g "$APK"
sh_ am start -n org.oceanlive.iccsim/.ControlActivity >/dev/null
sleep 2
"${ADB[@]}" forward tcp:8899 tcp:8899 >/dev/null
echo "Bridge check (from the computer):"
BRIDGE="not checked"
if command -v nc >/dev/null 2>&1; then
  reply=""
  for _ in $(seq 1 10); do
    reply="$(ICC_BRIDGE_WAIT=1 "$HERE/bridge.sh" GETI 557844999 2>/dev/null || true)"
    [ -n "$reply" ] && break
    sleep 2
  done
  case "$reply" in
    OK*) BRIDGE="ok"; echo "  GETI 557844999 -> $reply" ;;
    *) BRIDGE="no"; echo "  no good reply (${reply:-none}): open the ICC simulator app in the emulator and look at its \"bridge\" line" ;;
  esac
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
      # restarting adbd dropped the port forward too: set it again on the new connection
      if is_emulator 127.0.0.1:19250; then
        "$ADB_BIN" -s 127.0.0.1:19250 forward tcp:8899 tcp:8899 >/dev/null
        echo "  connected as 127.0.0.1:19250; bridge port 8899 forwarded again"
      else
        BRIDGE="no"
        echo "  adb couldn't reach the emulator on 127.0.0.1:19250, so the bridge isn't forwarded to this computer now" >&2
        echo "  (adbd inside the emulator may want a key: see the README). To undo: restart the emulator." >&2
      fi
    else
      BRIDGE="no"
      echo "  no console port (serial $SERIAL) or no nc: add the redirect by hand (emulator console: redir add tcp:19250:9250)"
    fi
  fi
  echo "If adb lost the emulator: adb connect 127.0.0.1:19250 (needs the console redirect above)."
fi

echo
if [ "$BRIDGE" = no ]; then
  echo "Set up, but the bridge doesn't answer on this computer's port 8899 (see above)." >&2
  exit 1
fi
echo "Ready. Control panel: the ICC simulator app. Bridge: 127.0.0.1:8899 (also forwarded to this computer)."
