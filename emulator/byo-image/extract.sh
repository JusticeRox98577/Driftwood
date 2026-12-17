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
JOINED=0      # 1 when this script made local/work/system.img (only then is it removed at the end)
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
SRC="$(cd "$(dirname "$SRC")" && pwd)/$(basename "$SRC")"

case "$SRC/" in
  "$KIT"/*) [ "${SRC#"$OUT"}" != "$SRC" ] || { echo "the image must not be inside the kit (only ./local is ignored by git)" >&2; exit 1; } ;;
esac
# local/work is this script's scratch space, emptied as it goes: keep your own files out of it
case "$SRC/" in
  "$OUT/work/"*) echo "the image must not be inside local/work (this script clears that folder); move it elsewhere" >&2; exit 1 ;;
esac

mkdir -p "$OUT/apks" "$OUT/meta" "$OUT/props" "$OUT/work"
cat > "$OUT/README.txt" <<'EOF'
Files extracted from your own ICC image by byo-image/extract.sh. Private: this folder is git-ignored.
Do not commit, publish or share anything in it.
EOF

sha() { if command -v sha256sum >/dev/null; then sha256sum "$1" | cut -d' ' -f1; else shasum -a 256 "$1" | cut -d' ' -f1; fi; }

# ---- from a folder of system files ----
copy_tree() {
  local root="$1" sys=""
  if [ -d "$root/system/priv-app" ]; then sys="$root/system"
  elif [ -d "$root/priv-app" ]; then sys="$root"
  else return 1; fi
  echo "System files: $sys"
  local dirs=(priv-app); [ "$WITH_APP" = 1 ] && dirs+=(app)
  for d in "${dirs[@]}"; do
    [ -d "$sys/$d" ] || continue
    find "$sys/$d" -name '*.apk' -type f | while read -r apk; do
      rel="${apk#"$sys"/}"
      mkdir -p "$OUT/apks/$(dirname "$rel")"
      cp -p "$apk" "$OUT/apks/$rel"
    done
  done
  [ -f "$sys/build.prop" ] && cp -p "$sys/build.prop" "$OUT/meta/build.prop"
  return 0
}

# ---- from a raw ext4 image (debugfs, read-only) ----
copy_image() {
  local img="$1"
  command -v debugfs >/dev/null || { echo "debugfs not found: install e2fsprogs (or mount the image and pass the folder)" >&2; exit 1; }
  local prefix=""
  if debugfs -R "ls -l /system/priv-app" "$img" 2>/dev/null | grep -q .; then prefix="/system"
  elif debugfs -R "ls -l /priv-app" "$img" 2>/dev/null | grep -q .; then prefix=""
  else echo "no priv-app folder in $img (is it the system partition?)" >&2; exit 1; fi
  echo "System image: $img (files under ${prefix:-/})"
  local dirs=(priv-app); [ "$WITH_APP" = 1 ] && dirs+=(app)
  for d in "${dirs[@]}"; do
    rm -rf "$OUT/work/dump"; mkdir -p "$OUT/work/dump"
    debugfs -R "rdump $prefix/$d $OUT/work/dump" "$img" >/dev/null 2>&1 || continue
    [ -d "$OUT/work/dump/$d" ] || continue
    (cd "$OUT/work/dump" && find "$d" -name '*.apk' -type f) | while read -r rel; do
      mkdir -p "$OUT/apks/$(dirname "$rel")"
      cp "$OUT/work/dump/$rel" "$OUT/apks/$rel"
    done
  done
  rm -rf "$OUT/work/dump"
  debugfs -R "dump $prefix/build.prop $OUT/meta/build.prop" "$img" >/dev/null 2>&1 || true
}

if [ -d "$SRC" ] && copy_tree "$SRC"; then
  :
elif [ -d "$SRC" ] && ls "$SRC"/system_a.0* >/dev/null 2>&1; then
  echo "Joining the split system image pieces into local/work/system.img (this needs as much free space as the image)"
  JOINED=1
  cat "$SRC"/system_a.0* > "$OUT/work/system.img"
  copy_image "$OUT/work/system.img"
elif [ -f "$SRC" ]; then
  copy_image "$SRC"
else
  echo "Don't know how to read $SRC: give a folder with system files, a system image, or a folder with system_a.0* pieces." >&2
  exit 1
fi

# ---- the list of what was copied ----
: > "$OUT/meta/apks.txt"
(cd "$OUT/apks" && find . -name '*.apk' -type f | sort) | while read -r rel; do
  f="$OUT/apks/${rel#./}"
  printf '%s\t%s\t%s\n' "${rel#./}" "$(wc -c < "$f" | tr -d ' ')" "$(sha "$f")" >> "$OUT/meta/apks.txt"
done
echo "APKs copied: $(wc -l < "$OUT/meta/apks.txt" | tr -d ' ') (list: local/meta/apks.txt)"
[ -f "$OUT/meta/build.prop" ] && grep -E '^ro\.(build\.version\.(release|sdk)|build\.id|product\.cpu\.abi)=' "$OUT/meta/build.prop" || true

# ---- the property list ----
if [ -n "$PROPS" ]; then
  [ -f "$PROPS" ] || { echo "property list not found: $PROPS" >&2; exit 1; }
  cp "$PROPS" "$OUT/props/"
  case "$PROPS" in
    *.json)
      cp "$PROPS" "$OUT/props/catalog.json" ;;
    *.csv)
      if head -1 "$PROPS" | grep -q 'id_decimal'; then
        python3 -I "$KIT/tools/gen_catalog.py" --csv "$PROPS" --out "$OUT/props/catalog.json"
      else
        echo "The CSV has no id_decimal column: copied as is, no catalog.json made."
      fi ;;
  esac
  [ -f "$OUT/props/catalog.json" ] && echo "Catalog: local/props/catalog.json (install-local.sh --catalog pushes it to the emulator)"
fi

[ "$JOINED" = 1 ] && rm -f "$OUT/work/system.img"
echo "Done. Everything is in $OUT (git-ignored)."
