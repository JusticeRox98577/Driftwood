#!/usr/bin/python3
"""Last-resort GND tie for a pad: a straight outer-layer stub from the pad to a new via to the GND plane (the via
beside the pad, its ring PAD_GAP = 0.15 mm or more from every pad, never in one).

Tries via sites on a 0.05 mm grid within R mm of the pad (nearest first). A site is a candidate if the via (all
layers) and the stub (pad's layer) clear every other-net pad, track, via and filled zone by CLEAR mm and the via sits
clear of the board edge rules; the first candidate that leaves KiCad DRC with no new errors is kept.

Usage: PCB=board.kicad_pcb /usr/bin/python3 padvia.py REF PAD [R]
"""
import json
import math
import os
import subprocess
import sys
import tempfile

import pcbnew

PCB = os.environ['PCB']
VIA_D, VIA_DRILL = float(os.environ.get('VIA_D', 0.6)), float(os.environ.get('VIA_DRILL', 0.3))
W = float(os.environ.get('TRK_W', 0.15))
CLEAR = float(os.environ.get('CLEAR', 0.16))
GAP = float(os.environ.get('PAD_GAP', 0.15))       # via ring to its own pad: never in or touching the pad
MM, mm = pcbnew.FromMM, pcbnew.ToMM
CU = (pcbnew.F_Cu, pcbnew.In1_Cu, pcbnew.In2_Cu, pcbnew.B_Cu)


def drc():
    rpt = tempfile.mktemp(suffix='.json')
    subprocess.run(['kicad-cli', 'pcb', 'drc', '--format', 'json', '--severity-error', '--refill-zones',
                    '-o', rpt, PCB], capture_output=True)
    d = json.load(open(rpt))
    os.remove(rpt)
    return [v for v in d['violations'] if v['severity'] == 'error'], d['unconnected_items']


def candidates(board, pad, rad):
    net = pad.GetNetCode()
    layer = pcbnew.F_Cu if pad.IsOnLayer(pcbnew.F_Cu) else pcbnew.B_Cu
    c = pad.GetPosition()
    cl = MM(CLEAR)
    obst = {L: [] for L in CU}
    for fp in board.GetFootprints():
        for q in fp.Pads():
            if q.GetNetCode() != net:
                for L in CU:
                    if q.IsOnLayer(L):
                        obst[L].append(q.GetEffectiveShape(L))
            if q.HasHole():
                for L in CU:
                    obst[L].append(q.GetEffectiveHoleShape())
    for t in board.GetTracks():
        if t.GetNetCode() != net:
            for L in CU:
                if t.IsOnLayer(L):
                    obst[L].append(t.GetEffectiveShape(L))
    edge = board.GetBoardEdgesBoundingBox()
    out = []
    n = int(rad / 0.05)
    for i in range(-n, n + 1):
        for j in range(-n, n + 1):
            d = math.hypot(i, j) * 0.05
            if d > rad:
                continue
            out.append((d, c.x + MM(i * 0.05), c.y + MM(j * 0.05)))
    out.sort()
    zones = [z for z in board.Zones() if not z.GetIsRuleArea() and z.GetNetCode() != net]
    keep = [z for z in board.Zones() if z.GetIsRuleArea() and z.GetDoNotAllowVias()]
    res = []
    for d, x, y in out:
        p = pcbnew.VECTOR2I(int(x), int(y))
        if any(q.HitTest(p, MM(VIA_D / 2 + GAP)) for f in board.GetFootprints() for q in f.Pads()):
            continue
        if any(t.GetClass() == 'PCB_VIA' and (t.GetPosition() - p).EuclideanNorm() < MM(VIA_DRILL + 0.3)
               for t in board.GetTracks()):
            continue
        if not (edge.GetLeft() + MM(1.0) < x < edge.GetRight() - MM(1.0) and
                edge.GetTop() + MM(1.0) < y < edge.GetBottom() - MM(1.0)):
            continue
        if any(z.GetLayerSet().Contains(pcbnew.F_Cu) and z.Outline().Contains(p) for z in keep):
            continue
        via = pcbnew.SHAPE_CIRCLE(p, MM(VIA_D / 2))
        hole = pcbnew.SHAPE_CIRCLE(p, MM(VIA_DRILL / 2))
        stub = pcbnew.SHAPE_SEGMENT(c, p, MM(W))
        ok = True
        for L in CU:
            for s in obst[L]:
                if s.Collide(via, cl) or (L == layer and s.Collide(stub, cl)):
                    ok = False
                    break
            if not ok:
                break
        if not ok:
            continue
        for z in zones:
            for L in CU:
                if z.IsOnLayer(L) and z.Outline().Collide(p, MM(VIA_D / 2 + 0.3)):
                    ok = False
        if ok:
            res.append((x, y))
    return res, layer


def main(ref, num, rad):
    base_err, base_unc = drc()
    board = pcbnew.LoadBoard(PCB)
    pad = next(q for q in board.FindFootprintByReference(ref).Pads() if q.GetNumber() == num)
    cands, layer = candidates(board, pad, rad)
    print(f'{ref}.{num}: {len(cands)} geometric candidates')
    for k, (x, y) in enumerate(cands[:12]):
        board = pcbnew.LoadBoard(PCB)
        pad = next(q for q in board.FindFootprintByReference(ref).Pads() if q.GetNumber() == num)
        p = pcbnew.VECTOR2I(int(x), int(y))
        v = pcbnew.PCB_VIA(board); v.SetPosition(p); v.SetWidth(MM(VIA_D)); v.SetDrill(MM(VIA_DRILL))
        v.SetNet(pad.GetNet()); board.Add(v)
        t = pcbnew.PCB_TRACK(board); t.SetStart(pad.GetPosition()); t.SetEnd(p); t.SetWidth(MM(W))
        t.SetLayer(layer); t.SetNet(pad.GetNet()); board.Add(t)
        bak = open(PCB).read()
        pcbnew.SaveBoard(PCB, board)
        err, unc = drc()
        if len(err) <= len(base_err) and len(unc) < len(base_unc):
            print(f'  kept via at ({mm(x):.2f}, {mm(y):.2f}); DRC {len(err)} errors, {len(unc)} unconnected')
            return
        open(PCB, 'w').write(bak)
        print(f'  ({mm(x):.2f}, {mm(y):.2f}) rejected: {len(err)} errors, {len(unc)} unconnected')
    print('  nothing worked')


if __name__ == '__main__':
    main(sys.argv[1], sys.argv[2], float(sys.argv[3]) if len(sys.argv) > 3 else 3.0)
