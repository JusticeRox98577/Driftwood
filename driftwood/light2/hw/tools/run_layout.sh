#!/bin/bash
# Full layout pipeline for Nova Light 2 (Driftwood Buoy 2). One heavy job at a time.
#   light2/hw/tools/run_layout.sh        (~1-2 h on the 4-core build box)
set -e
cd "$(dirname "$0")/.."
python3 tools/gen_pcb.py
python3 tools/route_critical.py > autoroute/route_critical.log 2>&1
cp nova-light-2.kicad_pcb autoroute/after_critical.kicad_pcb
python3 tools/route_all.py > autoroute/route_all.log 2>&1
cp nova-light-2.kicad_pcb autoroute/after_route_all.kicad_pcb
python3 tools/route_fixups.py ${FIXROUNDS:-3} > autoroute/route_fixups.log 2>&1
cp nova-light-2.kicad_pcb autoroute/after_fixups.kicad_pcb
echo PIPELINE DONE
