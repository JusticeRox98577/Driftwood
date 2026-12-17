#!/usr/bin/python3
"""Tie isolated pieces of the F.Cu/B.Cu GND pours to the planes with a via inside each piece.

A pour piece that holds a GND pad but no via is an island KiCad keeps (it touches a pad) yet
reports as unconnected. For every filled piece without a GND via or through-hole GND pad, candidate
via spots inside the piece are tried; DRC keeps the first one that raises nothing.
Usage: /usr/bin/python3 islands.py   (zones must be filled: run after stitch.py)
"""
import json
import os
import subprocess
import sys
import tempfile

import pcbnew

HERE = os.path.dirname(os.path.abspath(__file__))
PCB = os.environ.get('PCB') or os.path.join(HERE, '..', 'nova-core', 'nova-core.kicad_pcb')
VIA_D, VIA_DRILL = 0.45, 0.2


def drc():
    rpt = tempfile.mktemp(suffix='.json')
    subprocess.run(['kicad-cli', 'pcb', 'drc', '--format', 'json', '--severity-error', '--all-track-errors',
                    '--refill-zones', '--save-board', '-o', rpt, PCB], capture_output=True)
    d = json.load(open(rpt))
    os.remove(rpt)
    return d


def add(rank, listfile):
    """Add the rank-th candidate via in every unconnected pour piece; write their uuids."""
    board = pcbnew.LoadBoard(PCB)
    gnd = board.FindNet('GND')
    tied = [t.GetPosition() for t in board.GetTracks() if t.GetClass() == 'PCB_VIA' and t.GetNetname() == 'GND']
    for fp in board.GetFootprints():
        for p in fp.Pads():
            if p.GetNetname() == 'GND' and p.GetAttribute() == pcbnew.PAD_ATTRIB_PTH:
                tied.append(p.GetPosition())
    ids, pieces = [], 0
    for i in range(board.GetAreaCount()):
        z = board.GetArea(i)
        if z.GetIsRuleArea() or z.GetNetname() != 'GND' or z.GetLayer() not in (pcbnew.F_Cu, pcbnew.B_Cu):
            continue
        fill = z.GetFilledPolysList(z.GetLayer())
        for k in range(fill.OutlineCount()):
            piece = pcbnew.SHAPE_POLY_SET()
            piece.AddOutline(fill.Outline(k))
            if any(piece.Contains(pcbnew.VECTOR2I(p.x, p.y)) for p in tied):
                continue
            pieces += 1
            bb = fill.Outline(k).BBox()
            step = pcbnew.FromMM(0.25)
            cands = []
            y = bb.GetTop()
            while y <= bb.GetBottom():
                x = bb.GetLeft()
                while x <= bb.GetRight():
                    pt = pcbnew.VECTOR2I(x, y)
                    # well inside the copper: the whole via pad must sit on the piece
                    if piece.Contains(pt) and fill.Outline(k).SquaredDistance(pt, True) >= pcbnew.FromMM(VIA_D / 2 + 0.05) ** 2:
                        cands.append(pt)
                    x += step
                y += step
            if not cands:
                # piece is just the copper of a GND pad (e.g. the nRF9151 LGA): via in pad
                # (JLC fills and caps via-in-pad on 6-layer boards at no charge)
                cands = [p.GetPosition() for fp in board.GetFootprints() for p in fp.Pads()
                         if p.GetNetname() == 'GND' and piece.Contains(p.GetPosition())]
            if rank < len(cands) or (cands and rank == 0):
                pt = cands[(rank * 7919) % len(cands)]    # spread successive tries over the piece
                v = pcbnew.PCB_VIA(board)
                v.SetPosition(pt)
                v.SetWidth(pcbnew.FromMM(VIA_D)); v.SetDrill(pcbnew.FromMM(VIA_DRILL))
                v.SetNet(gnd); v.SetViaType(pcbnew.VIATYPE_THROUGH)
                board.Add(v)
                ids.append(v.m_Uuid.AsString())
    pcbnew.SaveBoard(PCB, board)
    json.dump(ids, open(listfile, 'w'))
    print(f'{pieces} untied pour pieces; added {len(ids)} vias', flush=True)


def drop(idfile):
    ids = set(json.load(open(idfile)))
    board = pcbnew.LoadBoard(PCB)
    dead = [t for t in board.GetTracks() if t.m_Uuid.AsString() in ids]
    for t in dead:
        board.Remove(t)
    pcbnew.SaveBoard(PCB, board)


def main():
    lst = tempfile.mktemp(suffix='.json')
    for rank in range(12):
        subprocess.run([sys.executable, __file__, '--add', str(rank), lst], check=True)
        added = set(json.load(open(lst)))
        if not added:
            break
        d = drc()
        bad = {it['uuid'] for v in d['violations'] for it in v['items']} & added
        if bad:
            json.dump(sorted(bad), open(lst, 'w'))
            subprocess.run([sys.executable, __file__, '--drop', lst], check=True)
    os.remove(lst)
    d = drc()
    print(f'DRC: {len(d["violations"])} errors, {len(d["unconnected_items"])} unconnected')


if __name__ == '__main__':
    if sys.argv[1:2] == ['--add']:
        add(int(sys.argv[2]), sys.argv[3])
    elif sys.argv[1:2] == ['--drop']:
        drop(sys.argv[2])
    else:
        main()
