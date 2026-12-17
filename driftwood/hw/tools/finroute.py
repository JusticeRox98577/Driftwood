#!/usr/bin/python3
"""Finish the last open connections with a small local maze router (A* on a grid, with vias).

For each 'unconnected items' pair DRC reports, routes a grid window around the gap. Copper of
other nets (pads, tracks, vias, grown by clearance + half the track width) is an obstacle; zone fills
are not (KiCad refills pours around new copper). The path may change layer through a via where
the via fits on every layer. A path is kept only if KiCad DRC raises nothing against it.

Usage: /usr/bin/python3 finroute.py          (repeat until DRC shows no unconnected signal items)
"""
import heapq
import json
import math
import os
import re
import subprocess
import sys
import tempfile

import pcbnew

HERE = os.path.dirname(os.path.abspath(__file__))
PCB = os.environ.get('PCB') or os.path.join(HERE, '..', 'nova-core', 'nova-core.kicad_pcb')
STEP = 0.05                      # grid pitch (mm)
MARGIN = 3.0                     # window margin around the two endpoints (mm)
CLEAR = float(os.environ.get('CLEAR', 0.11))                    # clearance used for the obstacle map (rules: 0.1)
HOLE_CLEAR = float(os.environ.get('HOLE_CLEAR', 0.21))               # hole-to-copper (rules: 0.2)
W = float(os.environ.get('TRK_W', 0.12))                        # track width
VIA_D, VIA_DRILL = float(os.environ.get('VIA_D', 0.45)), float(os.environ.get('VIA_DRILL', 0.2))
LAYERS = [pcbnew.F_Cu, pcbnew.In2_Cu, pcbnew.In3_Cu, pcbnew.B_Cu, pcbnew.In1_Cu, pcbnew.In4_Cu]
if os.environ.get('FR_LAYERS'):  # e.g. FR_LAYERS=F.Cu,In2.Cu,B.Cu (4-layer board, In1 a plane with no tracks)
    LAYERS = [getattr(pcbnew, n.replace('.', '_')) for n in os.environ['FR_LAYERS'].split(',')]
VIA_COST = 30
PAD_GAP = float(os.environ.get('PAD_GAP', '0.1'))   # GND mode: via edge to its own pad (mm)
VIA_PAD_GAP = float(os.environ.get('VIA_PAD_GAP', '0.15'))   # any via: ring to any pad of its own net (mm)
RIPUP = '--ripup' in sys.argv
RIP_R = float(os.environ.get('RIP_R', '1.5'))
KEEP = []
CUT = set()       # uuids of GND pads that are themselves cut off


def seg_d(px, py, ax, ay, bx, by):
    dx, dy = bx - ax, by - ay
    L = dx * dx + dy * dy
    u = 0 if L == 0 else max(0, min(1, ((px - ax) * dx + (py - ay) * dy) / L))
    return math.hypot(px - ax - u * dx, py - ay - u * dy)


def mm(v):
    return pcbnew.ToMM(v)


def drc(extra=()):
    rpt = tempfile.mktemp(suffix='.json')
    subprocess.run(['kicad-cli', 'pcb', 'drc', '--format', 'json', '--severity-error', '--all-track-errors',
                    '--refill-zones', '--save-board', *extra, '-o', rpt, PCB], capture_output=True)
    d = json.load(open(rpt))
    os.remove(rpt)
    return d


def own_clear(board, net):
    for fp in board.GetFootprints():
        for p in fp.Pads():
            if p.GetNetname() == net:
                return mm(p.GetOwnClearance(pcbnew.F_Cu))
    return CLEAR


def shapes_on(board, layer, net, box):
    """Polygons of other-net copper on a layer near box, grown for track routing by the larger of the
    two items' clearances (net classes differ: RF 0.2, HighCurrent 0.15, others 0.1)."""
    ps = pcbnew.SHAPE_POLY_SET()
    oc = own_clear(board, net)
    g = lambda it: pcbnew.FromMM(max(oc, mm(it.GetOwnClearance(layer))) + 0.01 + W / 2)
    x1, y1, x2, y2 = (pcbnew.FromMM(v) for v in box)
    def near(bb):
        return not (bb.GetRight() < x1 or bb.GetLeft() > x2 or bb.GetBottom() < y1 or bb.GetTop() > y2)
    for t in board.GetTracks():
        if t.GetNetname() == net or not t.IsOnLayer(layer) or not near(t.GetBoundingBox()):
            continue
        t.TransformShapeToPolygon(ps, layer, g(t), pcbnew.FromMM(0.005), pcbnew.ERROR_INSIDE)
    for fp in board.GetFootprints():
        if not near(fp.GetBoundingBox()):
            continue
        for p in fp.Pads():
            if p.GetNetname() == net or not near(p.GetBoundingBox()):
                continue
            if p.IsOnLayer(layer):
                p.TransformShapeToPolygon(ps, layer, g(p), pcbnew.FromMM(0.005), pcbnew.ERROR_INSIDE)
            elif p.HasHole():
                c = p.GetPosition()
                r = pcbnew.FromMM(mm(p.GetDrillSizeX()) / 2 + HOLE_CLEAR + W / 2)
                ps.AddOutline(_circle(c, r))
    return ps


def _circle(c, r, n=16):
    ch = pcbnew.SHAPE_LINE_CHAIN()
    for k in range(n):
        a = 2 * math.pi * k / n
        ch.Append(int(c.x + r * math.cos(a)), int(c.y + r * math.sin(a)))
    ch.SetClosed(True)
    return ch


def raster(ps, box, nx, ny):
    """Boolean grid: True where a cell centre lies inside the obstacle set."""
    grid = [[False] * nx for _ in range(ny)]
    if ps.OutlineCount() == 0:
        return grid
    x0, y0 = box[0], box[1]
    for j in range(ny):
        for i in range(nx):
            if ps.Contains(pcbnew.VECTOR2I_MM(x0 + i * STEP, y0 + j * STEP)):
                grid[j][i] = True
    return grid


def item_cells(board, desc_uuid, box, nx, ny):
    """Cells (layer, i, j) covered by the copper of one DRC item (pad or track/via)."""
    out = []
    obj = None
    for t in board.GetTracks():
        if t.m_Uuid.AsString() == desc_uuid:
            obj = t
            break
    if obj is None:
        for fp in board.GetFootprints():
            for p in fp.Pads():
                if p.m_Uuid.AsString() == desc_uuid:
                    obj = p
                    break
            if obj:
                break
    if obj is None:
        return out
    for li, L in enumerate(LAYERS):
        if not obj.IsOnLayer(L):
            continue
        ps = pcbnew.SHAPE_POLY_SET()
        obj.TransformShapeToPolygon(ps, L, 0, pcbnew.FromMM(0.005), pcbnew.ERROR_INSIDE)
        bb = ps.BBox()
        i1 = max(0, int((mm(bb.GetLeft()) - box[0]) / STEP)); i2 = min(nx - 1, int((mm(bb.GetRight()) - box[0]) / STEP) + 1)
        j1 = max(0, int((mm(bb.GetTop()) - box[1]) / STEP)); j2 = min(ny - 1, int((mm(bb.GetBottom()) - box[1]) / STEP) + 1)
        for j in range(j1, j2 + 1):
            for i in range(i1, i2 + 1):
                if ps.Contains(pcbnew.VECTOR2I_MM(box[0] + i * STEP, box[1] + j * STEP)):
                    out.append((li, i, j))
    return out


def nearest_on(board, uuid, px, py):
    """For a track item, the point on it closest to (px, py); else None."""
    for t in board.GetTracks():
        if t.m_Uuid.AsString() == uuid and t.GetClass() == 'PCB_TRACK':
            ax, ay, bx, by = mm(t.GetStart().x), mm(t.GetStart().y), mm(t.GetEnd().x), mm(t.GetEnd().y)
            dx, dy = bx - ax, by - ay
            L = dx * dx + dy * dy
            u = 0 if L == 0 else max(0, min(1, ((px - ax) * dx + (py - ay) * dy) / L))
            return (ax + u * dx, ay + u * dy)
    return None


def route_pair(board, net, ua, ub, pa, pb):
    if ub is not None:
        pb = nearest_on(board, ub, *pa) or pb
        pa = nearest_on(board, ua, *pb) or pa
    else:
        pb = pa                       # GND mode: find a via site near the pad
    x1, x2 = min(pa[0], pb[0]) - MARGIN, max(pa[0], pb[0]) + MARGIN
    y1, y2 = min(pa[1], pb[1]) - MARGIN, max(pa[1], pb[1]) + MARGIN
    box = (x1, y1, x2, y2)
    nx, ny = int((x2 - x1) / STEP) + 1, int((y2 - y1) / STEP) + 1
    if nx * ny > 250000:
        return None
    obst = [raster(shapes_on(board, L, net, box), box, nx, ny) for L in LAYERS]
    # no via on or beside a pad of this net (an open via in an SMD pad wicks the solder away), nor within
    # hole-to-hole reach of another via of this net
    nv = pcbnew.SHAPE_POLY_SET()
    bx1, by1, bx2, by2 = (pcbnew.FromMM(v) for v in box)
    for fp in board.GetFootprints():
        for q in fp.Pads():
            if q.GetNetname() != net:
                continue
            c = q.GetPosition()
            if not (bx1 - pcbnew.FromMM(3) < c.x < bx2 + pcbnew.FromMM(3) and by1 - pcbnew.FromMM(3) < c.y < by2 + pcbnew.FromMM(3)):
                continue
            for L in (pcbnew.F_Cu, pcbnew.B_Cu):
                if q.IsOnLayer(L):
                    q.TransformShapeToPolygon(nv, L, pcbnew.FromMM(VIA_D / 2 + VIA_PAD_GAP), pcbnew.FromMM(0.005),
                                              pcbnew.ERROR_OUTSIDE)
    for tr in board.GetTracks():
        if tr.GetClass() == 'PCB_VIA' and tr.GetNetname() == net:
            nv.AddOutline(_circle(tr.GetPosition(), pcbnew.FromMM(mm(tr.GetDrill()) / 2 + VIA_DRILL / 2 + 0.3)))
    novia = raster(nv, box, nx, ny)
    # via sites: a via (grown) must miss other-net copper on every layer; approximate with the track
    # grids plus a ring of cells for the larger via radius
    extra = int(math.ceil((VIA_D / 2 - W / 2) / STEP))
    start = item_cells(board, ua, box, nx, ny)
    goal = set(item_cells(board, ub, box, nx, ny)) if ub is not None else None
    if goal is not None and len(goal) < len(start):        # search from the smaller end
        start, goal = list(goal), set(start)
    gnd_goal = set()
    if ub is None:
        # GND mode: other GND pads in the window (not cut off themselves) are also fine targets
        for fp in board.GetFootprints():
            for q in fp.Pads():
                if q.GetNetname() == 'GND' and q.m_Uuid.AsString() not in CUT and q.m_Uuid.AsString() != ua:
                    c = q.GetPosition()
                    if x1 <= mm(c.x) <= x2 and y1 <= mm(c.y) <= y2:
                        gnd_goal |= set(item_cells(board, q.m_Uuid.AsString(), box, nx, ny))
    if not start or goal is not None and not goal:
        return None
    if goal is not None:
        gi = [g for g in goal]
        gc = (sum(g[1] for g in gi) / len(gi), sum(g[2] for g in gi) / len(gi))
        h = lambda i, j: math.hypot(i - gc[0], j - gc[1]) * 0.9
    else:
        h = lambda i, j: 0.0
    openq, came, cost = [], {}, {}
    for s in start:
        cost[s] = 0
        heapq.heappush(openq, (h(s[1], s[2]), s))
    via_ok_cache = {}
    def via_ok(i, j):
        k = (i, j)
        if k not in via_ok_cache:
            ok = not novia[j][i]
            for g in obst:
                for dj in range(-extra, extra + 1):
                    for di in range(-extra, extra + 1):
                        if di * di + dj * dj > extra * extra:
                            continue
                        ii, jj = i + di, j + dj
                        if 0 <= ii < nx and 0 <= jj < ny and g[jj][ii]:
                            ok = False
                            break
                    if not ok:
                        break
                if not ok:
                    break
            via_ok_cache[k] = ok
        return via_ok_cache[k]
    pad_cells = {(c[1], c[2]) for c in start}
    gap = int(math.ceil((VIA_D / 2 + PAD_GAP) / STEP))
    def clear_of_pad(i, j):
        # GND mode: the via sits beside the pad, not on it (no solder wicking into an open via)
        return not any((i + di, j + dj) in pad_cells for di in range(-gap, gap + 1) for dj in range(-gap, gap + 1)
                       if di * di + dj * dj <= gap * gap)
    end = None
    gnd_pad_hit = False
    seen = 0
    while openq:
        _, cur = heapq.heappop(openq)
        if goal is not None and cur in goal:
            end = cur
            break
        if goal is None and cur in gnd_goal:
            end = cur
            gnd_pad_hit = True
            break
        if goal is None and cur not in start and via_ok(cur[1], cur[2]) and clear_of_pad(cur[1], cur[2]):
            end = cur                 # GND mode: a via here reaches the In1/In4 planes
            break
        seen += 1
        if seen > 3000000:
            break
        li, i, j = cur
        c0 = cost[cur]
        for di, dj in ((1, 0), (-1, 0), (0, 1), (0, -1), (1, 1), (1, -1), (-1, 1), (-1, -1)):
            ii, jj = i + di, j + dj
            if not (0 <= ii < nx and 0 <= jj < ny):
                continue
            nxt = (li, ii, jj)
            if obst[li][jj][ii] and (goal is None and nxt not in gnd_goal or goal is not None and nxt not in goal):
                continue
            nc = c0 + (1.414 if di and dj else 1.0) + (0.2 if li >= 4 else 0)   # inner GND layers: last resort
            if nc < cost.get(nxt, 1e18):
                cost[nxt] = nc; came[nxt] = cur
                heapq.heappush(openq, (nc + h(ii, jj), nxt))
        if via_ok(i, j):
            for l2 in range(len(LAYERS)):
                if l2 == li:
                    continue
                nxt = (l2, i, j)
                nc = c0 + VIA_COST
                if nc < cost.get(nxt, 1e18):
                    cost[nxt] = nc; came[nxt] = cur
                    heapq.heappush(openq, (nc + h(i, j), nxt))
    if os.environ.get('FRDEBUG'):
        print(f'    dbg net={net} start={len(start)} goal={len(goal) if goal is not None else "via"} '
              f'gndgoal={len(gnd_goal)} explored={seen} box={tuple(round(v, 2) for v in box)} '
              f'start0={start[:2]}', flush=True)
    if end is None:
        return None
    path = [end]
    while path[-1] in came:
        path.append(came[path[-1]])
    path.reverse()
    if goal is None and end not in gnd_goal:
        path.append((5 if end[0] != 5 else 0, end[1], end[2]))   # layer change = via at the end
    return box, path


def emit(board, net, box, path):
    """Turn a grid path into tracks (merged straight runs) and vias; return new uuids."""
    ids = []
    n = board.FindNet(net)
    pt = lambda c: pcbnew.VECTOR2I_MM(box[0] + c[1] * STEP, box[1] + c[2] * STEP)
    k = 0
    while k < len(path) - 1:
        a = path[k]
        if path[k + 1][0] != a[0]:
            v = pcbnew.PCB_VIA(board)
            v.SetPosition(pt(a)); v.SetWidth(pcbnew.FromMM(VIA_D)); v.SetDrill(pcbnew.FromMM(VIA_DRILL))
            v.SetViaType(pcbnew.VIATYPE_THROUGH); v.SetNet(n)
            board.Add(v); ids.append(v.m_Uuid.AsString())
            k += 1
            continue
        # extend a straight run with constant direction on one layer
        d = (path[k + 1][1] - a[1], path[k + 1][2] - a[2])
        m = k + 1
        while m + 1 < len(path) and path[m + 1][0] == a[0] and (path[m + 1][1] - path[m][1], path[m + 1][2] - path[m][2]) == d:
            m += 1
        t = pcbnew.PCB_TRACK(board)
        t.SetStart(pt(a)); t.SetEnd(pt(path[m])); t.SetWidth(pcbnew.FromMM(W))
        t.SetLayer(LAYERS[a[0]]); t.SetNet(n)
        board.Add(t); ids.append(t.m_Uuid.AsString())
        k = m
    return ids


def one(pairs_file, out_file):
    """Route every pair in pairs_file (one process, one board load); write the new item uuids."""
    pairs = json.load(open(pairs_file))
    CUT.update(p['ua'] for p in pairs if p['ub'] is None)
    board = pcbnew.LoadBoard(PCB)
    made = {}
    for p in pairs:
        r = route_pair(board, p['net'], p['ua'], p['ub'], p['pa'], p['pb'])
        if r is None and RIPUP:
            # rip up thin other-net tracks around both ends, then try again; the ripped nets come back
            # as open pairs on the next run
            rip = []
            for t in board.GetTracks():
                if t.GetNetname() in (p['net'], 'GND') or t.GetWidth() >= pcbnew.FromMM(0.3):
                    continue
                s0, e0 = t.GetStart(), t.GetEnd()
                if any(seg_d(ax, ay, mm(s0.x), mm(s0.y), mm(e0.x), mm(e0.y)) < RIP_R for ax, ay in (p['pa'], p['pb'])):
                    rip.append(t)
            for t in rip:
                board.Remove(t)
            KEEP.extend(rip)          # keep the Python wrappers alive: freeing them crashes pcbnew
            n = len(rip)
            r = route_pair(board, p['net'], p['ua'], p['ub'], p['pa'], p['pb'])
            print(f"  {p['net']}: ripped {n} items nearby", flush=True)
        if r is None:
            print(f"  {p['net']}: no path", flush=True)
            continue
        box, path = r
        made[p['net'] + '|' + p['ua']] = emit(board, p['net'], box, path)
        print(f"  {p['net']}: routed ({len(path)} cells)", flush=True)
    pcbnew.SaveBoard(PCB, board)
    json.dump(made, open(out_file, 'w'))


def drop(idfile):
    ids = set(json.load(open(idfile)))
    board = pcbnew.LoadBoard(PCB)
    dead = [t for t in board.GetTracks() if t.m_Uuid.AsString() in ids]
    for t in dead:
        board.Remove(t)
    pcbnew.SaveBoard(PCB, board)


def main():
    d = drc()
    pairs = []
    for u in d['unconnected_items']:
        a, b = u['items'][:2]
        m = re.search(r'\[(.*?)\]', a['description'])
        net = m.group(1) if m else ''
        if net == 'GND' and (a['description'].startswith('Zone') or b['description'].startswith('Zone')):
            pad = a if a['description'].startswith('Pad') else b if b['description'].startswith('Pad') else None
            if pad:                       # pad on a cut-off piece of pour: stub + via to the planes
                pairs.append({'net': 'GND', 'ua': pad['uuid'], 'ub': None,
                              'pa': (pad['pos']['x'], pad['pos']['y']), 'pb': (pad['pos']['x'], pad['pos']['y'])})
            continue
        pairs.append({'net': net, 'ua': a['uuid'], 'ub': b['uuid'],
                      'pa': (a['pos']['x'], a['pos']['y']), 'pb': (b['pos']['x'], b['pos']['y'])})
    print(f'{len(pairs)} open pairs to route')
    pf, of = tempfile.mktemp(suffix='.json'), tempfile.mktemp(suffix='.json')
    json.dump(pairs, open(pf, 'w'))
    subprocess.run([sys.executable, __file__, '--one', pf, of] + (['--ripup'] if RIPUP else []), check=True)
    made = json.load(open(of))
    allnew = {u for v in made.values() for u in v}
    d = drc()
    bad = {it['uuid'] for v in d['violations'] for it in v['items']} & allnew
    import collections
    why = collections.Counter(v['type'] + ': ' + ' / '.join(re.sub(r'length [\d.]+ mm|, ', '', it['description'])[:40]
                                                         for it in v['items'])
                              for v in d['violations'] if {it['uuid'] for it in v['items']} & allnew)
    for k, n in why.most_common(8):
        print(f'    rejected: {n} x {k}')
    # drop every path that has any flagged item
    kill = set()
    for k, v in made.items():
        if bad & set(v):
            kill |= set(v)
    if kill:
        json.dump(sorted(kill), open(pf, 'w'))
        subprocess.run([sys.executable, __file__, '--drop', pf], check=True)
    os.remove(pf); os.remove(of)
    d = drc()
    print(f'kept {sum(1 for v in made.values() if not (set(v) & kill))} of {len(made)} paths; '
          f'DRC {len(d["violations"])} errors, {len(d["unconnected_items"])} unconnected')


if __name__ == '__main__':
    if sys.argv[1:2] == ['--one']:
        one(sys.argv[2], sys.argv[3])
    elif sys.argv[1:2] == ['--drop']:
        drop(sys.argv[2])
    else:
        main()
