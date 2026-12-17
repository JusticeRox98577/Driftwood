#!/usr/bin/python3
"""GND fanout: give every GND SMD pad that is not yet tied to a plane its own via to the In1/In4 planes.

For each pad, candidate via positions are tried in turn (outward from the footprint, then sideways);
a candidate is kept only if KiCad DRC raises nothing against it. Run on the routed board, before
the final DRC. Usage: /usr/bin/python3 gndfan.py
"""
import json
import math
import os
import subprocess
import tempfile

import shutil

import pcbnew

HERE = os.path.dirname(os.path.abspath(__file__))
PCB = os.environ.get('PCB') or os.path.join(HERE, '..', 'nova-core', 'nova-core.kicad_pcb')
PRO = os.path.splitext(PCB)[0] + '.kicad_pro'
VIA_D, VIA_DRILL, TRK_W = (float(os.environ.get(k, d)) for k, d in (('VIA_D', 0.45), ('VIA_DRILL', 0.2), ('TRK_W', 0.2)))


def drc(path):
    rpt = tempfile.mktemp(suffix='.json')
    subprocess.run(['kicad-cli', 'pcb', 'drc', '--format', 'json', '--severity-error', '--all-track-errors', '--refill-zones', '--save-board', '-o', rpt, path],
                   capture_output=True)
    d = json.load(open(rpt))
    os.remove(rpt)
    return d


def seg_dist(px, py, ax, ay, bx, by):
    dx, dy = bx - ax, by - ay
    L = dx * dx + dy * dy
    u = 0 if L == 0 else max(0, min(1, ((px - ax) * dx + (py - ay) * dy) / L))
    return math.hypot(px - ax - u * dx, py - ay - u * dy)


def mm(v):
    return pcbnew.ToMM(v)


def candidates(pad, fp_center):
    """Via positions around the pad, best first: outward from the part, then the other directions."""
    p = pad.GetPosition()
    px, py = mm(p.x), mm(p.y)
    sx, sy = mm(pad.GetBoundingBox().GetWidth()), mm(pad.GetBoundingBox().GetHeight())
    cx, cy = mm(fp_center.x), mm(fp_center.y)
    out = math.atan2(py - cy, px - cx) if (px, py) != (cx, cy) else 0.0
    res = []
    for k in range(8):
        a = out + [0, 1, -1, 2, -2, 3, -3, 4][k] * math.pi / 4
        dx, dy = math.cos(a), math.sin(a)
        # distance from pad centre to just past the pad edge along this direction
        edge = min(abs(sx / 2 / dx) if abs(dx) > 1e-6 else 1e9, abs(sy / 2 / dy) if abs(dy) > 1e-6 else 1e9)
        for extra in (0.45, 0.8):
            d = edge + extra
            res.append((px + d * dx, py + d * dy))
    return res


def plane_tied_pads(board):
    """Every GND SMD pad on an outer layer (through-hole pads already reach the planes)."""
    out = []
    for fp in board.GetFootprints():
        for pad in fp.Pads():
            if pad.GetNetname() != 'GND' or pad.GetAttribute() != pcbnew.PAD_ATTRIB_SMD:
                continue
            if not (pad.IsOnLayer(pcbnew.F_Cu) or pad.IsOnLayer(pcbnew.B_Cu)):
                continue
            out.append((fp.GetReference(), pad.GetNumber()))
    return out


def cleanup():
    """Remove fanout stubs (GND, TRK_W wide, outer layer) and GND vias that DRC still flags, plus the
    via at the end of any removed stub, until DRC flags none."""
    for _ in range(10):
        d = drc(PCB)
        bad = [(it['pos']['x'], it['pos']['y']) for v in d['violations'] if v['type'] != 'track_width'
               for it in v['items'] if it['description'].startswith(('Via [GND]', 'Track [GND]'))]
        if not bad:
            return
        board = pcbnew.LoadBoard(PCB)
        near = lambda p: any(math.hypot(mm(p.x) - bx, mm(p.y) - by) < 0.01 for bx, by in bad)
        stubs = [t for t in board.GetTracks() if t.GetNetname() == 'GND' and t.GetClass() == 'PCB_TRACK'
                 and t.GetLayer() in (pcbnew.F_Cu, pcbnew.B_Cu) and t.GetWidth() == pcbnew.FromMM(TRK_W)]
        kill_stub = [t for t in stubs if near(t.GetStart()) or near(t.GetEnd())
                     or near((t.GetStart() + t.GetEnd()) / 2)]
        ends = {(t.GetEnd().x, t.GetEnd().y) for t in kill_stub}
        vias = [t for t in board.GetTracks() if t.GetNetname() == 'GND' and t.GetClass() == 'PCB_VIA']
        kill_via = [v for v in vias if near(v.GetPosition()) or (v.GetPosition().x, v.GetPosition().y) in ends]
        vpos = {(v.GetPosition().x, v.GetPosition().y) for v in kill_via}
        kill_stub += [t for t in stubs if (t.GetEnd().x, t.GetEnd().y) in vpos and t not in kill_stub]
        for t in kill_stub + kill_via:
            board.Remove(t)
        pcbnew.SaveBoard(PCB, board)
        print(f'cleanup: removed {len(kill_stub)} stubs, {len(kill_via)} vias')
        if not kill_stub and not kill_via:
            return


def main():
    board = pcbnew.LoadBoard(PCB)
    todo = {}
    for ref, num in plane_tied_pads(board):
        fp = board.FindFootprintByReference(ref)
        pad = [p for p in fp.Pads() if p.GetNumber() == num][0]
        todo[(ref, num)] = candidates(pad, fp.GetPosition())
    print(f'{len(todo)} GND SMD pads')
    done = 0
    for rnd in range(16):
        if not todo:
            break
        board = pcbnew.LoadBoard(PCB)
        gnd = board.FindNet('GND')
        placed = {}
        allpads = [q for f in board.GetFootprints() for q in f.Pads()]
        holes = [(mm(t.GetPosition().x), mm(t.GetPosition().y), mm(t.GetDrill()) / 2)
                 for t in board.GetTracks() if t.GetClass() == 'PCB_VIA']
        holes += [(mm(q.GetPosition().x), mm(q.GetPosition().y), mm(max(q.GetDrillSize().x, q.GetDrillSize().y)) / 2)
                  for q in allpads if q.HasHole()]

        def clear(x, y):
            # not on or beside any pad (an open via in a pad wicks the solder away), not within hole-to-hole
            # reach of another hole (this round's new vias included)
            p = pcbnew.VECTOR2I_MM(x, y)
            if any(q.HitTest(p, pcbnew.FromMM(VIA_D / 2 + 0.15)) for q in allpads):
                return False
            return all((hx - x) ** 2 + (hy - y) ** 2 >= (hr + VIA_DRILL / 2 + 0.3) ** 2 for hx, hy, hr in holes)
        for key, cands in list(todo.items()):
            while cands and not clear(*cands[0]):
                cands.pop(0)
            if not cands:
                del todo[key]
                continue
            x, y = cands.pop(0)
            holes.append((x, y, VIA_DRILL / 2))
            fp = board.FindFootprintByReference(key[0])
            pad = [p for p in fp.Pads() if p.GetNumber() == key[1]][0]
            layer = pcbnew.F_Cu if pad.IsOnLayer(pcbnew.F_Cu) else pcbnew.B_Cu
            v = pcbnew.PCB_VIA(board)
            v.SetPosition(pcbnew.VECTOR2I_MM(x, y))
            v.SetWidth(pcbnew.FromMM(VIA_D)); v.SetDrill(pcbnew.FromMM(VIA_DRILL))
            v.SetViaType(pcbnew.VIATYPE_THROUGH); v.SetNet(gnd)
            board.Add(v)
            t = pcbnew.PCB_TRACK(board)
            t.SetStart(pad.GetPosition()); t.SetEnd(pcbnew.VECTOR2I_MM(x, y))
            t.SetWidth(pcbnew.FromMM(TRK_W)); t.SetLayer(layer); t.SetNet(gnd)
            board.Add(t)
            placed[key] = (round(x, 3), round(y, 3), t)
        # DRC a temp copy; it needs a matching .kicad_pro or KiCad falls back to default rules
        tmp = os.path.join(os.path.dirname(PCB), '_fantmp.kicad_pcb')
        shutil.copy(PRO, tmp[:-3] + 'pro')
        pcbnew.SaveBoard(tmp, board)
        d = drc(tmp)
        for f in (tmp, tmp[:-3] + 'pro'):
            os.remove(f)
        bad_pts = set()
        for viol in d['violations']:
            if viol['type'] in ('track_width',):
                continue
            for it in viol['items']:
                if '[GND]' in it['description'] and (it['description'].startswith('Via')
                                                     or it['description'].startswith('Track')):
                    bad_pts.add((it['pos']['x'], it['pos']['y']))
        kept = 0
        for key, (x, y, t) in placed.items():
            sx, sy = mm(t.GetStart().x), mm(t.GetStart().y)
            # DRC reports a collision point, not the item centre: reject the via if any GND error
            # lies on it or on its stub track
            if any(math.hypot(bx - x, by - y) < VIA_D / 2 + 0.05 or seg_dist(bx, by, sx, sy, x, y) < TRK_W / 2 + 0.05
                   for bx, by in bad_pts):
                continue
            kept += 1
            del todo[key]
        # rebuild board with only the kept vias of this round
        board = pcbnew.LoadBoard(PCB)
        gnd = board.FindNet('GND')
        for key, (x, y, t) in placed.items():
            if key in todo:
                continue
            fp = board.FindFootprintByReference(key[0])
            pad = [p for p in fp.Pads() if p.GetNumber() == key[1]][0]
            layer = pcbnew.F_Cu if pad.IsOnLayer(pcbnew.F_Cu) else pcbnew.B_Cu
            v = pcbnew.PCB_VIA(board)
            v.SetPosition(pcbnew.VECTOR2I_MM(x, y))
            v.SetWidth(pcbnew.FromMM(VIA_D)); v.SetDrill(pcbnew.FromMM(VIA_DRILL))
            v.SetViaType(pcbnew.VIATYPE_THROUGH); v.SetNet(gnd)
            board.Add(v)
            tr = pcbnew.PCB_TRACK(board)
            tr.SetStart(pad.GetPosition()); tr.SetEnd(pcbnew.VECTOR2I_MM(x, y))
            tr.SetWidth(pcbnew.FromMM(TRK_W)); tr.SetLayer(layer); tr.SetNet(gnd)
            board.Add(tr)
        pcbnew.SaveBoard(PCB, board)
        done += kept
        print(f'round {rnd}: kept {kept}, {len(todo)} pads still without via')
    cleanup()
    d = drc(PCB)
    print(f'GND fanout: {done} vias; DRC {len(d["violations"])} errors, {len(d["unconnected_items"])} unconnected')


if __name__ == '__main__':
    main()
