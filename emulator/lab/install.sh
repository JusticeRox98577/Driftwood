#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
: "${ANDROID_HOME:?Set ANDROID_HOME to your Android SDK}"
export LAB_SERIAL="${LAB_SERIAL:-emulator-5554}" LAB_AVD="${LAB_AVD:-icc-sim}"
python3 -c 'from lab import verify; verify()'
avd() { "$ANDROID_HOME/platform-tools/adb" -s "$LAB_SERIAL" "$@"; }
test -s build/sim.apk && test -s build/dw.apk || { echo 'Run build.sh first'; exit 1; }
avd install -r build/sim.apk
avd shell am start -n org.oceanlive.iccsim/.ControlActivity
avd shell setprop debug.nova.icc_sim 1
avd install -r build/dw.apk
avd shell am start -n org.oceanlive.nova/.ui.MainActivity
