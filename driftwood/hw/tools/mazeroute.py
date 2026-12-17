#!/usr/bin/python3
"""Scripted routing on a routed board: single nets and coupled differential pairs.

finroute.py closes short gaps one net at a time and cannot keep two tracks side by side. This module is the
tool for longer hand-planned routes: a route script (usb_pairs.py, expansion_route.py) names pads, layers and
widths, this module finds the paths around the copper that is already there and writes them as a section for
addtracks.py. It never saves the board itself, so the JSON file is the whole record of a change.

How it works: the copper of every other net is drawn into a raster per layer, grown by the clearance plus half
the new track's width (plus a small margin); an A* search (a few lines of C, built with gcc on first use) walks
a grid with 45-degree turns only. A coupled pair is searched as ONE wide track (2 x width + gap) and then split
into two parallel tracks, so the two lines stay side by side with the class gap everywhere. Loose GND stitching
vias in the way cost extra and are deleted when the path uses their place (addtracks 'delete' list); restitch()
puts new ones beside the lane. KiCad DRC stays the judge: run it after addtracks.py.

Use /usr/bin/python3 (pcbnew). One Router per process (one LoadBoard per process, hw/README.md).
"""
import ctypes
import json
import math
import os
import subprocess

import numpy as np
import pcbnew
from PIL import Image, ImageDraw

HERE = os.path.dirname(os.path.abspath(__file__))
MM = pcbnew.ToMM
CU = ['F.Cu', 'In1.Cu', 'In2.Cu', 'In3.Cu', 'In4.Cu', 'B.Cu']
MARGIN = 0.025           # mm added to every clearance in the raster (raster and rounding error)
HOLE_CLEAR = 0.2         # board rule: hole to copper of another net
EDGE_CLEAR = 0.3         # board rule: copper to board edge
DIRS = [(1, 0), (1, 1), (0, 1), (-1, 1), (-1, 0), (-1, -1), (0, -1), (1, -1)]

C_SRC = r'''
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <math.h>
typedef struct { float f; uint32_t s; } HN;
static const int DX[8] = {1, 1, 0, -1, -1, -1, 0, 1}, DY[8] = {0, 1, 1, 1, 0, -1, -1, -1};
static HN *heap; static long hn, hcap;
static void hpush(float f, uint32_t s) {
    if (hn >= hcap) { hcap *= 2; heap = realloc(heap, hcap * sizeof(HN)); }
    long i = hn++;
    while (i > 0) { long p = (i - 1) / 2; if (heap[p].f <= f) break; heap[i] = heap[p]; i = p; }
    heap[i].f = f; heap[i].s = s;
}
static HN hpop(void) {
    HN top = heap[0], last = heap[--hn];
    long i = 0;
    for (;;) { long c = 2 * i + 1; if (c >= hn) break; if (c + 1 < hn && heap[c + 1].f < heap[c].f) c++;
        if (last.f <= heap[c].f) break; heap[i] = heap[c]; i = c; }
    heap[i] = last;
    return top;
}
/* cost[l][y][x]: 0 free, 255 blocked, else extra cost. via[y][x]: 255 no via, else extra cost.
   goal[l][y][x]: bit d set = goal when arriving in direction d (0xFF: any). starts: l, x, y, dir (8 = any).
   Returns the number of path cells written to out (l, x, y each), 0 if there is no path, -1 on overflow. */
long route(int W, int H, int NL, const uint8_t *cost, const uint8_t *via, int ns, const int32_t *starts,
           const uint8_t *goal, int gx0, int gy0, int gx1, int gy1, float turn_cost, float via_cost, int R,
           float hweight, const float *lcost, int maxturn, float soft, int32_t *out, long maxout, long maxpop) {
    long N = (long)W * H * NL * 9 * R;
    float *g = malloc(N * sizeof(float));
    uint32_t *par = malloc(N * sizeof(uint32_t));
    if (!g || !par) return -2;
    for (long i = 0; i < N; i++) g[i] = 1e30f;
    hcap = 1 << 20; hn = 0; heap = malloc(hcap * sizeof(HN));
#define IDX(l, x, y, d, c) ((uint32_t)(((((long)(l) * H + (y)) * W + (x)) * 9 + (d)) * R + (c)))
#define HEUR(x, y) (hweight * heur(x, y, gx0, gy0, gx1, gy1))
    for (int i = 0; i < ns; i++) {
        int l = starts[4 * i], x = starts[4 * i + 1], y = starts[4 * i + 2], d = starts[4 * i + 3];
        uint32_t s = IDX(l, x, y, d, R - 1);
        g[s] = 0; par[s] = 0xFFFFFFFFu;
        int dx = x < gx0 ? gx0 - x : (x > gx1 ? x - gx1 : 0), dy = y < gy0 ? gy0 - y : (y > gy1 ? y - gy1 : 0);
        int mn = dx < dy ? dx : dy, mx = dx < dy ? dy : dx;
        hpush(hweight * (mx + 0.4142f * mn), s);
    }
    long found = -1, pops = 0;
    while (hn > 0) {
        HN t = hpop();
        uint32_t s = t.s;
        long q = s; int c = q % R; q /= R; int d = q % 9; q /= 9; int x = q % W; q /= W; int y = q % H; int l = q / H;
        float gs = g[s];
        {
            int dx = x < gx0 ? gx0 - x : (x > gx1 ? x - gx1 : 0), dy = y < gy0 ? gy0 - y : (y > gy1 ? y - gy1 : 0);
            int mn = dx < dy ? dx : dy, mx = dx < dy ? dy : dx;
            if (t.f > gs + hweight * (mx + 0.4142f * mn) + 1e-3f) continue;
        }
        uint8_t gm = goal[((long)l * H + y) * W + x];
        if (gm && (d == 8 || (gm >> d) & 1)) { found = s; break; }
        if (++pops > maxpop) break;
        for (int nd = 0; nd < 8; nd++) {
            int nc; float add = 0;
            if (d == 8) nc = 0;
            else {
                int df = abs(nd - d); if (df > 4) df = 8 - df;
                if (df == 0) nc = c + 1 < R ? c + 1 : R - 1;
                else if (df <= maxturn && c >= R - 1) { nc = 0; add = turn_cost * df; }
                else continue;
            }
            int nx = x + DX[nd], ny = y + DY[nd];
            if (nx < 0 || ny < 0 || nx >= W || ny >= H) continue;
            const uint8_t *cl = cost + (long)l * H * W;
            uint8_t cv = cl[(long)ny * W + nx];
            if (cv == 255) continue;
            if (DX[nd] && DY[nd] && (cl[(long)y * W + nx] == 255 || cl[(long)ny * W + x] == 255)) continue;
            float ng = gs + ((DX[nd] && DY[nd]) ? 1.41421f : 1.0f) * lcost[l] + add + soft * cv;
            uint32_t n = IDX(l, nx, ny, nd, nc);
            if (ng < g[n]) {
                g[n] = ng; par[n] = s;
                int dx = nx < gx0 ? gx0 - nx : (nx > gx1 ? nx - gx1 : 0), dy = ny < gy0 ? gy0 - ny : (ny > gy1 ? ny - gy1 : 0);
                int mn = dx < dy ? dx : dy, mx = dx < dy ? dy : dx;
                hpush(ng + hweight * (mx + 0.4142f * mn), n);
            }
        }
        uint8_t vv = via[(long)y * W + x];
        if (NL > 1 && vv != 255 && (d == 8 || c >= R - 1)) {
            for (int l2 = 0; l2 < NL; l2++) {
                if (l2 == l || cost[((long)l2 * H + y) * W + x] == 255) continue;
                float ng = gs + via_cost + soft * vv;
                uint32_t n = IDX(l2, x, y, 8, R - 1);
                if (ng < g[n]) {
                    g[n] = ng; par[n] = s;
                    int dx = x < gx0 ? gx0 - x : (x > gx1 ? x - gx1 : 0), dy = y < gy0 ? gy0 - y : (y > gy1 ? y - gy1 : 0);
                    int mn = dx < dy ? dx : dy, mx = dx < dy ? dy : dx;
                    hpush(ng + hweight * (mx + 0.4142f * mn), n);
                }
            }
        }
    }
    long n = 0;
    if (found >= 0) {
        uint32_t s = (uint32_t)found;
        while (s != 0xFFFFFFFFu) {
            if (n >= maxout) { n = -1; break; }
            long q = s; q /= R; q /= 9; int x = q % W; q /= W; int y = q % H; int l = q / H;
            out[3 * n] = l; out[3 * n + 1] = x; out[3 * n + 2] = y; n++;
            s = par[s];
        }
    } else n = 0;
    free(g); free(par); free(heap);
    return n;
}
'''


def _core():
    so = os.path.join(HERE, '__pycache__', 'mazeroute_core.so')
    src = so[:-3] + '.c'
    if not os.path.exists(so) or not os.path.exists(src) or open(src).read() != C_SRC:
        os.makedirs(os.path.dirname(so), exist_ok=True)
        open(src, 'w').write(C_SRC)
        subprocess.run(['gcc', '-O2', '-shared', '-fPIC', '-o', so, src, '-lm'], check=True)
    lib = ctypes.CDLL(so)
    lib.route.restype = ctypes.c_long
    return lib


class Prim:
    __slots__ = ('kind', 'layers', 'net', 'clear', 'geom', 'soft', 'bbox', 'key', 'hole', 'new')

    def __init__(self, kind, layers, net, clear, geom, soft=False, key=None, hole=False):
        self.kind, self.layers, self.net, self.clear, self.geom = kind, layers, net, clear, geom
        self.soft, self.key, self.hole = soft, key, hole
        self.new = False          # True for copper this session added
        if kind == 'seg':
            x1, y1, x2, y2, w = geom
            self.bbox = (min(x1, x2) - w / 2, min(y1, y2) - w / 2, max(x1, x2) + w / 2, max(y1, y2) + w / 2)
        elif kind == 'circ':
            x, y, r = geom
            self.bbox = (x - r, y - r, x + r, y + r)
        else:
            xs, ys = [p[0] for p in geom], [p[1] for p in geom]
            self.bbox = (min(xs), min(ys), max(xs), max(ys))


def poly_points(ps):
    out = []
    for i in range(ps.OutlineCount()):
        o = ps.Outline(i)
        out.append([(MM(o.CPoint(k).x), MM(o.CPoint(k).y)) for k in range(o.PointCount())])
    return out


class Router:
    def __init__(self, pcb, grid=0.05):
        self.lib = _core()
        self.grid = grid
        self.board = b = pcbnew.LoadBoard(pcb)
        self.prims = []
        self.ops = {'delete': [], 'tracks': [], 'vias': []}
        self.netclear = {}
        ALL = set(CU)
        padboxes = []
        gnd_ends = set()
        for t in b.GetTracks():
            n = t.GetNetname()
            if t.GetClass() == 'PCB_VIA':
                continue
            L = t.GetLayerName()
            s, e = t.GetStart(), t.GetEnd()
            if n not in self.netclear:
                self.netclear[n] = MM(t.GetOwnClearance(t.GetLayer()))
            self.prims.append(Prim('seg', {L}, n, self.netclear[n], (MM(s.x), MM(s.y), MM(e.x), MM(e.y), MM(t.GetWidth())),
                                   key=('track', L, MM(s.x), MM(s.y), MM(e.x), MM(e.y))))
            if n == 'GND':
                gnd_ends.add((round(MM(s.x), 2), round(MM(s.y), 2))); gnd_ends.add((round(MM(e.x), 2), round(MM(e.y), 2)))
        for fp in b.GetFootprints():
            for p in fp.Pads():
                n = p.GetNetname()
                bb = p.GetBoundingBox()
                padboxes.append((MM(bb.GetLeft()), MM(bb.GetTop()), MM(bb.GetRight()), MM(bb.GetBottom())))
                layers = {b.GetLayerName(l) for l in p.GetLayerSet().CuStack()}
                npth = p.GetAttribute() == pcbnew.PAD_ATTRIB_NPTH
                if not npth:
                    for L in layers:
                        ps = pcbnew.SHAPE_POLY_SET()
                        p.TransformShapeToPolygon(ps, b.GetLayerID(L), 0, pcbnew.FromMM(0.005), pcbnew.ERROR_OUTSIDE)
                        for pts in poly_points(ps):
                            self.prims.append(Prim('poly', {L}, n, MM(p.GetOwnClearance(b.GetLayerID(L))), pts,
                                                   key=('pad', fp.GetReference(), p.GetNumber())))
                if p.HasHole():
                    c = p.GetPosition()
                    r = max(MM(p.GetDrillSizeX()), MM(p.GetDrillSizeY())) / 2     # slots: taken as their long circle
                    self.prims.append(Prim('circ', ALL, None if npth else n, HOLE_CLEAR, (MM(c.x), MM(c.y), r), hole=True,
                                           key=('padhole', fp.GetReference(), p.GetNumber())))
            for z in fp.Zones():
                self._rule_area(z)
        for i in range(b.GetAreaCount()):
            z = b.GetArea(i)
            if z.GetIsRuleArea():
                self._rule_area(z)
        for t in b.GetTracks():
            if t.GetClass() != 'PCB_VIA':
                continue
            n = t.GetNetname()
            c = t.GetPosition()
            x, y, d = MM(c.x), MM(c.y), MM(t.GetWidth(pcbnew.F_Cu))
            if n not in self.netclear:
                self.netclear[n] = MM(t.GetOwnClearance(pcbnew.F_Cu))
            soft = (n == 'GND' and d <= 0.46 and (round(x, 2), round(y, 2)) not in gnd_ends
                    and not any(bx[0] <= x <= bx[2] and bx[1] <= y <= bx[3] for bx in padboxes))
            self.prims.append(Prim('circ', ALL, n, self.netclear[n], (x, y, d / 2), soft=soft, key=('via', x, y)))
        self.edges = []
        for d in list(b.GetDrawings()) + [g for fp in b.GetFootprints() for g in fp.GraphicalItems()]:
            if d.GetLayerName() != 'Edge.Cuts' or d.GetClass() != 'PCB_SHAPE':
                continue
            self._edge(d)

    def _edge(self, d):
        ps = pcbnew.SHAPE_POLY_SET()
        d.TransformShapeToPolygon(ps, pcbnew.Edge_Cuts, 0, pcbnew.FromMM(0.005), pcbnew.ERROR_OUTSIDE)
        for pts in poly_points(ps):
            for a, c in zip(pts, pts[1:] + pts[:1]):
                self.prims.append(Prim('seg', set(CU), None, EDGE_CLEAR, (a[0], a[1], c[0], c[1], 0.0), key=('edge',)))

    def add_edge(self, pts):
        """Extra board edge (a planned cut-out): copper keeps the edge clearance from this polyline."""
        for a, c in zip(pts, pts[1:]):
            self.prims.append(Prim('seg', set(CU), None, EDGE_CLEAR, (a[0], a[1], c[0], c[1], 0.0), key=('edge',)))

    def _rule_area(self, z):
        layers = {self.board.GetLayerName(l) for l in z.GetLayerSet().Seq()} & set(CU)
        if not layers:
            return
        for pts in poly_points(z.Outline()):
            if z.GetDoNotAllowTracks():
                self.prims.append(Prim('poly', layers, None, -1.0, pts, key=('keepout', 'tracks')))
            if z.GetDoNotAllowVias():
                self.prims.append(Prim('poly', layers, None, -2.0, pts, key=('keepout', 'vias')))

    def block(self, rect, layers=CU, name='block'):
        """Hand-made keep-away box for every later route (for example around a switching converter)."""
        x1, y1, x2, y2 = rect
        self.prims.append(Prim('poly', set(layers), None, -1.0, [(x1, y1), (x2, y1), (x2, y2), (x1, y2)], key=(name,)))

    def unblock(self, name='block'):
        self.prims = [p for p in self.prims if p.key != (name,)]

    # ---------------------------------------------------------------- raster
    def raster(self, win, pitch, layer, grow, ss=2, via=False):
        """uint8 map on the grid (x = i * pitch): 1 where grow(prim) says copper may not be. grow -> mm or None."""
        x0, y0, x1, y1 = win
        rp = pitch / ss
        i0, j0 = round(x0 / pitch), round(y0 / pitch)
        W, H = round(x1 / pitch) - i0 + 1, round(y1 / pitch) - j0 + 1
        img = Image.new('L', ((W - 1) * ss + 1, (H - 1) * ss + 1), 0)
        dr = ImageDraw.Draw(img)
        ox, oy = i0 * pitch, j0 * pitch
        X = lambda v: (v - ox) / rp
        Y = lambda v: (v - oy) / rp
        for p in self.prims:
            if layer not in p.layers:
                continue
            if p.clear == -1.0 and via or p.clear == -2.0 and not via:
                continue
            g = grow(p)
            if g is None:
                continue
            if p.clear < 0:
                g = max(g - 0.1, 0)
            bb = p.bbox
            if bb[2] + g < x0 or bb[0] - g > x1 or bb[3] + g < y0 or bb[1] - g > y1:
                continue
            if p.kind == 'seg':
                xa, ya, xb, yb, w = p.geom
                r = w / 2 + g
                self._fat(dr, X(xa), Y(ya), X(xb), Y(yb), r / rp)
            elif p.kind == 'circ':
                x, y, r = p.geom
                r = (r + g) / rp
                dr.ellipse((X(x) - r, Y(y) - r, X(x) + r, Y(y) + r), fill=1)
            else:
                pts = [(X(x), Y(y)) for x, y in p.geom]
                if len(pts) >= 3:
                    dr.polygon(pts, fill=1)
                if g > 0:
                    for a, c in zip(pts, pts[1:] + pts[:1]):
                        self._fat(dr, a[0], a[1], c[0], c[1], g / rp)
        a = np.asarray(img, dtype=np.uint8)[::ss, ::ss]
        return np.ascontiguousarray(a), (i0, j0)

    @staticmethod
    def _fat(dr, xa, ya, xb, yb, r):
        dx, dy = xb - xa, yb - ya
        L = math.hypot(dx, dy)
        if L > 1e-9:
            nx, ny = -dy / L * r, dx / L * r
            dr.polygon([(xa + nx, ya + ny), (xb + nx, yb + ny), (xb - nx, yb - ny), (xa - nx, ya - ny)], fill=1)
        dr.ellipse((xa - r, ya - r, xa + r, ya + r), fill=1)
        dr.ellipse((xb - r, yb - r, xb + r, yb + r), fill=1)

    def clearance(self, net):
        """Clearance of the net's class (read off a pad or track of the net)."""
        if net not in self.netclear:
            c = 0.1
            for fp in self.board.GetFootprints():
                for p in fp.Pads():
                    if p.GetNetname() == net:
                        c = MM(p.GetOwnClearance(p.GetLayerSet().CuStack()[0]))
                        break
                else:
                    continue
                break
            self.netclear[net] = c
        return self.netclear[net]

    def maps(self, win, pitch, layers, nets, width, clear, soft_cost=40, ref_layers=(), ref_grow=0.25, via_d=0.45,
             want_via=True, ss=2, keep_stitch=False):
        """cost[l] and via maps for a track of this width whose own nets are `nets`."""
        nets = set(nets)

        def g_for(extra, soft):
            def grow(p):
                if p.net in nets and p.net is not None:
                    return None
                if (p.soft and not keep_stitch) != soft:
                    return None
                if p.clear < 0:
                    return extra + 0.1 + MARGIN
                if p.hole:
                    return HOLE_CLEAR + extra + MARGIN
                return max(clear, p.clear) + extra + MARGIN
            return grow
        cost = []
        for L in layers:
            hard, org = self.raster(win, pitch, L, g_for(width / 2, False), ss)
            soft, _ = self.raster(win, pitch, L, g_for(width / 2, True), ss)
            c = np.where(hard > 0, 255, np.where(soft > 0, soft_cost, 0)).astype(np.uint8)
            cost.append(c)
        for RL in ref_layers:       # copper of other nets in the reference plane: keep the pair off it
            def grow(p):
                if p.net in nets or p.net == 'GND' or p.net is None or p.kind == 'poly' and p.clear < 0:
                    return None
                return width / 2 + ref_grow
            ref, _ = self.raster(win, pitch, RL, grow, ss)
            for c in cost:
                c[ref > 0] = 255
        via = None
        if want_via:
            via = np.zeros_like(cost[0])
            for L in CU:
                hard, _ = self.raster(win, pitch, L, g_for(via_d / 2, False), ss, via=True)
                soft, _ = self.raster(win, pitch, L, g_for(via_d / 2, True), ss, via=True)
                via = np.maximum(via, np.where(hard > 0, 255, np.where(soft > 0, soft_cost, 0)).astype(np.uint8))
        return cost, via, org

    # ---------------------------------------------------------------- search
    def search(self, cost, via, starts, goal, turn_cost=3.0, via_cost=60.0, minrun=2, hweight=1.0, lcost=None,
               maxturn=1, soft=1.0, maxpop=400_000_000):
        NL = len(cost)
        H, W = cost[0].shape
        cst = np.ascontiguousarray(np.stack(cost))
        if via is None:
            via = np.full((H, W), 255, np.uint8)
        via = np.ascontiguousarray(via)
        goal = np.ascontiguousarray(goal)
        ys, xs = np.nonzero(goal.max(axis=0))
        if len(xs) == 0:
            return None
        st = np.ascontiguousarray(np.array(starts, dtype=np.int32).reshape(-1, 4))
        lc = np.ascontiguousarray(np.array(lcost or [1.0] * NL, dtype=np.float32))
        maxout = 200000
        out = np.zeros(maxout * 3, dtype=np.int32)
        P = ctypes.POINTER
        n = self.lib.route(ctypes.c_int(W), ctypes.c_int(H), ctypes.c_int(NL),
                           cst.ctypes.data_as(P(ctypes.c_uint8)), via.ctypes.data_as(P(ctypes.c_uint8)),
                           ctypes.c_int(len(st)), st.ctypes.data_as(P(ctypes.c_int32)),
                           goal.ctypes.data_as(P(ctypes.c_uint8)),
                           ctypes.c_int(int(xs.min())), ctypes.c_int(int(ys.min())), ctypes.c_int(int(xs.max())),
                           ctypes.c_int(int(ys.max())), ctypes.c_float(turn_cost), ctypes.c_float(via_cost),
                           ctypes.c_int(minrun), ctypes.c_float(hweight), lc.ctypes.data_as(P(ctypes.c_float)),
                           ctypes.c_int(maxturn), ctypes.c_float(soft), out.ctypes.data_as(P(ctypes.c_int32)),
                           ctypes.c_long(maxout), ctypes.c_long(maxpop))
        if n <= 0:
            return None
        return out[:3 * n].reshape(-1, 3)[::-1].tolist()

    # ---------------------------------------------------------------- bookkeeping
    def rip(self, nets):
        """Forget every track and via of these nets (addtracks 'rip' removes them from the board)."""
        nets = set(nets)
        self.ops.setdefault('rip', [])
        self.ops['rip'] += sorted(nets)
        self.prims = [p for p in self.prims if not (p.net in nets and p.key and p.key[0] in ('track', 'via'))]

    def add_track(self, net, layer, w, pts, check=True):
        pts = [(round(x, 4), round(y, 4)) for x, y in pts]
        pts = [p for i, p in enumerate(pts) if i == 0 or p != pts[i - 1]]
        if len(pts) < 2:
            return
        self.ops['tracks'].append({'net': net, 'layer': layer, 'w': w, 'pts': [list(p) for p in pts]})
        c = self.clearance(net)
        for a, e in zip(pts, pts[1:]):
            if check:
                self.drop_soft([('seg', (a[0], a[1], e[0], e[1], w), c)])
                hit = self.conflict(net, layer, ('seg', (a[0], a[1], e[0], e[1], w)), c)
                if hit:
                    print(f'  !! {net} track {a}-{e} on {layer} too close to {hit}')
            self.prims.append(Prim('seg', {layer}, net, c, (a[0], a[1], e[0], e[1], w), key=('track', layer, *a, *e)))
            self.prims[-1].new = True

    def add_via(self, net, x, y, d=0.45, drill=0.2, check=True):
        x, y = round(x, 4), round(y, 4)
        self.ops['vias'].append({'net': net, 'at': [x, y], 'd': d, 'drill': drill})
        c = self.clearance(net)
        if check:
            self.drop_soft([('circ', (x, y, d / 2), c)])
            for L in CU:
                hit = self.conflict(net, L, ('circ', (x, y, d / 2)), c)
                if hit:
                    print(f'  !! {net} via at {x}, {y} too close on {L} to {hit}')
                    break
        self.prims.append(Prim('circ', set(CU), net, c, (x, y, d / 2), key=('via', x, y)))
        self.prims[-1].new = True

    def conflict(self, net, layer, shape, clear):
        """First copper of another net closer than the clearance to a new shape (segments, circles; pads by
        their outline points and edges)."""
        kind, g = shape
        def d_pt(px, py):
            if kind == 'seg':
                return seg_dist(px, py, g[0], g[1], g[2], g[3]) - g[4] / 2
            return math.hypot(px - g[0], py - g[1]) - g[2]
        bb = (min(g[0], g[2]) - 1, min(g[1], g[3]) - 1, max(g[0], g[2]) + 1, max(g[1], g[3]) + 1) if kind == 'seg' \
            else (g[0] - 1.5, g[1] - 1.5, g[0] + 1.5, g[1] + 1.5)
        for p in self.prims:
            if layer not in p.layers or p.net == net and p.net is not None or p.soft or p.clear < 0:
                continue
            if p.bbox[2] < bb[0] or p.bbox[0] > bb[2] or p.bbox[3] < bb[1] or p.bbox[1] > bb[3]:
                continue
            need = (HOLE_CLEAR if p.hole else max(clear, p.clear)) - 1e-6
            if p.kind == 'circ':
                dist = d_pt(p.geom[0], p.geom[1]) - p.geom[2]
            elif p.kind == 'seg':
                xa, ya, xb, yb, w = p.geom
                n = max(2, int(math.hypot(xb - xa, yb - ya) / 0.02) + 1)
                dist = min(d_pt(xa + (xb - xa) * k / (n - 1), ya + (yb - ya) * k / (n - 1)) for k in range(n)) - w / 2
            else:
                pts = p.geom
                dist = 1e9
                for a, e in zip(pts, pts[1:] + pts[:1]):
                    n = max(2, int(math.hypot(e[0] - a[0], e[1] - a[1]) / 0.02) + 1)
                    dist = min(dist, min(d_pt(a[0] + (e[0] - a[0]) * k / (n - 1), a[1] + (e[1] - a[1]) * k / (n - 1)) for k in range(n)))
            if dist < need:
                return (p.net, p.key, round(dist, 3))
        return None

    def drop_soft(self, shapes, layers_all=False):
        """Delete loose GND stitching vias that the new copper needs out of the way.
        shapes: [(kind, geom, clearance_needed, layer or None)] of the new copper."""
        dead = []
        for p in self.prims:
            if not p.soft or p.kind != 'circ' or p.net != 'GND':
                continue
            x, y, r = p.geom
            for kind, geom, need in shapes:
                if kind == 'seg':
                    xa, ya, xb, yb, w = geom
                    dist = seg_dist(x, y, xa, ya, xb, yb) - w / 2 - r
                else:
                    dist = math.hypot(x - geom[0], y - geom[1]) - geom[2] - r
                if dist < need + MARGIN + 0.03:
                    dead.append(p)
                    break
        for p in dead:
            self.ops['delete'].append({'via': [p.geom[0], p.geom[1]]})
        ids = {id(p) for p in dead}
        self.prims = [p for p in self.prims if id(p) not in ids]
        self.dropped = getattr(self, 'dropped', []) + [(p.geom[0], p.geom[1]) for p in dead]
        return len(dead)

    def unroute(self, net):
        """Take back every track and via of a net that this session added (not what was on the board)."""
        keep_t = {(p.key[1], p.key[2], p.key[3], p.key[4], p.key[5]) for p in self.prims
                  if p.net == net and not p.new and p.key and p.key[0] == 'track'}
        out = []
        for t in self.ops['tracks']:
            if t['net'] != net:
                out.append(t)
            elif all((t['layer'], *a, *b) in keep_t for a, b in zip(map(tuple, t['pts']), map(tuple, t['pts'][1:]))):
                out.append(t)          # hand-made (its flag was cleared): stays
        self.ops['tracks'] = out
        keep_v = {(p.key[1], p.key[2]) for p in self.prims if p.net == net and not p.new and p.key and p.key[0] == 'via'}
        self.ops['vias'] = [v for v in self.ops['vias'] if v['net'] != net or tuple(v['at']) in keep_v]
        self.prims = [p for p in self.prims if not (p.new and p.net == net)]

    def new_nets_near(self, x, y, r):
        """Nets with copper added in this session within r of a point."""
        out = set()
        for p in self.prims:
            if not p.new or p.net in out:
                continue
            d = seg_dist(x, y, *p.geom[:4]) - p.geom[4] / 2 if p.kind == 'seg' else math.hypot(x - p.geom[0], y - p.geom[1]) - p.geom[2]
            if d < r:
                out.add(p.net)
        return out

    def net_copper(self, net, min_w=0.0):
        """Copper of a net that is on the board now (pads, vias, tracks at least min_w wide)."""
        return [p for p in self.prims if p.net == net and not p.hole and
                (p.kind != 'seg' or p.geom[4] >= min_w)]

    def net_pads(self, net):
        """[(ref, number, x, y, layer)] of every SMD/PTH pad on a net."""
        out = []
        for fp in self.board.GetFootprints():
            for p in fp.Pads():
                if p.GetNetname() == net:
                    c = p.GetPosition()
                    ls = [self.board.GetLayerName(l) for l in p.GetLayerSet().CuStack()]
                    out.append((fp.GetReference(), p.GetNumber(), MM(c.x), MM(c.y), ls[0] if len(ls) == 1 else None))
        return out

    def _touch(self, a, b):
        """Do two pieces of copper of one net touch? (pads by their bounding box)"""
        if not (a.layers & b.layers):
            return False
        if a.kind == 'poly' and b.kind == 'poly':
            return False
        if a.kind == 'poly' or (a.kind == 'circ' and b.kind == 'seg'):
            a, b = b, a
        if b.kind == 'poly':
            bx = b.bbox
            pts = [a.geom[:2], a.geom[2:4]] if a.kind == 'seg' else [a.geom[:2]]
            return any(bx[0] - 0.01 <= x <= bx[2] + 0.01 and bx[1] - 0.01 <= y <= bx[3] + 0.01 for x, y in pts)
        if a.kind == 'circ':                       # via - via
            return math.hypot(a.geom[0] - b.geom[0], a.geom[1] - b.geom[1]) < a.geom[2] + b.geom[2]
        if b.kind == 'circ':                       # track - via
            return seg_dist(b.geom[0], b.geom[1], *a.geom[:4]) < a.geom[4] / 2 + b.geom[2]
        (x1, y1, x2, y2, w1), (x3, y3, x4, y4, w2) = a.geom, b.geom
        d = min(seg_dist(x1, y1, x3, y3, x4, y4), seg_dist(x2, y2, x3, y3, x4, y4),
                seg_dist(x3, y3, x1, y1, x2, y2), seg_dist(x4, y4, x1, y1, x2, y2))
        return d < (w1 + w2) / 2 - 0.01

    def components(self, net):
        """The net's copper (pads, tracks, vias) grouped into pieces that touch."""
        ps = [p for p in self.prims if p.net == net and not p.hole]
        par = list(range(len(ps)))

        def find(i):
            while par[i] != i:
                par[i] = par[par[i]]
                i = par[i]
            return i
        for i in range(len(ps)):
            bi = ps[i].bbox
            for j in range(i + 1, len(ps)):
                bj = ps[j].bbox
                if bi[2] < bj[0] - 0.5 or bj[2] < bi[0] - 0.5 or bi[3] < bj[1] - 0.5 or bj[3] < bi[1] - 0.5:
                    continue
                if find(i) != find(j) and self._touch(ps[i], ps[j]):
                    par[find(i)] = find(j)
        groups = {}
        for i, p in enumerate(ps):
            groups.setdefault(find(i), []).append(p)
        return list(groups.values())

    def connect(self, net, layers, w=0.12, via=(0.45, 0.2), min_w=0.0, margin=5.0, first=None, refs=None, **kw):
        """Join the pieces of a net into one. The trunk is the piece that holds a track at least min_w wide (the
        biggest such), else the piece with the pad `first` (ref, number), else the biggest piece. Every other piece
        is routed to the trunk from one of its pads, nearest first. refs: only pieces with a pad of these parts
        are joined (for a net that was routed before: the new parts). Returns the pads that could not be joined."""
        comps = self.components(net)
        def score(c):
            wide = sum(M_len(p) for p in c if p.kind == 'seg' and p.geom[4] >= max(min_w, 1e-9))
            has_first = first is not None and any(p.key[:3] == ('pad', first[0], first[1]) for p in c if p.key)
            return (wide if min_w > 0 else 0, has_first, len(c))
        comps.sort(key=score, reverse=True)
        tree = list(comps[0])
        todo = []
        for c in comps[1:]:
            pads = [p for p in c if p.key and p.key[0] == 'pad']
            if refs is not None:
                pads = [p for p in pads if p.key[1] in refs]
            if not pads:
                continue
            p = pads[0]
            L = next(iter(p.layers)) if len(p.layers) == 1 else None
            todo.append((p.key[1], p.key[2], (p.bbox[0] + p.bbox[2]) / 2, (p.bbox[1] + p.bbox[3]) / 2, L, c))
        npads = len({p.key[1:3] for c in comps for p in c if p.key and p.key[0] == 'pad'})
        total, fails = 0.0, []

        def near_pt(x, y):
            best = None
            for t in tree:
                if t.kind == 'seg':
                    xa, ya, xb, yb, _ = t.geom
                    dx, dy = xb - xa, yb - ya
                    u = 0 if dx == dy == 0 else max(0, min(1, ((x - xa) * dx + (y - ya) * dy) / (dx * dx + dy * dy)))
                    q = (xa + u * dx, ya + u * dy)
                else:
                    q = ((t.bbox[0] + t.bbox[2]) / 2, (t.bbox[1] + t.bbox[3]) / 2)
                d = math.hypot(q[0] - x, q[1] - y)
                if best is None or d < best[0]:
                    best = (d, q)
            return best
        while todo:
            todo.sort(key=lambda q: near_pt(q[2], q[3])[0])
            ref, num, x, y, L, comp = todo.pop(0)
            # the exact pad centre (the bounding box centre is the same for the pad shapes used here)
            for fpx, fpy in self.pads(ref, num):
                if abs(fpx - x) < 0.5 and abs(fpy - y) < 0.5:
                    x, y = fpx, fpy
            nx, ny = near_pt(x, y)[1]
            win = (min(x, nx) - margin, min(y, ny) - margin, max(x, nx) + margin, max(y, ny) + margin)
            n0 = len(self.prims)
            lay = layers if L is None or L in layers else [L] + list(layers)
            r = self.route(net, (x, y), 'net', lay, w=w, via=via, win=win, src_layer=L or lay[0], goal=tree,
                           quiet=True, **kw)
            if r is None:
                fails.append((f'{ref}.{num}', x, y))
                continue
            total += r
            tree += self.prims[n0:] + comp
        print(f'  {net}: {npads} pads, {total:.1f} mm' + (f'  FAILED: {[f[0] for f in fails]}' if fails else ''), flush=True)
        return fails

    def stub(self, ref, num, beyond=0.4, w=0.12, via=False):
        """Escape stub: a straight track from a pad's centre out along the pad's long axis, away from the part,
        to `beyond` mm past the pad's end. Reserves the way out of a fine-pitch pin before its neighbours are
        routed. via=True ends it in a via, so the pin can be reached on every layer. Not taken back by unroute()."""
        for fp in self.board.GetFootprints():
            if fp.GetReference() != ref:
                continue
            c = fp.GetPosition()
            for p in fp.Pads():
                if p.GetNumber() != num:
                    continue
                q = p.GetPosition()
                bb = p.GetBoundingBox()
                x, y = MM(q.x), MM(q.y)
                if bb.GetWidth() >= bb.GetHeight():
                    sgn = 1 if q.x > c.x else -1
                    end = (x + sgn * (MM(bb.GetWidth()) / 2 + beyond), y)
                else:
                    sgn = 1 if q.y > c.y else -1
                    end = (x, y + sgn * (MM(bb.GetHeight()) / 2 + beyond))
                n0 = len(self.prims)
                self.add_track(p.GetNetname(), 'F.Cu', w, [(x, y), end])
                if via:
                    self.add_via(p.GetNetname(), *end)
                for pr in self.prims[n0:]:
                    pr.new = False
                return end
        raise KeyError(f'{ref}.{num}')

    def pad(self, ref, num):
        for fp in self.board.GetFootprints():
            if fp.GetReference() == ref:
                for p in fp.Pads():
                    if p.GetNumber() == num:
                        c = p.GetPosition()
                        return MM(c.x), MM(c.y)
        raise KeyError(f'{ref}.{num}')

    def pads(self, ref, num):
        return [(MM(p.GetPosition().x), MM(p.GetPosition().y)) for fp in self.board.GetFootprints()
                if fp.GetReference() == ref for p in fp.Pads() if p.GetNumber() == num]

    def node(self, x, y, pitch=None):
        pitch = pitch or self.grid
        return round(x / pitch), round(y / pitch)

    def own_mask(self, win, pitch, layer, net, shrink=0.03, ss=2, only=None):
        """Grid nodes that lie inside the net's own copper on a layer."""
        def grow(p):
            if p.net != net or p.hole:
                return None
            if only is not None and not only(p):
                return None
            return -shrink
        # negative growth: draw thinner
        x0, y0, x1, y1 = win
        rp = pitch / ss
        i0, j0 = round(x0 / pitch), round(y0 / pitch)
        W, H = round(x1 / pitch) - i0 + 1, round(y1 / pitch) - j0 + 1
        img = Image.new('L', ((W - 1) * ss + 1, (H - 1) * ss + 1), 0)
        dr = ImageDraw.Draw(img)
        ox, oy = i0 * pitch, j0 * pitch
        for p in self.prims:
            if layer not in p.layers or grow(p) is None:
                continue
            if p.kind == 'seg':
                xa, ya, xb, yb, w = p.geom
                r = max(w / 2 - shrink, 0.01)
                self._fat(dr, (xa - ox) / rp, (ya - oy) / rp, (xb - ox) / rp, (yb - oy) / rp, r / rp)
            elif p.kind == 'circ':
                x, y, r = p.geom
                r = max(r - shrink, 0.01) / rp
                dr.ellipse(((x - ox) / rp - r, (y - oy) / rp - r, (x - ox) / rp + r, (y - oy) / rp + r), fill=1)
            else:
                cx = sum(q[0] for q in p.geom) / len(p.geom); cy = sum(q[1] for q in p.geom) / len(p.geom)
                pts = []
                for qx, qy in p.geom:          # pull the outline in toward the centre (pads are convex)
                    d = math.hypot(qx - cx, qy - cy)
                    f = max(d - shrink * 1.5, 0) / d if d > 0 else 0
                    pts.append(((cx + (qx - cx) * f - ox) / rp, (cy + (qy - cy) * f - oy) / rp))
                dr.polygon(pts, fill=1)
        return np.ascontiguousarray(np.asarray(img, dtype=np.uint8)[::ss, ::ss])

    # ---------------------------------------------------------------- single net
    def route(self, net, src, dst, layers, w=0.12, clear=None, margin=3.0, via=(0.45, 0.2), turn_cost=3.0,
              via_cost=60.0, lcost=None, soft_cost=40, minrun=2, win=None, src_layer=None, dst_layer=None,
              hweight=1.05, keep_stitch=False, quiet=False, goal=None):
        """Route from src to dst. src: (x, y) point (snapped to the grid, a stub joins the exact point) on
        src_layer (default layers[0]). dst: (x, y) or 'net' = any copper of the net already there, on any of
        `layers`. Returns the length or None."""
        pitch = self.grid
        clear = clear if clear is not None else self.clearance(net)
        tgt = dst if dst != 'net' else None
        if win is None:
            xs = [src[0]] + ([tgt[0]] if tgt else [])
            ys = [src[1]] + ([tgt[1]] if tgt else [])
            win = (min(xs) - margin, min(ys) - margin, max(xs) + margin, max(ys) + margin)
        cost, viam, (i0, j0) = self.maps(win, pitch, layers, {net}, w, clear, soft_cost, via_d=via[0],
                                         want_via=len(layers) > 1, keep_stitch=keep_stitch)
        H, W = cost[0].shape
        goal_prims = goal
        sl = layers.index(src_layer or layers[0])
        si, sj = self.node(*src)
        starts = [(sl, si - i0, sj - j0, 8)]
        goal = np.zeros((len(layers), H, W), np.uint8)
        if tgt:
            gi, gj = self.node(*tgt)
            dl = [layers.index(dst_layer)] if dst_layer else range(len(layers))
            for l in dl:
                goal[l, gj - j0, gi - i0] = 255
                cost[l][gj - j0, gi - i0] = 0
        else:
            ids = None if goal_prims is None else {id(p) for p in goal_prims}
            for l, L in enumerate(layers):
                m = self.own_mask(win, pitch, L, net, only=None if ids is None else (lambda p: id(p) in ids))
                goal[l][m > 0] = 255
            if ids is None:        # the start itself is copper of the net: do not finish where we begin
                for l in range(len(layers)):
                    y, x = sj - j0, si - i0
                    goal[l, max(y - 12, 0):y + 13, max(x - 12, 0):x + 13] = 0
        for l in range(len(layers)):
            cost[l][sj - j0, si - i0] = 0 if l == sl else cost[l][sj - j0, si - i0]
        path = self.search(cost, viam, starts, goal, turn_cost, via_cost, minrun, hweight, lcost, soft=1.0)
        if path is None:
            if not quiet:
                print(f'  {net}: NO PATH {src} -> {dst}')
            return None
        pts = [(layers[l], (x + i0) * pitch, (y + j0) * pitch) for l, x, y in path]
        length = self._emit(net, pts, w, via, src, tgt, clear)
        if not quiet:
            print(f'  {net}: {length:.2f} mm, {sum(1 for a, b in zip(pts, pts[1:]) if a[0] != b[0])} via(s)')
        return length

    def _emit(self, net, pts, w, via, src=None, tgt=None, clear=0.1):
        runs, cur = [], [pts[0]]
        vias = []
        for a, b in zip(pts, pts[1:]):
            if a[0] != b[0]:
                runs.append(cur); cur = [b]; vias.append((a[1], a[2]))
            else:
                cur.append(b)
        runs.append(cur)
        shapes = []
        length = 0.0
        for k, run in enumerate(runs):
            L = run[0][0]
            xy = [(p[1], p[2]) for p in run]
            if k == 0 and src and (abs(src[0] - xy[0][0]) > 1e-6 or abs(src[1] - xy[0][1]) > 1e-6):
                xy.insert(0, src)
            if k == len(runs) - 1 and tgt and (abs(tgt[0] - xy[-1][0]) > 1e-6 or abs(tgt[1] - xy[-1][1]) > 1e-6):
                xy.append(tgt)
            xy = simplify(xy)
            if len(xy) > 1:
                self.add_track(net, L, w, xy, check=False)
            for a, b in zip(xy, xy[1:]):
                shapes.append(('seg', (a[0], a[1], b[0], b[1], w), clear))
                length += math.hypot(a[0] - b[0], a[1] - b[1])
        for x, y in vias:
            self.add_via(net, x, y, *via, check=False)
            shapes.append(('circ', (x, y, via[0] / 2), clear))
        if net != 'GND':                   # a ground track may run into a stitching via: that is the point
            self.drop_soft(shapes)
        return length

    # ---------------------------------------------------------------- coupled pair
    def pair(self, netp, netn, layer, a, b, w=0.11, gap=0.13, pitch=0.1, ref_layers=(), margin=6.0, win=None,
             turn_cost=6.0, soft_cost=60, minrun=4, clear=None, hweight=1.02, p_left=None):
        """Route the centre line of a coupled pair on one layer from port a to port b and split it.
        Port: (x, y, direction index 0..7 of travel; a: leaving, b: arriving). Directions: 0 = +x, 2 = +y (down
        on screen), 4 = -x, 6 = -y, odd = diagonals. p_left: True if netp is on the left of the direction of
        travel as seen on screen (y down). Returns (points P, points N) of the coupled section, port to port."""
        clear = clear if clear is not None else self.clearance(netp)
        fat = 2 * w + gap
        if win is None:
            win = (min(a[0], b[0]) - margin, min(a[1], b[1]) - margin, max(a[0], b[0]) + margin, max(a[1], b[1]) + margin)
        cost, _, (i0, j0) = self.maps(win, pitch, [layer], {netp, netn}, fat, clear, soft_cost, ref_layers,
                                      want_via=False, ss=4)
        H, W = cost[0].shape
        ai, aj = self.node(a[0], a[1], pitch)
        bi, bj = self.node(b[0], b[1], pitch)
        assert abs(ai * pitch - a[0]) < 1e-6 and abs(bi * pitch - b[0]) < 1e-6, 'ports must be on the pair grid'
        assert abs(aj * pitch - a[1]) < 1e-6 and abs(bj * pitch - b[1]) < 1e-6, 'ports must be on the pair grid'
        goal = np.zeros((1, H, W), np.uint8)
        goal[0, bj - j0, bi - i0] = 1 << b[2]
        # clear the port cells and a short run-in, so the fat track may start between the fan-out copper
        for (pi, pj, d, sgn) in ((ai, aj, a[2], 1), (bi, bj, b[2], -1)):
            for k in range(0, 4):
                x, y = pi - i0 + sgn * k * DIRS[d][0], pj - j0 + sgn * k * DIRS[d][1]
                if 0 <= x < W and 0 <= y < H:
                    cost[0][y, x] = 0
        path = self.search(cost, None, [(0, ai - i0, aj - j0, a[2])], goal, turn_cost, 0, minrun, hweight)
        if path is None:
            print(f'  {netp}/{netn}: NO PATH')
            return None
        cl = simplify([((x + i0) * pitch, (y + j0) * pitch) for _, x, y in path])
        off = (w + gap) / 2
        left, right = offset(cl, -off), offset(cl, off)
        P, N = (left, right) if p_left else (right, left)
        self.add_track(netp, layer, w, P, check=False)
        self.add_track(netn, layer, w, N, check=False)
        shapes = [('seg', (p[0], p[1], q[0], q[1], w), clear) for line in (P, N) for p, q in zip(line, line[1:])]
        nd = self.drop_soft(shapes)
        print(f'  {netp}/{netn}: centre line {plen(cl):.2f} mm, {len(cl) - 2} bends, P {plen(P):.3f} N {plen(N):.3f}, '
              f'{nd} stitching vias removed')
        return P, N, cl

    def restitch(self, net='GND', radius=1.2, d=0.45, drill=0.2):
        """Put a GND via back near every stitching via that was deleted, where one fits on all layers."""
        n = 0
        for (x, y) in getattr(self, 'dropped', []):
            win = (x - radius - 0.5, y - radius - 0.5, x + radius + 0.5, y + radius + 0.5)
            pitch = self.grid
            ok = None
            for L in CU:
                def grow(p):
                    if p.hole:
                        return max(HOLE_CLEAR, 0.25 - 0.1) + d / 2 + MARGIN + 0.05
                    if p.net == net:
                        if p.kind == 'circ':
                            return 0.3 + d / 2          # keep stitching vias apart from each other
                        return None
                    if p.clear < 0:
                        return 0.1 + d / 2
                    return max(p.clear, 0.1) + d / 2 + MARGIN + 0.03
                m, (i0, j0) = self.raster(win, pitch, L, grow, 2, via=True)
                ok = m if ok is None else np.maximum(ok, m)
            # also keep off F.Cu pads of any net (a via in a pad of a GND part is not stitching)
            best = None
            H, W = ok.shape
            for j in range(H):
                for i in range(W):
                    if ok[j, i]:
                        continue
                    px, py = (i + i0) * pitch, (j + j0) * pitch
                    dd = math.hypot(px - x, py - y)
                    if dd <= radius and (best is None or dd < best[0]):
                        best = (dd, px, py)
            if best:
                self.add_via(net, best[1], best[2], d, drill, check=False)
                n += 1
        self.dropped = []
        return n

    def save(self, path, section):
        spec = json.load(open(path)) if os.path.exists(path) else {}
        spec[section] = {k: v for k, v in self.ops.items() if v}
        json.dump(spec, open(path, 'w'), indent=1)
        print(f'{section}: {len(self.ops["tracks"])} track runs, {len(self.ops["vias"])} vias, '
              f'{len(self.ops["delete"])} deletions -> {path}')


def M_len(p):
    return math.hypot(p.geom[0] - p.geom[2], p.geom[1] - p.geom[3])


def seg_dist(px, py, ax, ay, bx, by):
    dx, dy = bx - ax, by - ay
    L = dx * dx + dy * dy
    u = 0 if L == 0 else max(0, min(1, ((px - ax) * dx + (py - ay) * dy) / L))
    return math.hypot(px - ax - u * dx, py - ay - u * dy)


def simplify(pts):
    out = [pts[0]]
    for p in pts[1:]:
        if abs(p[0] - out[-1][0]) < 1e-9 and abs(p[1] - out[-1][1]) < 1e-9:
            continue
        if len(out) >= 2:
            ax, ay = out[-1][0] - out[-2][0], out[-1][1] - out[-2][1]
            bx, by = p[0] - out[-1][0], p[1] - out[-1][1]
            if abs(ax * by - ay * bx) < 1e-9 and ax * bx + ay * by > 0:
                out[-1] = p
                continue
        out.append(p)
    return out


def plen(pts):
    return sum(math.hypot(a[0] - b[0], a[1] - b[1]) for a, b in zip(pts, pts[1:]))


def offset(pts, d):
    """Parallel polyline at distance d (positive = right of travel on screen, y down), mitred corners."""
    segs = []
    for a, b in zip(pts, pts[1:]):
        L = math.hypot(b[0] - a[0], b[1] - a[1])
        nx, ny = -(b[1] - a[1]) / L * d, (b[0] - a[0]) / L * d
        segs.append(((a[0] + nx, a[1] + ny), (b[0] + nx, b[1] + ny)))
    out = [segs[0][0]]
    for (a1, b1), (a2, b2) in zip(segs, segs[1:]):
        d1 = (b1[0] - a1[0], b1[1] - a1[1]); d2 = (b2[0] - a2[0], b2[1] - a2[1])
        den = d1[0] * d2[1] - d1[1] * d2[0]
        if abs(den) < 1e-12:
            out.append(b1)
        else:
            t = ((a2[0] - a1[0]) * d2[1] - (a2[1] - a1[1]) * d2[0]) / den
            out.append((a1[0] + t * d1[0], a1[1] + t * d1[1]))
    out.append(segs[-1][1])
    return out
