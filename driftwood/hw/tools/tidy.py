#!/usr/bin/python3
"""Final tidy-up after routing: remove vias that sit on or too close to another hole (co-located
holes, hole-to-hole spacing) and dangling vias/tracks, as long as DRC stays at 0 errors and
0 unconnected. Board-level vias only; footprint holes are never touched. GND vias go first.
Usage: /usr/bin/python3 tidy.py
"""
import json
import os
import subprocess
import sys
import tempfile

import pcbnew

HERE = os.path.dirname(os.path.abspath(__file__))
PCB = os.environ.get('PCB') or os.path.join(HERE, '..', 'nova-core', 'nova-core.kicad_pcb')
TYPES = ('holes_co_located', 'hole_to_hole', 'via_dangling', 'track_dangling')


def drc():
    rpt = tempfile.mktemp(suffix='.json')
    subprocess.run(['kicad-cli', 'pcb', 'drc', '--format', 'json', '--severity-all', '--all-track-errors',
                    '--refill-zones', '--save-board', '-o', rpt, PCB], capture_output=True)
    d = json.load(open(rpt))
    os.remove(rpt)
    return d


def counts(d):
    errs = sum(v['severity'] == 'error' for v in d['violations'])
    return errs, len(d['unconnected_items'])


def drop(idfile):
    ids = set(json.load(open(idfile)))
    board = pcbnew.LoadBoard(PCB)
    dead = [t for t in board.GetTracks() if t.m_Uuid.AsString() in ids]
    for t in dead:
        board.Remove(t)
    pcbnew.SaveBoard(PCB, board)


def try_drop(ids, base):
    """Remove ids; keep the removal only if errors/unconnected do not grow. Bisect on failure."""
    if not ids:
        return 0
    backup = PCB + '.tidy-backup'
    subprocess.run(['cp', PCB, backup], check=True)
    lst = tempfile.mktemp(suffix='.json')
    json.dump(sorted(ids), open(lst, 'w'))
    subprocess.run([sys.executable, __file__, '--drop', lst], check=True)
    os.remove(lst)
    e, u = counts(drc())
    if e <= base[0] and u <= base[1]:
        os.remove(backup)
        return len(ids)
    subprocess.run(['cp', backup, PCB], check=True)
    os.remove(backup)
    if len(ids) == 1:
        return 0
    ids = sorted(ids)
    h = len(ids) // 2
    return try_drop(set(ids[:h]), base) + try_drop(set(ids[h:]), base)


def pick(d, kind):
    out = set()
    for v in d['violations']:
        if v['type'] != kind:
            continue
        its = [it for it in v['items'] if it['description'].startswith(('Via', 'Track'))]
        if not its:
            continue
        if kind in ('via_dangling', 'track_dangling'):
            out.add(its[0]['uuid'])
        else:
            gnd = [it for it in its if '[GND]' in it['description']]
            out.add((gnd or its)[0]['uuid'])
    return out


def main():
    import collections
    d = drc()
    base = counts(d)
    for kind in ('holes_co_located', 'hole_to_hole', 'via_dangling', 'track_dangling'):
        for _ in range(4):
            ids = pick(d, kind)
            if not ids:
                break
            n = try_drop(ids, base)
            d = drc()
            print(f'{kind}: removed {n} of {len(ids)}', flush=True)
            if n == 0:
                break
    print('remaining:', dict(collections.Counter(v['type'] for v in d['violations'])),
          'errors/unconnected', counts(d))


if __name__ == '__main__':
    if sys.argv[1:2] == ['--drop']:
        drop(sys.argv[2])
    else:
        main()
