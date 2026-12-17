#!/usr/bin/python3
"""Apply a small hand-made routing change to a routed board: delete, re-width and add tracks and vias.

Usage: /usr/bin/python3 addtracks.py <project> <spec.json> [section]
The spec is {"section": {"rip": [...], "delete": [...], "width": [...], "tracks": [...], "vias": [...]}}:
  rip:    "NET" = every track and via of that net, or {"net": "NET", "layer": "In4.Cu"} (tracks on one layer),
          {"net": "NET", "box": [x1, y1, x2, y2]} (tracks and vias that lie fully inside the box); both keys may be combined
  delete: {"via": [x, y]} or {"track": [x1, y1, x2, y2], "layer": "F.Cu"}      (matched within 0.01 mm)
  width:  {"track": [x1, y1, x2, y2], "layer": "F.Cu", "w": 0.23}
  tracks: {"net": "...", "layer": "F.Cu", "w": 0.12, "pts": [[x, y], ...]}
  vias:   {"net": "...", "at": [x, y], "d": 0.45, "drill": 0.2}
Then refill and check: kicad-cli pcb drc --refill-zones --save-board (fab.py refuses a board with errors).
One LoadBoard per process (hw/README.md); SaveBoard rewrites the .kicad_pro, so it is put back.
"""
import json
import os
import sys

import pcbnew

HERE = os.path.dirname(os.path.abspath(__file__))
MM = pcbnew.FromMM


def main():
    name, spec = sys.argv[1], json.load(open(sys.argv[2]))
    if len(sys.argv) > 3:
        spec = spec[sys.argv[3]]
    proj = os.path.join(HERE, '..', name)
    pcb = os.path.join(proj, f'{name}.kicad_pcb')
    pro = os.path.join(proj, f'{name}.kicad_pro')
    keep = open(pro).read()
    board = pcbnew.LoadBoard(pcb)

    def same(p, x, y):
        return abs(pcbnew.ToMM(p.x) - x) < 0.01 and abs(pcbnew.ToMM(p.y) - y) < 0.01

    def find(d):
        for t in board.GetTracks():
            if 'via' in d:
                if t.GetClass() == 'PCB_VIA' and same(t.GetPosition(), *d['via']):
                    return t
            elif t.GetClass() == 'PCB_TRACK' and t.GetLayerName() == d['layer']:
                x1, y1, x2, y2 = d['track']
                if same(t.GetStart(), x1, y1) and same(t.GetEnd(), x2, y2) or \
                        same(t.GetStart(), x2, y2) and same(t.GetEnd(), x1, y1):
                    return t
        sys.exit(f'not found: {d}')
    dead = [find(d) for d in spec.get('delete', [])]
    for r in spec.get('rip', []):
        r = {'net': r} if isinstance(r, str) else r
        if board.FindNet(r['net']) is None:
            sys.exit(f"no net {r['net']}")
        box = r.get('box')

        def inside(p):
            return box is None or box[0] <= pcbnew.ToMM(p.x) <= box[2] and box[1] <= pcbnew.ToMM(p.y) <= box[3]
        for t in board.GetTracks():
            if t.GetNetname() != r['net'] or t in dead:
                continue
            if t.GetClass() == 'PCB_VIA':
                if 'layer' not in r and inside(t.GetPosition()):
                    dead.append(t)
            elif r.get('layer') in (None, t.GetLayerName()) and inside(t.GetStart()) and inside(t.GetEnd()):
                dead.append(t)
    for t in dead:
        board.Remove(t)
    for d in spec.get('width', []):
        find(d).SetWidth(MM(d['w']))
    for d in spec.get('tracks', []):
        net = board.FindNet(d['net'])
        if net is None:
            sys.exit(f"no net {d['net']}")
        for a, b in zip(d['pts'], d['pts'][1:]):
            t = pcbnew.PCB_TRACK(board)
            t.SetStart(pcbnew.VECTOR2I_MM(*a)); t.SetEnd(pcbnew.VECTOR2I_MM(*b))
            t.SetWidth(MM(d['w'])); t.SetLayer(board.GetLayerID(d['layer'])); t.SetNet(net)
            board.Add(t)
    for d in spec.get('vias', []):
        v = pcbnew.PCB_VIA(board)
        v.SetPosition(pcbnew.VECTOR2I_MM(*d['at'])); v.SetWidth(MM(d['d'])); v.SetDrill(MM(d['drill']))
        v.SetViaType(pcbnew.VIATYPE_THROUGH); v.SetNet(board.FindNet(d['net']))
        board.Add(v)
    pcbnew.SaveBoard(pcb, board)
    open(pro, 'w').write(keep)
    print(f"{name}: -{len(dead)} items, {len(spec.get('width', []))} re-widthed, "
          f"+{sum(len(d['pts']) - 1 for d in spec.get('tracks', []))} tracks, +{len(spec.get('vias', []))} vias")


if __name__ == '__main__':
    main()
