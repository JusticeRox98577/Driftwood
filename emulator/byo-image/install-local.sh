#!/usr/bin/env bash
# Installs what byo-image/extract.sh put in ./local into the running emulator.
#
#   byo-image/install-local.sh [--catalog] [--only <name>] [--list]
#
#   (no option)    install every APK under local/apks as an ordinary app (adb install -r -g)
#   --only <name>  only APKs whose path contains <name>
#   --catalog      push local/props/catalog.json to /sdcard/icc-sim/catalog.json and restart the simulator app
#   --list         show what would be installed
#
# Apps from a car's system image expect to be system or privileged apps signed with that car's platform key, and
# expect the car's own services. Installed as ordinary apps on the emulator, many will not install or will stop at
# start. This script reports each result and carries on. Use only an image of a unit you own.
set -euo pipefail

HERE="$(cd "$(dirname "$0")" && pwd)"
KIT="$(cd "$HERE/.." && pwd)"
LOCAL="$KIT/local"
ONLY=""
CATALOG=0
LIST=0
while [ $# -gt 0 ]; do
  case "$1" in
    --only) [ $# -ge 2 ] || { echo "--only needs a name" >&2; exit 2; }; ONLY="$2"; shift ;;
    --catalog) CATALOG=1 ;;
    --list) LIST=1 ;;
    -h|--help) sed -n '2,15p' "$0"; exit 0 ;;
    *) echo "unknown option: $1" >&2; exit 2 ;;
  esac
  shift
done

SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
ADB="${SDK:+$SDK/platform-tools/adb}"; [ -n "$ADB" ] && [ -x "$ADB" ] || ADB="$(command -v adb)" || { echo "adb not found" >&2; exit 1; }

[ -d "$LOCAL" ] || { echo "Nothing in $LOCAL yet: run byo-image/extract.sh first." >&2; exit 1; }

if [ "$CATALOG" = 1 ]; then
  [ -f "$LOCAL/props/catalog.json" ] || { echo "No local/props/catalog.json (extract.sh --props ...)" >&2; exit 1; }
  "$ADB" shell mkdir -p /sdcard/icc-sim
  "$ADB" push "$LOCAL/props/catalog.json" /sdcard/icc-sim/catalog.json
  "$ADB" shell am force-stop org.oceanlive.iccsim
  "$ADB" shell am start -n org.oceanlive.iccsim/.ControlActivity >/dev/null
  echo "Catalog pushed; the simulator restarted with it."
  exit 0
fi

# (a while-read loop rather than mapfile, so macOS's bash 3.2 can run it)
APKS=()
while IFS= read -r rel; do APKS+=("$rel"); done < <(cd "$LOCAL/apks" 2>/dev/null && find . -name '*.apk' -type f | sort | sed 's|^\./||')
[ "${#APKS[@]}" -gt 0 ] || { echo "No APKs in $LOCAL/apks." >&2; exit 1; }

ok=0; failed=0
for rel in "${APKS[@]}"; do
  [ -n "$ONLY" ] && [[ "$rel" != *"$ONLY"* ]] && continue
  if [ "$LIST" = 1 ]; then echo "$rel"; continue; fi
  printf '%s ... ' "$rel"
  if out="$("$ADB" install -r -g "$LOCAL/apks/$rel" 2>&1)" && echo "$out" | grep -q Success; then
    echo "installed"; ok=$((ok + 1))
  else
    echo "not installed: $(echo "$out" | tail -1)"; failed=$((failed + 1))
  fi
done
[ "$LIST" = 1 ] || echo "Installed $ok, not installed $failed."
