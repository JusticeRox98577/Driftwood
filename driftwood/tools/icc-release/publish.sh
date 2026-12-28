#!/usr/bin/env bash
# One-step Driftwood publish: builds, signs, checks and publishes
#   - the owner's car build (iccFast, target app-icc)
#   - the public build      (iccPublic, target app-icc-public)
# with the next build numbers, read from what the server has out now. Both are built and checked before either is
# uploaded. It runs no tests: test before publishing.
#
# Needs only RELEASE_KEY (the hardware.oceanlive.org upload key). The signing keys and the owner key are read from
# the server's private signing store with it (GET /api/admin/signing), so nothing secret lives in this repository.
# While the server has a separate key for that store (SIGNING_KEY_SHA256), also set SIGNING_KEY to that key.
#
#   RELEASE_KEY=<upload key> ./publish.sh "<what changed>" [both|owner|public|tester]
#
# tester: the testers' build alone (iccTester: the public build with the test pages, signed with the same key), to channel
# "owner" of app-icc-public, which only the cars on the owner's list get. After the public build of the same version, with
# the number after it (it is taken from there).
#
# BUILD_NUMBER (owner) and PUBLIC_BUILD_NUMBER set the build numbers by hand. Do that after retiring the newest build in
# /admin: the server only tells what is out now, so the retired build's number would be used again, and a car that
# already has it would never see the new one.
#
# The owner's car build stops while nobody says whether it has backup drawings of its own (ui/BackupDrawings.kt): the
# Gradle property driftwoodBackupDrawings in ~/.gradle/gradle.properties, the full path of their folder or "none". On
# GitHub there are none, so publish that build from the computer that has them, and only "public" there.
#
# Run by hand from GitHub: Actions, "Publish Driftwood", Run workflow (.github/workflows/driftwood-publish.yml).
set -euo pipefail
LABEL="${1:?what changed}"; WHICH="${2:-both}"
case "$WHICH" in both|owner|public|tester) ;; *) echo "second argument: both, owner, public or tester"; exit 1;; esac
VARIANT=IccPublic; CHANNEL=stable; [ "$WHICH" != tester ] || { VARIANT=IccTester; CHANNEL=owner; }
: "${RELEASE_KEY:?set RELEASE_KEY}"
: "${ANDROID_HOME:?set ANDROID_HOME to the Android SDK}"
export -n RELEASE_KEY ${SIGNING_KEY+SIGNING_KEY}   # this script's own: Gradle and the other tools never get them
API=${NOVA_API:-https://hardware.oceanlive.org}
HERE="$(cd "$(dirname "$0")/../../android" && pwd)"
TOOLS="$(cd "$(dirname "$0")" && pwd)"
BT="$ANDROID_HOME/build-tools/36.0.0"; AAPT2="$ANDROID_HOME/build-tools/34.0.0/aapt2"
[ -x "$BT/apksigner" ] && [ -x "$AAPT2" ] || { echo "needs Android build-tools 36.0.0 and 34.0.0"; exit 1; }
GRADLE_OFFLINE=${GRADLE_OFFLINE:-}   # set to --offline on a machine without network
TMP="$(mktemp -d)"; chmod 700 "$TMP"; trap 'rm -rf "$TMP"' EXIT

# Certificates (a certificate hash is public, not a key): the owner's test key and Ocean Live's release key. A car only
# takes an update signed with the key it already has, so an APK signed with any other is never uploaded.
OWNER_CERT=bdbb0240218880c56bf70897e4f9ffe1baf00bfd7d54ee373773d3a4224107e1
PUBLIC_CERT=b291a3d8389cf9b05338a49ce4774bf80caf3141aa91cea52ec63038569c2cdd

# The secret header comes from a pipe, not the command line (other users of the machine can list those).
get() { curl -fsS --connect-timeout 15 --max-time 120 --retry 3 --retry-connrefused "$@"; }
key() { get -H @<(printf 'Authorization: Bearer %s' "${SIGNING_KEY:-$RELEASE_KEY}") "$API/api/admin/signing?name=$1" -o "$TMP/$1"; }
j() { python3 -c "import json,sys;print(json.load(open(sys.argv[1]))[sys.argv[2]])" "$TMP/nova-icc-release.json" "$1"; }
mask() { [ "${GITHUB_ACTIONS:-}" != true ] || [ -z "$1" ] || echo "::add-mask::${1//%/%25}"; }   # never shown in a public log

# Next build numbers: one past the "(build N)" in the label of what each target has out now.
next() {  # stdin: the server's answer
  python3 -c '
import json,re,sys
u=(json.load(sys.stdin) or {}).get("update") or {}
m=re.search(r"\(build (\d+)\)", u.get("label",""))
print(int(m[1])+1 if m else "")'
}
number() { [[ "$1" =~ ^[1-9][0-9]{0,2}$ ]] || { echo "build number \"$1\" is not 1 to 999 (the versionCode has room for three digits)"; exit 1; }; }

cd "$HERE"
G=(./gradlew -q --no-daemon $GRADLE_OFFLINE -PnovaMinSdk=26)

check() {  # $1 apk: the parts every Driftwood build needs, then prints "version name"
  local m b; m="$("$AAPT2" dump xmltree "$1" --file AndroidManifest.xml 2>/dev/null)" || true
  for need in org.oceanlive.nova.ui.MainActivity 'org.oceanlive.nova.update.Updater$InstallResult' org.oceanlive.nova.NovaService; do
    grep -qF "\"$need\"" <<< "$m" || { echo "REFUSED: no $need. Nothing published." >&2; exit 1; }
  done
  ! grep -qF 'retired.RetiredActivity' <<< "$m" || { echo "REFUSED: retirement build. Nothing published." >&2; exit 1; }
  b="$("$AAPT2" dump badging "$1" 2>/dev/null)" || true
  echo "$b" | sed -nE "1s/.*versionCode='([0-9]+)' versionName='([^']+)'.*/\1 \2/p"
}
sign() {  # $1 built apk $2 signed apk $3 its certificate, then apksigner's key options
  local in="$1" out="$2" want="$3" got; shift 3
  python3 -I "$TOOLS/repack.py" "$in" "$TMP/r.apk"
  "$BT/zipalign" -P 16 -f 4 "$TMP/r.apk" "$TMP/ra.apk"
  "$BT/apksigner" sign "$@" --min-sdk-version 21 --v1-signing-enabled true --v2-signing-enabled true --out "$out" "$TMP/ra.apk"
  "$BT/apksigner" verify --min-sdk-version 21 "$out" >/dev/null
  got="$("$BT/apksigner" verify --min-sdk-version 21 --print-certs "$out" 2>/dev/null | sed -nE 's/^Signer #1 certificate SHA-256 digest: //p')"
  [ "$got" = "$want" ] || { echo "REFUSED: wrong signer (${got:-none}). Nothing published."; exit 1; }
}
enc() { python3 -c "import urllib.parse,sys;print(urllib.parse.quote(sys.argv[1]))" "$1"; }
upload() {  # $1 apk $2 target $3 version $4 label $5 channel
  # Not retried by itself: a lost answer can still mean it arrived.
  curl -fsS -X POST --connect-timeout 15 --max-time 1200 --speed-limit 1000 --speed-time 60 \
    -H @<(printf 'Authorization: Bearer %s' "$RELEASE_KEY") --data-binary @"$1" \
    "$API/api/admin/releases?target=$2&version=$3&label=$(enc "$4")&channel=$5" ||
    { echo; echo "Upload to $2 failed.${UP:+ Already published: $UP.} Look in /admin, Releases, before trying again: it may have arrived anyway."; exit 1; }
  echo " <- $2 ($3)"; UP="${UP:+$UP, }$2 ($3)"
}

# 1. Everyone else (app-icc-public). Built first and unsigned, before any key is on this machine; signed below.
if [ "$WHICH" != owner ]; then
  PUBLIC="${PUBLIC_BUILD_NUMBER:-$(get "$API/api/updates?target=app-icc-public" | next)}"
  [ -n "$PUBLIC" ] || { echo "can't tell the public build number: set PUBLIC_BUILD_NUMBER"; exit 1; }
  number "$PUBLIC"
  # a wrong key for the signing store stops here, not after the build
  get -H @<(printf 'Authorization: Bearer %s' "${SIGNING_KEY:-$RELEASE_KEY}") "$API/api/admin/signing?name=nova-icc-release.jks" -o /dev/null
  rm -rf "app/build/outputs/apk/${VARIANT/Icc/icc}"
  env -u NOVA_OWNER_KEY -u NOVA_ICC_STORE_FILE -u NOVA_ICC_STORE_PASSWORD -u NOVA_ICC_KEY_ALIAS -u NOVA_ICC_KEY_PASSWORD \
    PUBLIC_BUILD_NUMBER="$PUBLIC" "${G[@]}" ":app:assemble$VARIANT"
  mv "app/build/outputs/apk/${VARIANT/Icc/icc}/"*.apk "$TMP/public-unsigned.apk"   # app-iccPublic-unsigned.apk: no key, no signature
fi

key nova-icc-release.jks; key nova-icc-release.json
NOVA_ICC_STORE_PASSWORD="$(j storePassword)"; NOVA_ICC_KEY_ALIAS="$(j keyAlias)"; NOVA_ICC_KEY_PASSWORD="$(j keyPassword)"
mask "$NOVA_ICC_STORE_PASSWORD"; mask "$NOVA_ICC_KEY_PASSWORD"
if [ "$WHICH" != owner ]; then
  PUB="$TMP/public.apk"
  KS_PASS="$NOVA_ICC_STORE_PASSWORD" KEY_PASS="$NOVA_ICC_KEY_PASSWORD" sign "$TMP/public-unsigned.apk" "$PUB" "$PUBLIC_CERT" \
    --ks "$TMP/nova-icc-release.jks" --ks-pass env:KS_PASS --key-pass env:KEY_PASS --ks-key-alias "$NOVA_ICC_KEY_ALIAS"
  read -r PUB_V PUB_NAME <<< "$(check "$PUB")"; [ -n "${PUB_V:-}" ] || { echo "can't read the version"; exit 1; }
fi

# 2. The owner's car (app-icc): signed with the owner test key, carries the owner key. This build does get the release
# key: the Nova Switch bundled in it (android/switcher) is signed with it inside Gradle.
if [ "$WHICH" != public ] && [ "$WHICH" != tester ]; then
  key nova-owner-key.txt; key nova-icc-owner-test.keystore
  NOVA_OWNER_KEY="$(tr -d '\r\n ' < "$TMP/nova-owner-key.txt")"; mask "$NOVA_OWNER_KEY"
  BUILD="${BUILD_NUMBER:-$(get -H @<(printf 'X-Nova-Owner-Key: %s' "$NOVA_OWNER_KEY") "$API/api/updates?target=app-icc" | next)}"
  [ -n "$BUILD" ] || { echo "can't tell the owner build number: set BUILD_NUMBER"; exit 1; }
  number "$BUILD"
  NOVA_OWNER_KEY="$NOVA_OWNER_KEY" NOVA_ICC_STORE_FILE="$TMP/nova-icc-release.jks" NOVA_ICC_STORE_PASSWORD="$NOVA_ICC_STORE_PASSWORD" \
    NOVA_ICC_KEY_ALIAS="$NOVA_ICC_KEY_ALIAS" NOVA_ICC_KEY_PASSWORD="$NOVA_ICC_KEY_PASSWORD" BUILD_NUMBER="$BUILD" \
    "${G[@]}" :app:assembleIccFast -PnovaRequireOwnerKey=true -PnovaSwitchTestCerts="$OWNER_CERT"
  OWN="$TMP/owner.apk"
  sign app/build/outputs/apk/iccFast/app-iccFast.apk "$OWN" "$OWNER_CERT" --ks "$TMP/nova-icc-owner-test.keystore" \
    --ks-pass pass:android --key-pass pass:android --ks-key-alias androiddebugkey
  read -r OWN_V OWN_NAME <<< "$(check "$OWN")"; [ -n "${OWN_V:-}" ] || { echo "can't read the version"; exit 1; }
fi

# 3. Everything built, signed and checked: publish.
UP=
[ "$WHICH" = public ] || [ "$WHICH" = tester ] || upload "$OWN" app-icc "$OWN_V" "$OWN_NAME (build $BUILD) $LABEL" stable
[ "$WHICH" = owner ] || upload "$PUB" app-icc-public "$PUB_V" "$PUB_NAME (build $PUBLIC) $LABEL" "$CHANNEL"
echo "Done."
