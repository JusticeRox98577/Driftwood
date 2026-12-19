#!/usr/bin/env bash
# One-step Driftwood publish: runs the tests, then builds, signs and publishes
#   - the owner's car build (iccFast, target app-icc)
#   - the public build      (iccPublic, target app-icc-public)
# with the next build numbers, read from what the server has out now. Nothing is published if any test fails.
#
# Needs only RELEASE_KEY (the hardware.oceanlive.org upload key). The signing keys and the owner key are read from
# the server's private signing store with it (GET /api/admin/signing), so nothing secret lives in this repository.
#
#   RELEASE_KEY=<upload key> ./publish.sh "<what changed>" [both|owner|public]
#
# Run by hand from GitHub: Actions, "Publish Driftwood", Run workflow (.github/workflows/driftwood-publish.yml).
set -euo pipefail
LABEL="${1:?what changed}"; WHICH="${2:-both}"
case "$WHICH" in both|owner|public) ;; *) echo "second argument: both, owner or public"; exit 1;; esac
: "${RELEASE_KEY:?set RELEASE_KEY}"
: "${ANDROID_HOME:?set ANDROID_HOME to the Android SDK}"
API=${NOVA_API:-https://hardware.oceanlive.org}
HERE="$(cd "$(dirname "$0")/../../android" && pwd)"
TOOLS="$(cd "$(dirname "$0")" && pwd)"
BT="$ANDROID_HOME/build-tools/36.0.0"; AAPT2="$ANDROID_HOME/build-tools/34.0.0/aapt2"
[ -x "$BT/apksigner" ] && [ -x "$AAPT2" ] || { echo "needs Android build-tools 36.0.0 and 34.0.0"; exit 1; }
GRADLE_OFFLINE=${GRADLE_OFFLINE:-}   # set to --offline on a machine without network
TMP="$(mktemp -d)"; chmod 700 "$TMP"; trap 'rm -rf "$TMP"' EXIT

key() { curl -fsS -H "Authorization: Bearer $RELEASE_KEY" "$API/api/admin/signing?name=$1" -o "$TMP/$1"; }
key nova-icc-release.jks; key nova-icc-release.json
j() { python3 -c "import json,sys;print(json.load(open(sys.argv[1]))[sys.argv[2]])" "$TMP/nova-icc-release.json" "$1"; }
export NOVA_ICC_STORE_FILE="$TMP/nova-icc-release.jks"
export NOVA_ICC_STORE_PASSWORD="$(j storePassword)" NOVA_ICC_KEY_ALIAS="$(j keyAlias)" NOVA_ICC_KEY_PASSWORD="$(j keyPassword)"
if [ "$WHICH" != public ]; then
  key nova-owner-key.txt; key nova-icc-owner-test.keystore
  export NOVA_OWNER_KEY="$(tr -d '\r\n ' < "$TMP/nova-owner-key.txt")"
fi

# Next build numbers: one past the "(build N)" in the label of what each target has out now.
next() {
  local hdr=(); [ "$1" = app-icc ] && hdr=(-H "X-Nova-Owner-Key: $NOVA_OWNER_KEY")
  curl -fsS "${hdr[@]}" "$API/api/updates?target=$1" | python3 -c '
import json,re,sys
u=(json.load(sys.stdin) or {}).get("update") or {}
m=re.search(r"\(build (\d+)\)", u.get("label",""))
print(int(m[1])+1 if m else "")'
}
[ "$WHICH" = public ] || { BUILD="${BUILD_NUMBER:-$(next app-icc)}"; [ -n "$BUILD" ] || { echo "can't tell the owner build number: set BUILD_NUMBER"; exit 1; }; }
[ "$WHICH" = owner ] || { PUBLIC="${PUBLIC_BUILD_NUMBER:-$(next app-icc-public)}"; [ -n "$PUBLIC" ] || { echo "can't tell the public build number: set PUBLIC_BUILD_NUMBER"; exit 1; }; }
export BUILD_NUMBER="${BUILD:-1}" PUBLIC_BUILD_NUMBER="${PUBLIC:-1}"

cd "$HERE"
G=(./gradlew -q --no-daemon $GRADLE_OFFLINE -PnovaMinSdk=26)

# 1. Tests. Any failure stops here: nothing is published.
rm -rf app/build/test-results/testIccFastUnitTest
"${G[@]}" :app:testIccFastUnitTest || { echo "Tests failed: nothing published."; exit 1; }
python3 - <<'PY'
import glob,re
t=f=0
for x in glob.glob('app/build/test-results/testIccFastUnitTest/*.xml'):
    s=open(x).read(); m=re.search(r'tests="(\d+)".*?failures="(\d+)".*?errors="(\d+)"',s,re.S); t+=int(m[1]); f+=int(m[2])+int(m[3])
print(f"tests {t}, failures {f}")
assert t>0 and f==0, "tests failed: nothing published"
PY

check() {  # $1 apk: the parts every Driftwood build needs, then prints "version name"
  local m b; m="$("$AAPT2" dump xmltree "$1" --file AndroidManifest.xml 2>/dev/null)" || true
  for need in org.oceanlive.nova.ui.MainActivity 'org.oceanlive.nova.update.Updater$InstallResult' org.oceanlive.nova.NovaService; do
    grep -qF "\"$need\"" <<< "$m" || { echo "REFUSED: no $need. Nothing published." >&2; exit 1; }
  done
  ! grep -qF 'retired.RetiredActivity' <<< "$m" || { echo "REFUSED: retirement build. Nothing published." >&2; exit 1; }
  b="$("$AAPT2" dump badging "$1" 2>/dev/null)" || true
  echo "$b" | sed -nE "1s/.*versionCode='([0-9]+)' versionName='([^']+)'.*/\1 \2/p"
}
enc() { python3 -c "import urllib.parse,sys;print(urllib.parse.quote(sys.argv[1]))" "$1"; }
upload() {  # $1 apk $2 target $3 version $4 label
  curl -fsS -X POST -H "Authorization: Bearer $RELEASE_KEY" --data-binary @"$1" \
    "$API/api/admin/releases?target=$2&version=$3&label=$(enc "$4")&channel=stable"; echo " <- $2 ($3)"
}

# 2. The owner's car (app-icc): signed with the owner test key, carries the owner key.
if [ "$WHICH" != public ]; then
  "${G[@]}" :app:assembleIccFast -PnovaRequireOwnerKey=true \
    -PnovaSwitchTestCerts=bdbb0240218880c56bf70897e4f9ffe1baf00bfd7d54ee373773d3a4224107e1
  OWN=app/build/outputs/apk/iccFast/app-iccFast.apk
  python3 -I "$TOOLS/repack.py" "$OWN" "$TMP/r.apk"
  "$BT/zipalign" -P 16 -f 4 "$TMP/r.apk" "$TMP/ra.apk"
  "$BT/apksigner" sign --ks "$TMP/nova-icc-owner-test.keystore" --ks-pass pass:android --key-pass pass:android \
    --ks-key-alias androiddebugkey --min-sdk-version 21 --v1-signing-enabled true --v2-signing-enabled true --out "$OWN" "$TMP/ra.apk"
  "$BT/apksigner" verify --min-sdk-version 21 "$OWN" >/dev/null
  read -r V NAME <<< "$(check "$OWN")"; [ -n "${V:-}" ] || { echo "can't read the version"; exit 1; }
  upload "$OWN" app-icc "$V" "$NAME (build $BUILD) $LABEL"
fi

# 3. Everyone else (app-icc-public): signed with Ocean Live's release key, same signer as the build already out.
if [ "$WHICH" != owner ]; then
  "${G[@]}" :app:assembleIccPublic
  PUB=app/build/outputs/apk/iccPublic/app-iccPublic.apk
  python3 -I "$TOOLS/repack.py" "$PUB" "$TMP/p.apk"
  "$BT/zipalign" -P 16 -f 4 "$TMP/p.apk" "$TMP/pa.apk"
  "$BT/apksigner" sign --ks "$NOVA_ICC_STORE_FILE" --ks-pass "pass:$NOVA_ICC_STORE_PASSWORD" --key-pass "pass:$NOVA_ICC_KEY_PASSWORD" \
    --ks-key-alias "$NOVA_ICC_KEY_ALIAS" --min-sdk-version 21 --v1-signing-enabled true --v2-signing-enabled true --out "$PUB" "$TMP/pa.apk"
  "$BT/apksigner" verify --min-sdk-version 21 "$PUB" >/dev/null
  CERT="$("$BT/apksigner" verify --print-certs "$PUB" 2>/dev/null | sed -nE 's/^Signer #1 certificate SHA-256 digest: //p')"
  [ "$CERT" = b291a3d8389cf9b05338a49ce4774bf80caf3141aa91cea52ec63038569c2cdd ] || { echo "REFUSED: wrong signer. Nothing published."; exit 1; }
  read -r V NAME <<< "$(check "$PUB")"; [ -n "${V:-}" ] || { echo "can't read the version"; exit 1; }
  upload "$PUB" app-icc-public "$V" "$NAME (build $PUBLIC) $LABEL"
fi
echo "Done."
