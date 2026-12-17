#!/usr/bin/python3
"""Tie every isolated F.Cu/B.Cu GND pour fragment to the GND plane with a via (FRAG_MIN=2: two vias per piece).

A pour piece walled in by tracks has no via of its own, so DRC reports it as unconnected. For each such fragment,
this tries via spots well inside it (a 0.5 mm via must sit at least 0.4 mm inside the fill) and keeps the first
spot that leaves KiCad DRC with no new errors. Repeats until no fragment is left or no spot works.

With FRAG_MIN=n, every piece of FRAG_AREA mm2 or more (default 2) that holds fewer than n anchors (GND vias or
through-hole GND pads) gets more vias, the extra ones as far from the existing anchors as the piece allows, so a long
piece is tied at both ends. Vias never land on or beside a pad (solder would wick into an open via) or within
hole-to-hole distance of another hole.

Usage: PCB=path/to/board.kicad_pcb [FRAG_MIN=2] /usr/bin/python3 fragstitch.py
"""
import json
import math
import os
import subprocess
import sys
import tempfile

import pcbnew

PCB = os.environ['PCB']
VIA_D, VIA_DRILL = float(os.environ.get('VIA_D', 0.5)), float(os.environ.get('VIA_DRILL', 0.25))
INSET = float(os.environ.get("INSET", VIA_D / 2 + 0.25))
NEED = int(os.environ.get('FRAG_MIN', '1'))
MIN_AREA = float(os.environ.get('FRAG_AREA', '2.0'))
mm, MM = pcbnew.ToMM, pcbnew.FromMM


def drc(path):
    rpt = tempfile.mktemp(suffix='.json')
    subprocess.run(['kicad-cli', 'pcb', 'drc', '--format', 'json', '--severity-error', '--refill-zones',
                    '--save-board', '-o', rpt, path], capture_output=True)
    d = json.load(open(rpt))
    os.remove(rpt)
    return [v for v in d['violations'] if v['severity'] == 'error'], d['unconnected_items']


def lonely_fragments(board):
    """Filled GND polygons on F.Cu/B.Cu with fewer than NEED GND vias / through-hole GND pads inside (pieces
    smaller than MIN_AREA count only when they have none), each with its anchors."""
    anchors = [t.GetPosition() for t in board.GetTracks() if t.GetClass() == 'PCB_VIA' and t.GetNetname() == 'GND']
    anchors += [p.GetPosition() for f in board.GetFootprints() for p in f.Pads()
                if p.GetNetname() == 'GND' and p.GetAttribute() == pcbnew.PAD_ATTRIB_PTH]
    out = []
    for z in board.Zones():
        if z.GetIsRuleArea() or z.GetNetname() != 'GND' or z.GetLayer() not in (pcbnew.F_Cu, pcbnew.B_Cu):
            continue
        polys = z.GetFilledPolysList(z.GetLayer())
        for i in range(polys.OutlineCount()):
            one = pcbnew.SHAPE_POLY_SET()
            one.AddOutline(polys.Outline(i))
            for h in range(polys.HoleCount(i)):
                one.AddHole(polys.Hole(i, h))
            mine = [a for a in anchors if one.Contains(a)]
            need = NEED if one.Area() >= MIN_AREA * 1e12 else 1
            if len(mine) < need:
                out.append((z.GetLayer(), one, mine))
    return out


def clear_spot(board, x, y):
    """No pad within a via radius + 0.15 mm, no hole within hole-to-hole reach."""
    p = pcbnew.VECTOR2I(int(x), int(y))
    for f in board.GetFootprints():
        for q in f.Pads():
            if q.HitTest(p, MM(VIA_D / 2 + 0.15)):
                return False
            if q.HasHole() and math.hypot(mm(q.GetPosition().x - x), mm(q.GetPosition().y - y)) < \
                    mm(max(q.GetDrillSize().x, q.GetDrillSize().y)) / 2 + VIA_DRILL / 2 + 0.3:
                return False
    for t in board.GetTracks():
        if t.GetClass() == 'PCB_VIA' and math.hypot(mm(t.GetPosition().x - x), mm(t.GetPosition().y - y)) < \
                mm(t.GetDrill()) / 2 + VIA_DRILL / 2 + 0.3:
            return False
    return True


def spots(poly, mine=()):
    """Grid points whose whole via ring (plus margin) lies in the fill: nearest the fragment's middle first, or
    with anchors already in it, farthest from them first."""
    bb = poly.BBox()
    cx, cy = (bb.GetLeft() + bb.GetRight()) / 2, (bb.GetTop() + bb.GetBottom()) / 2
    if mine:
        far = lambda x, y: -min(math.hypot(x - a.x, y - a.y) for a in mine)
    else:
        far = lambda x, y: abs(x - cx) + abs(y - cy)
    pts = []
    step = MM(0.1)
    y = bb.GetTop()
    while y <= bb.GetBottom():
        x = bb.GetLeft()
        while x <= bb.GetRight():
            ring = [(x + MM(INSET) * dx, y + MM(INSET) * dy) for dx, dy in
                    ((0, 0), (1, 0), (-1, 0), (0, 1), (0, -1), (0.7, 0.7), (-0.7, 0.7), (0.7, -0.7), (-0.7, -0.7))]
            if all(poly.Contains(pcbnew.VECTOR2I(int(a), int(b))) for a, b in ring):
                pts.append((far(x, y), x, y))
            x += step
        y += step
    return [(x, y) for _, x, y in sorted(pts)][::3][:40]


def main():
    base_err, _ = drc(PCB)
    base = len(base_err)
    for rnd in range(6):
        board = pcbnew.LoadBoard(PCB)
        frags = lonely_fragments(board)
        print(f'round {rnd}: {len(frags)} fragments without a via', flush=True)
        if not frags:
            return
        kept = 0
        for layer, poly, mine in frags:
            for x, y in [s for s in spots(poly, mine) if clear_spot(board, *s)][:8]:
                b = pcbnew.LoadBoard(PCB)
                v = pcbnew.PCB_VIA(b)
                v.SetPosition(pcbnew.VECTOR2I(int(x), int(y)))
                v.SetWidth(MM(VIA_D)); v.SetDrill(MM(VIA_DRILL)); v.SetNet(b.FindNet('GND'))
                b.Add(v)
                tmp = os.path.join(os.path.dirname(PCB), '_fragtmp.kicad_pcb')
                pcbnew.SaveBoard(tmp, b)
                err, _ = drc(tmp)
                if len(err) <= base:
                    os.replace(tmp, PCB)
                    kept += 1
                    break
                os.remove(tmp)
        print(f'  kept {kept} vias', flush=True)
        if not kept:
            break
    err, unc = drc(PCB)
    print(f'DRC {len(err)} errors, {len(unc)} unconnected')
    for f in ('_fragtmp.kicad_pro', '_fragtmp.kicad_prl'):
        p = os.path.join(os.path.dirname(PCB), f)
        if os.path.exists(p):
            os.remove(p)


if __name__ == '__main__':
    main()
