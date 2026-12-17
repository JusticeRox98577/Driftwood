"""Run DRC (with schematic parity) on the board, summarise it, and export placement/routing SVGs.

    python tools/check_pcb.py            (any Python 3; calls kicad-cli by full path)
Writes reports/drc.json, reports/drc.rpt, reports/placement_*.svg, reports/routed_*.svg and
reports/render_top.png. For PNG views of the copper (no SVG viewer needed) run
tools/render_copper.py with KiCad's Python.
"""
import collections
import json
import os
import re
import subprocess
from pathlib import Path

HW = Path(__file__).resolve().parents[1]
CLI = Path(os.environ.get("KICAD_CLI", r"C:\Program Files\KiCad\10.0\bin\kicad-cli.exe"))
PCB = HW / "ocean-live-device.kicad_pcb"
REP = HW / "reports"


def run(*args):
    r = subprocess.run([str(CLI), *map(str, args)], capture_output=True, text=True)
    if r.returncode not in (0, 5):          # 5 = DRC found violations
        print(r.stdout, r.stderr)
    return r


def main():
    REP.mkdir(exist_ok=True)
    run("pcb", "drc", "--schematic-parity", "--severity-all", "--format", "json",
        "-o", REP / "drc.json", PCB)
    run("pcb", "drc", "--schematic-parity", "--severity-all", "-o", REP / "drc.rpt", PCB)
    d = json.loads((REP / "drc.json").read_text(encoding="utf-8"))
    for key in ("violations", "unconnected_items", "schematic_parity"):
        items = d.get(key, [])
        c = collections.Counter((x["type"], x["severity"]) for x in items)
        print(f"{key}: {len(items)}")
        for (t, s), n in sorted(c.items()):
            print(f"   {n:4} {t} ({s})")
    by_net = collections.Counter()
    for x in d.get("unconnected_items", []):
        m = re.search(r"\[(/[^\]]+)\]", x["items"][0]["description"])
        by_net[m.group(1) if m else "(no net)"] += 1
    print(f"unconnected items on {len(by_net)} nets; most: " +
          ", ".join(f"{n} {c}" for n, c in by_net.most_common(8)))
    for x in d.get("violations", []) + d.get("schematic_parity", []):
        if x["severity"] == "error" or x["type"].startswith(("footprint", "courtyard", "clearance")):
            print("  ", x["type"], "|", x["description"], "|",
                  "; ".join(i["description"] for i in x["items"]))

    # placement drawings
    common = ["--mode-single", "--page-size-mode", "2", "--exclude-drawing-sheet", "--fit-page-to-board"]
    run("pcb", "export", "svg", *common, "--layers", "Edge.Cuts,F.Fab,F.Courtyard,F.Silkscreen,F.Cu",
        "-o", REP / "placement_top.svg", PCB)
    run("pcb", "export", "svg", *common, "--layers", "Edge.Cuts,F.Fab,F.Courtyard",
        "-o", REP / "placement_fab.svg", PCB)
    run("pcb", "export", "svg", *common, "--layers", "Edge.Cuts,B.Silkscreen",
        "-o", REP / "placement_bottom_silk.svg", PCB)
    # routed copper (locked critical routing from tools/route_critical.py, plus anything later)
    run("pcb", "export", "svg", *common, "--layers", "Edge.Cuts,F.Fab,F.Cu,B.Cu",
        "-o", REP / "routed_critical.svg", PCB)
    run("pcb", "export", "svg", *common, "--layers", "Edge.Cuts,F.Silkscreen,F.Cu",
        "-o", REP / "routed_top.svg", PCB)
    run("pcb", "export", "svg", *common, "--layers", "Edge.Cuts,B.Cu",
        "-o", REP / "routed_bottom.svg", PCB)
    for lay in ("In1.Cu", "In2.Cu"):
        run("pcb", "export", "svg", *common, "--layers", f"Edge.Cuts,{lay}",
            "-o", REP / f"zones_{lay.replace('.', '_')}.svg", PCB)
    # one SVG per copper layer (tracks, vias, pads and filled zones), after autorouting
    for lay in ("F.Cu", "In1.Cu", "In2.Cu", "B.Cu"):
        run("pcb", "export", "svg", *common, "--layers", f"Edge.Cuts,{lay}",
            "-o", REP / f"copper_{lay.replace('.', '_')}.svg", PCB)
    run("pcb", "render", "--side", "top", "--width", "2400", "--height", "1400",
        "-o", REP / "render_top.png", PCB)
    print("exports in", REP)


if __name__ == "__main__":
    main()
