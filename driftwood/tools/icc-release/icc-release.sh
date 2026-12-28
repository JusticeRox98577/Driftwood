#!/usr/bin/env bash
# Builds and publishes one Nova ICC update twice:
#   - the owner's car: iccFast, signed with the test key, channel app-icc
#   - everyone else:   iccPublic, signed with Ocean Live's release key, channel app-icc-public
# The release keystore is read from a local file: NOVA_ICC_STORE_FILE (the .jks) and NOVA_ICC_KEYINFO (a JSON file with
# storePassword, keyAlias and keyPassword). Neither is in this repository; keep them offline.
#
# The owner build carries the owner key for the private app-icc target (X-Nova-Owner-Key), from NOVA_OWNER_KEY or
# the Gradle property novaOwnerKey (~/.gradle/gradle.properties); the build stops without it, since a keyless build
# on the owner's car could never update again once the server locks app-icc. It stops as well while nobody says whether
# this build has backup drawings of its own: the Gradle property driftwoodBackupDrawings (ui/BackupDrawings.kt), the full
# path of their folder or "none", also from ~/.gradle/gradle.properties.
#
#   NOVA_ICC_STORE_FILE=/path/release.jks NOVA_ICC_KEYINFO=/path/release.json RELEASE_KEY=<upload key> \
#     ./icc-release.sh <owner build> <public build> "<what changed>"
#   e.g. ./icc-release.sh 19 1 "First public release"  ->  0.1.1 (build 19) for the owner, 1.0.0 (build 1) for everyone
set -euo pipefail
BUILD="$1"; PUBLIC="$2"; LABEL="$3"
: "${RELEASE_KEY:?set RELEASE_KEY}" "${NOVA_ICC_STORE_FILE:?set NOVA_ICC_STORE_FILE to the release .jks}" "${NOVA_ICC_KEYINFO:?set NOVA_ICC_KEYINFO to the key info .json}"
export -n RELEASE_KEY   # this script's own: Gradle and the other tools never get it
API=${NOVA_API:-https://hardware.oceanlive.org}
HERE="$(cd "$(dirname "$0")/../../android" && pwd)"
TMP="$(mktemp -d)"; chmod 700 "$TMP"; trap 'rm -rf "$TMP"' EXIT

STORE="$(cd "$(dirname "$NOVA_ICC_STORE_FILE")" && pwd)/$(basename "$NOVA_ICC_STORE_FILE")"
[ -f "$STORE" ] || { echo "no keystore at $NOVA_ICC_STORE_FILE"; exit 1; }
[ -f "$NOVA_ICC_KEYINFO" ] || { echo "no key info at $NOVA_ICC_KEYINFO"; exit 1; }
j() { python3 -c "import json,sys;print(json.load(open(sys.argv[1]))[sys.argv[2]])" "$NOVA_ICC_KEYINFO" "$1"; }

cd "$HERE"
export BUILD_NUMBER="$BUILD" PUBLIC_BUILD_NUMBER="$PUBLIC" NOVA_ICC_STORE_FILE="$STORE"
export NOVA_ICC_STORE_PASSWORD="$(j storePassword)" NOVA_ICC_KEY_ALIAS="$(j keyAlias)" NOVA_ICC_KEY_PASSWORD="$(j keyPassword)"
# Nova Switch (bundled into iccFast) takes hand-overs only from a Nova signed with this certificate: the test key's
# (the app-icc signer; a certificate hash is public, not a key). docs/nova-switch.md.
SWITCH_TEST_CERT=bdbb0240218880c56bf70897e4f9ffe1baf00bfd7d54ee373773d3a4224107e1
PUBLIC_CERT=b291a3d8389cf9b05338a49ce4774bf80caf3141aa91cea52ec63038569c2cdd   # Ocean Live's release key's
gradle -q :app:assembleIccFast :app:assembleIccPublic -PnovaMinSdk=26 -PnovaRequireOwnerKey=true \
  -PnovaSwitchTestCerts="$SWITCH_TEST_CERT"

# version code and name from an APK (read whole, then cut, so no pipe can fail under pipefail)
info() { local b; b="$("$ANDROID_HOME/build-tools/34.0.0/aapt2" dump badging "$1" 2>/dev/null)" || true
  echo "$b" | sed -nE "1s/.*versionCode='([0-9]+)' versionName='([^']+)'.*/\1 \2/p"; }
OWN=app/build/outputs/apk/iccFast/app-iccFast.apk
PUB=app/build/outputs/apk/iccPublic/app-iccPublic.apk
# Classic APK layout and a v1 signature as well as v2 (repack.py says why), each with its own key.
BT="$ANDROID_HOME/build-tools/36.0.0"
resign() { local f="$1" want="$2" got; shift 2
  python3 -I "$HERE/../tools/icc-release/repack.py" "$f" "$TMP/r.apk"
  # 16 KB page alignment for native libraries (newer devices want it; 4 KB devices like the ICC are fine with it)
  "$ANDROID_HOME/build-tools/36.0.0/zipalign" -P 16 -f 4 "$TMP/r.apk" "$TMP/ra.apk"
  "$BT/apksigner" sign "$@" --min-sdk-version 21 --v1-signing-enabled true --v2-signing-enabled true --out "$f" "$TMP/ra.apk"
  "$BT/apksigner" verify --min-sdk-version 21 "$f" >/dev/null
  # A car only takes an update signed with the key it already has (this computer's debug keystore may be another one).
  got="$("$BT/apksigner" verify --min-sdk-version 21 --print-certs "$f" 2>/dev/null | sed -nE 's/^Signer #1 certificate SHA-256 digest: //p')"
  [ "$got" = "$want" ] || { echo "REFUSED: $f is signed with the wrong key (${got:-none}). Nothing published."; exit 1; }; }
resign "$OWN" "$SWITCH_TEST_CERT" --ks "$HOME/.android/debug.keystore" --ks-pass pass:android --key-pass pass:android --ks-key-alias androiddebugkey
# (env: the passwords stay off the command line, which other users of this computer can list)
resign "$PUB" "$PUBLIC_CERT" --ks "$STORE" --ks-pass env:NOVA_ICC_STORE_PASSWORD --key-pass env:NOVA_ICC_KEY_PASSWORD --ks-key-alias "$NOVA_ICC_KEY_ALIAS"
# Guard: never publish a build without Nova's home screen and self-updater (the retirement build of 2026-12-07
# shipped by mistake in builds 38/22 and 39/23 and removed both on the cars that took it).
for f in "$OWN" "$PUB"; do
  m="$("$ANDROID_HOME/build-tools/34.0.0/aapt2" dump xmltree "$f" --file AndroidManifest.xml 2>/dev/null)" || true
  for need in org.oceanlive.nova.ui.MainActivity 'org.oceanlive.nova.update.Updater$InstallResult' org.oceanlive.nova.NovaService; do
    grep -qF "\"$need\"" <<< "$m" || { echo "REFUSED: $f has no $need (a retirement or broken build). Nothing published."; exit 1; }
  done
  ! grep -qF 'retired.RetiredActivity' <<< "$m" || { echo "REFUSED: $f is the retirement build. Nothing published."; exit 1; }
done
enc() { python3 -c "import urllib.parse,sys;print(urllib.parse.quote(sys.argv[1]))" "$1"; }
for t in app-icc app-icc-public; do
  f=$OWN; b=$BUILD; [ "$t" = app-icc-public ] && { f=$PUB; b=$PUBLIC; }
  read -r V NAME <<< "$(info "$f")"
  [ -n "$V" ] || { echo "can't read the version of $f"; exit 1; }
  # Not retried by itself: a lost answer can still mean it arrived. The key's header comes from a pipe, not the command line.
  curl -fsS -X POST --connect-timeout 15 --max-time 1200 --speed-limit 1000 --speed-time 60 \
    -H @<(printf 'Authorization: Bearer %s' "$RELEASE_KEY") --data-binary @"$f" \
    "$API/api/admin/releases?target=$t&version=$V&label=$(enc "$NAME (build $b) $LABEL")&channel=stable" ||
    { echo; echo "Upload to $t failed. Look in /admin, Releases, before trying again: it may have arrived anyway."; exit 1; }
  echo " <- $t $NAME ($V)"
done
