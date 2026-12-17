"""Cross-check every schematic part's footprint against its symbol pins.

Run with KiCad's own Python (has pcbnew):
    "C:\Program Files\KiCad\10.0\bin\python.exe" tools\check_footprints.py
Reads ocean-live-device.net (export it first with kicad-cli sch export netlist).
For each component: the footprint must load, every symbol pin number used in a net
must exist as a pad, and pads without a symbol pin are listed (shield / NPTH / extra).
"""
import os
import re
import sys
from pathlib import Path

import pcbnew

HW = Path(__file__).resolve().parents[1]
NET = HW / "ocean-live-device.net"
KFP = Path(os.environ.get("KICAD10_FOOTPRINT_DIR", r"C:\Program Files\KiCad\10.0\share\kicad\footprints"))
PRJ = {"ocean-live-device": HW / "lib" / "ocean-live-device.pretty"}

txt = NET.read_text(encoding="utf-8")


def blocks(src, head):
    out, i = [], 0
    key = "(" + head
    while True:
        j = src.find(key, i)
        if j < 0:
            return out
        d, k = 0, j
        while True:
            c = src[k]
            if c == "(":
                d += 1
            elif c == ")":
                d -= 1
                if d == 0:
                    break
            k += 1
        out.append(src[j:k + 1])
        i = k + 1


comps = {}
for b in blocks(txt[txt.find("(components"):txt.find("(libparts")], "comp\n"):
    ref = re.search(r'\(ref "([^"]+)"', b).group(1)
    fp = re.search(r'\(footprint "([^"]*)"', b)
    comps[ref] = fp.group(1) if fp else ""
used = {}
for b in blocks(txt[txt.find("(nets"):], "node"):
    r = re.search(r'\(ref "([^"]+)"', b).group(1)
    p = re.search(r'\(pin "([^"]+)"', b).group(1)
    used.setdefault(r, set()).add(p)

bad = 0
cache = {}
for ref in sorted(comps, key=lambda r: (re.sub(r"\d", "", r), int(re.sub(r"\D", "", r) or 0))):
    fp = comps[ref]
    if not fp:
        continue
    lib, name = fp.split(":", 1)
    path = PRJ.get(lib, KFP / f"{lib}.pretty")
    if fp not in cache:
        m = pcbnew.FootprintLoad(str(path), name)
        cache[fp] = None if m is None else sorted({p.GetNumber() for p in m.Pads()})
    pads = cache[fp]
    if pads is None:
        print(f"FAIL {ref}: footprint {fp} not found")
        bad += 1
        continue
    pins = used.get(ref, set())
    missing = sorted(pins - set(pads))
    extra = sorted(set(pads) - pins - {""})
    status = "FAIL" if missing else "ok  "
    bad += bool(missing)
    print(f"{status} {ref:5} {fp:70} pads={len(pads):3} used={len(pins):3}"
          + (f" MISSING={missing}" if missing else "") + (f" unused_pads={extra}" if extra and len(extra) < 12 else (f" unused_pads={len(extra)}" if extra else "")))
print("RESULT:", "FAIL" if bad else "PASS", f"({bad} problems)")
sys.exit(1 if bad else 0)
