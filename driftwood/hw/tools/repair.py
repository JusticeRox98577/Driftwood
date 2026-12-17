#!/usr/bin/python3
"""One repair step for the routed board.

1. Run KiCad DRC. Tracks thinner than 0.09 mm are widened; every track/via named in a clearance,
   hole-clearance, short or mask-bridge error is deleted (those connections go back to the router).
2. Export a Specctra DSN for Freerouting with the outer GND pours removed and every net-class
   clearance raised by MARGIN, so Freerouting's result passes KiCad's stricter checks.

Usage: /usr/bin/python3 repair.py out.dsn
"""
import json
import os
import re
import subprocess
import sys
import tempfile

import pcbnew

HERE = os.path.dirname(os.path.abspath(__file__))
PCB = os.environ.get('PCB') or os.path.join(HERE, '..', 'nova-core', 'nova-core.kicad_pcb')
MARGIN = float(os.environ.get("MARGIN", "0"))
MIN_W = 0.09
CLEAR_R = 1.0        # mm around a pad of an open net that GND vias are cleared from
RIPUP_MAX = 60       # segments+vias: open nets up to this size are rerouted from scratch
DELETE_TYPES = {'clearance', 'hole_clearance', 'shorting_items', 'solder_mask_bridge', 'tracks_crossing',
                'via_dangling', 'track_dangling', 'copper_edge_clearance', 'drill_out_of_range'}


def drc():
    rpt = tempfile.mktemp(suffix='.json')
    subprocess.run(['kicad-cli', 'pcb', 'drc', '--format', 'json', '--severity-error', '--all-track-errors', '--refill-zones', '--save-board', '-o', rpt, PCB],
                   capture_output=True)
    d = json.load(open(rpt))
    os.remove(rpt)
    return d


def key(x, y):
    return (round(x, 3), round(y, 3))


def export_dsn(out):
    """Plain DSN export, then raise every class clearance by MARGIN in the DSN text (um units).
    (Changing net classes through the pcbnew Python API crashes KiCad 10.)"""
    board = pcbnew.LoadBoard(PCB)
    for z in [z for z in board.Zones() if not z.GetIsRuleArea() and z.GetLayer() in (pcbnew.F_Cu, pcbnew.B_Cu)]:
        board.Remove(z)
    if not pcbnew.ExportSpecctraDSN(board, out):
        sys.exit('DSN export failed')
    txt = open(out).read()
    assert '(unit um)' in txt
    m = int(MARGIN * 1000)
    txt = re.sub(r'\(clearance (\d+)\)', lambda g: f'(clearance {int(g.group(1)) + m})', txt)
    txt = re.sub(r'\(width (\d+)\)', lambda g: f'(width {max(int(g.group(1)), int(MIN_W * 1000) + 10)})', txt)
    open(out, 'w').write(txt)
    print('DSN written', out)


def main(out):
    d = drc()
    print(f'before: {len(d["violations"])} errors, {len(d["unconnected_items"])} unconnected')
    kill, thin = set(), set()
    for v in d['violations']:
        for it in v['items']:
            if not it['description'].startswith(('Track', 'Via')):
                continue
            if v['type'] == 'track_width':
                thin.add(it['uuid'])
            elif v['type'] in DELETE_TYPES:
                kill.add(it['uuid'])
    board = pcbnew.LoadBoard(PCB)
    dead, widened = [], 0
    for t in board.GetTracks():
        u = t.m_Uuid.AsString()
        if u in kill:
            dead.append(t)
        elif u in thin and t.GetClass() == 'PCB_TRACK':
            t.SetWidth(max(t.GetWidth(), pcbnew.FromMM(MIN_W)))
            widened += 1
    # Freerouting may use a small via on a net whose class drill is larger; KiCad then keeps the class
    # drill and the ring vanishes. Give such vias a drill that leaves a 0.125 mm ring.
    redrilled = 0
    for t in board.GetTracks():
        if t.GetClass() == 'PCB_VIA' and t not in dead:
            w, dr = t.GetWidth(pcbnew.F_Cu), t.GetDrillValue()
            if (w - dr) / 2 < pcbnew.FromMM(0.1):
                t.SetDrill(max(pcbnew.FromMM(0.2), w - pcbnew.FromMM(0.25)))
                redrilled += 1
    print(f'redrilled {redrilled} vias')
    # Rip up every net that is still open so the router starts it fresh, instead of having to join
    # stubs left by earlier passes. Very large nets (power) only lose their dangling stubs (below).
    open_nets = set()
    for u in d['unconnected_items']:
        for it in u['items']:
            m = re.search(r'\[(.*?)\]', it['description'])
            if m and m.group(1) != 'GND':
                open_nets.add(m.group(1))
    by_net = {}
    for t in board.GetTracks():
        by_net.setdefault(t.GetNetname(), []).append(t)
    ripped = 0
    for n in open_nets:
        ts = by_net.get(n, [])
        wide = sum(t.GetClass() == 'PCB_TRACK' and t.GetWidth() >= pcbnew.FromMM(0.3) for t in ts)
        if len(ts) <= RIPUP_MAX and wide * 2 < len(ts):     # keep power routing; only its stubs go
            dead += [t for t in ts if t not in dead]
            ripped += 1
    print(f'ripped up {ripped} of {len(open_nets)} open nets')
    # GND fanout/stitch vias next to a pad of an open net can block its only escape (fine-pitch QFN
    # pins between GND pins): clear them; stitch.py/gndfan.py put vias back after routing.
    pads = [(it['pos']['x'], it['pos']['y']) for u in d['unconnected_items'] for it in u['items']
            if it['description'].startswith('Pad') and '[GND]' not in it['description']]
    vpos = set()
    for t in board.GetTracks():
        if t.GetClass() == 'PCB_VIA' and t.GetNetname() == 'GND' and t not in dead:
            x, y = pcbnew.ToMM(t.GetPosition().x), pcbnew.ToMM(t.GetPosition().y)
            if any(((x - a) ** 2 + (y - b) ** 2) ** 0.5 < CLEAR_R for a, b in pads):
                dead.append(t)
                vpos.add((t.GetPosition().x, t.GetPosition().y))
    dead += [t for t in board.GetTracks() if t.GetClass() == 'PCB_TRACK' and t.GetNetname() == 'GND'
             and ((t.GetStart().x, t.GetStart().y) in vpos or (t.GetEnd().x, t.GetEnd().y) in vpos)]
    print(f'cleared {len(vpos)} GND vias next to open pads')
    for t in dead:
        board.Remove(t)
    print(f'removed {len(dead)} tracks/vias, widened {widened} tracks', flush=True)
    pcbnew.SaveBoard(PCB, board)
    # each step in its own process: a second LoadBoard in one process yields broken SWIG objects
    for _ in range(20):
        if subprocess.run([sys.executable, __file__, '--dangling']).returncode != 3:
            break
    refill()
    subprocess.run([sys.executable, __file__, out, '--export-only'], check=True)


def remove_dangling():
    """Delete dangling tracks/vias (DRC warnings) once. Exit code 3 = something was removed."""
    rpt = tempfile.mktemp(suffix='.json')
    subprocess.run(['kicad-cli', 'pcb', 'drc', '--format', 'json', '--severity-all', '-o', rpt, PCB],
                   capture_output=True)
    d = json.load(open(rpt))
    os.remove(rpt)
    ids = {it['uuid'] for v in d['violations'] if v['type'] in ('track_dangling', 'via_dangling')
           for it in v['items'] if it['description'].startswith(('Track', 'Via'))
           and '[GND]' not in it['description']}
    if not ids:
        sys.exit(0)
    board = pcbnew.LoadBoard(PCB)
    dead = [t for t in board.GetTracks() if t.m_Uuid.AsString() in ids]
    for t in dead:
        board.Remove(t)
    pcbnew.SaveBoard(PCB, board)
    print(f'removed {len(dead)} dangling items', flush=True)
    sys.exit(3 if dead else 0)


def refill():
    """Refill zones with kicad-cli (pcbnew's ZONE_FILLER segfaults on this board after edits)."""
    rpt = tempfile.mktemp(suffix='.rpt')
    subprocess.run(['kicad-cli', 'pcb', 'drc', '--refill-zones', '--save-board', '-o', rpt, PCB], capture_output=True)
    os.remove(rpt)


if __name__ == '__main__':
    if sys.argv[1] == '--dangling':
        remove_dangling()
    elif len(sys.argv) > 2 and sys.argv[2] == '--export-only':
        export_dsn(sys.argv[1])
    else:
        main(sys.argv[1])
