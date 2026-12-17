#!/usr/bin/python3
"""Tie outer GND pour pieces to the GND plane: every F.Cu/B.Cu GND fill piece gets at least FRAG_MIN (default 2)
vias / through-hole GND pads, where a via fits (pieces under FRAG_AREA mm2, default 2, need only one).

Faster and more thorough than fragstitch.py: candidate spots are checked geometrically first (0.1 mm grid inside the
piece; the via ring inside the fill; clear of other-net copper on every copper layer by CLEAR, of every pad by
0.15 mm, of every hole by hole-to-hole + 0.05 mm, and of rule areas that forbid vias), the best spot per piece
(farthest from its existing anchors) is added for all pieces at once, then one KiCad DRC drops any that raise an
error. Repeats while it adds vias.

Usage: PCB=board.kicad_pcb [FRAG_MIN=2] /usr/bin/python3 gndtie.py
Every board edit runs in its own process (a second LoadBoard in one process misbehaves in this KiCad build).
"""
import json
import math
import os
import subprocess
import sys
import tempfile

PCB = os.environ['PCB']
VIA_D, VIA_DRILL = float(os.environ.get('VIA_D', 0.6)), float(os.environ.get('VIA_DRILL', 0.3))
CLEAR = float(os.environ.get('CLEAR', 0.16))
NEED = int(os.environ.get('FRAG_MIN', '2'))
MIN_AREA = float(os.environ.get('FRAG_AREA', '2.0'))


def drc():
    rpt = tempfile.mktemp(suffix='.json')
    subprocess.run(['kicad-cli', 'pcb', 'drc', '--format', 'json', '--severity-error', '--refill-zones',
                    '--save-board', '-o', rpt, PCB], capture_output=True)
    d = json.load(open(rpt))
    os.remove(rpt)
    return d


def plan(out):
    import pcbnew
    mm, MM = pcbnew.ToMM, pcbnew.FromMM
    b = pcbnew.LoadBoard(PCB)
    pcbnew.ZONE_FILLER(b).Fill(b.Zones())
    CU = (pcbnew.F_Cu, pcbnew.In1_Cu, pcbnew.In2_Cu, pcbnew.B_Cu)
    gnd = b.FindNet('GND').GetNetCode()
    vias = [t for t in b.GetTracks() if t.GetClass() == 'PCB_VIA']
    pads = [p for f in b.GetFootprints() for p in f.Pads()]
    anchors = [v.GetPosition() for v in vias if v.GetNetCode() == gnd]
    anchors += [p.GetPosition() for p in pads if p.GetNetCode() == gnd and p.GetAttribute() == pcbnew.PAD_ATTRIB_PTH]
    holes = [(v.GetPosition(), mm(v.GetDrill()) / 2) for v in vias]
    holes += [(p.GetPosition(), mm(max(p.GetDrillSize().x, p.GetDrillSize().y)) / 2) for p in pads if p.HasHole()]
    obst = {L: [] for L in CU}
    for t in b.GetTracks():
        if t.GetNetCode() != gnd:
            for L in CU:
                if t.IsOnLayer(L):
                    obst[L].append(t.GetEffectiveShape(L))
    for p in pads:
        if p.GetNetCode() != gnd:
            for L in CU:
                if p.IsOnLayer(L):
                    obst[L].append(p.GetEffectiveShape(L))
    zones = [z for z in b.Zones() if not z.GetIsRuleArea() and z.GetNetCode() != gnd]
    keep = [z for z in b.Zones() if z.GetIsRuleArea() and z.GetDoNotAllowVias()]
    edge = b.GetBoardEdgesBoundingBox()
    res = []
    for z in b.Zones():
        if z.GetIsRuleArea() or z.GetNetCode() != gnd or z.GetLayer() not in (pcbnew.F_Cu, pcbnew.B_Cu):
            continue
        ps = z.GetFilledPolysList(z.GetLayer())
        for i in range(ps.OutlineCount()):
            one = pcbnew.SHAPE_POLY_SET(); one.AddOutline(ps.Outline(i))
            for h in range(ps.HoleCount(i)):
                one.AddHole(ps.Hole(i, h))
            area = one.Area() / 1e12
            mine = [a for a in anchors if one.Contains(a)]
            need = NEED if area >= MIN_AREA else 1
            if len(mine) >= need:
                continue
            inner = pcbnew.SHAPE_POLY_SET(one)
            inner.Deflate(MM(VIA_D / 2 + 0.05), pcbnew.CORNER_STRATEGY_ROUND_ALL_CORNERS, MM(0.01))
            if inner.OutlineCount() == 0:
                continue
            bb = inner.BBox()
            best = None
            y = bb.GetTop()
            while y <= bb.GetBottom():
                x = bb.GetLeft()
                while x <= bb.GetRight():
                    p = pcbnew.VECTOR2I(int(x), int(y))
                    x += MM(0.1)
                    if not inner.Contains(p):
                        continue
                    score = min((math.hypot(mm(p.x - a.x), mm(p.y - a.y)) for a in mine), default=0.0)
                    if best and score <= best[0]:
                        continue
                    if not (edge.GetLeft() + MM(1.0) < p.x < edge.GetRight() - MM(1.0) and
                            edge.GetTop() + MM(1.0) < p.y < edge.GetBottom() - MM(1.0)):
                        continue
                    if any(math.hypot(mm(p.x - h.x), mm(p.y - h.y)) < r + VIA_DRILL / 2 + 0.3 for h, r in holes):
                        continue
                    if any(q.HitTest(p, MM(VIA_D / 2 + 0.15)) for q in pads):
                        continue
                    if any(k.Outline().Contains(p) for k in keep):
                        continue
                    ring = pcbnew.SHAPE_CIRCLE(p, MM(VIA_D / 2))
                    if any(s.Collide(ring, MM(CLEAR)) for L in CU for s in obst[L]):
                        continue
                    if any(zz.Outline().Collide(p, MM(VIA_D / 2 + 0.3)) for zz in zones):
                        continue
                    best = (score, p.x, p.y)
                    if not mine:
                        break
                if best and not mine:
                    break
                y += MM(0.1)
            if best:
                res.append((best[1], best[2]))
                holes.append((pcbnew.VECTOR2I(best[1], best[2]), VIA_DRILL / 2))
                print(f'  {z.GetLayerName()} piece {area:.1f} mm2 ({len(mine)} via): via at '
                      f'({mm(best[1]):.2f}, {mm(best[2]):.2f})', flush=True)
    json.dump(res, open(out, 'w'))


def add(inp, out):
    import pcbnew
    b = pcbnew.LoadBoard(PCB)
    n = b.FindNet('GND')
    ids = []
    for x, y in json.load(open(inp)):
        v = pcbnew.PCB_VIA(b)
        v.SetPosition(pcbnew.VECTOR2I(int(x), int(y))); v.SetWidth(pcbnew.FromMM(VIA_D))
        v.SetDrill(pcbnew.FromMM(VIA_DRILL)); v.SetViaType(pcbnew.VIATYPE_THROUGH); v.SetNet(n)
        b.Add(v)
        ids.append(v.m_Uuid.AsString())
    pcbnew.SaveBoard(PCB, b)
    json.dump(ids, open(out, 'w'))


def drop(inp):
    import pcbnew
    ids = set(json.load(open(inp)))
    b = pcbnew.LoadBoard(PCB)
    dead = [t for t in b.GetTracks() if t.m_Uuid.AsString() in ids]
    for t in dead:
        b.Remove(t)
    pcbnew.SaveBoard(PCB, b)


def main():
    base = drc()
    nerr = len([v for v in base['violations'] if v['severity'] == 'error'])
    for rnd in range(8):
        f, g = tempfile.mktemp(suffix='.json'), tempfile.mktemp(suffix='.json')
        subprocess.run([sys.executable, __file__, '--plan', f], check=True)
        if not json.load(open(f)):
            print('nothing more fits')
            break
        subprocess.run([sys.executable, __file__, '--add', f, g], check=True)
        ids = set(json.load(open(g)))
        d = drc()
        bad = {it['uuid'] for v in d['violations'] if v['severity'] == 'error' for it in v['items']} & ids
        if bad:
            json.dump(sorted(bad), open(f, 'w'))
            subprocess.run([sys.executable, __file__, '--drop', f], check=True)
        print(f'round {rnd}: kept {len(ids) - len(bad)} of {len(ids)}', flush=True)
        if len(ids) == len(bad):
            break
    d = drc()
    print(f'gndtie: DRC {len([v for v in d["violations"] if v["severity"] == "error"])} errors (was {nerr}), '
          f'{len(d["unconnected_items"])} unconnected')


if __name__ == '__main__':
    if sys.argv[1:2] == ['--plan']:
        plan(sys.argv[2])
    elif sys.argv[1:2] == ['--add']:
        add(sys.argv[2], sys.argv[3])
    elif sys.argv[1:2] == ['--drop']:
        drop(sys.argv[2])
    else:
        main()
