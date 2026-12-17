#!/bin/sh
# Post-routing steps: import a Freerouting session, restore the outer GND pours, fan GND pads out to
# the planes, stitch the pours, and report DRC. Usage: hw/tools/finish.sh path/to/nova-core.ses
set -e
T=$(dirname "$0")
PY=/usr/bin/python3
$PY "$T/route_import.py" "$1"
$PY "$T/gndfan.py"
$PY "$T/stitch.py" 2.5
kicad-cli pcb drc --all-track-errors --severity-error -o /tmp/nova-drc.rpt "$T/../nova-core/nova-core.kicad_pcb" | tail -3
