#!/usr/bin/env bash
# Bring your own image: copies apps and settings from YOUR OWN ICC image into ./local (never committed).
#
#   byo-image/extract.sh <image path> [--props <property list.csv|catalog.json>] [--with-app]
#
# <image path> is one of:
#   - a folder with the system files: the root of a mounted system partition (with system/priv-app) or the
#     system folder itself (with priv-app)
#   - a raw system image file (ext4), or a folder with its split pieces system_a.000, system_a.001, ...
#     (read with debugfs from e2fsprogs: no root, no mounting)
#
# What it writes, all under local/ (git-ignored):
#   local/apks/priv-app/...   the priv-app APKs (and local/apks/app/... with --with-app)
#   local/meta/build.prop     the image's build.prop
#   local/meta/apks.txt       path, size and sha256 of each APK copied
#   local/props/              your property list, and catalog.json made from it (when it is a CSV with
#                             the columns id_hex,id_decimal,name,type,area,category,direction)
#
# The image is only read. Use only an image of a unit you own. Nothing from ./local is ever part of this kit:
# don't commit, publish or share it.
set -euo pipefail

HERE="$(cd "$(dirname "$0")" && pwd)"
KIT="$(cd "$HERE/.." && pwd)"
OUT="$KIT/local"

SRC=""
PROPS=""
WITH_APP=0
while [ $# -gt 0 ]; do
  case "$1" in
    --props) [ $# -ge 2 ] || { echo "--props needs a file" >&2; exit 2; }; PROPS="$2"; shift ;;
    --with-app) WITH_APP=1 ;;
    -h|--help) sed -n '2,22p' "$0"; exit 0 ;;
    -*) echo "unknown option: $1" >&2; exit 2 ;;
    *) [ -z "$SRC" ] && SRC="$1" || { echo "one image path only" >&2; exit 2; } ;;
  esac
  shift
done
[ -n "$SRC" ] || { sed -n '2,22p' "$0"; exit 2; }
[ -e "$SRC" ] || { echo "not found: $SRC" >&2; exit 1; }
[ -z "$PROPS" ] || [ -f "$PROPS" ] || { echo "property list not found: $PROPS" >&2; exit 1; }
SRC="$(cd "$(dirname "$SRC")" && pwd)/$(basename "$SRC")"
[ -z "$PROPS" ] || PROPS="$(cd "$(dirname "$PROPS")" && pwd)/$(basename "$PROPS")"

case "$SRC/" in
  "$KIT"/*) [ "${SRC#"$OUT"}" != "$SRC" ] || { echo "the image must not be inside the kit (only ./local is ignored by git)" >&2; exit 1; } ;;
esac
# local/work is this script's scratch space, emptied as it goes: keep your own files out of it
case "$SRC/" in
  "$OUT/work/"*|"$OUT/apks/"*|"$OUT/meta/"*)
    echo "the image must not be inside local/work, local/apks or local/meta (this script clears them); move it elsewhere" >&2; exit 1 ;;
esac

mkdir -p "$OUT/apks" "$OUT/meta" "$OUT/props" "$OUT/work"
# the joined image can be several GB: never leave it behind, also when something fails or on Ctrl-C
trap 'rm -rf "$OUT/work/system.img" "$OUT/work/dump" "$OUT/work/build.prop" "$OUT/work/errors.txt"' EXIT
trap 'exit 130' INT TERM
cat > "$OUT/README.txt" <<'EOF'
Files extracted from your own ICC image by byo-image/extract.sh. Private: this folder is git-ignored.
Do not commit, publish or share anything in it.
EOF

sha() { if command -v sha256sum >/dev/null; then sha256sum "$1" | cut -d' ' -f1; else shasum -a 256 "$1" | cut -d' ' -f1; fi; }

DIRS=(priv-app); [ "$WITH_APP" = 1 ] && DIRS+=(app)

# Before copying: nothing left from an earlier image (another version's APKs would mix with this one's).
fresh() { rm -rf "$OUT/apks"; mkdir -p "$OUT/apks"; rm -f "$OUT/meta/apks.txt" "$OUT/meta/build.prop"; }

# ---- from a folder of system files ----
copy_tree() {
  local sys="$1" d rel
  echo "System files: $sys"
  fresh
  for d in "${DIRS[@]}"; do
    [ -d "$sys/$d" ] || continue
    (cd "$sys" && find "$d" -name '*.apk' -type f) | while IFS= read -r rel; do
      mkdir -p "$OUT/apks/$(dirname "$rel")"
      cp -p "$sys/$rel" "$OUT/apks/$rel"
    done
  done
  [ ! -f "$sys/build.prop" ] || cp -p "$sys/build.prop" "$OUT/meta/build.prop"
}

# ---- from a raw ext4 image (debugfs, read-only) ----
need_debugfs() {
  command -v debugfs >/dev/null || { echo "debugfs not found: install e2fsprogs (or mount the image and pass the folder)" >&2; exit 1; }
}

# u32 <file> <offset>: a little-endian 32-bit number of the file
u32() { od -An -v -tu1 -j "$2" -N 4 "$1" | awk '{ print $1 + 256 * ($2 + 256 * ($3 + 256 * $4)) }'; }
size_of() { wc -c < "$1" | tr -d ' '; }

# The file system's own size against the file's: a cut-off image (or a missing last piece) still lists its folders,
# but the APKs in the missing part would come out as garbage.
check_image() {
  local img="$1" have want
  if [ "$(u32 "$img" 0)" = 3978755898 ]; then      # 0xED26FF3A
    echo "$img is an Android sparse image: make it a raw one first (simg2img in.img out.img)" >&2; exit 1
  fi
  [ "$(od -An -v -tx1 -j 1080 -N 2 "$img" | tr -d ' \n')" = 53ef ] || { echo "$img is not an ext4 image (is it the system partition?)" >&2; exit 1; }
  have="$(size_of "$img")"
  want=$(( $(u32 "$img" 1028) * (1024 << $(u32 "$img" 1048)) ))
  [ "$have" -ge "$want" ] || { echo "$img is cut short: $have bytes, its file system has $want. Is a piece missing?" >&2; exit 1; }
}

copy_image() {
  local img="$1" prefix="" d rel
  check_image "$img"
  if debugfs -R "ls -l /system/priv-app" "$img" 2>/dev/null | grep . >/dev/null; then prefix="/system"
  elif debugfs -R "ls -l /priv-app" "$img" 2>/dev/null | grep . >/dev/null; then prefix=""
  else echo "no priv-app folder in $img (is it the system partition?)" >&2; exit 1; fi
  echo "System image: $img (files under ${prefix:-/})"
  fresh
  # debugfs splits its command at spaces, so it runs in local/work and gets relative names
  cd "$OUT/work"
  for d in "${DIRS[@]}"; do
    rm -rf dump; mkdir dump
    # it exits 0 also when a file fails, so read what it says. As an ordinary user it can't set the owners: fine.
    debugfs -R "rdump $prefix/$d dump" "$img" 2>errors.txt >/dev/null || true
    if grep -v -e '^debugfs [0-9]' -e 'changing ownership' errors.txt | grep . >&2; then
      # /app may not exist; priv-app does (checked above)
      if [ "$d" = app ] && [ ! -d "dump/$d" ]; then continue; fi
      echo "Not every file of $prefix/$d could be copied (see above): stopped." >&2; exit 1
    fi
    find "dump/$d" -name '*.apk' -type f | while IFS= read -r rel; do
      rel="${rel#dump/}"
      mkdir -p "$OUT/apks/$(dirname "$rel")"
      mv "dump/$rel" "$OUT/apks/$rel"
    done
  done
  rm -rf dump
  debugfs -R "dump $prefix/build.prop build.prop" "$img" >/dev/null 2>&1 || true
  if [ -s build.prop ]; then mv build.prop "$OUT/meta/build.prop"; else echo "(no build.prop in this image)"; fi
  cd "$KIT"
}

# Joins system_a.000, system_a.001, ... (any number of them) into local/work/system.img.
join_pieces() {
  local n=0 all=0 total=0 free f pieces=()
  while f="$SRC/system_a.$(printf '%03d' "$n")"; [ -f "$f" ]; do
    pieces+=("$f"); total=$((total + $(size_of "$f"))); n=$((n + 1))
  done
  for f in "$SRC"/system_a.[0-9][0-9][0-9]*; do [ ! -f "$f" ] || all=$((all + 1)); done
  [ "$n" -gt 0 ] && [ "$n" = "$all" ] || { echo "The pieces in $SRC don't follow on: system_a.$(printf '%03d' "$n") is missing." >&2; exit 1; }
  free="$(df -Pk "$OUT/work" | awk 'NR == 2 { print $4 }')"
  [ "$((total / 1024))" -lt "$free" ] || { echo "Joining needs $((total / 1048576)) MB of free space in $OUT/work; there is $((free / 1024)) MB." >&2; exit 1; }
  echo "Joining the $n pieces of the system image into local/work/system.img ($((total / 1048576)) MB, removed afterwards)"
  cat "${pieces[@]}" > "$OUT/work/system.img"
}

if [ -d "$SRC/system/priv-app" ]; then copy_tree "$SRC/system"
elif [ -d "$SRC/priv-app" ]; then copy_tree "$SRC"
elif [ -d "$SRC" ] && ls "$SRC"/system_a.[0-9][0-9][0-9]* >/dev/null 2>&1; then
  need_debugfs
  join_pieces
  copy_image "$OUT/work/system.img"
elif [ -f "$SRC" ]; then
  need_debugfs
  copy_image "$SRC"
else
  echo "Don't know how to read $SRC: give a folder with system files, a system image, or a folder with system_a.000, system_a.001, ..." >&2
  exit 1
fi

# ---- the list of what was copied ----
: > "$OUT/meta/apks.txt"
(cd "$OUT/apks" && find . -name '*.apk' -type f | sort) | while IFS= read -r rel; do
  f="$OUT/apks/${rel#./}"
  printf '%s\t%s\t%s\n' "${rel#./}" "$(wc -c < "$f" | tr -d ' ')" "$(sha "$f")" >> "$OUT/meta/apks.txt"
done
COUNT="$(wc -l < "$OUT/meta/apks.txt" | tr -d ' ')"
[ "$COUNT" -gt 0 ] || { echo "No APKs found in $SRC: nothing copied." >&2; exit 1; }
echo "APKs copied: $COUNT (list: local/meta/apks.txt)"
[ -f "$OUT/meta/build.prop" ] && grep -E '^ro\.(build\.version\.(release|sdk)|build\.id|product\.cpu\.abi)=' "$OUT/meta/build.prop" || true

# ---- the property list ----
if [ -n "$PROPS" ]; then
  [ "$PROPS" -ef "$OUT/props/catalog.json" ] || rm -f "$OUT/props/catalog.json"       # an older list's, in case this one can't be made into a catalog
  # (-ef: the list may already be the one in local/props, and cp fails on copying a file onto itself)
  [ "$PROPS" -ef "$OUT/props/$(basename "$PROPS")" ] || cp "$PROPS" "$OUT/props/"
  case "$PROPS" in
    *.json)
      [ "$PROPS" -ef "$OUT/props/catalog.json" ] || cp "$PROPS" "$OUT/props/catalog.json" ;;
    *.csv)
      if head -1 "$PROPS" | grep -q 'id_decimal'; then
        python3 -I "$KIT/tools/gen_catalog.py" --csv "$PROPS" --allow-missing --out "$OUT/props/catalog.json"
      else
        echo "The CSV has no id_decimal column: copied as is, no catalog.json made."
      fi ;;
  esac
  [ ! -f "$OUT/props/catalog.json" ] || echo "Catalog: local/props/catalog.json (install-local.sh --catalog pushes it to the emulator)"
fi

echo "Done. Everything is in $OUT (git-ignored)."
