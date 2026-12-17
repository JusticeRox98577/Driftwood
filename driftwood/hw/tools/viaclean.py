#!/usr/bin/python3
"""Via clean-up after routing and stitching: every via drilled once, none dangling, none in a pad.

  1. Duplicates: two vias of the same net on the same spot (a stitching pass run twice) -> keep one.
  2. Near-duplicates: same-net vias whose drills are closer than hole-to-hole allows (drill edges < 0.25 mm) ->
     drop the one that no track ends on (a stitching or fan-out via); if tracks end on both, report it.
  3. Dangling: vias KiCad DRC calls via_dangling (copper on one layer only) and the track stubs left with them
     (track_dangling), repeated until DRC lists none. Locked items (the buck cluster) are never touched.
  4. Vias in pads: a via whose ring comes closer than 0.15 mm to an SMD pad of its own net (an open via in a pad
     wicks the solder away). Dropped with the stub that feeds it if DRC shows no new unconnected item; else
     reported (padvia.py REF PAD puts a via beside the pad instead).
Each step keeps the board only if the DRC error count does not rise and no new unconnected item appears.

Usage: PCB=board.kicad_pcb /usr/bin/python3 viaclean.py
Every board edit runs in its own process (a second LoadBoard in one process misbehaves in this KiCad build).
"""
import json
import math
import os
import subprocess
import sys
import tempfile

HERE = os.path.dirname(os.path.abspath(__file__))
PCB = os.environ['PCB']
HOLE_GAP = 0.25
PAD_GAP = 0.15


def drc():
    rpt = tempfile.mktemp(suffix='.json')
    subprocess.run(['kicad-cli', 'pcb', 'drc', '--format', 'json', '--severity-all', '--refill-zones',
                    '--save-board', '-o', rpt, PCB], capture_output=True)
    d = json.load(open(rpt))
    os.remove(rpt)
    return d


def errors(d):
    return [v for v in d['violations'] if v['severity'] == 'error']


def plan(mode, out):
    """Decide what to remove (one board load); write the uuids and a report."""
    import pcbnew
    mm = pcbnew.ToMM
    b = pcbnew.LoadBoard(PCB)
    vias = [t for t in b.GetTracks() if t.GetClass() == 'PCB_VIA']
    tracks = [t for t in b.GetTracks() if t.GetClass() != 'PCB_VIA']
    ends = {}
    for t in tracks:
        for p in (t.GetStart(), t.GetEnd()):
            ends[(p.x, p.y, t.GetNetCode())] = ends.get((p.x, p.y, t.GetNetCode()), 0) + 1
    nends = lambda v: ends.get((v.GetPosition().x, v.GetPosition().y, v.GetNetCode()), 0)
    kill, notes, groups = set(), [], []
    if mode == 'dup':
        seen = {}
        for v in sorted(vias, key=lambda v: (not v.IsLocked(), -nends(v))):
            k = (v.GetPosition().x, v.GetPosition().y, v.GetNetCode())
            if k in seen:
                kill.add(v.m_Uuid.AsString())
            else:
                seen[k] = v
        live = [v for v in vias if v.m_Uuid.AsString() not in kill]
        for i, a in enumerate(live):
            for c in live[i + 1:]:
                if a.GetNetCode() != c.GetNetCode():
                    continue
                d = math.hypot(mm(a.GetPosition().x - c.GetPosition().x), mm(a.GetPosition().y - c.GetPosition().y))
                if d - mm(a.GetDrill()) / 2 - mm(c.GetDrill()) / 2 >= HOLE_GAP:
                    continue
                if a.m_Uuid.AsString() in kill or c.m_Uuid.AsString() in kill:
                    continue
                cand = [v for v in (a, c) if not v.IsLocked() and nends(v) == 0]
                if cand:
                    kill.add(cand[-1].m_Uuid.AsString())
                else:
                    notes.append(f'{a.GetNetname()} vias at ({mm(a.GetPosition().x):.3f}, {mm(a.GetPosition().y):.3f}) '
                                 f'and ({mm(c.GetPosition().x):.3f}, {mm(c.GetPosition().y):.3f}): both carry tracks')
    elif mode == 'inpad':
        pads = [p for f in b.GetFootprints() for p in f.Pads() if p.GetAttribute() == pcbnew.PAD_ATTRIB_SMD]
        for v in vias:
            if v.IsLocked():
                continue
            pos = v.GetPosition()
            for p in pads:
                if p.GetNetCode() != v.GetNetCode():
                    continue
                if p.HitTest(pos, pcbnew.FromMM(mm(v.GetWidth(pcbnew.F_Cu)) / 2 + PAD_GAP - 0.001)):
                    g = [v.m_Uuid.AsString()]
                    # the stub that feeds only this via, from this pad
                    for t in tracks:
                        if t.GetNetCode() == v.GetNetCode() and not t.IsLocked() and \
                                pos in (t.GetStart(), t.GetEnd()) and nends(v) <= 1:
                            g.append(t.m_Uuid.AsString())
                    groups.append(g)
                    kill.update(g)
                    notes.append(f'{v.GetNetname()} via ({mm(pos.x):.3f}, {mm(pos.y):.3f}) in/at '
                                 f'{p.GetParentFootprint().GetReference()}.{p.GetNumber()}')
                    break
    json.dump({'kill': sorted(kill), 'notes': notes, 'groups': groups}, open(out, 'w'))


def remove(ids_file):
    import pcbnew
    ids = set(json.load(open(ids_file)))
    b = pcbnew.LoadBoard(PCB)
    dead = [t for t in b.GetTracks() if t.m_Uuid.AsString() in ids and not t.IsLocked()]
    for t in dead:
        b.Remove(t)
    pcbnew.SaveBoard(PCB, b)
    print(f'  removed {len(dead)} items', flush=True)


def apply(ids, label):
    """Remove ids; keep the result only if DRC errors and unconnected items do not rise."""
    if not ids:
        return True
    before = drc()
    bak = open(PCB).read()
    f = tempfile.mktemp(suffix='.json')
    json.dump(sorted(ids), open(f, 'w'))
    subprocess.run([sys.executable, __file__, '--remove', f], check=True)
    os.remove(f)
    after = drc()
    ok = len(errors(after)) <= len(errors(before)) and len(after['unconnected_items']) <= len(before['unconnected_items'])
    if not ok:
        open(PCB, 'w').write(bak)
        print(f'  {label}: reverted (errors {len(errors(before))} -> {len(errors(after))}, unconnected '
              f'{len(before["unconnected_items"])} -> {len(after["unconnected_items"])})', flush=True)
    return ok


def step(mode):
    f = tempfile.mktemp(suffix='.json')
    subprocess.run([sys.executable, __file__, '--plan', mode, f], check=True)
    r = json.load(open(f))
    os.remove(f)
    return r


def main():
    r = step('dup')
    print(f'duplicates / near-duplicates: {len(r["kill"])} vias to drop', flush=True)
    for n in r['notes']:
        print('  left:', n)
    apply(r['kill'], 'duplicates')
    for rnd in range(8):
        d = drc()
        ids = {it['uuid'] for v in d['violations'] if v['type'] in ('via_dangling', 'track_dangling')
               for it in v['items']}
        print(f'dangling round {rnd}: {len(ids)} items', flush=True)
        if not ids or not apply(ids, 'dangling'):
            break
    r = step('inpad')
    print(f'vias in pads: {len(r["notes"])}', flush=True)
    for n in r['notes']:
        print('  ', n)
    if r['kill'] and not apply(r['kill'], 'vias in pads'):
        # one at a time: keep each removal that leaves connectivity intact
        for g in r['groups']:
            apply(set(g), 'via in pad')
    left = step('inpad')
    for n in left['notes']:
        print('  still in a pad:', n)
    d = drc()
    print(f'viaclean: DRC {len(errors(d))} errors, {len(d["unconnected_items"])} unconnected', flush=True)


if __name__ == '__main__':
    if sys.argv[1:2] == ['--plan']:
        plan(sys.argv[2], sys.argv[3])
    elif sys.argv[1:2] == ['--remove']:
        remove(sys.argv[2])
    else:
        main()
