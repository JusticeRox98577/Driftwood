#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
lab="$PWD"
root="$(git rev-parse --show-toplevel)"
out="$lab/build"
mkdir -p "$out"
tmp=$(mktemp -d "${TMPDIR:-/tmp}/ocean-lab.XXXXXXXX")
trap 'rm -rf -- "$tmp"' EXIT
# Only the disposable debug checkout contains the cockpit. Never modify a production target.
git -C "$root" archive HEAD driftwood/android | tar -xf - -C "$tmp"
cd "$tmp"
git apply "$lab/cockpit.patch"
app=driftwood/android/app/src
cp "$lab"/ui/*.kt "$app/main/java/org/oceanlive/nova/ui/"
cp "$lab"/tests/*.kt "$app/test/java/org/oceanlive/nova/ui/"
(
    cd "$root/emulator/sim-app"
    ./gradlew "$@" testDebugUnitTest assembleDebug
    cp build/outputs/apk/debug/icc-sim-debug.apk "$out/sim.apk"
)
cd driftwood/android
./gradlew "$@" -PnovaMinSdk=26 :app:assembleDebug :app:testDebugUnitTest --tests '*OceanClusterLabTest'
cp app/build/outputs/apk/debug/app-debug.apk "$out/dw.apk"
