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
#   RELEASE_KEY=<upload key> ./publish.sh "<what changed>" [both|owner|public|beta|tester]
#
# beta: the public build (iccPublic, same key) to channel "beta" of app-icc-public, for every car with Beta updates on.
# Needs BETA_TEST="<what to test>" as well: the note made from both (beta_note.py) is in the build, under "What's new".
# On GitHub: "Publish Driftwood beta" (.github/workflows/driftwood-beta.yml), which Justice approves.
#
# tester: the testers' build alone (iccTester: the public build with the test pages, signed with the same key), to channel
# "owner" of app-icc-public, which only the cars on the owner's list get. After the public build of the same version, with
# the number after it (it is taken from there).
#
# Public, beta and tester builds share one count: the next number is one past the highest any of the three has out, so a
# car on a beta always takes the next public build. Whatever isn't above the public and beta builds out now is refused.
#
# BUILD_NUMBER (owner) and PUBLIC_BUILD_NUMBER (public, beta, tester) set the build numbers by hand. Do that after retiring
# the newest build in /admin: the server only tells what is out now, so the retired build's number would be used again, and
# a car that already has it would never see the new one.
#
# ONLY=<choice> refuses every other choice (the beta workflow sets ONLY=beta).
#
# The owner's car build stops while nobody says whether it has backup drawings of its own (ui/BackupDrawings.kt): the
# Gradle property driftwoodBackupDrawings in ~/.gradle/gradle.properties, the full path of their folder or "none". On
# GitHub there are none, so publish that build from the computer that has them, and only "public" there.
#
# Run by hand from GitHub: Actions, "Publish Driftwood", Run workflow (.github/workflows/driftwood-publish.yml).
set -euo pipefail
LABEL="${1:?what changed}"; WHICH="${2:-both}"
case "$WHICH" in both|owner|public|beta|tester) ;; *) echo "second argument: both, owner, public, beta or tester"; exit 1;; esac
[ -z "${ONLY:-}" ] || [ "$WHICH" = "$ONLY" ] || { echo "REFUSED: only \"$ONLY\" may be published here, not \"$WHICH\"."; exit 1; }
VARIANT=IccPublic; CHANNEL=stable
case "$WHICH" in beta) CHANNEL=beta;; tester) VARIANT=IccTester; CHANNEL=owner;; esac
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

# The car data bridge's payload, which isn't in this repository: public, beta and tester builds get it from the server's
# private signing store (bridge.dex), and only exactly this one. A new bridge: put it there and its SHA-256 here.
BRIDGE_SHA256=45fb686187690b92f7d4450970bbfafee817af63ff5ae160fc88e05461f3c9bf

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
# What cars get from app-icc-public now: $1 the file for the answer, $2 the channel, then curl options. Asked anew each time.
out_now() { local to="$1" c="$2"; shift 2; get "$@" "$API/api/updates?target=app-icc-public&channel=$c&now=$(date +%s)" -o "$to"; }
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
upload() {  # $1 apk $2 target $3 version $4 label $5 channel $6 notes (empty: the server takes them from the label)
  # Not retried by itself: a lost answer can still mean it arrived.
  curl -fsS -X POST --connect-timeout 15 --max-time 1200 --speed-limit 1000 --speed-time 60 \
    -H @<(printf 'Authorization: Bearer %s' "$RELEASE_KEY") --data-binary @"$1" \
    "$API/api/admin/releases?target=$2&version=$3&label=$(enc "$4")&channel=$5${6:+&notes=$(enc "$6")}" ||
    { echo; echo "Upload to $2 failed.${UP:+ Already published: $UP.} Look in /admin, Releases, before trying again: it may have arrived anyway."; exit 1; }
  echo " <- $2 ($3)"; UP="${UP:+$UP, }$2 ($3)"
}

# 1. Everyone else (app-icc-public). Built first and unsigned, before any key is on this machine; signed below.
if [ "$WHICH" != owner ]; then
  NOTE=; NOTE_DIR=
  if [ "$WHICH" = beta ]; then
    NOTE="$(python3 -I "$TOOLS/beta_note.py" "$LABEL" "${BETA_TEST:?what to test}")"
    NOTE_DIR="$TMP/note"; mkdir -p "$NOTE_DIR/help"; printf '%s\n' "$NOTE" > "$NOTE_DIR/help/beta_note.txt"
  fi
  PUBLIC="${PUBLIC_BUILD_NUMBER:-}"
  if [ -z "$PUBLIC" ]; then
    out_now "$TMP/stable.json" stable; out_now "$TMP/beta.json" beta; cp "$TMP/beta.json" "$TMP/tester.json"
    # The testers' builds are told only to a car on the owner's list, so ask as one of those (no car on it: nobody has any).
    get -H @<(printf 'Authorization: Bearer %s' "$RELEASE_KEY") "$API/api/admin/releases/cars" -o "$TMP/cars.json" ||
      { echo "can't tell the testers' builds: look in /admin, Releases, and set PUBLIC_BUILD_NUMBER"; exit 1; }
    CAR="$(python3 -c 'import json,sys; c=json.load(open(sys.argv[1]))["cars"]; print(c[0]["id"] if c else "")' "$TMP/cars.json")"; mask "$CAR"
    [ -z "$CAR" ] || out_now "$TMP/tester.json" beta -H @<(printf 'X-Nova-Library: %s' "$CAR")
    PUBLIC="$(python3 -I "$TOOLS/highest_build.py" "$TMP/stable.json" "$TMP/beta.json" "$TMP/tester.json")"
    PUBLIC=$((${PUBLIC% *} + 1))
    [ "$PUBLIC" != 1 ] || { echo "can't tell the public build number (nothing is out): set PUBLIC_BUILD_NUMBER"; exit 1; }
  fi
  number "$PUBLIC"
  # (a wrong key for the signing store stops here, not after the build)
  key bridge.dex || { echo "REFUSED: the car data bridge (bridge.dex) can't be read from the signing store. Nothing published."; exit 1; }
  BRIDGE="$(python3 -c 'import hashlib,sys; print(hashlib.sha256(open(sys.argv[1], "rb").read()).hexdigest())' "$TMP/bridge.dex")"
  [ "$BRIDGE" = "$BRIDGE_SHA256" ] || { echo "REFUSED: bridge.dex in the signing store isn't the one publish.sh names (BRIDGE_SHA256). Nothing published."; exit 1; }
  mkdir -p "$TMP/assets/bridge"; mv "$TMP/bridge.dex" "$TMP/assets/bridge/"
  rm -rf "app/build/outputs/apk/${VARIANT/Icc/icc}"
  env -u NOVA_OWNER_KEY -u NOVA_ICC_STORE_FILE -u NOVA_ICC_STORE_PASSWORD -u NOVA_ICC_KEY_ALIAS -u NOVA_ICC_KEY_PASSWORD \
    PUBLIC_BUILD_NUMBER="$PUBLIC" "${G[@]}" ":app:assemble$VARIANT" -PdriftwoodBetaNote="$NOTE_DIR" -PdriftwoodBridgeAssets="$TMP/assets"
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
  has() { python3 -c 'import sys,zipfile; print("yes" if sys.argv[2] in zipfile.ZipFile(sys.argv[1]).namelist() else "no")' "$PUB" "$1"; }
  [ "$(has assets/help/beta_note.txt)" = "$([ "$WHICH" = beta ] && echo yes || echo no)" ] ||
    { echo "REFUSED: a beta has its note in it and no other build has. Nothing published."; exit 1; }
  python3 -c 'import hashlib,sys,zipfile; z=zipfile.ZipFile(sys.argv[1]); n="assets/bridge/bridge.dex"
sys.exit(n not in z.namelist() or hashlib.sha256(z.read(n)).hexdigest() != sys.argv[2])' "$PUB" "$BRIDGE_SHA256" ||
    { echo "REFUSED: the car data bridge isn't in this build. Nothing published."; exit 1; }
  echo "Car data bridge in this build: yes"
fi

# 2. The owner's car (app-icc): signed with the owner test key, carries the owner key. This build does get the release
# key: the Nova Switch bundled in it (android/switcher) is signed with it inside Gradle.
if [ "$WHICH" = both ] || [ "$WHICH" = owner ]; then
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

# 3. Everything built, signed and checked: publish. First asked once more what is out: another publish may have finished
# meanwhile, and a car on a beta would never take a build that isn't above it.
if [ "$WHICH" != owner ]; then
  out_now "$TMP/stable.json" stable; out_now "$TMP/beta.json" beta
  OUT="$(python3 -I "$TOOLS/highest_build.py" "$TMP/stable.json" "$TMP/beta.json")"
  [ "$PUB_V" -gt "${OUT#* }" ] || {
    echo "REFUSED: $PUB_V isn't above ${OUT#* }, which is out now, so cars that have that one wouldn't take it. Nothing published."
    echo "Raise driftwoodVersion if it is lower than that build's, else start again (it takes the next number)."; exit 1; }
fi
UP=
[ "$WHICH" != both ] && [ "$WHICH" != owner ] || upload "$OWN" app-icc "$OWN_V" "$OWN_NAME (build $BUILD) $LABEL" stable
[ "$WHICH" = owner ] || upload "$PUB" app-icc-public "$PUB_V" "$PUB_NAME (build $PUBLIC) $LABEL" "$CHANNEL" "$NOTE"
echo "Done."
