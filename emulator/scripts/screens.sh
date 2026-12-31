#!/usr/bin/env bash
# Shows or hides the emulator's floating screens. They lie over the main screen and take its touches: the climate strip at
# the top left, the driver display stand-in at the bottom right, over the menu bar. Needs the emulator running.
#
#   scripts/screens.sh off | climate | all
#
#   off      neither
#   climate  the climate strip's display only
#   all      both, as start.sh sets them
#
# A floating screen can be dragged, and resized with a pinch (Ctrl or Cmd and drag). For all screens in one window without
# overlap, and a climate strip that takes touches, see lab/README.md.
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
case "${1:-}" in
  off) SCREENS="" ;;
  climate) SCREENS="1280x400/128" ;;
  all) SCREENS="1280x400/128\\;1280x400/128" ;;
  -h|--help) sed -n '2,14p' "$0"; exit 0 ;;
  *) echo "Use: scripts/screens.sh off | climate | all" >&2; exit 2 ;;
esac
SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
if [ -z "$SDK" ]; then
  for d in "$HOME/Android/Sdk" "$HOME/Library/Android/sdk" "$HOME/android-sdk"; do [ -d "$d" ] && SDK="$d" && break; done
fi
ADB_BIN="$SDK/platform-tools/adb"; [ -x "$ADB_BIN" ] || ADB_BIN="$(command -v adb)" || { echo "adb not found: set ANDROID_HOME to your Android SDK folder." >&2; exit 1; }
. "$HERE/device.sh"
SERIAL=""
pick_running_emulator || exit 1
if [ -n "$SCREENS" ]; then "$ADB_BIN" -s "$SERIAL" shell settings put global overlay_display_devices "$SCREENS"
else "$ADB_BIN" -s "$SERIAL" shell settings delete global overlay_display_devices >/dev/null; fi
echo "Floating screens: $1"
