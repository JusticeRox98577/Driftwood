# Which emulator to work on. Sourced by start.sh and byo-image/install-local.sh (not run by itself); needs $ADB_BIN.
AVD_NAME="icc-sim"

# is_emulator <serial>: true for an Android emulator, so a phone that is plugged in is never changed
is_emulator() {
  case "$("$ADB_BIN" -s "$1" shell 'getprop ro.kernel.qemu; getprop ro.boot.qemu' 2>/dev/null | tr -d '\r\n')" in
    *1*) return 0 ;;
  esac
  return 1
}

running_emulators() {
  "$ADB_BIN" devices | awk '$2 == "device" && ($1 ~ /^emulator-/ || $1 == "127.0.0.1:19250") { print $1 }'
}

# find_icc_sim: prints the serial of the running "icc-sim" emulator, or nothing. 127.0.0.1:19250 is that one too:
# start.sh --adb-tcp makes it, and the emulator's own name can't be asked there.
find_icc_sim() {
  local s name
  for s in $(running_emulators); do
    name="$("$ADB_BIN" -s "$s" emu avd name 2>/dev/null </dev/null | tr -d '\r' | head -1 || true)"
    if [ "$name" = "$AVD_NAME" ] || [ "$s" = "127.0.0.1:19250" ]; then echo "$s"; return 0; fi
  done
}

# find_emulator: prints the serial of the running "icc-sim" emulator, else of the only emulator that is running.
# Prints nothing when there is none, or several others.
find_emulator() {
  local s
  s="$(find_icc_sim)"
  [ -n "$s" ] || s="$(running_emulators)"
  case "$s" in *[[:space:]]*) ;; *) echo "$s" ;; esac
}

# pick_running_emulator: sets SERIAL to $ANDROID_SERIAL (it must be an emulator) or to what find_emulator finds
pick_running_emulator() {
  if [ -n "${ANDROID_SERIAL:-}" ]; then
    SERIAL="$ANDROID_SERIAL"
    is_emulator "$SERIAL" || { echo "ANDROID_SERIAL=$SERIAL is not a running emulator: nothing done." >&2; return 1; }
    return 0
  fi
  SERIAL="$(find_emulator)"
  [ -n "$SERIAL" ] || { echo "No running $AVD_NAME emulator found (or several others): start it, or set ANDROID_SERIAL to one from \"adb devices\"." >&2; return 1; }
}
