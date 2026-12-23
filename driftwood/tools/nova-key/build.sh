#!/usr/bin/env bash
# Builds Driftwood Shell (the Nova Install Key): Driftwood Setup (signed), then the RP2040-Zero firmware with it inside.
#   PICO_SDK_PATH=~/pico-sdk ANDROID_HOME=~/android-sdk [NOVA_ICC_STORE_FILE=<release .jks> NOVA_ICC_KEYINFO=<key info .json>] ./build.sh
# With NOVA_ICC_STORE_FILE and NOVA_ICC_KEYINFO (a JSON file with storePassword, keyAlias, keyPassword), Driftwood Setup
# is signed with that release key (as shipped); without, with the debug key (tests). The release key is not in this repo.
# Output: out/nova-key.uf2, the same as out/driftwood-shell.uf2 and out/nova-pico.uf2 (hold BOOT, plug the board in,
# drop the file on the RPI-RP2 drive). check_uf2.py then checks the descriptors, names and APK inside it.
set -euo pipefail
cd "$(dirname "$0")"
: "${PICO_SDK_PATH:?set PICO_SDK_PATH}" "${ANDROID_HOME:?set ANDROID_HOME}"
OUT="$PWD/out"; mkdir -p "$OUT"
TMP=$(mktemp -d); trap 'rm -rf "$TMP"' EXIT
BT=$(ls -d "$ANDROID_HOME"/build-tools/* | sort -V | tail -1)

# The car-data bridge rides on the key as an asset of Driftwood Setup. It is not in the repo (it is the owner's signed
# injector): give its path in BRIDGE_APK, and it is copied into Setup's assets for this build only.
BRIDGE_ASSET=../../android/setup/src/main/assets/bridge.apk
if [ -n "${BRIDGE_APK:-}" ]; then mkdir -p "$(dirname "$BRIDGE_ASSET")"; cp "$BRIDGE_APK" "$BRIDGE_ASSET"; fi
[ -f "$BRIDGE_ASSET" ] || { echo "No bridge APK: set BRIDGE_APK to the signed org.oceanlive.injector APK" >&2; exit 1; }
(cd ../../android && ./gradlew -q --no-daemon :setup:assembleRelease)
APK_IN=../../android/setup/build/outputs/apk/release/setup-release-unsigned.apk
"$BT/zipalign" -f -p 4 "$APK_IN" "$TMP/aligned.apk"
if [ -n "${NOVA_ICC_STORE_FILE:-}" ]; then
  : "${NOVA_ICC_KEYINFO:?set NOVA_ICC_KEYINFO to the key info .json}"
  STORE="$(cd "$(dirname "$NOVA_ICC_STORE_FILE")" && pwd)/$(basename "$NOVA_ICC_STORE_FILE")"
  KEYINFO="$(cd "$(dirname "$NOVA_ICC_KEYINFO")" && pwd)/$(basename "$NOVA_ICC_KEYINFO")"
  pw() { python3 -c "import json,sys;print(json.load(open(sys.argv[1]))[sys.argv[2]])" "$KEYINFO" "$1"; }
  # passwords go through the environment (env:), not the command line, so the process list never shows them
  KS_PASS="$(pw storePassword)" KEY_PASS="$(pw keyPassword)" "$BT/apksigner" sign --ks "$STORE" \
    --ks-pass env:KS_PASS --key-pass env:KEY_PASS --ks-key-alias "$(pw keyAlias)" --v4-signing-enabled false \
    --out "$OUT/NovaSetup.apk" "$TMP/aligned.apk"
else
  echo "No NOVA_ICC_STORE_FILE: signing Driftwood Setup with the debug key (for tests only)"
  "$BT/apksigner" sign --ks "$HOME/.android/debug.keystore" --ks-pass pass:android --key-pass pass:android \
    --ks-key-alias androiddebugkey --v4-signing-enabled false --out "$OUT/NovaSetup.apk" "$TMP/aligned.apk"
fi
rm -f "$OUT/NovaSetup.apk.idsig"                                      # left by older builds (v4 signing)
"$BT/apksigner" verify "$OUT/NovaSetup.apk"

cmake -S firmware -B "$TMP/fw" -DPICO_SDK_PATH="$PICO_SDK_PATH" -DAPK_PATH="$OUT/NovaSetup.apk" >/dev/null
cmake --build "$TMP/fw" -j"$(nproc)" >/dev/null
rm -f "$OUT/nova-key.uf2" "$OUT/driftwood-shell.uf2" "$OUT/nova-pico.uf2"
python3 check_uf2.py "$TMP/fw/nova_key.uf2" "$OUT/NovaSetup.apk"     # check first: a failed check ships nothing
cp "$TMP/fw/nova_key.uf2" "$OUT/nova-key.uf2"
cp "$OUT/nova-key.uf2" "$OUT/driftwood-shell.uf2"
cp "$OUT/nova-key.uf2" "$OUT/nova-pico.uf2"
ls -l "$OUT"
