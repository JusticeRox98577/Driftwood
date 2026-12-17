#!/usr/bin/env bash
# Builds the simulator app (sim-app/build/outputs/apk/debug/icc-sim-debug.apk) with a JDK Gradle 9.9 runs on
# (17 to 27): $JAVA_HOME if it fits, Android Studio's bundled JDK, then any other installed one.
#
#   scripts/build.sh [extra gradle arguments]
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
KIT="$(cd "$HERE/.." && pwd)"

major() { "$1/bin/java" -version 2>&1 | sed -nE 's/.*version "([0-9]+)[^"]*".*/\1/p' | head -1; }
fits() { [ -x "$1/bin/java" ] && m="$(major "$1")" && [ -n "$m" ] && [ "$m" -ge 17 ] && [ "$m" -le 27 ]; }

pick=""
cands=()
[ -n "${JAVA_HOME:-}" ] && cands+=("$JAVA_HOME")
cands+=("/Applications/Android Studio.app/Contents/jbr/Contents/Home"
        "$HOME/Applications/Android Studio.app/Contents/jbr/Contents/Home"
        "/opt/android-studio/jbr" "$HOME/android-studio/jbr" "/snap/android-studio/current/jbr")
if [ -x /usr/libexec/java_home ]; then
  for v in 27 26 25 21 17; do j="$(/usr/libexec/java_home -v "$v" 2>/dev/null || true)"; [ -n "$j" ] && cands+=("$j"); done
fi
for d in /usr/lib/jvm/*; do [ -d "$d" ] && cands+=("$d"); done
for c in "${cands[@]}"; do if fits "$c"; then pick="$c"; break; fi; done
if [ -z "$pick" ]; then
  echo "No JDK 17-27 found. Install Android Studio (it bundles one), or a JDK 21, for example:" >&2
  echo "  brew install --cask temurin@21" >&2
  echo "then run this again (or set JAVA_HOME to it)." >&2
  exit 1
fi
SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
if [ -z "$SDK" ]; then
  for d in "$HOME/Library/Android/sdk" "$HOME/Android/Sdk" "$HOME/android-sdk"; do [ -d "$d" ] && SDK="$d" && break; done
fi
[ -n "$SDK" ] && [ -d "$SDK" ] || { echo "Android SDK not found: set ANDROID_HOME to it." >&2; exit 1; }
export ANDROID_HOME="$SDK"
echo "Using JDK $(major "$pick"): $pick"
cd "$KIT/sim-app"
JAVA_HOME="$pick" ./gradlew assembleDebug "$@"
echo "Built: $KIT/sim-app/build/outputs/apk/debug/icc-sim-debug.apk"
