#!/bin/sh
# Route the Nova Box add-on (hw/nova-hat): DSN without the outer GND pours -> Freerouting 1.9 (headless, under
# Xvfb) -> import the session, put the pours back, fan GND pads to the plane, stitch, DRC.
# Usage: hw/tools/hat_route.sh path/to/freerouting-1.9.0.jar [passes]
set -e
T=$(cd "$(dirname "$0")" && pwd)
JAR=$1
PASSES=${2:-40}
PY=/usr/bin/python3
JAVA=${JAVA:-$(ls -d /usr/lib/jvm/java-21-openjdk-*/bin/java 2>/dev/null | head -1)}
JAVA=${JAVA:-java}   # needs a JDK with AWT (Freerouting 1.9 has a GUI even when headless)
export PCB="$T/../nova-hat/nova-hat.kicad_pcb"
W=$(mktemp -d)
MARGIN=${MARGIN:-0.02} $PY "$T/repair.py" "$W/hat.dsn" --export-only
# In1.Cu is the solid GND plane: tell Freerouting it is a plane layer so no signal is routed on it
$PY - "$W/hat.dsn" <<'EOF'
import re, sys
t = open(sys.argv[1]).read()
t = re.sub(r'(\(layer In1\.Cu\s*\(type )signal', r'\1power', t)
open(sys.argv[1], 'w').write(t)
EOF
xvfb-run -a "$JAVA" -jar "$JAR" -de "$W/hat.dsn" -do "$W/hat.ses" -mp "$PASSES" -oit 0.1 >"$W/fr.log" 2>&1 || true
[ -s "$W/hat.ses" ] || { tail -20 "$W/fr.log"; echo "Freerouting wrote no session"; exit 1; }
$PY "$T/hat_import.py" "$W/hat.ses"
$PY "$T/gndfan.py"
$PY "$T/stitch.py" 3.0
kicad-cli pcb drc --severity-error --refill-zones --save-board -o "$W/drc.rpt" "$PCB" | tail -3
echo "work files in $W"
