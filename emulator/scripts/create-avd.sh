#!/usr/bin/env bash
# Creates the Android emulator "icc-sim": Android 8.1 (API 27, like the ICC) on x86_64, a 1080x1920 portrait screen.
# On Apple-chip Macs and ARM Linux it uses arm64 and Android 9 (API 28) instead: Android 8.1's arm64 image hangs and
# crashes there. --api picks another level (for example --api 30 if 28 doesn't boot either).
#
#   scripts/create-avd.sh [--api N] [--google-apis] [--force]
#
# Needs the Android SDK command-line tools (sdkmanager, avdmanager) and the emulator. Set ANDROID_HOME (or
# ANDROID_SDK_ROOT) to your SDK folder. The system image is downloaded by sdkmanager if it isn't there yet.
#
# Density: the ICC's vendor settings say 128 dpi. The emulator only offers its own list of densities, so the AVD
# is made at 120 and start.sh sets 128 with "wm density" after boot.
set -euo pipefail

NAME="icc-sim"
VARIANT="default"          # "default" (AOSP, allows adb root) or "google_apis"
FORCE=0
API=""
while [ $# -gt 0 ]; do
  case "$1" in
    --google-apis) VARIANT="google_apis" ;;
    --force) FORCE=1 ;;
    --api) [ $# -ge 2 ] || { echo "--api needs a number, like 28" >&2; exit 2; }; API="$2"; shift ;;
    -h|--help) sed -n '2,14p' "$0"; exit 0 ;;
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
export ANDROID_HOME="$SDK" ANDROID_SDK_ROOT="$SDK"

find_tool() {
  local t="$1"
  for d in "$SDK/cmdline-tools/latest/bin" "$SDK"/cmdline-tools/*/bin "$SDK/tools/bin"; do
    [ -x "$d/$t" ] && { echo "$d/$t"; return 0; }
  done
  command -v "$t" 2>/dev/null || return 1
}
SDKMANAGER="$(find_tool sdkmanager)" || { echo "sdkmanager not found: install the SDK command-line tools." >&2; exit 1; }
AVDMANAGER="$(find_tool avdmanager)" || { echo "avdmanager not found: install the SDK command-line tools." >&2; exit 1; }

case "$(uname -m)" in arm64|aarch64) ABI="arm64-v8a"; DEF_API=28 ;; *) ABI="x86_64"; DEF_API=27 ;; esac
API="${API:-$DEF_API}"
case "$API" in ''|*[!0-9]*) echo "--api needs a number, like 28" >&2; exit 2 ;; esac
[ "$API" = 27 ] || echo "Note: API $API, not the ICC's 27 (Android 8.1). The simulator and the bridge work the same."
# Google publishes the API 27 google_apis image only as 32-bit x86, not x86_64
if [ "$API" = 27 ] && [ "$VARIANT" = google_apis ] && [ "$ABI" = x86_64 ]; then
  ABI="x86"
  echo "Note: the google_apis image of API 27 is 32-bit x86 only: an app with x86_64 libraries alone won't install on it."
fi
IMAGE="system-images;android-${API};${VARIANT};${ABI}"
echo "Installing (if needed): emulator, platform-tools, $IMAGE"
yes | "$SDKMANAGER" --licenses >/dev/null 2>&1 || true
"$SDKMANAGER" --install "emulator" "platform-tools" "$IMAGE"

AVD_HOME="${ANDROID_AVD_HOME:-$HOME/.android/avd}"
if [ -d "$AVD_HOME/$NAME.avd" ]; then
  if [ "$FORCE" = 1 ]; then
    "$AVDMANAGER" delete avd -n "$NAME"
  else
    echo "AVD $NAME already exists (use --force to make it again)."
    exit 0
  fi
fi

echo "no" | "$AVDMANAGER" create avd -n "$NAME" -k "$IMAGE" --force

CFG="$AVD_HOME/$NAME.avd/config.ini"
[ -f "$CFG" ] || { echo "AVD config not found at $CFG" >&2; exit 1; }

# set_cfg key value: replace or add one line of config.ini
set_cfg() {
  local k="$1" v="$2"
  if grep -q "^$k=" "$CFG" || grep -q "^$k *=" "$CFG"; then
    sed -i.bak -E "s|^$k *=.*|$k=$v|" "$CFG"
  else
    echo "$k=$v" >> "$CFG"
  fi
}
set_cfg hw.lcd.width 1080
set_cfg hw.lcd.height 1920
set_cfg hw.lcd.density 120
set_cfg hw.initialOrientation portrait
set_cfg hw.cpu.ncore 4
set_cfg hw.ramSize 4096
set_cfg disk.dataPartition.size 6G
set_cfg hw.keyboard yes
set_cfg hw.gpu.enabled yes
set_cfg hw.gpu.mode auto
set_cfg showDeviceFrame no
set_cfg skin.dynamic yes
rm -f "$CFG.bak"

echo
echo "Made AVD $NAME ($IMAGE, 1080x1920). Next: scripts/start.sh"
