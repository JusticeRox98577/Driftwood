#!/usr/bin/python3
"""Round 2 routing on the video card (2026-12-02): CSI-2 from the DS90UB940N to J1, new parts, FPD-Link pairs.

Each step reads the board as the step before left it; KiCad DRC (--refill-zones) is the judge:
  /usr/bin/python3 card2_route.py <section>   then   /usr/bin/python3 addtracks.py video-card card2_routes.json <section>
card2_routes.json is the record of what is on the board; this script is how it was made.

csi: U201's CSI port 0 (bottom row, pins 21-30: CK, D0..D3 west to east) to J1's even row (pins 4-30, the
  module's CSI lanes; J1 sits on the bottom side, so seen from the top its row runs CK, D0..D3 west to east
  as well but is reached from the south). A planar route on one layer would arrive with the lane order
  mirrored, so the pairs cross once in a two-layer grid right under U201: each pair drops on the top layer
  from its pins to a via pair at its own depth (lane 3 shallowest, the clock deepest), then runs west on the
  bottom layer in rows (lane 3 north, clock south) and turns north into its J1 column. Bottom layer
  microstrip 0.10/0.16 mm over the In4 ground plane is the 100-ohm pair of the LVDS_100R class. The lanes
  that turn north first are shorter; a nested bump north of the rows (lanes 0-3, outer = lane 3) evens out
  the lengths to the clock. Before the route, five vias that sat in the rows or columns are moved: V1V2
  (C110 feed), V5 (J1 feed), DIP2, TAP_B_L; C110 is turned and moved west, and V3V3 from U201 pin 31 is
  routed again around the pairs.
csi2, nets, fix, fix2, fix3: the CSI route again after the via moves, then the other new nets and small fixes.
rip, old, dout1: take up the round-1 autorouted FPD-Link copper between the HSD jacks, the relays and the chips.
fpd: the FPD-Link III lanes as coupled 100-ohm pairs (0.10/0.16 mm, LVDS_100R) on the outer layers over the In1/In4
  ground planes: ICC jack J2 -> K301/K303 COM, display jack J3 -> K302/K304 COM, the bypass links NC -> NC, and
  relay NO -> AC caps -> DS90UB940N RIN / DS90UB941AS DOUT. The relay rows (NC, COM, NO) are folded so each relay
  sees the same skew; fpd_tune places folds and trombones so every lane is P = N from the chip pin to the relay pad
  (the uncoupled round-1 chip stubs included). fpd_prep moves the vias and stubs in the way (GND_MOVE).
tidy2, tidy3, tidy4: clean-up of dangling or duplicated copper after each step (tidy4 re-adds the C110 feed).
parts: the 2026-12-02 review parts: RN201/RN202 (10k pull-downs on the unused 940N GPIOs, routed on F/In2/In3) and
  the per-pin VDD12 decouplers C247-C258 (V1V2), with a GND strip from pad 5 to pad 8 of each array, then gnd.
gnd: GND vias from new pads to the planes (expansion_route.gnd).
len: print the CSI lane lengths.
"""
import math
import os
import sys

import mazeroute as M
from video2_route import exact, delete, fixed, plen, chamfer

HERE = os.path.dirname(os.path.abspath(__file__))
PCB = os.path.join(HERE, '..', 'video-card', 'video-card.kicad_pcb')
OUT = os.path.join(HERE, 'card2_routes.json')
W, GAP = 0.10, 0.16
OFF = (W + GAP) / 2
LANES = ['CK', '0', '1', '2', '3']            # U201 pins 21/22 ... 29/30, west to east


def net(l, s):
    return f'CSI_{l}_{s}'


C = {l: 184.5 + i for i, l in enumerate(LANES)}                         # pin pair centre x
VIA_ROW = {l: 194.55 + (4 - i) * 0.86 for i, l in enumerate(LANES)}       # via pair centre y
ROW = {l: 194.55 + (4 - i) * 0.65 for i, l in enumerate(LANES)}           # bottom-layer row centre y
COL = {'CK': 169.45, '0': 170.3, '1': 171.2, '2': 172.4, '3': 173.6}       # J1 columns (pair centre x)
PADC = {l: 168.8 + 1.2 * i for i, l in enumerate(LANES)}                  # J1 pad pair centre x
PAD_Y = 179.47
COMP_X = 183.7                      # rows close up from the via pitch to the row pitch west of here
LEG_R = {'3': 181.6, '2': 180.9, '1': 180.2, '0': 179.5}                  # bump legs, east side
LEG_L = {'0': 178.7, '1': 178.0, '2': 177.3, '3': 176.6}                  # bump legs, west side
TOP = {'0': 195.75, '1': 194.25, '2': 192.75, '3': 191.25}                # bump tops (centre y), tuned below
CH = 0.3                            # corner chamfer


def centre(l, top):
    """Centre line of a lane on the bottom layer, from where the pair is coupled to the split at J1."""
    y0, z = VIA_ROW[l], ROW[l]
    pts = [(C[l] - 0.75, y0), (COMP_X, y0)]
    if abs(y0 - z) > 1e-9:
        pts.append((COMP_X - (y0 - z), z))
    if l != 'CK':
        pts += [(LEG_R[l], z), (LEG_R[l], top), (LEG_L[l], top), (LEG_L[l], z)]
    pts += [(COL[l], z)]
    if abs(COL[l] - PADC[l]) > 1e-6:          # clock and lane 0 step west onto their pads (V3V3 via west of the clock column)
        pts += [(COL[l], 180.75 + COL[l] - PADC[l]), (PADC[l], 180.75)]
    pts += [(PADC[l], 180.35)]
    # chamfer the right-angle corners only (the compression and jog diagonals are already 45 degrees)
    out = [pts[0]]
    for a, b, d in zip(pts, pts[1:], pts[2:]):
        u = (b[0] - a[0], b[1] - a[1]); v = (d[0] - b[0], d[1] - b[1])
        if abs(u[0] * v[0] + u[1] * v[1]) < 1e-9:          # right angle
            lu, lv = math.hypot(*u), math.hypot(*v)
            out += [(b[0] - u[0] / lu * CH, b[1] - u[1] / lu * CH), (b[0] + v[0] / lv * CH, b[1] + v[1] / lv * CH)]
        else:
            out.append(b)
    out.append(pts[-1])
    return M.simplify(out)


BUMP_A = {'CK': 0.2, '0': 0.3, '1': 0.35, '2': 0.35, '3': 0.35}    # N-trace skew bumps, amplitude east
BUMP_L, BUMP_G = 0.3, 0.5
VIA_DX = {'CK': -0.3}        # clock P via 0.3 mm west of its pin: In1 DSI0_D3N runs at x 184.86


def bumps(pts, x, y0, need, a):
    """Put 45-degree bumps (east, amplitude a) into the northbound run of pts at x, starting at y0 going north,
    until the run is 'need' mm longer. Each full bump adds 2a(sqrt2 - 1)."""
    per = 2 * a * (math.sqrt(2) - 1)
    k = next(i for i in range(len(pts) - 1) if abs(pts[i][0] - x) < 1e-6 and abs(pts[i + 1][0] - x) < 1e-6
             and pts[i][1] > y0 > pts[i + 1][1])
    new, y, left = [], y0, need
    while left > 1e-4:
        aa = a if left >= per else left / (2 * (math.sqrt(2) - 1))
        new += [(x, y), (x + aa, y - aa), (x + aa, y - aa - BUMP_L), (x, y - 2 * aa - BUMP_L)]
        y -= 2 * aa + BUMP_L + BUMP_G
        left -= 2 * aa * (math.sqrt(2) - 1)
    assert y > 182.6, (x, y)
    return pts[:k + 1] + new + pts[k + 1:]


def lane(l, top, skew=None):
    """(F stubs P, N), (bottom P, N) point lists of one lane. skew: N extra length (bumps in the column)."""
    c, y = C[l], VIA_ROW[l]
    dx = VIA_DX.get(l, 0.0)
    fp = [(c + 0.25, 193.438), (c + 0.25, y + 0.35)] if not dx else \
        [(c + 0.25, 193.438), (c + 0.25, y + 0.35 + dx), (c + 0.25 + dx, y + 0.35)]
    fn = [(c - 0.25, 193.438), (c - 0.25, y - 0.35)]
    cl = centre(l, top)
    N = M.offset(cl, OFF)            # right of travel: north while heading west, east while heading north
    P = M.offset(cl, -OFF)
    bn = [(c - 0.25, y - 0.35), (c - 0.47, y - 0.13)] + N[1:]
    bp = [(c + 0.25 + dx, y + 0.35), (c - 0.5, y + 0.35), (c - 0.72, y + 0.13)] + P[1:]
    # split to the pads (0.4 mm pitch) and up onto them
    px = PADC[l]
    bn = bn[:-1] + [(px + OFF, 180.35), (px + 0.2, 180.15), (px + 0.2, PAD_Y)]
    bp = bp[:-1] + [(px - OFF, 180.35), (px - 0.2, 180.15), (px - 0.2, PAD_Y)]
    if skew:
        bn = bumps(bn, COL[l] + OFF, ROW[l] - 1.0, skew, BUMP_A[l])
    return (fp, fn), (bp, bn)


SKEW = {}


def skews():
    for l in LANES:
        (fp, fn), (bp, bn) = lane(l, TOP.get(l))
        SKEW[l] = plen(fp) + plen(bp) - plen(fn) - plen(bn)
    return SKEW


def lengths(top):
    out = {}
    for l in LANES:
        (fp, fn), (bp, bn) = lane(l, top.get(l), SKEW.get(l))
        out[l] = (plen(fp) + plen(bp), plen(fn) + plen(bn))
    return out


def tune():
    """Bump tops so each lane's P and N average matches the clock's."""
    top = dict(TOP)
    skews()
    for _ in range(40):
        L = lengths(top)
        ref = sum(L['CK']) / 2
        for l in '0123':
            err = ref - sum(L[l]) / 2
            top[l] -= err / 2
    return top, lengths(top)


def prepare(R):
    """Move what sits in the pairs' way (see the module note)."""
    # V3V3 from U201 pin 31: the old top-layer run across the CSI pins goes; routed again at the end
    delete(R, exact(R, 'V3V3', 'F.Cu', (179.4, 193.4, 189.3, 198.4), vias=False))
    # C110 (turned, now at 182.8/196.0, V1V2 pad north on U201 pin 20's run): old copper of its old pads
    delete(R, exact(R, 'V1V2', 'F.Cu', (182.75, 194.3, 182.85, 197.3), vias=False))
    delete(R, exact(R, 'V1V2', 'F.Cu', (181.2, 197.2, 182.85, 197.3), vias=False))
    delete(R, exact(R, 'V1V2', 'In1.Cu', (179.9, 197.2, 181.3, 197.3), vias=False))
    delete(R, exact(R, 'V1V2', None, (181.2, 197.2, 181.3, 197.3), tracks=False))
    delete(R, exact(R, 'GND', 'F.Cu', (183.7, 196.4, 185.6, 197.7), vias=False))
    delete(R, exact(R, 'GND', None, (183.7, 196.4, 185.6, 197.7), tracks=False))
    R.add_track('V1V2', 'F.Cu', 0.4, [(182.8, 194.187), (182.8, 195.05)])
    # C109 (turned, now at 189.8/197.5, V1V2 pad north on the run to C209): old copper of its old pads
    delete(R, exact(R, 'V1V2', 'F.Cu', (187.2, 196.1, 191.3, 197.3), vias=False))
    R.add_track('V1V2', 'F.Cu', 0.4, [(189.8, 196.202), (191.222, 196.202)])
    delete(R, exact(R, 'GND', 'F.Cu', (188.2, 197.2, 190.2, 197.4), vias=False))
    delete(R, exact(R, 'GND', None, (188.2, 196.9, 190.5, 197.4), tracks=False))
    # SD_SDA and VID_LOCK: their inner runs under the via field and the rows go (routed again in 'nets')
    delete(R, exact(R, 'SD_SDA', 'In1.Cu', (187.3, 185.7, 191.3, 203.2), vias=False))
    delete(R, exact(R, 'VID_LOCK', None, (171.4, 191.1, 174.5, 195.3)))
    delete(R, exact(R, 'VID_LOCK', 'In2.Cu', (166.2, 195.2, 171.5, 200.5), vias=False))
    # V5: the J1 feed via moves east of the lane-3 column; its In1 run to the south goes (V5 reaches it on F/In3)
    delete(R, exact(R, 'V5', None, (173.8, 183.6, 173.9, 183.7), tracks=False))
    delete(R, exact(R, 'V5', 'B.Cu', (173.8, 181.7, 175.9, 183.7), vias=False))
    delete(R, exact(R, 'V5', 'In1.Cu', (168.8, 183.6, 173.9, 196.2), vias=False))
    R.add_via('V5', 174.95, 183.657, d=0.6, drill=0.3)
    R.add_track('V5', 'F.Cu', 0.4, [(173.887, 183.657), (174.95, 183.657)])
    R.add_track('V5', 'B.Cu', 0.4, [(175.802, 181.742), (174.95, 182.594), (174.95, 183.657)])
    delete(R, exact(R, 'V5', 'In3.Cu', (173.8, 183.6, 183.9, 183.7), vias=False))
    R.add_track('V5', 'In3.Cu', 0.4, [(174.95, 183.657), (183.862, 183.657)])
    # DIP2: via out of the clock row
    delete(R, exact(R, 'DIP2', None, (172.0, 196.6, 172.3, 197.5)))
    R.add_via('DIP2', 173.0, 197.85)
    R.add_track('DIP2', 'F.Cu', 0.12, [(172.24, 196.5), (172.4, 196.66), (172.4, 197.25), (173.0, 197.85)])
    delete(R, exact(R, 'DIP2', 'In1.Cu', (172.2, 197.4, 172.3, 200.1), vias=False))
    R.add_track('DIP2', 'In1.Cu', 0.12, [(173.0, 197.85), (173.0, 199.3), (172.261, 200.04)])
    # TAP_B_L: via out of the lane-3 column
    delete(R, exact(R, 'TAP_B_L', None, (173.9, 192.9, 175.0, 193.6)))
    R.add_via('TAP_B_L', 174.65, 193.0)
    R.add_track('TAP_B_L', 'F.Cu', 0.12, [(174.9375, 193.0), (174.65, 193.0)])
    R.add_track('TAP_B_L', 'In4.Cu', 0.12, [(174.65, 193.0), (174.002, 193.477)])


def clear_gnd(R, geo):
    """Ground vias (and the short ground tracks that end on them) closer than the clearance to the pairs."""
    shapes = []
    for (fp, fn), (bp, bn) in geo:
        for pts, L in ((fp, 'F.Cu'), (fn, 'F.Cu'), (bp, 'B.Cu'), (bn, 'B.Cu')):
            shapes += [(L, ('seg', (a[0], a[1], b[0], b[1], W))) for a, b in zip(pts, pts[1:])]
        for pts in (fp, fn):
            shapes += [(L, ('circ', (pts[-1][0], pts[-1][1], 0.225))) for L in M.CU]
    dead = set()
    for p in R.prims:
        if p.net != 'GND' or p.kind != 'circ' or not p.key or p.key[0] != 'via':
            continue
        for L, sh in shapes:
            if L in p.layers and _near(sh, p.geom, 0.1):
                dead.add(p.key[1:3])
                break
    vias = [p for p in R.prims if p.net == 'GND' and p.key and p.key[0] == 'via' and p.key[1:3] in dead]
    tracks = [p for p in R.prims if p.net == 'GND' and p.key and p.key[0] == 'track'
              and ((p.key[2], p.key[3]) in dead or (p.key[4], p.key[5]) in dead)]
    print(f'  {len(vias)} ground vias and {len(tracks)} of their tracks out of the way:', sorted(dead))
    delete(R, vias + tracks)


def _near(sh, circ, clear):
    x, y, r = circ
    kind, g = sh
    if kind == 'seg':
        d = M.seg_dist(x, y, g[0], g[1], g[2], g[3]) - g[4] / 2
    else:
        d = math.hypot(x - g[0], y - g[1]) - g[2]
    return d - r < clear + 0.02


def csi(R, again=False):
    n0 = len(R.prims)
    if again:            # 'csi2': the pairs only, on the board as 'csi' left it (lanes 1 and 3 had a loop at J1)
        R.rip([net(l, s) for l in LANES for s in 'PN'])
    else:
        prepare(R)
    top, L = tune()
    print('bump tops', {k: round(v, 3) for k, v in top.items()})
    clear_gnd(R, [lane(l, top.get(l), SKEW.get(l)) for l in LANES])
    for l in LANES:
        (fp, fn), (bp, bn) = lane(l, top.get(l), SKEW.get(l))
        for s, f, b in (('P', fp, bp), ('N', fn, bn)):
            R.add_track(net(l, s), 'F.Cu', W, f)
            R.add_via(net(l, s), *f[-1])
            R.add_track(net(l, s), 'B.Cu', W, b)
    for l in LANES:
        p, n = L[l]
        print(f'  CSI {l:>2}: P {p:.2f} mm, N {n:.2f} mm, P-N {p - n:+.3f}, to clock {(p + n) / 2 - sum(L["CK"]) / 2:+.3f}')
    fixed(R, n0)


def nets(R):
    """What 'csi' moved out of the way, joined again: V3V3 (U201 pin 31), V1V2 (C110's old feed), SD_SDA,
    VID_LOCK; ground for the two turned bulk caps."""
    import expansion_route as E
    n0 = len(R.prims)
    E.gnd(R, ['C110.2', 'C109.2'])
    for net_, w, layers in (('V3V3', 0.3, ['F.Cu', 'In2.Cu', 'In3.Cu']), ('V1V2', 0.4, ['F.Cu', 'In1.Cu', 'In2.Cu', 'In3.Cu']),
                            ('SD_SDA', 0.12, ['In1.Cu', 'In2.Cu', 'In3.Cu', 'F.Cu']),
                            ('VID_LOCK', 0.12, ['In1.Cu', 'In2.Cu', 'In3.Cu', 'F.Cu'])):
        print(net_, R.connect(net_, layers, w=w, margin=6.0))
    fixed(R, n0)


def fix(R):
    """Leftovers of 'csi': C110's old copper (two copies on the board), V5 joined again, ground vias for the J1
    ground pins between the CSI pairs."""
    n0 = len(R.prims)
    delete(R, exact(R, 'GND', 'F.Cu', (184.6, 196.4, 185.6, 197.3), vias=False))
    delete(R, [p for p in exact(R, 'V1V2', 'F.Cu', (182.75, 194.1, 182.85, 197.3), vias=False) if p.key[5] > 197.0])
    for x, y in ((170.6, 178.0), (173.1, 178.45)):     # between J1's rows (inner layers are taken south of it)
        R.add_via('GND', x, y)
        R.add_track('GND', 'B.Cu', 0.1, [(round(x, 1) if x != 173.1 else 173.0, PAD_Y), (x, y)])
    print('V5', R.connect('V5', ['F.Cu', 'In1.Cu', 'In2.Cu', 'In3.Cu', 'In4.Cu'], w=0.4, margin=6.0))
    fixed(R, n0)


def fix2(R):
    """The two J1 ground vias of 'fix' touched inner tracks: out again; the router finds the ground."""
    import expansion_route as E
    n0 = len(R.prims)
    delete(R, exact(R, 'GND', None, (170.5, 177.9, 170.7, 179.5)))
    delete(R, exact(R, 'GND', None, (172.9, 178.4, 173.2, 179.5)))
    E.gnd(R, ['J1.14', 'J1.26'])
    fixed(R, n0)


def fix3(R):
    """J1 ground pins 14 and 26 between the CSI pairs: 'fix2' put useless top-layer tracks at them (the pads are
    on the bottom side). Pin 14 gets a via between J1's rows, pin 26 one just south of its pad."""
    n0 = len(R.prims)
    delete(R, exact(R, 'GND', 'F.Cu', (167.7, 179.4, 170.7, 179.5), vias=False))
    delete(R, exact(R, 'GND', 'F.Cu', (172.9, 177.6, 174.3, 179.5), vias=False))
    R.add_via('GND', 170.45, 178.05)
    R.add_track('GND', 'B.Cu', 0.1, [(170.6, PAD_Y), (170.6, 178.9), (170.45, 178.05)])
    R.add_via('GND', 173.0, 180.55)
    R.add_track('GND', 'B.Cu', 0.15, [(173.0, PAD_Y), (173.0, 180.55)])
    fixed(R, n0)


FPD = [f'{a}{l}{s}' for a in ('ICC_L', 'BYP_L', 'DES_L', 'DSP_L', 'SER_L') for l in '01' for s in 'PN'] + \
      [f'{a}{l}{s}' for a in ('DES_RIN', 'SER_DOUT') for l in '01' for s in 'PN']


def rip(R):
    """All FPD-Link pairs off the board (round 1 ran them as single tracks; J2/J3 pin map changed)."""
    R.rip(FPD)


PRECSI = os.environ.get('PRECSI', '')        # the board as round 1 left it (before 'csi'), for 'old'
CHIP_SIDE = [f'{a}{l}{s}' for a in ('DES_RIN', 'SER_DOUT') for l in '01' for s in 'PN']


def old(R):
    """Chip side of the FPD-Link lanes (U201 RIN / U202 DOUT pins to the AC caps) back as round 1 had it: these
    short runs leave the chips between the core-supply escapes, where there is no room for a coupled pair."""
    import pcbnew
    n0 = len(R.prims)
    b = pcbnew.LoadBoard(PRECSI)
    for t in b.GetTracks():
        n = t.GetNetname()
        if n not in CHIP_SIDE:
            continue
        if t.GetClass() == 'PCB_VIA':
            p = t.GetPosition()
            R.add_via(n, p.x / 1e6, p.y / 1e6, d=t.GetWidth(pcbnew.F_Cu) / 1e6, drill=t.GetDrillValue() / 1e6)
        else:
            s, e = t.GetStart(), t.GetEnd()
            R.add_track(n, t.GetLayerName(), t.GetWidth() / 1e6, [(s.x / 1e6, s.y / 1e6), (e.x / 1e6, e.y / 1e6)])
    fixed(R, n0)



def dout1(R):
    """C245 (lane 1 serializer AC cap, P) moved beside C246: SER_DOUT1P from U202 pin 23 routed to it again."""
    n0 = len(R.prims)
    R.rip(['SER_DOUT1P'])
    print(R.connect('SER_DOUT1P', ['In3.Cu', 'In2.Cu', 'F.Cu'], w=0.1, margin=4.0))
    fixed(R, n0)



# ---------------------------------------------------------------------------------------------------------------
# FPD-Link lanes (2026-12-02). Each relay (K301/K303 deserializer side, K302/K304 display side) has the P contacts
# in its west pad column (x 198.5) and the N contacts in its east column (x 205.5), 7 mm apart, rows NC (bypass),
# COM (HSD jack side) and NO (chip side). Every pad pair is reached so that P and N cross the relay the same
# number of times: on the COM rows P crosses under the relay body on the top layer between the NC and COM rows
# while N makes a fold of the same length west along its own row and back; on the NO rows N crosses between the
# COM and NO rows and P folds. The fold length is the per-segment skew trim. Between relays, caps and jacks the
# lanes run as coupled pairs, 0.10 mm tracks with 0.16 mm gap (LVDS_100R; ~100 ohm differential as microstrip
# on the top or bottom layer over the In1/In4 ground planes). The bypass pairs get a trombone on the short
# side. The chip side (U201 RIN, U202 DOUT to the AC caps) is the round-1 routing; its P/N difference is taken
# out in the NO-row folds, so each lane is matched from chip pin to relay pad.
PXC, NXC = 198.5, 205.5                 # relay pad columns (P, N)
VWX, VEX = 196.9, 206.9                 # via columns west and east of the relays
ROWS = {'K301': (175.23, 177.77, 180.31), 'K303': (185.73, 188.27, 190.81),
        'K302': (204.23, 206.77, 209.31), 'K304': (214.73, 217.27, 219.81)}


def com_relay(k, xt, to_via):
    """COM row: P crosses east between the NC and COM rows, N folds west to xt and back 0.68 mm lower.
    Returns P and N top-layer paths from the pads to their east ends (vias at VEX if to_via)."""
    nc, rc, _ = ROWS[k]
    ym = (nc + rc) / 2
    p = [(PXC, rc), (199.6, rc), (199.6 + rc - ym, ym), (VEX if to_via else 206.8, ym)]
    n = [(NXC, rc), (xt + 0.2, rc), (xt, rc + 0.2), (xt, rc + 0.48), (xt + 0.2, rc + 0.68), (VEX if to_via else 206.6, rc + 0.68)]
    return p, n


def no_relay(k, xt):
    """NO row: N crosses west between the COM and NO rows, P folds east to xt and back 0.68 mm lower.
    P and N top-layer paths from the pads to the vias at VWX."""
    _, rc, rn = ROWS[k]
    ym = (rc + rn) / 2
    n = [(NXC, rn), (NXC - (rn - ym), ym), (VWX, ym)]
    p = [(PXC, rn), (xt - 0.2, rn), (xt, rn + 0.2), (xt, rn + 0.48), (xt - 0.2, rn + 0.68), (VWX, rn + 0.68)]
    return p, n


def coupled(cl, p_right):
    """P and N lines of a coupled section on centre line cl."""
    a, b = M.offset(cl, OFF), M.offset(cl, -OFF)
    return (a, b) if p_right else (b, a)


def trombone(pts, x0, y0, extra, side, amax=1.2, pitch=0.4, gap=0.45):
    """U-turns (amplitude up to amax, to side -1 west / +1 east) into the southbound run of pts at x0 from y0 on,
    adding 'extra' mm of length."""
    k = next(i for i in range(len(pts) - 1) if abs(pts[i][0] - x0) < 1e-6 and abs(pts[i + 1][0] - x0) < 1e-6
             and pts[i][1] < y0 < pts[i + 1][1])
    n = max(1, math.ceil(extra / (2 * amax) - 1e-9))
    a = extra / (2 * n)
    new, y = [], y0
    for _ in range(n):
        new += [(x0, y), (x0 + side * a, y), (x0 + side * a, y + pitch), (x0, y + pitch)]
        y += pitch + gap
    assert y < pts[k + 1][1] - 0.3
    return pts[:k + 1] + new + pts[k + 1:]


def trombone2(pts, s, d, nrm, extra, amax=0.9, pitch=0.4, gap=0.45):
    """U-turns into the straight run of pts that holds point s, starting there and going along d (unit, the
    direction of the run), bulging to nrm; adds 'extra' mm."""
    def on(a, b):
        cr = (b[0] - a[0]) * (s[1] - a[1]) - (b[1] - a[1]) * (s[0] - a[0])
        dot = (s[0] - a[0]) * (b[0] - a[0]) + (s[1] - a[1]) * (b[1] - a[1])
        return abs(cr) < 1e-6 and 0 < dot < (b[0] - a[0]) ** 2 + (b[1] - a[1]) ** 2
    k = next(i for i in range(len(pts) - 1) if on(pts[i], pts[i + 1]))
    n = max(1, math.ceil(extra / (2 * amax) - 1e-9))
    a = extra / (2 * n)
    new, (x, y) = [], s
    for _ in range(n):
        new += [(x, y), (x + nrm[0] * a, y + nrm[1] * a), (x + nrm[0] * a + d[0] * pitch, y + nrm[1] * a + d[1] * pitch),
                (x + d[0] * pitch, y + d[1] * pitch)]
        x, y = x + d[0] * (pitch + gap), y + d[1] * (pitch + gap)
    e = pts[k + 1]
    assert (e[0] - x) * d[0] + (e[1] - y) * d[1] > 0.2, ('trombone longer than the run', extra, s, e)
    return pts[:k + 1] + new + pts[k + 1:]


def chip_len(R, net_):
    return sum(M.seg_len(p) if hasattr(M, 'seg_len') else math.hypot(p.geom[2] - p.geom[0], p.geom[3] - p.geom[1])
               for p in R.prims if p.net == net_ and p.kind == 'seg' and p.key and p.key[0] == 'track')


def fpd_geometry(R, tune=None):
    """All FPD-Link copper: {net: [(layer, pts)]}, [(net, x, y)] vias, and the trims used."""
    T = dict(tune or {})
    tr, vias = {}, []

    def put(net_, layer, pts):
        tr.setdefault(net_, []).append((layer, pts))

    # ---- COM rows to the HSD jacks --------------------------------------------------------------------------
    # ICC_L0 (K301 -> J2 pins 3/1) and DSP_L0 (K302 -> J3 pins 3/1): top layer all the way
    for name, k, yc, jy in (('ICC_L0', 'K301', 178.0, 179.0), ('DSP_L0', 'K302', 206.6, 211.0)):
        p, n = com_relay(k, T.get(name, 202.5), False)
        ym = p[-1][1]
        if name == 'ICC_L0':
            cl = [(208.3, yc), (210.0, yc)]
            P, N = coupled(cl, False)                               # east: P north (left)
            p += [(206.8 + (yc - OFF - ym), yc - OFF)] + P + [(213.05, yc - OFF), (213.45, yc - OFF + 0.4), (213.45, jy)]
            n += [(206.6 + 0.32, yc + OFF)] + N + [(210.3, yc + OFF + 0.3), (210.3, 180.4), (210.9, 181.0), (211.45, 181.0)]
        else:
            cl = [(207.9, yc), (212.15, yc), (212.45, yc + 0.3), (212.45, 210.3)]
            P, N = coupled(cl, False)                               # east: P north; south: P east
            p += [(206.8 + (yc - OFF - ym), yc - OFF)] + P + [(212.58, 210.4), (213.18, 211.0), (213.45, 211.0)]
            n += [(206.6 + 0.72, yc + OFF)] + N + [(212.32, 212.4), (211.72, 213.0), (211.45, 213.0)]
        put(name + 'P', 'F.Cu', p)
        put(name + 'N', 'F.Cu', n)
    # ICC_L1 (K303 -> J2 pins 4/2) and DSP_L1 (K304 -> J3 pins 4/2): vias east of the relay, bottom layer
    for name, k, yc, jy in (('ICC_L1', 'K303', 188.0, 179.0), ('DSP_L1', 'K304', 217.45, 211.0)):
        p, n = com_relay(k, T.get(name, 202.5), True)
        put(name + 'P', 'F.Cu', p)
        put(name + 'N', 'F.Cu', n)
        vias += [(name + 'P', *p[-1]), (name + 'N', *n[-1])]
        x0 = 207.9 if name == 'ICC_L1' else 208.3
        cl = [(x0, yc), (212.15, yc), (212.45, yc - 0.3), (212.45, jy + 2.9)]
        P, N = coupled(cl, False)                                   # east: P north; north: P west
        (px, py), (nx, ny) = p[-1], n[-1]
        bp = [(px, py), (px + (yc - OFF - py), yc - OFF)] + P + [(212.32, jy + 1.0), (211.45, jy + 0.13), (211.45, jy)]
        bn = [(nx, ny), (nx + (ny - yc - OFF), yc + OFF)] + N + [(212.58, jy + 2.4), (212.98, jy + 2.0), (213.45, jy + 2.0)]
        put(name + 'P', 'B.Cu', bp)
        put(name + 'N', 'B.Cu', bn)

    # ---- NO rows to the AC caps (bottom layer) --------------------------------------------------------------
    # DES_L0: K301 -> C239.2 (P) / C240.2 (N)
    p, n = no_relay('K301', T.get('DES_L0', 201.5))
    put('DES_L0P', 'F.Cu', p); put('DES_L0N', 'F.Cu', n)
    vias += [('DES_L0P', *p[-1]), ('DES_L0N', *n[-1])]
    cl = [(196.0, 180.0), (193.8, 180.0), (190.55, 176.75), (189.4, 176.75)]
    P, N = coupled(cl, False)                                       # west: P south (left)
    bp = [p[-1], (196.04, 180.13)] + P + [(186.02, 176.88), (185.9, 177.0)]
    bn = [n[-1], (196.07, 179.87)] + N + [(188.78, 176.0)]
    if T.get('DES_L0_x', 0) > 0.01:                                 # N short: U-turns north of the pair
        bn = trombone2(bn, (195.9, 179.87), (-1, 0), (0, -1), T['DES_L0_x'])
    if T.get('DES_L0_xp', 0) > 0.01:
        bp = trombone2(bp, (195.9, 180.13), (-1, 0), (0, 1), T['DES_L0_xp'])
    put('DES_L0P', 'B.Cu', bp)
    put('DES_L0N', 'B.Cu', bn)
    vias += [('DES_L0P', 185.9, 177.0), ('DES_L0N', 188.78, 176.0)]
    put('DES_L0P', 'F.Cu', [(185.9, 177.0), (185.23, 177.0)])
    put('DES_L0N', 'F.Cu', [(188.78, 176.0), (187.98, 176.0)])
    # DES_L1: K303 -> C243.2 (P) / C244.2 (N), between J1's pad rows
    p, n = no_relay('K303', T.get('DES_L1', 201.5))
    put('DES_L1P', 'F.Cu', p); put('DES_L1N', 'F.Cu', n)
    vias += [('DES_L1P', *p[-1]), ('DES_L1N', *n[-1])]
    cl = [(183.3, 178.0), (184.5, 178.0), (188.3, 181.8), (194.5, 181.8), (195.8, 183.1), (195.8, 188.5)]
    P, N = coupled(cl, True)                                        # east: P south (right)
    put('DES_L1P', 'B.Cu', [(180.9, 178.75), (181.52, 178.13)] + P + [(195.67, 190.26), p[-1]])
    put('DES_L1N', 'B.Cu', [(182.6, 177.27), (183.2, 177.87)] + N + [(195.93, 188.57), n[-1]])
    vias += [('DES_L1P', 180.9, 178.75), ('DES_L1N', 182.6, 177.27)]       # either side of the V1V2 run at y 178
    put('DES_L1P', 'F.Cu', [(180.23, 178.75), (180.9, 178.75)])
    put('DES_L1N', 'F.Cu', [(181.98, 176.75), (182.6, 177.27)])
    # SER_L0: K302 -> C241.2 (P) / C242.2 (N)
    p, n = no_relay('K302', T.get('SER_L0', 201.5))
    put('SER_L0P', 'F.Cu', p); put('SER_L0N', 'F.Cu', n)
    vias += [('SER_L0P', *p[-1]), ('SER_L0N', *n[-1])]
    cl = [(196.0, 209.0), (190.25, 209.0), (189.65, 209.6), (189.65, 217.9)]
    P, N = coupled(cl, False)                                       # west: P south (left); south: P east
    bp = [p[-1], (196.04, 209.13)] + P + [(189.78, 218.08), (190.45, 218.75)]
    bn = [n[-1], (196.07, 208.87)] + N + [(189.52, 220.0), (188.77, 220.75)]
    if T.get('SER_L0_xp', 0) > 0.01:                                # P short: U-turns south of the pair
        bp = trombone2(bp, (194.6, 209.13), (-1, 0), (0, 1), T['SER_L0_xp'])
    if T.get('SER_L0_x', 0) > 0.01:
        bn = trombone2(bn, (194.6, 208.87), (-1, 0), (0, -1), T['SER_L0_x'])
    put('SER_L0P', 'B.Cu', bp)
    put('SER_L0N', 'B.Cu', bn)
    vias += [('SER_L0P', 190.45, 218.75), ('SER_L0N', 188.77, 220.75)]
    put('SER_L0P', 'F.Cu', [(190.45, 218.75), (189.73, 218.75)])
    put('SER_L0N', 'F.Cu', [(188.77, 220.75), (187.98, 220.75)])
    # SER_L1: K304 -> C245.2 (P) / C246.2 (N), along the bottom edge
    p, n = no_relay('K304', T.get('SER_L1', 201.5))
    put('SER_L1P', 'F.Cu', p); put('SER_L1N', 'F.Cu', n)
    vias += [('SER_L1P', *p[-1]), ('SER_L1N', *n[-1])]
    cl = [(184.6, 224.13), (195.9, 224.13), (196.3, 223.73), (196.3, 221.2)]
    P, N = coupled(cl, True)                                        # east: P south (right); north: P east
    put('SER_L1P', 'B.Cu', [(182.44, 224.26)] + P + [(196.43, 220.96), p[-1]])
    put('SER_L1N', 'B.Cu', [(184.2, 222.25), (184.2, 223.6)] + N + [(196.17, 219.27), n[-1]])
    vias += [('SER_L1P', 182.44, 224.26), ('SER_L1N', 184.2, 222.25)]
    put('SER_L1P', 'F.Cu', [(181.78, 223.6), (182.44, 224.26)])
    put('SER_L1N', 'F.Cu', [(183.48, 222.25), (184.2, 222.25)])

    # ---- NC rows: bypass K301 -> K302 and K303 -> K304 (bottom layer) ---------------------------------------
    cl = [(200.5, 175.9), (200.5, 202.9)]
    P, N = coupled(cl, True)                                        # south: P west (right)
    bp = [(199.75, 175.23), (200.37, 175.85)] + P + [(200.37, 203.61), (199.75, 204.23)]
    bn = [(204.25, 175.23), (200.93, 175.23), (200.63, 175.53)] + N + [(200.63, 203.08), (200.85, 203.3)]
    put('BYP_L0P', 'F.Cu', [(PXC, 175.23), (199.75, 175.23)])
    put('BYP_L0P', 'F.Cu', [(PXC, 204.23), (199.75, 204.23)])
    put('BYP_L0N', 'F.Cu', [(NXC, 175.23), (204.25, 175.23)])
    put('BYP_L0N', 'F.Cu', [(200.85, 203.3), (204.4, 203.3), (205.33, 204.23), (NXC, 204.23)])
    vias += [('BYP_L0P', 199.75, 175.23), ('BYP_L0P', 199.75, 204.23), ('BYP_L0N', 204.25, 175.23), ('BYP_L0N', 200.85, 203.3)]
    cl = [(203.75, 186.4), (203.75, 214.1)]
    P1, N1 = coupled(cl, True)
    bp1 = [(203.3, 185.73), (203.62, 186.05)] + P1 + [(203.0, 214.73), (199.75, 214.73)]
    bn1 = [(204.25, 185.73), (203.88, 186.1)] + N1 + [(203.88, 214.36), (204.25, 214.73)]
    put('BYP_L1P', 'F.Cu', [(PXC, 185.73), (203.3, 185.73)])
    put('BYP_L1P', 'F.Cu', [(PXC, 214.73), (199.75, 214.73)])
    put('BYP_L1N', 'F.Cu', [(NXC, 185.73), (204.25, 185.73)])
    put('BYP_L1N', 'F.Cu', [(NXC, 214.73), (204.25, 214.73)])
    vias += [('BYP_L1P', 203.3, 185.73), ('BYP_L1P', 199.75, 214.73), ('BYP_L1N', 204.25, 185.73), ('BYP_L1N', 204.25, 214.73)]
    # trombones on the short side (amount from the lengths without them)
    def tl(net_):
        return sum(plen(q) for _, q in tr.get(net_, []))
    base = {k: tl(k) for k in ('BYP_L0P', 'BYP_L0N', 'BYP_L1P', 'BYP_L1N')}
    d0 = base['BYP_L0N'] + plen(bn) - base['BYP_L0P'] - plen(bp)
    d1 = base['BYP_L1P'] + plen(bp1) - base['BYP_L1N'] - plen(bn1)
    if d0 > 0.01:
        bp = trombone(bp, 200.37, 194.0, d0, -1)
    if d1 > 0.01:
        bn1 = trombone(bn1, 203.88, 194.0, d1, +1)
    put('BYP_L0P', 'B.Cu', bp); put('BYP_L0N', 'B.Cu', bn)
    put('BYP_L1P', 'B.Cu', bp1); put('BYP_L1N', 'B.Cu', bn1)
    return tr, vias, T


def fpd_lengths(R, tr):
    L = {k: sum(plen(q) for _, q in v) for k, v in tr.items()}
    seg = {}
    for name in ('ICC_L0', 'ICC_L1', 'DSP_L0', 'DSP_L1', 'BYP_L0', 'BYP_L1'):
        seg[name] = (L[name + 'P'], L[name + 'N'])
    for name, chip in (('DES_L0', 'DES_RIN0'), ('DES_L1', 'DES_RIN1'), ('SER_L0', 'SER_DOUT0'), ('SER_L1', 'SER_DOUT1')):
        cp, cn = chip_len(R, chip + 'P'), chip_len(R, chip + 'N')
        seg[name] = (L[name + 'P'] + cp, L[name + 'N'] + cn, cp, cn)
    return seg


def fpd_tune(R):
    """Fold positions so each segment (each lane from the chip pin) has P = N."""
    T = {}
    for name in ('ICC_L0', 'ICC_L1', 'DSP_L0', 'DSP_L1', 'DES_L0', 'DES_L1', 'SER_L0', 'SER_L1'):
        T[name] = 202.5
    for _ in range(30):
        tr, _, _ = fpd_geometry(R, T)
        seg = fpd_lengths(R, tr)
        for name in [k for k in T if not k.endswith(('_x', '_xp'))]:
            p, n = seg[name][:2]
            if name[:3] in ('ICC', 'DSP'):      # N fold: further west = longer N
                T[name] -= (p - n) / 2
                T[name] = min(max(T[name], 201.0), 204.3)
            else:                               # P fold: further east = longer P
                want = T[name] + (n - p) / 2
                T[name] = min(max(want, 199.7), 203.7)
                if abs(want - T[name]) > 1e-9:       # fold at its limit: the rest in a trombone on the B run
                    key = name + ('_x' if p > n else '_xp')
                    T[key] = max(0.0, T.get(key, 0.0) + 2 * abs(want - T[name]))
    return T


GND_MOVE = [((195.46, 183.25), 'C211.2'), ((195.73, 185.25), 'R203.2'), ((195.71, 189.5), 'C204.2'),
            ((189.846, 181.836), 'R205.2'), ((194.46, 209.5), 'C225.2'), ((189.46, 216.75), 'C226.2')]


def fpd_prep(R):
    """Out of the lanes' way: the relay coil feeds (V5, RLY_COIL_N) that crossed the relays on the top layer,
    and the ground vias of six decoupling parts (they get new ones after the lanes are in)."""
    for net_, box in (('V5', (192.9, 177.2, 198.6, 183.3)), ('V5', (198.4, 183.1, 208.9, 188.8)),
                      ('V5', (197.2, 201.6, 198.6, 212.3)),
                      ('RLY_COIL_N', (204.3, 201.6, 205.6, 212.3)), ('RLY_COIL_N', (195.6, 175.9, 205.6, 183.3))):
        delete(R, exact(R, net_, 'F.Cu', box, vias=False))
    for (x, y), _ in GND_MOVE:
        delete(R, exact(R, 'GND', None, (x - 0.01, y - 0.01, x + 0.01, y + 0.01), tracks=False))
        delete(R, [p for p in R.prims if p.net == 'GND' and p.key and p.key[0] == 'track' and p.key[1] == 'F.Cu'
                   and any(abs(a - x) < 0.01 and abs(b - y) < 0.01 for a, b in ((p.key[2], p.key[3]), (p.key[4], p.key[5])))])
    # C210's second ground via (it has one more at 186.71/179.0)
    delete(R, exact(R, 'GND', None, (186.8, 179.8, 187.1, 179.9)))
    delete(R, exact(R, 'GND', 'F.Cu', (185.9, 178.9, 186.9, 179.9), vias=False))
    # R209's second ground via (it keeps the one at 190.76/212.27)
    delete(R, exact(R, 'GND', None, (190.1, 212.2, 190.2, 212.3)))
    delete(R, exact(R, 'GND', 'F.Cu', (190.1, 211.55, 190.8, 212.25), vias=False))
    delete(R, exact(R, 'GND', 'F.Cu', (190.7, 211.45, 190.8, 211.6), vias=False))


def fpd_after(R):
    import expansion_route as E
    E.gnd(R, [ref for _, ref in GND_MOVE])
    print('V5', R.connect('V5', ['In2.Cu', 'In3.Cu', 'F.Cu'], w=0.3, margin=6.0))
    print('RLY_COIL_N', R.connect('RLY_COIL_N', ['In2.Cu', 'In3.Cu', 'F.Cu'], w=0.2, margin=6.0))


def fpd(R):
    n0 = len(R.prims)
    fpd_prep(R)
    T = fpd_tune(R)
    tr, vias, T = fpd_geometry(R, T)
    print('folds', {k: round(v, 3) for k, v in T.items()})
    for net_, x, y in vias:
        R.add_via(net_, x, y)
    for net_, runs in tr.items():
        for layer, pts in runs:
            R.add_track(net_, layer, W, pts)
    for name, v in fpd_lengths(R, tr).items():
        extra = f'  (chip side P {v[2]:.2f} N {v[3]:.2f})' if len(v) > 2 else ''
        print(f'  {name}: P {v[0]:.2f} mm  N {v[1]:.2f} mm  P-N {v[0] - v[1]:+.3f}{extra}')
    fpd_after(R)
    fixed(R, n0)



def tidy2(R):
    """Leftovers of 'nets' that DRC flags: a second SD_SDA via, a V3V3 stub, C110's old In1 V1V2 feed."""
    n0 = len(R.prims)
    delete(R, exact(R, 'SD_SDA', None, (191.2, 185.78, 191.22, 185.8), tracks=False))
    delete(R, exact(R, 'V3V3', 'F.Cu', (177.6, 196.89, 179.43, 196.91), vias=False))
    delete(R, [p for p in exact(R, 'V1V2', 'In1.Cu', (171.1, 197.2, 179.96, 207.44), vias=False)
               if abs(p.key[2] - 172.85) > 0.01 and abs(p.key[4] - 172.85) > 0.01])
    delete(R, exact(R, 'V1V2', None, (171.1, 207.43, 171.11, 207.44), tracks=False))
    delete(R, exact(R, 'V1V2', 'F.Cu', (171.1, 207.43, 172.745, 207.51), vias=False))
    fixed(R, n0)



NEW = ['RN201', 'RN202'] + [f'C{i}' for i in range(247, 259)]
GPIO = ['DES_GPIO1', 'DES_GPIO3', 'DES_GPIO2', 'DES_GPIO5', 'DES_GPIO6', 'DES_GPIO8', 'DES_GPIO7', 'DES_GPIO9']


def parts(R):
    """The 2026-12-02 review parts: 10k pull-down arrays on U201's unused GPIOs (RN201-203) and the extra
    VDD12 decoupling (C247-C258), placed by addparts.py where the routed board had room."""
    import expansion_route as E
    n0 = len(R.prims)
    # the V1V2 run from C205/C207 to U201 pin 20 crossed RN202's place (pin 20 has C110 and C248 beside it)
    delete(R, exact(R, 'V1V2', 'F.Cu', (177.8, 192.8, 182.1, 194.2), vias=False))
    # and the run from C206 to pin 6 that crossed RN201's ground pads (pin 6 now has C247 beside it)
    delete(R, exact(R, 'V1V2', 'F.Cu', (177.6, 187.6, 181.5, 188.9), vias=False))
    # C205's long ground stub ran under RN202 (C205 keeps its via at 178.96/191.5)
    delete(R, [p for p in exact(R, 'GND', 'F.Cu', (178.2, 191.45, 179.75, 191.55), vias=False) if max(p.key[2], p.key[4]) > 179.7])
    for g in GPIO:
        print(g, R.connect(g, ['F.Cu', 'In2.Cu', 'In3.Cu'], w=0.12, margin=4.0))
    print('V1V2', R.connect('V1V2', ['F.Cu', 'In2.Cu', 'In3.Cu'], w=0.3, margin=4.0, refs=set(NEW)))
    print('V1V2', R.connect('V1V2', ['F.Cu', 'In2.Cu', 'In3.Cu'], w=0.3, margin=4.0))
    for r in NEW[:2]:                       # the four ground pads of each array in one strip
        R.add_track('GND', 'F.Cu', 0.2, [R.pad(r, '5'), R.pad(r, '8')])
    E.gnd(R, [f'{r}.{n}' for r in NEW for n in (('5', '6', '7', '8') if r.startswith('RN') else ('2',))])
    fixed(R, n0)



def tidy3(R):
    """C110's V1V2 stub left pointing at the deleted run to pin 20 (C110 is joined through its pad)."""
    n0 = len(R.prims)
    delete(R, exact(R, 'V1V2', 'F.Cu', (182.79, 194.18, 182.81, 195.06), vias=False))
    fixed(R, n0)



def tidy4(R):
    """'tidy3' took the wrong piece: C110's feed back, the stub west of it (to the deleted run) off."""
    n0 = len(R.prims)
    R.add_track('V1V2', 'F.Cu', 0.4, [(182.8, 194.187), (182.8, 195.05)])
    delete(R, exact(R, 'V1V2', 'F.Cu', (182.0, 194.18, 182.81, 194.19), vias=False))
    fixed(R, n0)


if __name__ == '__main__':
    what = sys.argv[1]
    if what == 'len':
        top, L = tune()
        print(top)
        for l in LANES:
            print(l, [round(v, 3) for v in L[l]])
        sys.exit()
    R = M.Router(PCB)
    if what == 'gnd':
        import expansion_route as E
        E.gnd(R, sys.argv[2:])
    else:
        {'csi': csi, 'csi2': lambda R: csi(R, True), 'nets': nets, 'fix': fix, 'fix2': fix2, 'fix3': fix3, 'rip': rip, 'old': old, 'dout1': dout1, 'fpd': fpd, 'tidy2': tidy2, 'parts': parts, 'tidy3': tidy3, 'tidy4': tidy4}[what](R)
    R.save(OUT, what)
