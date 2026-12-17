"""Finish the routing: connect whatever Freerouting left open with a small grid maze router, then
refill and re-check with KiCad's DRC until no unconnected item is left.

Light 2 copy of the v0.2 script (light/hw/tools/route_fixups.py): geometry from gen_pcb.py via
autoroute.py, two RF areas, 12 V nets 0.8 mm. Also used by route_critical.py (route_nets).

Run after tools/autoroute.py, with the system python3 (KiCad 10.0.8):
    python3 tools/route_fixups.py [rounds]
then tools/check_pcb.py.

How it routes one unconnected pair (from `kicad-cli pcb drc --schematic-parity`):
  - the two copper clusters of the net (pads/tracks/vias joined on F.Cu/B.Cu, plus the inner
    plane for the plane nets) are the source and the target;
  - every other net's copper is rasterised on a 0.05 mm grid per routing layer (F.Cu, B.Cu),
    grown by the net-class clearance (the larger of the two nets) + half the track width + 0.06 mm
    for the grid; keepouts are added the same way as for Freerouting (rule areas, footprint
    rule areas, NPTH holes, the RF band on F.Cu for non-RF nets, inside the nRF9151 pad ring,
    copper-to-edge 0.3 mm);
  - vias only where a via clears every other net on both layers and the rules allow one (not
    under U3, not in the RF area unless GND, not in rule areas that forbid vias, 0.3 mm from
    other vias of the same net);
  - A* over (layer, cell) with 8-way moves and a via cost, then each layer run is straightened
    by line-of-sight on the same raster; tracks use the net-class width (Power falls back from
    0.5 to 0.4 / 0.3 mm only when 0.5 does not fit, and that is reported).
All tracks/vias it adds are unlocked. Zones are refilled after every round.
"""
import heapq
import json
import math
import re
import subprocess
import sys
import time
from pathlib import Path

import numpy as np
import pcbnew
from PIL import Image, ImageDraw

HW = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(HW / "tools"))
from autoroute import (BW, BH, OX, OY, POWER, RF_AREAS, RF_BOXES, RF_NETS, CAN_BUS, U3_INNER,  # noqa: E402
                       PLANES, loc, V2, clr_for, is_via, net_clusters)

PCB = HW / "nova-light-2.kicad_pcb"
CLI = "kicad-cli"
DRC_JSON = HW / "autoroute" / "fixups_drc.json"
MM = pcbnew.FromMM
F, B, IN2 = pcbnew.F_Cu, pcbnew.B_Cu, pcbnew.In2_Cu
LAYERS = (F, B, IN2)          # routing layers (Light 2: In2 too, outside the In2 power islands)
NL = len(LAYERS)


def lcost(layer_cost):
    return tuple(layer_cost) + (1.4,) * (NL - len(layer_cost))
RES = 0.05
GW, GH = int(round(BW / RES)) + 1, int(round(BH / RES)) + 1
N = GW * GH
MARGIN = 0.02
EDGE_CLR = 0.3
VIA_COST = 16.0                       # in cells (0.8 mm of track)
SOFT_PEN = 20.0                       # extra cost per cell through rip-up-able copper
MAX_POPS = 3000000                    # A* expansion cap per search (about 30 s)
HIST_STEP = 3.0                       # added to a contested cell each time it causes a rip-up
MAX_RIPS = 12                         # times one net may be ripped up for others
PLANE_LAYER = dict(PLANES)


WIDE = {"/OBD12", "/OBD12_B", "/VIN_F", "/VBAT_RP"}      # 12 V harness side: 0.8 mm where it fits
NARROW_POWER = {"/3V3", "/RP_1V1", "/VDD_SIP", "/3V3_PROG", "/SIM_VCC"}


def width_options(net):
    if net in WIDE:
        return (0.8, 0.6, 0.5)
    if net in POWER and net not in NARROW_POWER:
        return (0.5, 0.4, 0.3, 0.25)
    if net in NARROW_POWER:
        return (0.3, 0.25, 0.2)
    if CAN_BUS.match(net):
        return (0.2,)
    if net in RF_NETS:
        return (0.32,)
    if net.startswith("/USB_"):
        return (0.2,)
    return (0.15,)


def via_size(net):
    return (0.8, 0.4) if net in POWER else (0.6, 0.3)


# ============================================================================ rasterising
class Canvas:
    def __init__(self):
        self.img = Image.new("L", (GW, GH), 0)
        self.d = ImageDraw.Draw(self.img)

    @staticmethod
    def p(x, y):
        # cell (i, j) has its centre at board (i*RES, j*RES); PIL puts pixel centres at +0.5
        return (x / RES + 0.5, y / RES + 0.5)

    def circle(self, x, y, r, fill=1):
        cx, cy = self.p(x, y)
        rr = r / RES
        self.d.ellipse([cx - rr, cy - rr, cx + rr, cy + rr], fill=fill)

    def seg(self, a, b, hw, fill=1):
        (x0, y0), (x1, y1) = a, b
        L = math.hypot(x1 - x0, y1 - y0)
        if L > 1e-9:
            nx, ny = -(y1 - y0) / L * hw, (x1 - x0) / L * hw
            self.d.polygon([self.p(x0 + nx, y0 + ny), self.p(x1 + nx, y1 + ny),
                            self.p(x1 - nx, y1 - ny), self.p(x0 - nx, y0 - ny)], fill=fill)
        self.circle(x0, y0, hw, fill)
        self.circle(x1, y1, hw, fill)

    def poly(self, pts, grow):
        if len(pts) > 2:
            self.d.polygon([self.p(*q) for q in pts], fill=1)
        if grow > 0:
            for a, b in zip(pts, pts[1:] + pts[:1]):
                self.seg(a, b, grow)

    def rect(self, x0, y0, x1, y1):
        self.d.rectangle([*self.p(x0, y0), *self.p(x1, y1)], fill=1)

    def array(self):
        return np.asarray(self.img, dtype=np.uint8).reshape(-1)


def poly_sets(sps):
    out = []
    for i in range(sps.OutlineCount()):
        o = sps.Outline(i)
        out.append([loc(o.CPoint(j)) for j in range(o.PointCount())])
    return out


PAD_CACHE = {}


class BoardGeo:
    """Copper and keepout geometry of the board, cached as plain Python data."""

    def __init__(self, board):
        self.items = []          # (net, kind, layers, data, clr, soft)
        for fp in board.GetFootprints():
            for p in fp.Pads():
                if p.GetAttribute() == pcbnew.PAD_ATTRIB_NPTH:
                    d = max(pcbnew.ToMM(p.GetDrillSize().x), pcbnew.ToMM(p.GetDrillSize().y))
                    self.items.append(("", "hole", LAYERS, (*loc(p.GetPosition()), d / 2), 0.25, False))
                    continue
                for lay in LAYERS:
                    if p.IsOnLayer(lay):
                        key = (p.m_Uuid.AsString(), lay)
                        if key not in PAD_CACHE:
                            PAD_CACHE[key] = {"polys": poly_sets(p.GetEffectivePolygon(lay)),
                                              "c": loc(p.GetPosition()), "uuid": key[0]}
                        self.items.append((p.GetNetname(), "pad", (lay,), PAD_CACHE[key], None, False))
        for t in board.GetTracks():
            if is_via(t):
                self.items.append((t.GetNetname(), "via", LAYERS,
                                   (*loc(t.GetPosition()), pcbnew.ToMM(t.GetWidth(F)) / 2), None, not t.IsLocked()))
            else:
                self.items.append((t.GetNetname(), "seg", (t.GetLayer(),),
                                   (loc(t.GetStart()), loc(t.GetEnd()), pcbnew.ToMM(t.GetWidth()) / 2), None,
                                   not t.IsLocked()))
        self.keepouts = []       # (layers_for_tracks, blocks_vias, polys, name)
        zones = list(board.Zones()) + [z for fp in board.GetFootprints() for z in fp.Zones()]
        for z in zones:
            if not z.GetIsRuleArea():
                continue
            tl = tuple(ly for ly in LAYERS if z.IsOnLayer(ly)) if z.GetDoNotAllowTracks() else ()
            bv = z.GetDoNotAllowVias()
            if tl or bv:
                self.keepouts.append((tl, bv, poly_sets(z.Outline()), z.GetZoneName()))
        self.islands = []        # In2 power islands: (net, polys) - no other net's tracks on In2 there
        for z in board.Zones():
            if not z.GetIsRuleArea() and z.IsOnLayer(IN2) and z.GetNetname() != "/GND":
                self.islands.append((z.GetNetname(), poly_sets(z.Outline())))
        self.u3_box = None
        # nRF9151 body (12.1 x 11.1 mm, turned 90 deg): no vias under it; the courtyard ring
        # outside the body is allowed so the 0.5 mm-pitch pins can escape through vias
        fp = board.FindFootprintByReference("U3")
        cx, cy = loc(fp.GetPosition())
        self.u3_box = (cx - 5.55, cy - 6.05, cx + 5.55, cy + 6.05)

    def obstacles(self, net, layer, hw, soft=False):
        """Cells where a track centreline (half width hw) of `net` may NOT go on `layer`: 1 = hard,
        2 (with soft=True) = only unlocked tracks/vias of other nets, which may be ripped up."""
        hard = Canvas()
        sc = Canvas() if soft else hard
        cl = clr_for(net)
        for nn, kind, lays, data, hc, sf in self.items:
            if layer not in lays or (nn == net and kind != "hole"):
                continue
            c = sc if sf else hard
            g = max(cl, clr_for(nn)) + hw + MARGIN
            if kind == "pad":
                for pts in data["polys"]:
                    c.poly(pts, g)
            elif kind == "via":
                c.circle(data[0], data[1], data[2] + g)
            elif kind == "seg":
                c.seg(data[0], data[1], data[2] + g)
            elif kind == "hole":
                c.circle(data[0], data[1], data[2] + hc + hw + MARGIN)
        c = hard
        for tl, _bv, polys, _name in self.keepouts:
            if layer in tl:
                for pts in polys:
                    c.poly(pts, hw + MARGIN)
        if layer == IN2:
            for inet, polys in self.islands:
                if inet != net:
                    for pts in polys:
                        c.poly(pts, hw + max(cl, clr_for(inet)) + MARGIN)
        if layer == F:
            if net not in RF_NETS:
                for bx in RF_BOXES:
                    c.rect(bx[0] - hw - MARGIN, bx[1] - hw - MARGIN, bx[2] + hw + MARGIN, bx[3] + hw + MARGIN)
            c.rect(U3_INNER[0] - hw - MARGIN, U3_INNER[1] - hw - MARGIN, U3_INNER[2] + hw + MARGIN, U3_INNER[3] + hw + MARGIN)
        e0 = EDGE_CLR + hw + MARGIN
        c.rect(0, 0, BW, e0)
        c.rect(0, BH - e0, BW, BH)
        c.rect(0, 0, e0, BH)
        c.rect(BW - e0, 0, BW, BH)
        k = 1.0 + e0                              # 1 mm corner radius: block the corner squares
        for x0, y0 in ((0, 0), (BW - k, 0), (0, BH - k), (BW - k, BH - k)):
            c.rect(x0, y0, x0 + k, y0 + k)
        h = hard.array()
        if not soft:
            return h
        return np.where(h > 0, 1, np.where(sc.array() > 0, 2, 0)).astype(np.uint8)

    def via_blocked(self, net, r, soft=False):
        hard = Canvas()
        sc = Canvas() if soft else hard
        c = hard
        cl = clr_for(net)
        for nn, kind, lays, data, hc, sf in self.items:
            c = sc if sf and nn != net else hard
            if kind == "hole":
                c.circle(data[0], data[1], data[2] + 0.25 + r + MARGIN)
                continue
            if nn == net:
                if kind == "pad":                       # no via in pad
                    for pts in data["polys"]:
                        c.poly(pts, r + 0.02)
                elif kind == "via":                     # hole-to-hole
                    c.circle(data[0], data[1], data[2] + r + 0.1)
                continue
            g = max(cl, clr_for(nn)) + r + MARGIN
            if kind == "pad":
                for pts in data["polys"]:
                    c.poly(pts, g)
            elif kind == "via":
                c.circle(data[0], data[1], data[2] + g)
            elif kind == "seg":
                c.seg(data[0], data[1], data[2] + g)
        c = hard
        for tl, bv, polys, _name in self.keepouts:
            if bv or tl:
                for pts in polys:
                    c.poly(pts, r + MARGIN)
        if net != "/GND":
            for a in RF_AREAS:
                c.rect(a[0] - r - MARGIN, a[1] - r - MARGIN, a[2] + r + MARGIN, a[3] + r + MARGIN)
        x0, y0, x1, y1 = self.u3_box
        c.rect(x0 - r - MARGIN, y0 - r - MARGIN, x1 + r + MARGIN, y1 + r + MARGIN)
        e = EDGE_CLR + r + MARGIN + 0.3
        c.rect(0, 0, BW, e)
        c.rect(0, BH - e, BW, BH)
        c.rect(0, 0, e, BH)
        c.rect(BW - e, 0, BW, BH)
        h = hard.array()
        if not soft:
            return h
        return np.where(h > 0, 1, np.where(sc.array() > 0, 2, 0)).astype(np.uint8)

    def soft_items(self):
        return [(nn, kind, lays, data) for nn, kind, lays, data, hc, sf in self.items if sf]


def own_cells(items, hw, layer):
    """Cells inside the given own-net items where a track end of half width hw stays on copper."""
    c = Canvas()
    for kind, lays, data in items:
        if layer not in lays:
            continue
        if kind == "pad":
            for pts in data["polys"]:
                c.d.polygon([c.p(*q) for q in pts], fill=1)
            for pts in data["polys"]:
                for a, b in zip(pts, pts[1:] + pts[:1]):
                    c.seg(a, b, hw + RES * 0.6, fill=0)
            c.circle(*data["c"], RES * 0.6)
        elif kind == "via":
            c.circle(data[0], data[1], max(data[2] - hw, RES))
        elif kind == "seg":
            c.seg(data[0], data[1], max(data[2] - hw, RES * 0.7))
    return c.array()


# ============================================================================ search
HIST = [np.zeros(GW * GH, dtype=np.float32) for _ in range(NL)]

SQ2 = math.sqrt(2)
MOVES = [(1, 0, 1.0), (-1, 0, 1.0), (0, 1, 1.0), (0, -1, 1.0),
         (1, 1, SQ2), (1, -1, SQ2), (-1, 1, SQ2), (-1, -1, SQ2)]


def astar(free, viaok, srcs, tgts, region, weight=1.4, layer_cost=(1.0, 1.0)):
    """Weighted A* on the sub-grid `region` (x0, y0, x1, y1 in cells) of both layers.
    free: [np.uint8 F, np.uint8 B] full-grid arrays; viaok: np.uint8 full grid; srcs/tgts: sets of
    full-grid states (layer*N + idx). Returns a list of full-grid states or None."""
    x0, y0, x1, y1 = region
    RW, RH = x1 - x0 + 1, y1 - y0 + 1
    RN = RW * RH
    sub = []
    for L in range(NL):
        a = free[L].reshape(GH, GW)[y0:y1 + 1, x0:x1 + 1].copy()
        a[0, :] = a[-1, :] = 0
        a[:, 0] = a[:, -1] = 0
        sub.append(a.reshape(-1).tolist())
    vo = viaok.reshape(GH, GW)[y0:y1 + 1, x0:x1 + 1].reshape(-1).tolist()
    hist = [HIST[L].reshape(GH, GW)[y0:y1 + 1, x0:x1 + 1].reshape(-1).tolist() for L in range(NL)]

    def to_sub(s):
        L, idx = divmod(s, N)
        iy, ix = divmod(idx, GW)
        if not (x0 < ix < x1 and y0 < iy < y1):
            return None
        return L * RN + (iy - y0) * RW + (ix - x0)

    S = [v for v in map(to_sub, srcs) if v is not None]
    T = {v for v in map(to_sub, tgts) if v is not None}
    if not S or not T:
        return None
    for v in S + list(T):                       # own copper is always enterable
        sub[v // RN][v % RN] = 1
    tl = [(v % RN) % RW for v in T]
    tt = [(v % RN) // RW for v in T]
    tb = (min(tl), min(tt), max(tl), max(tt))
    moves = [(1, 1.0, 0, 0), (-1, 1.0, 0, 0), (RW, 1.0, 0, 0), (-RW, 1.0, 0, 0),
             (RW + 1, SQ2, 1, RW), (RW - 1, SQ2, -1, RW), (-RW + 1, SQ2, 1, -RW), (-RW - 1, SQ2, -1, -RW)]
    INF = 1e18
    g = [INF] * (NL * RN)
    came = [-1] * (NL * RN)
    heap = []
    push, pop = heapq.heappush, heapq.heappop
    for v in S:
        g[v] = 0.0
        idx = v % RN
        ix, iy = idx % RW, idx // RW
        dx = max(tb[0] - ix, 0, ix - tb[2])
        dy = max(tb[1] - iy, 0, iy - tb[3])
        push(heap, (weight * (max(dx, dy) + 0.4142 * min(dx, dy)), 0.0, v))
    pops = 0
    while heap:
        pops += 1
        if pops > MAX_POPS:
            return None
        f, gc, s = pop(heap)
        if gc > g[s]:
            continue
        if s in T:
            path = [s]
            while came[path[-1]] >= 0:
                path.append(came[path[-1]])
            path.reverse()
            out = []
            for v in path:
                L, idx = divmod(v, RN)
                out.append(L * N + (idx // RW + y0) * GW + (idx % RW + x0))
            return out
        L = s // RN
        idx = s - L * RN
        fl = sub[L]
        base = L * RN
        lc = layer_cost[L]
        hl = hist[L]
        for d, c, d1, d2 in moves:
            ni = idx + d
            fv = fl[ni]
            if not fv:
                continue
            if d1 and not (fl[idx + d1] and fl[idx + d2]):
                continue
            ng = gc + c * lc + hl[ni] + (SOFT_PEN if fv == 2 else 0.0)
            ns = base + ni
            if ng < g[ns]:
                g[ns] = ng
                came[ns] = s
                ix, iy = ni % RW, ni // RW
                dx = max(tb[0] - ix, 0, ix - tb[2])
                dy = max(tb[1] - iy, 0, iy - tb[3])
                push(heap, (ng + weight * (max(dx, dy) + 0.4142 * min(dx, dy)), ng, ns))
        if not vo[idx]:
            continue
        for L2 in range(NL):
            if L2 == L or not sub[L2][idx]:
                continue
            ns = L2 * RN + idx
            ng = gc + VIA_COST + (SOFT_PEN * 4 if vo[idx] == 2 or sub[L2][idx] == 2 else 0.0)
            if ng < g[ns]:
                g[ns] = ng
                came[ns] = s
                ix, iy = idx % RW, idx // RW
                dx = max(tb[0] - ix, 0, ix - tb[2])
                dy = max(tb[1] - iy, 0, iy - tb[3])
                push(heap, (ng + weight * (max(dx, dy) + 0.4142 * min(dx, dy)), ng, ns))
    return None


def line_free(fl, a, b):
    """Every sample along a->b (every 1/4 cell) has all four surrounding cell centres free, so
    the continuous segment keeps the clearance the raster was grown by."""
    (ax, ay), (bx, by) = a, b
    n = max(abs(bx - ax), abs(by - ay)) * 4 + 1
    for k in range(n + 1):
        x = ax + (bx - ax) * k / n
        y = ay + (by - ay) * k / n
        x0, y0 = int(math.floor(x)), int(math.floor(y))
        for yy in (y0, y0 + 1) if y - y0 > 1e-9 else (y0,):
            for xx in (x0, x0 + 1) if x - x0 > 1e-9 else (x0,):
                if not fl[yy * GW + xx]:
                    return False
    return True


def simplify(fl, pts):
    out = [pts[0]]
    i = 0
    while i < len(pts) - 1:
        j = len(pts) - 1
        while j > i + 1 and not line_free(fl, pts[i], pts[j]):
            j -= 1
        out.append(pts[j])
        i = j
    return out


# ============================================================================ board edits
def add_track(board, netinfo, a, b, w, layer):
    t = pcbnew.PCB_TRACK(board)
    t.SetStart(V2(*a))
    t.SetEnd(V2(*b))
    t.SetWidth(MM(w))
    t.SetLayer(layer)
    t.SetNet(netinfo)
    board.Add(t)
    return t


def add_via(board, netinfo, x, y, d, drill):
    v = pcbnew.PCB_VIA(board)
    v.SetViaType(pcbnew.VIATYPE_THROUGH)
    v.SetLayerPair(F, B)
    v.SetPosition(V2(x, y))
    v.SetWidth(MM(d))
    v.SetDrill(MM(drill))
    v.SetNet(netinfo)
    board.Add(v)
    return v


def item_rec(it):
    """pcbnew item -> (kind, layers, data) as used by own_cells."""
    if isinstance(it, pcbnew.PAD):
        bb = it.GetBoundingBox()
        lay = F if it.IsOnLayer(F) else B
        return ("pad", (lay,), {"c": loc(it.GetPosition()), "polys": poly_sets(it.GetEffectivePolygon(lay))})
    if is_via(it):
        return ("via", LAYERS, (*loc(it.GetPosition()), pcbnew.ToMM(it.GetWidth(F)) / 2))
    return ("seg", (it.GetLayer(),), (loc(it.GetStart()), loc(it.GetEnd()), pcbnew.ToMM(it.GetWidth()) / 2))


def clusters_with_planes(board, net):
    cls = net_clusters(board, net, PLANE_LAYER.get(net, pcbnew.In1_Cu))
    if net in PLANE_LAYER:
        on = [c for c in cls if c["plane"]]
        if len(on) > 1:
            merged = {"items": sum((c["items"] for c in on), []), "plane": True,
                      "pads": sum((c["pads"] for c in on), [])}
            cls = [c for c in cls if not c["plane"]] + [merged]
    return cls


def route_pair(board, geo, net, uuid_a, uuid_b, log):
    cls = clusters_with_planes(board, net)
    ca = cb = None
    for c in cls:
        ids = {x.m_Uuid.AsString() for x in c["items"]}
        if uuid_a in ids:
            ca = c
        if uuid_b in ids:
            cb = c
    if ca is None or cb is None:
        log.append(f"{net}: item not found in clusters")
        return False
    if ca is cb:
        log.append(f"{net}: already joined by copper (zone/connectivity difference?)")
        return False
    return route_between(board, geo, net, ca, cb, log)


def cluster_gap(ca, cb):
    pa = [loc(x.GetPosition()) if isinstance(x, pcbnew.PAD) or is_via(x) else loc(x.GetStart()) for x in ca["items"]]
    pa += [loc(x.GetEnd()) for x in ca["items"] if not isinstance(x, pcbnew.PAD) and not is_via(x)]
    pb = [loc(x.GetPosition()) if isinstance(x, pcbnew.PAD) or is_via(x) else loc(x.GetStart()) for x in cb["items"]]
    pb += [loc(x.GetEnd()) for x in cb["items"] if not isinstance(x, pcbnew.PAD) and not is_via(x)]
    return min(math.dist(a, b) for a in pa for b in pb)


def rip_up(board, net):
    gone = [t for t in board.GetTracks() if t.GetNetname() == net and not t.IsLocked()]
    for t in gone:
        board.Delete(t)
    return len(gone)


PROTECTED = {"/GND"}                        # never ripped up (plane fanout is locked anyway)


def route_nets(board, nets, log, order="short", layer_cost=(1.0, 1.0), rrr=True):
    """Join every copper cluster of each net (nearest pair first), shortest-total net first
    (order='short') or longest first ('long'). A join that is blocked only by unlocked copper of
    other nets rips those nets up (each at most MAX_RIPS times) and queues them again.
    Returns the number of joins left open."""
    def total(n):
        cls = clusters_with_planes(board, n)
        return sum(min(cluster_gap(c, d) for d in cls if d is not c) for c in cls) if len(cls) > 1 else 0
    queue = sorted(nets, key=total, reverse=(order == "long"))
    touched = set(queue)
    rips = {}

    def lay(net, ca, cb, n0):
        ok = route_between(board, BoardGeo(board), net, ca, cb, log, layer_cost)
        if ok and len(clusters_with_planes(board, net)) >= n0:
            log.append(f"{net}: route added but clusters still apart (removed)")
            for it in MADE:
                board.Delete(it)
            MADE.clear()
            ok = False
        return ok

    def attempt(net, ca, cb):
        """Cheapest path with rip-up-able copper as a cost; rip its victims, then lay it."""
        n0 = len(clusters_with_planes(board, net))
        t0 = time.time()
        if not rrr:
            ok = lay(net, ca, cb, n0)
        else:
            vic = route_between(board, BoardGeo(board), net, ca, cb, log, layer_cost, soft=True)
            if vic is None:                 # nothing at the class width: narrower power widths?
                ok = lay(net, ca, cb, n0)
            elif vic and (vic & PROTECTED or any(rips.get(v, 0) >= MAX_RIPS for v in vic)):
                ok = lay(net, ca, cb, n0)
                if not ok:
                    log.append(f"{net}: NO PATH (blocked by {', '.join(sorted(vic))})")
            else:
                for v in sorted(vic):
                    rip_up(board, v)
                    rips[v] = rips.get(v, 0) + 1
                    if v not in queue:
                        queue.append(v)
                    touched.add(v)
                if vic:
                    log.append(f"{net}: ripped up {', '.join(sorted(vic))}")
                    print(f"    {log[-1]}", flush=True)
                ok = lay(net, ca, cb, n0)
        print(f"    [{time.time() - t0:5.1f} s] {log[-1]}", flush=True)
        return ok

    guard = 0
    while queue and guard < 600:
        guard += 1
        net = queue.pop(0)
        bad = set()
        while True:
            cls = clusters_with_planes(board, net)
            if len(cls) < 2:
                break
            pairs = sorted(((cluster_gap(a, b), i, j) for i, a in enumerate(cls) for j, b in enumerate(cls) if i < j),
                           key=lambda q: q[0])
            pairs = [q for q in pairs if (q[1], q[2], len(cls)) not in bad]
            if not pairs:
                break
            _, i, j = pairs[0]
            if not attempt(net, cls[i], cls[j]):
                bad.add((i, j, len(cls)))
    return sum(len(clusters_with_planes(board, n)) - 1 for n in touched)


MADE = []                    # items laid by the last route_between call


def route_between(board, geo, net, ca, cb, log, layer_cost=(1.0, 1.0), soft=False):
    """Route ca -> cb. With soft=True nothing is laid: returns the set of other nets whose
    unlocked copper the cheapest path crosses (the rip-up victims), or None if no path."""
    MADE.clear()
    netinfo = board.FindNet(net)
    vd, vdr = via_size(net)
    rec_a = [item_rec(x) for x in ca["items"]]
    rec_b = [item_rec(x) for x in cb["items"]]
    for w in (width_options(net)[:1] if soft else width_options(net)):
        hw = w / 2
        free, srcs, tgts = [], set(), set()
        for li, lay in enumerate(LAYERS):
            obst = geo.obstacles(net, lay, hw, soft)
            oa = own_cells(rec_a, hw, lay)
            ob = own_cells(rec_b, hw, lay)
            fr = ((obst == 0) | (oa > 0) | (ob > 0)).astype(np.uint8)
            if soft:
                fr[(fr == 0) & (obst == 2)] = 2
            free.append(fr)
            srcs |= {li * N + int(i) for i in np.flatnonzero(oa)}
            tgts |= {li * N + int(i) for i in np.flatnonzero(ob)}
        vb = geo.via_blocked(net, vd / 2, soft)
        viaok = (vb == 0).astype(np.uint8)
        if soft:
            viaok[vb == 2] = 2
        if not srcs or not tgts:
            log.append(f"{net}: no source/target cells")
            return False
        allc = [s % N for s in srcs | tgts]
        xs = [i % GW for i in allc]
        ys = [i // GW for i in allc]
        path = None
        for m in ((int(4 / RES), int(10 / RES)) if soft else (int(4 / RES), int(12 / RES))):
            region = (max(min(xs) - m, 0), max(min(ys) - m, 0), min(max(xs) + m, GW - 1), min(max(ys) + m, GH - 1))
            path = astar(free, viaok, srcs, tgts, region, weight=(2.0 if soft else 1.6), layer_cost=lcost(layer_cost))
            if path:
                break
        if not path:
            continue
        if len(path) < 2:
            log.append(f"{net}: clusters overlap on the grid but are not joined (needs a look)")
            return None if soft else False
        if soft:
            vic = victims(geo, net, path, hw, vd / 2)
            if vic:                         # remember the contested cells (PathFinder-style history)
                for L in range(NL):
                    m = np.zeros(N, dtype=bool)
                    for s in path:
                        if s // N == L and free[L][s % N] == 2:
                            m[s % N] = True
                    m2 = m.reshape(GH, GW)
                    grown = m2.copy()
                    for dy in range(-3, 4):          # spread over +-0.15 mm
                        for dx in range(-3, 4):
                            grown |= np.roll(np.roll(m2, dy, 0), dx, 1)
                    HIST[L] += grown.reshape(-1) * np.float32(HIST_STEP)
            return vic
        # split into layer runs, straighten, write
        runs, cur = [], [path[0]]
        for s in path[1:]:
            if s // N != cur[-1] // N:
                runs.append(cur)
                cur = [s]
            else:
                cur.append(s)
        runs.append(cur)
        n_seg = n_via = 0
        length = 0.0
        for k, run in enumerate(runs):
            L = run[0] // N
            pts = [((s % N) % GW, (s % N) // GW) for s in run]
            pts = simplify(free[L].tobytes(), pts)
            mm = [(x * RES, y * RES) for x, y in pts]
            for a, b in zip(mm, mm[1:]):
                MADE.append(add_track(board, netinfo, a, b, w, LAYERS[L]))
                n_seg += 1
                length += math.dist(a, b)
            if k + 1 < len(runs):
                x, y = mm[-1]
                MADE.append(add_via(board, netinfo, x, y, vd, vdr))
                n_via += 1
        log.append(f"{net}: routed {w} mm, {n_seg} segments, {n_via} vias, {length:.1f} mm"
                   + ("  (narrower than the class width)" if net in POWER and w < 0.5 else ""))
        return True
    if not soft:
        log.append(f"{net}: NO PATH")
    return None if soft else False


def victims(geo, net, path, hw, vr):
    """Nets whose unlocked copper lies within clearance of the path cells."""
    pts = []
    for k, s in enumerate(path):
        L, idx = divmod(s, N)
        p = ((idx % GW) * RES, (idx // GW) * RES)
        via_here = (k + 1 < len(path) and path[k + 1] // N != L)
        pts.append((L, p, via_here))
    xs = [p[1][0] for p in pts]
    ys = [p[1][1] for p in pts]
    bx = (min(xs) - 1.5, min(ys) - 1.5, max(xs) + 1.5, max(ys) + 1.5)
    out = set()
    cl = clr_for(net)
    for nn, kind, lays, data in geo.soft_items():
        if nn == net or nn in out:
            continue
        if kind == "seg":
            (ax, ay), (bxx, byy), r = data
            if max(ax, bxx) < bx[0] or min(ax, bxx) > bx[2] or max(ay, byy) < bx[1] or min(ay, byy) > bx[3]:
                continue
        else:
            ax, ay, r = data
            if not (bx[0] <= ax <= bx[2] and bx[1] <= ay <= bx[3]):
                continue
        g = max(cl, clr_for(nn)) + MARGIN
        for L, (px, py), via_here in pts:
            lay = LAYERS[L]
            reach = r + g + (vr if via_here else hw)
            if not via_here and lay not in lays:
                continue
            if kind == "seg":
                (ax, ay), (bxx, byy), _ = data
                dx, dy = bxx - ax, byy - ay
                ll = dx * dx + dy * dy
                u = 0.0 if ll == 0 else max(0.0, min(1.0, ((px - ax) * dx + (py - ay) * dy) / ll))
                d = math.hypot(px - ax - u * dx, py - ay - u * dy)
            else:
                d = math.hypot(px - data[0], py - data[1])
            if d < reach:
                out.add(nn)
                break
    return out


def run_drc():
    subprocess.run([CLI, "pcb", "drc", "--schematic-parity", "--severity-all", "--format", "json",
                    "-o", str(DRC_JSON), str(PCB)], capture_output=True)
    return json.loads(DRC_JSON.read_text(encoding="utf-8"))


def net_of(desc):
    m = re.search(r"\[([^\]]+)\]", desc)
    return m.group(1) if m else None


def gnd_fanout(board, uuids, log):
    """GND pads the pours leave isolated: a stub + via into In1."""
    from autoroute import Obstacles, fanout_pad
    ob = Obstacles(board)
    code = board.FindNet("/GND").GetNetCode()
    zones = [z for z in board.Zones() if not z.GetIsRuleArea() and z.GetNetCode() == code and z.IsOnLayer(pcbnew.In1_Cu)]
    for u in uuids:
        it = board.ResolveItem(pcbnew.KIID(u)).Cast()
        if not isinstance(it, pcbnew.PAD):
            log.append(f"/GND: {it.GetClass()} isolated, not a pad (needs a look)")
            continue
        res = fanout_pad(board, ob, it, zones, pcbnew.In1_Cu)
        tag = f"{it.GetParentFootprint().GetReference()}.{it.GetNumber()}"
        log.append(f"/GND: {tag} " + (f"via at ({res[0]:.2f}, {res[1]:.2f})" if res else "NO ROOM for a via"))


def main():
    rounds = int(sys.argv[1]) if len(sys.argv) > 1 else 4
    for rnd in range(1, rounds + 1):
        d = run_drc()
        unc = d.get("unconnected_items", [])
        errs = [v for v in d.get("violations", []) if v["severity"] == "error"]
        print(f"round {rnd}: {len(unc)} unconnected, {len(errs)} DRC errors", flush=True)
        if not unc:
            break
        board = pcbnew.LoadBoard(str(PCB))
        log = []
        nets, gnd = set(), []
        for u in unc:
            a, b = u["items"][0], u["items"][1]
            net = net_of(a["description"])
            if net is None or net != net_of(b["description"]):
                log.append(f"skip: {a['description']} / {b['description']}")
            elif net == "/GND":
                gnd += [i["uuid"] for i in (a, b) if i["description"].startswith("Pad")]
            else:
                nets.add(net)
        if gnd:
            gnd_fanout(board, sorted(set(gnd)), log)
        left = route_nets(board, sorted(nets), log, rrr=True, layer_cost=(1.3, 1.0))
        print(f"  round {rnd}: {left} joins left open on {len(nets)} nets", flush=True)
        for line in log:
            if "NO PATH" in line or "ripped" in line or "GND" in line or "needs a look" in line:
                print("   ", line)
        pcbnew.ZONE_FILLER(board).Fill(board.Zones())
        pcbnew.SaveBoard(str(PCB), board)
    d = run_drc()
    print(f"final: {len(d.get('unconnected_items', []))} unconnected, "
          f"{sum(v['severity'] == 'error' for v in d.get('violations', []))} errors, "
          f"{sum(v['severity'] == 'warning' for v in d.get('violations', []))} warnings")


if __name__ == "__main__":
    main()
