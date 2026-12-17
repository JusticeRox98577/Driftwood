#!/usr/bin/python3
"""Add GND stitching vias on a grid, keep only the ones KiCad DRC accepts.

Ties the F.Cu/B.Cu GND pours to the In1/In4 planes. Run after route_import.py and gndfan.py.
Usage: /usr/bin/python3 stitch.py [pitch_mm]

Every board edit runs in its own process and loads the board once: in this KiCad build a second
LoadBoard in one process returns broken SWIG wrappers (wrong nets, missing methods).
"""
import json
import os
import subprocess
import sys
import tempfile

import pcbnew

HERE = os.path.dirname(os.path.abspath(__file__))
PCB = os.environ.get('PCB') or os.path.join(HERE, '..', 'nova-core', 'nova-core.kicad_pcb')
VIA_D, VIA_DRILL = float(os.environ.get('VIA_D', 0.45)), float(os.environ.get('VIA_DRILL', 0.2))


def drc(path):
    rpt = tempfile.mktemp(suffix='.json')
    subprocess.run(['kicad-cli', 'pcb', 'drc', '--format', 'json', '--severity-error', '--all-track-errors',
                    '--refill-zones', '--save-board', '-o', rpt, path], capture_output=True)
    d = json.load(open(rpt))
    os.remove(rpt)
    return d


def add(pitch, listfile):
    board = pcbnew.LoadBoard(PCB)
    gnd = board.FindNet('GND')
    assert gnd.GetNetname() == 'GND'
    bb = board.GetBoardEdgesBoundingBox()
    x1, y1, x2, y2 = (pcbnew.ToMM(v) for v in (bb.GetLeft(), bb.GetTop(), bb.GetRight(), bb.GetBottom()))
    ids = []
    # no via on or touching a pad (solder would wick into it, and KiCad may hand a via sitting on another
    # net's pad to that net)
    pads = [p for f in board.GetFootprints() for p in f.Pads()]
    keep = pcbnew.FromMM(VIA_D / 2 + 0.15)
    # no second via on (or next to) an existing via or hole: run twice, this must add nothing new on the same
    # spots (drill centres at least drill + 0.3 mm apart, so hole-to-hole stays >= 0.3 mm)
    holes = [(pcbnew.ToMM(t.GetPosition().x), pcbnew.ToMM(t.GetPosition().y), pcbnew.ToMM(t.GetDrill()) / 2)
             for t in board.GetTracks() if t.GetClass() == 'PCB_VIA']
    holes += [(pcbnew.ToMM(p.GetPosition().x), pcbnew.ToMM(p.GetPosition().y),
               pcbnew.ToMM(max(p.GetDrillSize().x, p.GetDrillSize().y)) / 2) for p in pads if p.HasHole()]
    # and no GND via inside another net's copper pour on an outer layer (it would punch the pour where the
    # current flows, e.g. the 12 V pours)
    pours = [z for z in board.Zones() if not z.GetIsRuleArea() and z.GetNetname() != 'GND'
             and z.GetLayer() in (pcbnew.F_Cu, pcbnew.B_Cu)]

    def taken(x, y):
        if any((hx - x) ** 2 + (hy - y) ** 2 < (hr + VIA_DRILL / 2 + 0.3) ** 2 for hx, hy, hr in holes):
            return True
        p = pcbnew.VECTOR2I_MM(x, y)
        return any(z.Outline().Collide(p, pcbnew.FromMM(VIA_D / 2 + 0.3)) for z in pours)
    y = y1 + 2.0
    while y < y2 - 2.0:
        x = x1 + 2.0
        while x < x2 - 2.0:
            if any(p.HitTest(pcbnew.VECTOR2I_MM(x, y), keep) for p in pads) or taken(x, y):
                x += pitch
                continue
            v = pcbnew.PCB_VIA(board)
            v.SetPosition(pcbnew.VECTOR2I_MM(x, y))
            v.SetWidth(pcbnew.FromMM(VIA_D)); v.SetDrill(pcbnew.FromMM(VIA_DRILL))
            v.SetNet(gnd); v.SetViaType(pcbnew.VIATYPE_THROUGH)
            board.Add(v)
            ids.append(v.m_Uuid.AsString())
            x += pitch
        y += pitch
    pcbnew.SaveBoard(PCB, board)
    json.dump(ids, open(listfile, 'w'))
    print(f'added {len(ids)} stitching vias', flush=True)


def drop(idfile):
    ids = set(json.load(open(idfile)))
    board = pcbnew.LoadBoard(PCB)
    dead = [t for t in board.GetTracks() if t.m_Uuid.AsString() in ids]
    for t in dead:
        board.Remove(t)
    pcbnew.SaveBoard(PCB, board)
    print(f'removed {len(dead)} conflicting stitching vias', flush=True)


def main(pitch):
    lst = tempfile.mktemp(suffix='.json')
    subprocess.run([sys.executable, __file__, '--add', str(pitch), lst], check=True)
    added = set(json.load(open(lst)))
    for _ in range(8):
        d = drc(PCB)
        bad = {it['uuid'] for v in d['violations'] for it in v['items']} & added
        if not bad:
            break
        json.dump(sorted(bad), open(lst, 'w'))
        subprocess.run([sys.executable, __file__, '--drop', lst], check=True)
    os.remove(lst)
    d = drc(PCB)
    print(f'DRC after stitching: {len(d["violations"])} errors, {len(d["unconnected_items"])} unconnected')


if __name__ == '__main__':
    if sys.argv[1:2] == ['--add']:
        add(float(sys.argv[2]), sys.argv[3])
    elif sys.argv[1:2] == ['--drop']:
        drop(sys.argv[2])
    else:
        main(float(sys.argv[1]) if len(sys.argv) > 1 else 2.5)
