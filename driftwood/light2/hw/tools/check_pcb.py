"""DRC (schematic parity, all severities, zones refilled) + board checks + small renders.

    python3 light2/hw/tools/check_pcb.py [--no-render]
Writes reports/drc.json, reports/drc.rpt, reports/check_pcb.txt and ../renders/top.png,
../renders/bottom.png (3D renders, 1400 px wide). Exit code 1 when anything fails.

Besides KiCad's DRC it checks the Light 2 layout rules that DRC cannot see (DESIGN.md 15):
  - every CANn_P / CANn_N net only touches its connector pin, the ESD and the transceiver
    (no termination resistor anywhere: the schematic rule, re-checked on the copper side);
  - the RF lines: LTE and GNSS on F.Cu only, 0.32 mm, and no non-GND via inside the RF areas;
  - no via inside the nRF9151 (U3) body; the TC2030 J4 has no part (DNP-free footprint, not in BOM);
  - all mounting holes, fiducials and the board size as in gen_pcb.py;
  - every track is >= 0.15 mm, every via 0.6/0.3 or 0.8/0.4 mm (JLC 4-layer standard).
"""
import collections
import json
import re
import subprocess
import sys
from pathlib import Path

HW = Path(__file__).resolve().parents[1]
PCB = HW / "nova-light-2.kicad_pcb"
REP = HW / "reports"
RENDERS = HW.parent / "renders"


def run(*args):
    r = subprocess.run(["kicad-cli", *map(str, args)], capture_output=True, text=True)
    if r.returncode not in (0, 5):
        print(r.stdout[-2000:], r.stderr[-2000:])
    return r


def drc(lines):
    run("pcb", "drc", "--schematic-parity", "--severity-all", "--refill-zones", "--format", "json",
        "-o", REP / "drc.json", PCB)
    run("pcb", "drc", "--schematic-parity", "--severity-all", "--refill-zones", "-o", REP / "drc.rpt", PCB)
    d = json.loads((REP / "drc.json").read_text(encoding="utf-8"))
    ok = True
    for key in ("violations", "unconnected_items", "schematic_parity"):
        items = d.get(key, [])
        c = collections.Counter((x["type"], x["severity"]) for x in items)
        lines.append(f"DRC {key}: {len(items)}")
        for (t, s), n in sorted(c.items()):
            lines.append(f"   {n:4} {t} ({s})")
        if items:
            ok = False
    for x in d.get("violations", []) + d.get("schematic_parity", []) + d.get("unconnected_items", []):
        lines.append(f"   - {x['type']} | {x['description']} | " + "; ".join(i["description"] for i in x["items"]))
    return ok


def board_checks(lines):
    import pcbnew
    sys.path.insert(0, str(HW / "tools"))
    import gen_pcb as G
    from autoroute import RF_AREAS, RF_NETS, in_box, loc
    b = pcbnew.LoadBoard(str(PCB))
    bad = []
    # CAN bus nets: only J5/J7 pin, ESD, transceiver
    for n in range(1, 9):
        for s in ("P", "N"):
            net = f"/CAN{n}_{s}"
            refs = sorted({p.GetParentFootprint().GetReference() for fp in b.GetFootprints() for p in fp.Pads()
                           if p.GetNetname() == net})
            want = sorted([("J5" if n <= 4 else "J7"), f"D{n}01", f"U{n}02"])
            if refs != want:
                bad.append(f"{net} touches {refs}, expected {want}")
    tracks = list(b.GetTracks())
    for t in tracks:
        nn = t.GetNetname()
        if t.Type() == pcbnew.PCB_VIA_T:
            d, dr = round(pcbnew.ToMM(t.GetWidth(pcbnew.F_Cu)), 3), round(pcbnew.ToMM(t.GetDrillValue()), 3)
            if (d, dr) not in ((0.6, 0.3), (0.8, 0.4)):
                bad.append(f"via {nn} {d}/{dr} at {loc(t.GetPosition())}")
            if t.GetViaType() != pcbnew.VIATYPE_THROUGH:
                bad.append(f"non-through via {nn} at {loc(t.GetPosition())}")
            if nn != "/GND" and any(in_box(loc(t.GetPosition()), a, 0.3) for a in RF_AREAS):
                bad.append(f"non-GND via in an RF area: {nn} at {loc(t.GetPosition())}")
            x, y = loc(t.GetPosition())
            if abs(x - G.U3X) < 5.55 + 0.3 and abs(y - G.U3Y) < 6.05 + 0.3:
                bad.append(f"via under U3: {nn} at {(round(x, 2), round(y, 2))}")
            continue
        w = pcbnew.ToMM(t.GetWidth())
        if w < 0.15 - 1e-6:
            bad.append(f"track {nn} {w} mm")
        neck = abs(w - 0.2) < 1e-3 and pcbnew.ToMM(t.GetLength()) <= 0.5   # pad exit at the nRF
        if nn in RF_NETS and (t.GetLayer() != pcbnew.F_Cu or (abs(w - 0.32) > 1e-3 and not neck)):
            bad.append(f"RF track {nn} on {b.GetLayerName(t.GetLayer())} {w} mm")
    holes = [fp for fp in b.GetFootprints() if fp.GetReference().startswith("H")]
    fids = [fp for fp in b.GetFootprints() if fp.GetReference().startswith("FID")]
    if len(holes) != 4 or len(fids) != 3:
        bad.append(f"{len(holes)} mounting holes, {len(fids)} fiducials")
    bb = b.GetBoardEdgesBoundingBox()
    size = (round(pcbnew.ToMM(bb.GetWidth()), 2), round(pcbnew.ToMM(bb.GetHeight()), 2))
    if abs(size[0] - G.BW) > 0.2 or abs(size[1] - G.BH) > 0.2:
        bad.append(f"board size {size}")
    if b.FindFootprintByReference("J4") is None:
        bad.append("J4 (TC2030 footprint) missing")
    n_via = sum(t.Type() == pcbnew.PCB_VIA_T for t in tracks)
    length = {}
    for t in tracks:
        if t.Type() != pcbnew.PCB_VIA_T:
            ln = b.GetLayerName(t.GetLayer())
            length[ln] = length.get(ln, 0.0) + pcbnew.ToMM(t.GetLength())
    lines.append(f"board {size[0]} x {size[1]} mm, {len(list(b.GetFootprints()))} footprints, {n_via} vias, "
                 + ", ".join(f"{k} {v:.0f} mm" for k, v in sorted(length.items())))
    lines.append(f"board checks: {len(bad)} problems")
    lines += [f"   - {x}" for x in bad]
    return not bad


def renders():
    RENDERS.mkdir(exist_ok=True)
    for side in ("top", "bottom"):
        run("pcb", "render", "--side", side, "--width", "1400", "--height", "1064", "--quality", "basic",
            "--background", "opaque", "-o", RENDERS / f"{side}.png", PCB)


def main():
    REP.mkdir(exist_ok=True)
    lines = []
    ok = drc(lines)
    ok = board_checks(lines) and ok
    (REP / "check_pcb.txt").write_text("\n".join(lines) + "\n", encoding="utf-8")
    print("\n".join(lines[:80]))
    if "--no-render" not in sys.argv:
        renders()
    print("PASS" if ok else "FAIL")
    sys.exit(0 if ok else 1)


if __name__ == "__main__":
    main()
