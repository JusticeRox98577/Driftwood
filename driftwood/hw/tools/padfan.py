#!/usr/bin/python3
"""Tie GND pads that sit on cut-off pieces of the outer GND pours to the GND plane (finroute.py's GND mode).

KiCad reports such a piece only as 'Zone [GND] <-> Zone [GND]' (no pad named), which finroute.py skips. This finds
each filled F.Cu/B.Cu GND polygon with no GND via and no through-hole GND pad in it, takes the GND SMD pads on it,
and asks finroute.py for a short stub + via from each (kept only if DRC raises nothing against it).

Usage: PCB=path/to/board.kicad_pcb [VIA_D=.. VIA_DRILL=.. TRK_W=.. FR_LAYERS=..] /usr/bin/python3 padfan.py
"""
import json
import os
import subprocess
import sys
import tempfile

HERE = os.path.dirname(os.path.abspath(__file__))
PCB = os.environ['PCB']


def lonely_pads():
    import pcbnew
    b = pcbnew.LoadBoard(PCB)
    pcbnew.ZONE_FILLER(b).Fill(b.Zones())
    vias = [t.GetPosition() for t in b.GetTracks() if t.GetClass() == 'PCB_VIA' and t.GetNetname() == 'GND']
    pads = [p for fp in b.GetFootprints() for p in fp.Pads() if p.GetNetname() == 'GND']
    out = []
    for z in b.Zones():
        if z.GetIsRuleArea() or z.GetNetname() != 'GND' or z.GetLayer() not in (pcbnew.F_Cu, pcbnew.B_Cu):
            continue
        ps = z.GetFilledPolysList(z.GetLayer())
        for i in range(ps.OutlineCount()):
            sub = pcbnew.SHAPE_POLY_SET(); sub.AddOutline(ps.Outline(i))
            for h in range(ps.HoleCount(i)):
                sub.AddHole(ps.Hole(i, h))
            if any(sub.Contains(v) for v in vias):
                continue
            if any(p.GetAttribute() == pcbnew.PAD_ATTRIB_PTH and sub.Contains(p.GetPosition()) for p in pads):
                continue
            for p in pads:
                if p.IsOnLayer(z.GetLayer()) and sub.Contains(p.GetPosition()):
                    x, y = pcbnew.ToMM(p.GetPosition().x), pcbnew.ToMM(p.GetPosition().y)
                    out.append({'net': 'GND', 'ua': p.m_Uuid.AsString(), 'ub': None, 'pa': (x, y), 'pb': (x, y)})
                    print(f'  {p.GetParentFootprint().GetReference()}.{p.GetNumber()} on {z.GetLayerName()}')
                    break
    return out


if __name__ == '__main__':
    if sys.argv[1:2] == ['--list']:
        json.dump(lonely_pads(), open(sys.argv[2], 'w'))
        sys.exit(0)
    sys.path.insert(0, HERE)
    pf, of = tempfile.mktemp(suffix='.json'), tempfile.mktemp(suffix='.json')
    subprocess.run([sys.executable, __file__, '--list', pf], check=True)
    pairs = json.load(open(pf))
    print(f'{len(pairs)} cut-off GND pads')
    fr = os.path.join(HERE, 'finroute.py')
    subprocess.run([sys.executable, fr, '--one', pf, of] + (['--ripup'] if os.environ.get('RIPUP') else []), check=True)
    made = json.load(open(of))
    import finroute
    d = finroute.drc()
    new = {u for v in made.values() for u in v}
    bad = {it['uuid'] for v in d['violations'] for it in v['items']} & new
    kill = sorted({u for v in made.values() if bad & set(v) for u in v})
    if kill:
        json.dump(kill, open(pf, 'w'))
        subprocess.run([sys.executable, fr, '--drop', pf], check=True)
    d = finroute.drc()
    print(f'kept {sum(1 for v in made.values() if not (set(v) & set(kill)))} of {len(made)}; '
          f'DRC {len(d["violations"])} errors, {len(d["unconnected_items"])} unconnected')
