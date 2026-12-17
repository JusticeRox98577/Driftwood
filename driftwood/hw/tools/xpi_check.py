#!/usr/bin/python3
"""Measure the routed Nova Box XPI-3576 add-on against its power and fab rules (the numbers in hw/README.md).

  - tracks per layer, minimum width; In1 must carry no track of any net
  - vias: count, distinct positions, sizes; vias in SMD pads; co-located holes; smallest hole-to-hole gap
  - 12 V nets (V12_RAW, V12_F, V12, V12_XPI): no track off F.Cu, no via; narrowest neck of each F.Cu pour between its
    terminals (largest width w such that the pour eroded by w/2 still joins them), against IPC-2221 for 3 A at
    20 C rise on 1 oz outer copper (0.9 mm)
  - MH2: distance from its centre to the nearest V12_XPI copper (>= 4.0 mm: washer / standoff land on GND only)
  - LMR36510 cluster: no UAON_SW, UAON_BOOT, UAON_FB or UAON_VCC copper off F.Cu
  - outer GND pour pieces and how many vias / through-hole GND pads tie each to the plane

Usage: /usr/bin/python3 xpi_check.py [board]   (exit 1 if a hard rule fails)
"""
import math
import os
import sys

import pcbnew

HERE = os.path.dirname(os.path.abspath(__file__))
PCB = sys.argv[1] if len(sys.argv) > 1 else os.environ.get('PCB') or os.path.join(HERE, '..', 'nova-xpi', 'nova-xpi.kicad_pcb')
mm, MM = pcbnew.ToMM, pcbnew.FromMM
IPC_3A = 0.90
# (net, from pad, to pads): the current path each pour carries
PATHS = [('V12_RAW', ('J1', '1'), [('F1', '1')]),
         ('V12_F', ('F1', '2'), [('Q1', '2'), ('D101', '1')]),
         ('V12', ('Q1', '3'), [('Q2', '3'), ('U101', '2'), ('C104', '1')]),
         ('V12_XPI', ('Q2', '2'), [('J3', '1'), ('J3', '2')])]


def pad(b, ref, num):
    f = b.FindFootprintByReference(ref)
    return next(p for p in f.Pads() if p.GetNumber() == num and p.GetNetname())


def copper(b, net, layer=pcbnew.F_Cu):
    """The net's copper on a layer: zone fill + pads + tracks, merged."""
    s = pcbnew.SHAPE_POLY_SET()
    for z in b.Zones():
        if not z.GetIsRuleArea() and z.GetNetname() == net and z.IsOnLayer(layer):
            s.Append(z.GetFilledPolysList(layer))
    for f in b.GetFootprints():
        for p in f.Pads():
            if p.GetNetname() == net and p.IsOnLayer(layer):
                p.TransformShapeToPolygon(s, layer, 0, MM(0.005), pcbnew.ERROR_INSIDE)
    for t in b.GetTracks():
        if t.GetNetname() == net and t.IsOnLayer(layer):
            t.TransformShapeToPolygon(s, layer, 0, MM(0.005), pcbnew.ERROR_INSIDE)
    s.Simplify()
    return s


def joined(s, r, a, others):
    """Does the copper eroded by r (then grown back by r) still join pad a to every pad in others?"""
    e = pcbnew.SHAPE_POLY_SET(s)
    e.Deflate(MM(r), pcbnew.CORNER_STRATEGY_ROUND_ALL_CORNERS, MM(0.005))
    e.Inflate(MM(r), pcbnew.CORNER_STRATEGY_ROUND_ALL_CORNERS, MM(0.005))
    e.Simplify()
    def comp(p):
        sh = p.GetEffectivePolygon(pcbnew.F_Cu, pcbnew.ERROR_INSIDE)
        for i in range(e.OutlineCount()):
            one = pcbnew.SHAPE_POLY_SET(); one.AddOutline(e.Outline(i))
            if one.Collide(p.GetPosition(), 0) or any(one.Collide(sh.CVertex(k), 0) for k in range(sh.TotalVertices())):
                return i
        return None
    ca = comp(a)
    return ca is not None and all(comp(o) == ca for o in others)


def neck(b, net, src, dsts):
    s = copper(b, net)
    a = pad(b, *src)
    others = [pad(b, *d) for d in dsts]
    lo, hi = 0.0, 4.0
    if not joined(s, 0.01, a, others):
        return 0.0
    for _ in range(14):
        mid = (lo + hi) / 2
        if joined(s, mid, a, others):
            lo = mid
        else:
            hi = mid
    return 2 * lo


def main():
    b = pcbnew.LoadBoard(PCB)
    pcbnew.ZONE_FILLER(b).Fill(b.Zones())
    fail = []
    tracks = [t for t in b.GetTracks() if t.GetClass() != 'PCB_VIA']
    vias = [t for t in b.GetTracks() if t.GetClass() == 'PCB_VIA']
    per = {}
    for t in tracks:
        per[b.GetLayerName(t.GetLayer())] = per.get(b.GetLayerName(t.GetLayer()), 0) + 1
    print(f'tracks: {len(tracks)} ({", ".join(f"{k} {v}" for k, v in sorted(per.items()))}); '
          f'narrowest {min(mm(t.GetWidth()) for t in tracks):.2f} mm')
    widths = {}
    for t in tracks:
        widths[round(mm(t.GetWidth()), 3)] = widths.get(round(mm(t.GetWidth()), 3), 0) + 1
    print('  widths:', ', '.join(f'{w} mm x{n}' for w, n in sorted(widths.items())))
    if per.get('In1.Cu'):
        fail.append(f'{per["In1.Cu"]} tracks on In1')
    sizes = {(round(mm(v.GetWidth(pcbnew.F_Cu)), 3), round(mm(v.GetDrill()), 3)) for v in vias}
    pos = {(v.GetPosition().x, v.GetPosition().y) for v in vias}
    print(f'vias: {len(vias)} at {len(pos)} distinct spots; pad/drill {sorted(sizes)}')
    if len(pos) != len(vias):
        fail.append(f'{len(vias) - len(pos)} stacked vias')
    # holes: vias, plated and non-plated pad holes
    holes = [(v.GetPosition(), mm(v.GetDrill()) / 2, v.GetNetname(), 'via') for v in vias]
    for f in b.GetFootprints():
        for p in f.Pads():
            if p.HasHole():
                holes.append((p.GetPosition(), mm(max(p.GetDrillSize().x, p.GetDrillSize().y)) / 2,
                              p.GetNetname(), f'{f.GetReference()}.{p.GetNumber()}'))
    gap, worst = 99.0, None
    for i, (pa, ra, na, la) in enumerate(holes):
        for pb, rb, nb, lb in holes[i + 1:]:
            if la.startswith(lb.split('.')[0] + '.') and la != 'via':
                continue                      # holes inside one footprint (its own drawing)
            d = math.hypot(mm(pa.x - pb.x), mm(pa.y - pb.y)) - ra - rb
            if d < gap:
                gap, worst = d, (la, lb, mm(pa.x), mm(pa.y))
    print(f'smallest hole-to-hole gap: {gap:.3f} mm ({worst[0]} / {worst[1]} at {worst[2]:.2f}, {worst[3]:.2f})')
    if gap < 0.25:
        fail.append(f'hole-to-hole {gap:.3f} mm')
    smd = [p for f in b.GetFootprints() for p in f.Pads() if p.GetAttribute() == pcbnew.PAD_ATTRIB_SMD]
    inpad = []
    for v in vias:
        r = MM(mm(v.GetWidth(pcbnew.F_Cu)) / 2 + 0.15 - 0.001)
        for p in smd:
            if p.HitTest(v.GetPosition(), r):
                inpad.append(f'{v.GetNetname()} ({mm(v.GetPosition().x):.2f}, {mm(v.GetPosition().y):.2f}) at '
                             f'{p.GetParentFootprint().GetReference()}.{p.GetNumber()}')
                break
    print(f'vias in or within 0.15 mm of an SMD pad: {len(inpad)}', *inpad, sep='\n  ')
    if inpad:
        fail.append(f'{len(inpad)} vias in pads')
    # 12 V nets
    for net in ('V12_RAW', 'V12_F', 'V12', 'V12_XPI'):
        off = [t for t in tracks if t.GetNetname() == net and t.GetLayer() != pcbnew.F_Cu]
        nv = [v for v in vias if v.GetNetname() == net]
        if off or nv:
            fail.append(f'{net}: {len(off)} tracks off F.Cu, {len(nv)} vias')
    print('12 V pour necks (F.Cu, 1 oz; IPC-2221 3 A / 20 C rise needs 0.90 mm):')
    for net, src, dsts in PATHS:
        for d in dsts:
            w = neck(b, net, src, [d])
            print(f'  {net:8} {src[0]}.{src[1]} -> {d[0]}.{d[1]}: {w:.2f} mm')
            if w < IPC_3A:
                fail.append(f'{net} neck {w:.2f} mm')
    # MH2 against V12_XPI
    mh = b.FindFootprintByReference('MH2').GetPosition()
    s = copper(b, 'V12_XPI')
    dmin = 99.0
    for i in range(s.OutlineCount()):
        ch = s.Outline(i)
        for k in range(ch.PointCount()):
            p = ch.CPoint(k)
            dmin = min(dmin, math.hypot(mm(p.x - mh.x), mm(p.y - mh.y)))
        seg = ch.SegmentCount()
        for k in range(seg):
            sg = ch.CSegment(k)
            dmin = min(dmin, mm(sg.Distance(mh)))
    print(f'MH2 centre to nearest V12_XPI copper: {dmin:.2f} mm')
    if dmin < 4.0:
        fail.append(f'MH2 to V12_XPI {dmin:.2f} mm')
    # buck cluster
    for net in ('UAON_SW', 'UAON_BOOT', 'UAON_FB', 'UAON_VCC'):
        off = [t for t in tracks if t.GetNetname() == net and t.GetLayer() != pcbnew.F_Cu]
        nv = [v for v in vias if v.GetNetname() == net]
        ln = sum(mm(t.GetLength()) for t in tracks if t.GetNetname() == net)
        print(f'  {net:9} {ln:5.1f} mm of track, {len(off)} off F.Cu, {len(nv)} vias')
        if off or nv:
            fail.append(f'{net} leaves F.Cu')
    # GND pour pieces
    anchors = [v.GetPosition() for v in vias if v.GetNetname() == 'GND']
    anchors += [p.GetPosition() for f in b.GetFootprints() for p in f.Pads()
                if p.GetNetname() == 'GND' and p.GetAttribute() == pcbnew.PAD_ATTRIB_PTH]
    for layer in (pcbnew.F_Cu, pcbnew.In1_Cu, pcbnew.In2_Cu, pcbnew.B_Cu):
        pieces, single = 0, []
        for z in b.Zones():
            if z.GetIsRuleArea() or z.GetNetname() != 'GND' or not z.IsOnLayer(layer):
                continue
            ps = z.GetFilledPolysList(layer)
            for i in range(ps.OutlineCount()):
                one = pcbnew.SHAPE_POLY_SET(); one.AddOutline(ps.Outline(i))
                for h in range(ps.HoleCount(i)):
                    one.AddHole(ps.Hole(i, h))
                pieces += 1
                n = sum(1 for a in anchors if one.Contains(a))
                if n < 2:
                    bb = one.BBox()
                    single.append((one.Area() / 1e12, n, mm(bb.Centre().x), mm(bb.Centre().y)))
        big = [s for s in single if s[0] >= 2.0]
        print(f'GND on {b.GetLayerName(layer)}: {pieces} pieces, {len(single)} with fewer than 2 vias '
              f'({len(big)} of them 2 mm2 or larger)')
        for a, n, x, y in sorted(big, reverse=True)[:12]:
            print(f'    {a:6.2f} mm2 at ({x:.2f}, {y:.2f}): {n} via')
    print('FAIL: ' + '; '.join(fail) if fail else 'all checks pass')
    return 1 if fail else 0


if __name__ == '__main__':
    sys.exit(main())
