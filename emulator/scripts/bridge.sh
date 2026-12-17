#!/usr/bin/env bash
# Sends one command to the simulator's bridge (through start.sh's adb forward) and prints the reply.
#
#   scripts/bridge.sh GETI 557844999
#   scripts/bridge.sh SIM GEAR D
#
# Why not just "printf ... | nc": macOS's nc closes its sending side as soon as the input ends, and adb's port
# forward takes that as a hang-up, so the reply never arrives. Keeping the input open for a moment avoids it.
set -euo pipefail
[ $# -gt 0 ] || { sed -n '2,6p' "$0"; exit 2; }
PORT="${ICC_BRIDGE_PORT:-8899}"
command -v nc >/dev/null 2>&1 || { echo "nc not found" >&2; exit 1; }
reply="$( (printf '%s\n' "$*"; sleep "${ICC_BRIDGE_WAIT:-1}") | nc 127.0.0.1 "$PORT" 2>/dev/null || true)"
[ -n "$reply" ] || { echo "no reply: is the emulator running with the simulator (scripts/start.sh)?" >&2; exit 1; }
printf '%s\n' "$reply"
