#!/usr/bin/python3
"""Via-in-pad for GND pads that have no GND via close by (JLC fills and caps via-in-pad on 6-layer
boards at no charge). Ties pads whose pour piece is cut off from the rest of the ground.
DRC decides: every added via that raises an error is removed again.
Usage: /usr/bin/python3 viapad.py
"""
import json
import math
import os
import subprocess
import sys
import tempfile

import pcbnew

HERE = os.path.dirname(os.path.abspath(__file__))
PCB = os.environ.get('PCB') or os.path.join(HERE, '..', 'nova-core', 'nova-core.kicad_pcb')
VIA_D, VIA_DRILL = 0.35, 0.2
SKIP = {'J4', 'J6'}         # fine-pitch board-to-board sockets: fed by the pour, keep their pads flat
NEAR = 1.2                  # mm: a GND via this close already ties the pad


def drc():
    rpt = tempfile.mktemp(suffix='.json')
    subprocess.run(['kicad-cli', 'pcb', 'drc', '--format', 'json', '--severity-error', '--all-track-errors',
                    '--refill-zones', '--save-board', '-o', rpt, PCB], capture_output=True)
    d = json.load(open(rpt))
    os.remove(rpt)
    return d


def add(listfile):
    board = pcbnew.LoadBoard(PCB)
    gnd = board.FindNet('GND')
    vias = [(pcbnew.ToMM(t.GetPosition().x), pcbnew.ToMM(t.GetPosition().y)) for t in board.GetTracks()
            if t.GetClass() == 'PCB_VIA' and t.GetNetname() == 'GND']
    ids = []
    for fp in board.GetFootprints():
        if fp.GetReference() in SKIP:
            continue
        for p in fp.Pads():
            if p.GetNetname() != 'GND' or p.GetAttribute() != pcbnew.PAD_ATTRIB_SMD:
                continue
            x, y = pcbnew.ToMM(p.GetPosition().x), pcbnew.ToMM(p.GetPosition().y)
            if any(math.hypot(x - a, y - c) < NEAR for a, c in vias):
                continue
            v = pcbnew.PCB_VIA(board)
            v.SetPosition(p.GetPosition())
            v.SetWidth(pcbnew.FromMM(VIA_D)); v.SetDrill(pcbnew.FromMM(VIA_DRILL))
            v.SetNet(gnd); v.SetViaType(pcbnew.VIATYPE_THROUGH)
            board.Add(v)
            ids.append(v.m_Uuid.AsString())
            vias.append((x, y))
    pcbnew.SaveBoard(PCB, board)
    json.dump(ids, open(listfile, 'w'))
    print(f'added {len(ids)} via-in-pad', flush=True)


def drop(idfile):
    ids = set(json.load(open(idfile)))
    board = pcbnew.LoadBoard(PCB)
    dead = [t for t in board.GetTracks() if t.m_Uuid.AsString() in ids]
    for t in dead:
        board.Remove(t)
    pcbnew.SaveBoard(PCB, board)
    print(f'removed {len(dead)} via-in-pad that DRC rejects', flush=True)


def main():
    lst = tempfile.mktemp(suffix='.json')
    subprocess.run([sys.executable, __file__, '--add', lst], check=True)
    added = set(json.load(open(lst)))
    for _ in range(4):
        d = drc()
        bad = {it['uuid'] for v in d['violations'] for it in v['items']} & added
        if not bad:
            break
        json.dump(sorted(bad), open(lst, 'w'))
        subprocess.run([sys.executable, __file__, '--drop', lst], check=True)
    os.remove(lst)
    d = drc()
    print(f'DRC: {len(d["violations"])} errors, {len(d["unconnected_items"])} unconnected')


if __name__ == '__main__':
    if sys.argv[1:2] == ['--add']:
        add(sys.argv[2])
    elif sys.argv[1:2] == ['--drop']:
        drop(sys.argv[2])
    else:
        main()
