#!/usr/bin/python3
"""Route the second video card position J13 (sheet 12) on the routed Nova Core (2026-12-02).

Run after reoutline.py (wider board, MH5/MH6, pours) and addparts.py (J13 and the sheet-12 parts at the positions
in layout.ADDED). Each step reads the board as the step before left it; KiCad DRC (--refill-zones) is the judge:
  /usr/bin/python3 video2_route.py dsi    then  addtracks.py nova-core video2_routes.json dsi
  /usr/bin/python3 video2_route.py hub    then  addtracks.py nova-core video2_routes.json hub
  /usr/bin/python3 video2_route.py j13    then  addtracks.py nova-core video2_routes.json j13
  /usr/bin/python3 video2_route.py nets   then  addtracks.py nova-core video2_routes.json nets
  /usr/bin/python3 video2_route.py gnd REF.PAD ...   then  addtracks.py nova-core video2_routes.json gnd
video2_routes.json is the record of what is on the board; this script is how it was made.

dsi: the old LVDS1 routes (SMARC S108-S121 to J11's even row, which the card never used) are taken out. The five
  DSI1 pairs leave the S row northwards on the top layer, under the module and the M.2 card to x = 228 (mazeroute
  pairs, 0.10/0.16 mm, kept 0.2 mm off other copper), then run as drawn here: on the top layer east and north, down
  to the bottom layer, and up under J13's even row to vias between its rows, from where short top stubs reach the
  odd-row pads from the south. The top-layer bundle has the clock first; J13 wants it between lanes 2 and 3, so the
  clock goes to the bottom layer first and crosses under lanes 0-2. The ground pins S110/S119 between the pairs get
  their vias south of the S row; the LCD1 single pins (S107, S116, S122) get a via there too (routed in 'nets').
hub: SMARC USB0 (HUB_USB) is cut out of the old expansion pair on the bottom layer at y = 113: the north part stays
  EXP_USB (hub port 1 to the fingers), the south part becomes HUB_USB (SMARC to the hub). Both run as pairs on the
  inner layers to the hub U1205 beside MH1.
j13: J13's own copper: power and ground pins joined odd-to-even through the gap between the rows, vias for them,
  escape stubs and vias for the signal pins on the north side.
nets: everything else with the maze router (connect): I2C, control lines, USB_VID2, LCD1 lines, V5, V3V3M, V12_SW...
"""
import json
import math
import os
import sys

import mazeroute as M

HERE = os.path.dirname(os.path.abspath(__file__))
PCB = os.path.join(HERE, '..', 'nova-core', 'nova-core.kicad_pcb')
OUT = os.path.join(HERE, 'video2_routes.json')
W, GAP = 0.10, 0.16              # LVDS_100R pair
OFF = (W + GAP) / 2
LANES = ['CK', '0', '1', '2', '3']                      # top-layer bundle, north to south at x = 228
SROW = {'CK': ('S108', 'S109'), '0': ('S111', 'S112'), '1': ('S114', 'S115'), '2': ('S117', 'S118'),
        '3': ('S120', 'S121')}
J13PIN = {'0': ('3', '5'), '1': ('9', '11'), '2': ('15', '17'), 'CK': ('21', '23'), '3': ('27', '29')}
PORT_X = 228.0                    # where the routed part hands over to the drawn part
PORT_Y = {'CK': 124.0, '0': 125.2, '1': 126.4, '2': 127.6, '3': 128.8}
COLX = {'CK': 245.6, '0': 246.8, '1': 248.0, '2': 249.2, '3': 251.6}   # top-layer columns (corner x)
VIA_Y = 117.5                     # lanes 0-3: top -> bottom
CK_VIA_Y = 121.8                  # clock: top -> bottom
CK_CROSS_Y = 119.6                # clock crosses under lanes 0-2 on the bottom layer here
FAN_Y = 111.0                     # bottom-layer lanes spread to the J13 via pattern from here
NEW = {'J13'} | {f'{p}{n}' for p in 'URCYQD' for n in range(1201, 1240)}


def net(l, s):
    return f'LVDS1_{l}_{s}'


def exact(R, net_, layer=None, box=None, vias=True, tracks=True):
    """Prims of a net (tracks on a layer, vias) that lie in a box."""
    out = []
    for p in R.prims:
        if p.net != net_ or not p.key or p.key[0] not in ('track', 'via'):
            continue
        if p.key[0] == 'track':
            if not tracks or layer and p.key[1] != layer:
                continue
            pts = [(p.key[2], p.key[3]), (p.key[4], p.key[5])]
        else:
            if not vias:
                continue
            pts = [(p.key[1], p.key[2])]
        if box and not all(box[0] <= x <= box[2] and box[1] <= y <= box[3] for x, y in pts):
            continue
        out.append(p)
    return out


def delete(R, prims):
    for p in prims:
        if p.key[0] == 'via':
            R.ops['delete'].append({'via': [p.key[1], p.key[2]]})
        else:
            R.ops['delete'].append({'track': list(p.key[2:6]), 'layer': p.key[1]})
    ids = {id(p) for p in prims}
    R.prims = [p for p in R.prims if id(p) not in ids]
    return [(p.key, p.geom) for p in prims]


def fixed(R, n0):
    for p in R.prims[n0:]:
        p.new = False


def plen(pts):
    return sum(math.hypot(a[0] - b[0], a[1] - b[1]) for a, b in zip(pts, pts[1:]))


def chamfer(pts, c):
    """Polyline with every corner cut by a 45-degree segment of reach c."""
    out = [pts[0]]
    for a, b, d in zip(pts, pts[1:], pts[2:]):
        u = ((b[0] - a[0]) / max(abs(b[0] - a[0]) + abs(b[1] - a[1]), 1e-9), (b[1] - a[1]) / max(abs(b[0] - a[0]) + abs(b[1] - a[1]), 1e-9))
        v = ((d[0] - b[0]) / max(abs(d[0] - b[0]) + abs(d[1] - b[1]), 1e-9), (d[1] - b[1]) / max(abs(d[0] - b[0]) + abs(d[1] - b[1]), 1e-9))
        out += [(b[0] - u[0] * c, b[1] - u[1] * c), (b[0] + v[0] * c, b[1] + v[1] * c)]
    out.append(pts[-1])
    return out


def drawn_pair(R, l, layer, centre, p_left, tracks):
    P, N = M.offset(centre, -OFF), M.offset(centre, OFF)
    if not p_left:
        P, N = N, P
    tracks.setdefault(l, {'P': [], 'N': []})
    tracks[l]['P'].append(P); tracks[l]['N'].append(N)
    R.add_track(net(l, 'P'), layer, W, P, check=False)
    R.add_track(net(l, 'N'), layer, W, N, check=False)
    return P, N


def dsi(R):
    R.rip([net(l, s) for l in LANES for s in 'PN'])
    # S110 / S119 ground stubs and vias north of the S row go; new ones south of it
    for x in (163.0, 167.5):
        delete(R, exact(R, 'GND', 'F.Cu', (x - 0.8, 156.0, x + 0.8, 158.5)))
    n0 = len(R.prims)
    for x in (163.0, 167.5):
        R.add_track('GND', 'F.Cu', 0.3, [(x, 158.38), (x, 160.2)])
        R.add_via('GND', x, 160.2)
    # (S107's via goes north: an In2 track (M2_WDIS_N) passes right under the spot south of it)
    for pin, x, vy in (('S107', 161.5, 156.5), ('S116', 166.0, 160.2), ('S122', 169.0, 160.2)):
        n_ = R.board.FindFootprintByReference('J4').FindPadByNumber(pin).GetNetname()
        R.add_track(n_, 'F.Cu', 0.12, [(x, 158.38), (x, vy)])
        R.add_via(n_, x, vy)
    fixed(R, n0)
    tracks = {}
    # the routed part: S row -> x = 228, innermost lane first
    for l in ['3', '2', '1', '0', 'CK']:
        pp, pn = R.pad('J4', SROW[l][0]), R.pad('J4', SROW[l][1])
        px = round((pp[0] + pn[0]) / 2 - 0.05, 1)
        a = (px, 156.6, 6)
        b = (PORT_X, PORT_Y[l], 0)
        sp = [pp, (pp[0], 157.0), (px - OFF, 156.6)]
        sn = [pn, (pn[0], 157.0), (px + OFF, 156.6)]
        R.add_track(net(l, 'P'), 'F.Cu', W, sp, check=False); R.add_track(net(l, 'N'), 'F.Cu', W, sn, check=False)
        r = R.pair(net(l, 'P'), net(l, 'N'), 'F.Cu', a, b, W, GAP, win=(155.0, 112.0, 232.0, 160.0), clear=0.2,
                   ref_layers=['In1.Cu'], p_left=True, soft_cost=2)
        if r is None:
            r = R.pair(net(l, 'P'), net(l, 'N'), 'F.Cu', a, b, W, GAP, win=(155.0, 112.0, 232.0, 160.0), clear=0.2,
                       p_left=True, soft_cost=2)
        if r is None:
            sys.exit(f'lane {l}: no path')
        tracks[l] = {'P': [sp, r[0]], 'N': [sn, r[1]]}
    # the drawn part
    c = 1.0
    for l in ['0', '1', '2', '3']:
        y, x = PORT_Y[l], COLX[l]
        # top layer: east, north to the via pair (P via VIA_Y, N via VIA_Y + 0.5, spread to +-0.35)
        cl = chamfer([(PORT_X, y), (x, y), (x, VIA_Y + 1.0)], c)
        P, N = M.offset(cl, -OFF), M.offset(cl, OFF)
        P = P + [(x - OFF, VIA_Y + 0.22), (x - 0.35, VIA_Y)]
        N = N + [(x + OFF, VIA_Y + 0.72), (x + 0.35, VIA_Y + 0.5)]
        P, N = M.simplify(P), M.simplify(N)
        R.add_track(net(l, 'P'), 'F.Cu', W, P, check=False); R.add_track(net(l, 'N'), 'F.Cu', W, N, check=False)
        R.add_via(net(l, 'P'), x - 0.35, VIA_Y, check=False); R.add_via(net(l, 'N'), x + 0.35, VIA_Y + 0.5, check=False)
        tracks[l]['P'].append(P); tracks[l]['N'].append(N)
        bot(R, l, x, [(x - 0.35, VIA_Y), (x - 0.35, VIA_Y - 0.28), (x - OFF, VIA_Y - 0.5)],
            [(x + 0.35, VIA_Y + 0.5), (x + 0.35, VIA_Y - 0.28), (x + OFF, VIA_Y - 0.5)], tracks)
    # clock: east, north, vias, then on the bottom layer east under lanes 0-2 to its J13 column
    l, y, x = 'CK', PORT_Y['CK'], COLX['CK']
    cl = chamfer([(PORT_X, y), (x, y), (x, CK_VIA_Y + 1.0)], c)
    P, N = M.offset(cl, -OFF), M.offset(cl, OFF)
    P = M.simplify(P + [(x - OFF, CK_VIA_Y + 0.22), (x - 0.35, CK_VIA_Y)])
    N = M.simplify(N + [(x + OFF, CK_VIA_Y + 0.72), (x + 0.35, CK_VIA_Y + 0.5)])
    R.add_track(net(l, 'P'), 'F.Cu', W, P, check=False); R.add_track(net(l, 'N'), 'F.Cu', W, N, check=False)
    R.add_via(net(l, 'P'), x - 0.35, CK_VIA_Y, check=False); R.add_via(net(l, 'N'), x + 0.35, CK_VIA_Y + 0.5, check=False)
    tracks[l]['P'].append(P); tracks[l]['N'].append(N)
    xk = 250.4
    cl = chamfer([(x, CK_VIA_Y - 0.5), (x, CK_CROSS_Y), (xk, CK_CROSS_Y), (xk, CK_CROSS_Y - 1.0)], 0.8)
    Pb, Nb = M.offset(cl, -OFF), M.offset(cl, OFF)
    Pb = M.simplify([(x - 0.35, CK_VIA_Y), (x - 0.35, CK_VIA_Y - 0.28)] + Pb)
    Nb = M.simplify([(x + 0.35, CK_VIA_Y + 0.5), (x + 0.35, CK_VIA_Y - 0.28)] + Nb)
    bot(R, l, xk, Pb, Nb, tracks)
    print('stitching vias put back:', R.restitch())
    # report
    rep = {}
    for l in LANES:
        lp = sum(plen(s) for s in tracks[l]['P']); ln = sum(plen(s) for s in tracks[l]['N'])
        rep[l] = (round(lp, 3), round(ln, 3))
        print(f'  LVDS1_{l}: P {lp:.2f} mm, N {ln:.2f} mm, P-N {lp - ln:+.2f}')
    json.dump(rep, open(os.path.join(HERE, '..', 'nova-core', 'dsi1_lengths.json'), 'w'), indent=1)


def bot(R, l, x, P0, N0, tracks):
    """Bottom layer from the via pair north to J13 (column x), then the via pattern between the rows and the
    top stubs into the odd-row pads from the south."""
    pp, pn = R.pad('J13', J13PIN[l][0]), R.pad('J13', J13PIN[l][1])
    assert abs((pp[0] + pn[0]) / 2 - x) < 1e-6, (l, pp, pn, x)
    vp, vn = (x - 0.3, 107.55), (x + 0.3, 108.3)
    P = M.simplify(P0 + [(x - OFF, FAN_Y), (vp[0], FAN_Y - 0.17), vp])
    N = M.simplify(N0 + [(x + OFF, FAN_Y), (vn[0], FAN_Y - 0.17), vn])
    R.add_track(net(l, 'P'), 'B.Cu', W, P, check=False); R.add_track(net(l, 'N'), 'B.Cu', W, N, check=False)
    R.add_via(net(l, 'P'), *vp, check=False); R.add_via(net(l, 'N'), *vn, check=False)
    sp = [vp, (pp[0], vp[1] - 0.1), pp]
    sn = [vn, (pn[0], vn[1] - 0.1), pn]
    R.add_track(net(l, 'P'), 'F.Cu', W, sp, check=False); R.add_track(net(l, 'N'), 'F.Cu', W, sn, check=False)
    tracks[l]['P'] += [P, sp]; tracks[l]['N'] += [N, sn]


UW, UGAP = 0.11, 0.13            # USB_90R pair
UOFF = (UW + UGAP) / 2


def hub(R):
    """Cut the old SMARC-USB0-to-fingers pair (bottom layer, x 134.88/135.12) at y 113 and take both halves to
    the hub: the north half (fingers, ESD) stays EXP_USB and comes from hub port 1 on In2, the south half (SMARC)
    becomes HUB_USB and goes to the hub's upstream port on In3."""
    for n_ in ('EXP_USB_P', 'EXP_USB_N'):
        long_ = exact(R, n_, 'B.Cu', (134.5, 108.0, 135.5, 159.0))
        assert len(long_) == 1, long_
        delete(R, long_)
        south = exact(R, n_, None, (134.0, 158.0, 138.5, 166.0))
        for key, g in delete(R, south):
            h = 'HUB_' + n_[4:]
            if key[0] == 'via':
                R.add_via(h, g[0], g[1], 2 * g[2], 0.2, check=False)
            else:
                R.add_track(h, key[1], g[4], [(g[0], g[1]), (g[2], g[3])], check=False)
    n0 = len(R.prims)
    # bottom layer to the cut vias
    R.add_track('EXP_USB_P', 'B.Cu', UW, [(134.88, 108.1), (134.88, 111.22), (134.6, 111.5)])
    R.add_track('EXP_USB_N', 'B.Cu', UW, [(135.12, 108.1), (135.12, 112.02), (135.3, 112.2)])
    R.add_via('EXP_USB_P', 134.6, 111.5); R.add_via('EXP_USB_N', 135.3, 112.2)
    R.add_track('HUB_USB_P', 'B.Cu', UW, [(134.88, 158.75), (134.88, 113.68), (134.6, 113.4)])
    R.add_track('HUB_USB_N', 'B.Cu', UW, [(135.12, 158.65), (135.12, 114.38), (135.4, 114.1)])
    R.add_via('HUB_USB_P', 134.6, 113.4); R.add_via('HUB_USB_N', 135.4, 114.1)
    # hub side: top-layer stubs from the pads to the vias
    p9, p10, p11, p12 = (R.pad('U1205', k) for k in ('9', '10', '11', '12'))
    ev_p, ev_n, hv_p, hv_n = (113.0, p10[1]), (113.6, p9[1] + 0.2), (113.6, p12[1]), (114.2, p11[1])
    R.add_track('EXP_USB_P', 'F.Cu', UW, [p10, ev_p])
    R.add_track('EXP_USB_N', 'F.Cu', UW, [p9, (ev_n[0] - 0.2, p9[1]), ev_n])
    R.add_track('HUB_USB_P', 'F.Cu', UW, [p12, hv_p])
    R.add_track('HUB_USB_N', 'F.Cu', UW, [p11, hv_n])
    for n_, v in (('EXP_USB_P', ev_p), ('EXP_USB_N', ev_n), ('HUB_USB_P', hv_p), ('HUB_USB_N', hv_n)):
        R.add_via(n_, *v)
    fixed(R, n0)
    lens = {}
    for (P, N, layer, ref, vp_c, vn_c, a, vp_h, vn_h, b) in (
            ('EXP_USB_P', 'EXP_USB_N', 'In2.Cu', 'In1.Cu', (134.6, 111.5), (135.3, 112.2), (133.7, 111.8, 4),
             ev_p, ev_n, (114.5, 110.2, 4)),
            ('HUB_USB_P', 'HUB_USB_N', 'In3.Cu', 'In4.Cu', (134.6, 113.4), (135.4, 114.1), (133.7, 113.7, 4),
             hv_p, hv_n, (115.2, 109.0, 4))):
        # travelling west, P is the north (right-hand) line
        sa_p = [vp_c, (vp_c[0] - 0.23, a[1] - UOFF), (a[0], a[1] - UOFF)]
        sa_n = [vn_c, (vn_c[0] - 0.23, a[1] + UOFF), (a[0], a[1] + UOFF)]
        sb_p = [(b[0], b[1] - UOFF), (vp_h[0] + abs(b[1] - UOFF - vp_h[1]), b[1] - UOFF), vp_h]
        sb_n = [(b[0], b[1] + UOFF), (vn_h[0] + abs(b[1] + UOFF - vn_h[1]), b[1] + UOFF), vn_h]
        for n_, pts in ((P, sa_p), (N, sa_n), (P, sb_p), (N, sb_n)):
            R.add_track(n_, layer, UW, M.simplify(pts))
        r = R.pair(P, N, layer, a, b, UW, UGAP, ref_layers=[ref], p_left=False, soft_cost=2, clear=0.15)
        if r is None:
            r = R.pair(P, N, layer, a, b, UW, UGAP, p_left=False, soft_cost=2, clear=0.15)
        if r is None:
            sys.exit(f'{P}: no path')
        lens[P[:-2]] = (plen(sa_p) + plen(r[0]) + plen(sb_p), plen(sa_n) + plen(r[1]) + plen(sb_n))
    for k, (lp, ln) in lens.items():
        print(f'  {k} inner-layer part: P {lp:.2f} N {ln:.2f}')
    print('stitching vias put back:', R.restitch())



# J13 odd-row pins that get an escape stub north and a via (pin: distance of the via past the pad end); three
# rows of vias, because the pins are 0.4 mm apart. Pins 3-29 (DSI1) are reached from the south (dsi).
NORTH = {'1': 0.5, '7': 0.5, '13': 0.5, '19': 0.5, '25': 0.5, '31': 1.2, '33': 0.5, '35': 1.2, '37': 0.5,
         '45': 0.5, '51': 1.2, '53': 0.5, '55': 1.9, '57': 1.2, '59': 0.5, '61': 1.9, '63': 1.2, '65': 0.5,
         '67': 1.9, '69': 1.2, '71': 0.5, '73': 1.9, '77': 0.5}
# (75 and 79, the ground pins beside WAKE2_12V, keep its 0.15 mm clearance free: they are tied to 76/80 instead)


def j13(R):
    """J13's own copper: odd and even pins of the same supply or ground joined straight across the gap between the
    rows (pins 37-52, 67/68, 75/76, 79/80), a V5 via (0.8 mm) and a V3V3M via in that gap, and the escape stubs."""
    pins = {p['ref']: p for p in json.load(open(os.path.join(HERE, '..', 'nova-core', 'parts.json')))}['J13']['pins']
    n0 = len(R.prims)
    for k in range(37, 81, 2):
        a, b = pins.get(str(k)), pins.get(str(k + 1))
        if a and a == b and a in ('GND', 'V5', 'V3V3M'):
            R.add_track(a, 'F.Cu', 0.2, [R.pad('J13', str(k)), R.pad('J13', str(k + 1))])
    x5 = R.pad('J13', '41')[0]
    R.add_via('V5', x5, 107.9, 0.8, 0.4)
    x3 = (R.pad('J13', '47')[0] + R.pad('J13', '49')[0]) / 2
    R.add_via('V3V3M', x3, 107.9, 0.6, 0.3)
    for num, beyond in NORTH.items():
        w = 0.2 if pins[num] == 'WAKE2_12V' or pins[num] == 'GND' and beyond <= 0.5 else 0.12
        R.stub('J13', num, beyond=beyond, w=w, via=True)
    fixed(R, n0)



SIG = ['F.Cu', 'B.Cu', 'In3.Cu', 'In2.Cu']


def nets(R):
    import expansion_route as E
    # J11 pins 63/65 are CARD1_SCL/SDA now (I2C switch channel 0): their stubs to the root-bus vias go
    delete(R, exact(R, 'CARD_SCL', 'F.Cu', (180.4, 176.3, 180.8, 177.3), vias=False))
    delete(R, exact(R, 'CARD_SDA', 'F.Cu', (179.9, 175.2, 181.1, 176.7), vias=False))
    # stitching vias left under the new parts' pads (they took the pad's net when the parts moved)
    dead = []
    for fp in R.board.GetFootprints():
        if fp.GetReference() not in NEW or fp.GetReference() == 'J13':
            continue
        for pad in fp.Pads():
            bb = pad.GetBoundingBox()
            x0, y0, x1, y1 = (M.MM(v) for v in (bb.GetLeft(), bb.GetTop(), bb.GetRight(), bb.GetBottom()))
            for p in R.prims:
                if p.key and p.key[0] == 'via' and not getattr(p, 'new', False) and p not in dead:
                    x, y, r = p.geom
                    if x0 - r - 0.1 < x < x1 + r + 0.1 and y0 - r - 0.1 < y < y1 + r + 0.1:
                        dead.append(p)
    print(f'  {len(dead)} old vias under the new parts removed')
    delete(R, dead)
    n0 = len(R.prims)
    # J13's supply pins in the gap between the rows: one bar along each supply group, through its via
    for net_, a, b in (('V5', '39', '43'), ('V3V3M', '47', '49')):
        R.add_track(net_, 'F.Cu', 0.3, [(R.pad('J13', a)[0], 107.9), (R.pad('J13', b)[0], 107.9)])
    # ground: a via for every ground pad of the new parts (J13 has its own)
    for ref, num, x, y, L in sorted(R.net_pads('GND')):
        if ref in NEW and ref != 'J13' and num:
            if not E.gnd_via(R, ref, num):
                print(f'  !! no ground via for {ref}.{num}')
    # escape stubs on the TSSOPs for the pins that leave the block
    for pin in ('1', '3', '4', '5', '6', '7', '8', '22', '23'):
        R.stub('U1203', pin, beyond=0.33, via=True)
    for pin in ('3', '14', '15', '6', '7', '4', '5'):
        R.stub('U1202', pin, beyond=0.33, via=pin in ('3', '14', '15', '6', '7'))
    fixed(R, n0)
    lc = [1.0, 1.0, 1.4, 1.4]
    plan, failed = {}, {}

    def go(net_, layers=SIG, **kw):
        plan[net_] = (layers, kw)
        f = R.connect(net_, layers, **kw)
        if f:
            failed[net_] = f
        else:
            failed.pop(net_, None)
    sig = dict(lcost=lc, margin=6, via_cost=50, hweight=1.2)
    pw = dict(lcost=lc + [1.4], hweight=1.2)
    # 1. short nets inside the blocks
    for n_ in ('HUB_XO', 'HUB_XI', 'WAKE2_CL', 'WAKE2_DLY', 'VID2_SEL_X'):
        go(n_, **sig)
    go('HUB_VDD33', w=0.3, **sig)
    # 2. supplies: taps from the new parts onto the rails that are there
    go('V5', SIG + ['In1.Cu'], w=0.8, min_w=1.0, refs={'J13', 'C1201', 'C1202'}, via=(0.8, 0.4), margin=12, **pw)
    go('V5', SIG + ['In1.Cu'], w=0.3, min_w=0.45, refs={'U1205', 'C1209'}, via=(0.6, 0.3), margin=12, **pw)
    go('V3V3M', SIG + ['In1.Cu'], w=0.5, min_w=0.45, refs={'J13', 'C1203', 'C1204'}, via=(0.6, 0.3), margin=12, **pw)
    go('V12_SW', SIG + ['In1.Cu'], w=0.5, min_w=1.0, refs={'U1201', 'R1202', 'C1205'}, via=(0.6, 0.3), margin=12, **pw)
    go('V3V3_AON', w=0.25, min_w=0.45, refs=NEW, **dict(sig, margin=10))
    for n_ in ('SUP_NRST', 'CARD_INT_N', 'CARD_SCL', 'CARD_SDA', 'VID_SEL'):
        go(n_, refs=NEW, **sig)
    # 3. the card buses and lines
    for n_ in ('CARD1_SCL', 'CARD1_SDA', 'CARD2_SCL', 'CARD2_SDA', 'VID2_SEL', 'VID2_ACTIVE', 'VID2_LOCK',
               'CARD2_RST_N', 'CARD2_INT_N', 'WAKE2_ON'):
        go(n_, **sig)
    go('WAKE2_12V', w=0.25, **sig)
    for n_ in ('LCD1_BKLT_EN', 'LCD1_VDD_EN', 'LCD1_BKLT_PWM', 'USB_VID2_P', 'USB_VID2_N'):
        go(n_, **dict(sig, margin=10))
    order = list(plan)
    for rnd in range(10):
        if not failed:
            break
        net_, fl = next(iter(failed.items()))
        victims = set()
        for _, x, y in fl:
            victims |= R.new_nets_near(x, y, 1.0 + 0.3 * rnd)
        victims = (victims - {net_}) & set(plan)
        print(f'retry {net_}: taking back {sorted(victims)}')
        for v in victims | {net_}:
            R.unroute(v)
        go(net_, plan[net_][0], **plan[net_][1])
        for v in sorted(victims, key=order.index):
            go(v, plan[v][0], **plan[v][1])
    print('stitching vias put back:', R.restitch())
    if failed:
        print('SOME NETS FAILED', {k: [f[0] for f in v] for k, v in failed.items()})



def renet(R, prims, new):
    """The same copper on another net (delete and draw again)."""
    for key, geom in delete(R, prims):
        if key[0] == 'via':
            R.add_via(new, key[1], key[2], 2 * geom[2], 0.2, check=False)
        else:
            R.add_track(new, key[1], geom[4], [(key[2], key[3]), (key[4], key[5])], check=False)


def fix(R):
    """What 'nets' left: J13's supply pins to their capacitors (an LCD1_BKLT_EN track crossed in between), the
    J11 card-1 I2C pins (the old root-bus stubs are now channel 0 of the switch) and WAKE2_12V."""
    pick = lambda net_, layer, *pts: [p for p in exact(R, net_, layer, vias=layer is None, tracks=layer is not None)
                                      if (p.key[0] == 'via' and (p.key[1], p.key[2]) in pts) or
                                      (p.key[0] == 'track' and ((p.key[2], p.key[3]) in pts or (p.key[4], p.key[5]) in pts))]
    # 1. LCD1_BKLT_EN off the strip between J13's even row and its capacitors
    delete(R, pick('LCD1_BKLT_EN', 'F.Cu', (245.05, 110.0)) + pick('LCD1_BKLT_EN', None, (255.9, 110.0))
           + pick('LCD1_BKLT_EN', 'In2.Cu', (255.9, 110.0)))
    n0 = len(R.prims)
    # 2. J13 V5 (pin 40) and V3V3M (pin 50) to their capacitors, between the capacitors' ground pads
    R.add_track('V5', 'F.Cu', 0.25, [(253.8, 109.28), (253.8, 109.85), (253.275, 109.85), (253.275, 112.175)])
    R.add_track('V3V3M', 'F.Cu', 0.25, [(255.8, 109.28), (255.8, 109.85), (256.525, 109.85), (256.525, 112.275)])
    # 3. card 1 I2C: the routes from the vias north of J11 to the 0R bypasses become channel 0 (CARD1_x), the
    #    root bus from the module is joined to the switch again by the router
    renet(R, pick('CARD_SCL', None, (180.4, 175.85)), 'CARD1_SCL')
    scl = [(180.8, 175.45), (193.55, 175.45), (194.9, 176.8), (194.9, 177.3), (195.3, 177.7), (200.55, 177.7),
           (201.75, 176.5), (202.5, 176.5)]
    renet(R, [p for p in exact(R, 'CARD_SCL', 'F.Cu', vias=False) if (p.key[2], p.key[3]) in scl + [(180.4, 175.85)]
              and (p.key[4], p.key[5]) in scl + [(180.4, 175.85)]], 'CARD1_SCL')
    delete(R, pick('CARD_SCL', 'F.Cu', (202.5, 176.5)))
    delete(R, [p for p in exact(R, 'CARD_SCL', 'In3.Cu', vias=False) if (180.4, 175.85) in ((p.key[2], p.key[3]), (p.key[4], p.key[5]))
               or (180.5, 175.95) in ((p.key[2], p.key[3]), (p.key[4], p.key[5]))])
    sda = [(183.0, 172.35), (183.1, 172.45), (189.55, 172.45), (189.9, 172.1), (194.25, 172.1), (194.65, 172.5),
           (198.85, 172.5), (199.2, 172.15), (201.5, 172.15), (203.8, 172.15)]
    renet(R, [p for p in exact(R, 'CARD_SDA', None) if p.key[0] == 'via' and (p.key[1], p.key[2]) in sda[:1] + sda[-2:]]
          + [p for p in exact(R, 'CARD_SDA', vias=False) if (p.key[2], p.key[3]) in sda and (p.key[4], p.key[5]) in sda], 'CARD1_SDA')
    delete(R, pick('CARD_SDA', 'F.Cu', (183.0, 172.35)) + pick('CARD_SDA', 'F.Cu', (203.8, 172.15)))
    fixed(R, n0)
    sig = dict(lcost=[1.0, 1.0, 1.4, 1.4], margin=8, via_cost=50, hweight=1.2)
    for n_, kw in (('CARD1_SCL', {}), ('CARD1_SDA', {}), ('CARD_SCL', {}), ('CARD_SDA', {}),
                   ('LCD1_BKLT_EN', {'margin': 10}), ('WAKE2_12V', {'w': 0.25})):
        f = R.connect(n_, SIG, **dict(sig, **kw))
        if f:
            print('  FAILED', n_, f)



def fix2(R):
    """Pin 63's escape to its via north of J11 straightened (it blocked pin 65); round U1201 the wake output goes first: WAKE2_DLY and the
    short V12_SW taps there are taken up and routed again after WAKE2_12V."""
    delete(R, [p for p in exact(R, 'CARD1_SCL', 'F.Cu', vias=False) if p.key[2:6] == (180.6, 176.15, 181.3, 175.45)])
    n0 = len(R.prims)
    R.add_track('CARD1_SCL', 'F.Cu', 0.12, [(180.6, 176.15), (180.4, 175.85)])
    fixed(R, n0)
    R.rip(['WAKE2_DLY'])
    delete(R, exact(R, 'V12_SW', 'F.Cu', (265.0, 111.0, 269.2, 117.19), vias=False))
    sig = dict(lcost=[1.0, 1.0, 1.4, 1.4], margin=8, via_cost=50, hweight=1.2)
    for n_, kw in (('WAKE2_12V', {'w': 0.25}), ('V12_SW', {'w': 0.5, 'refs': {'U1201', 'R1202', 'C1205'}}),
                   ('WAKE2_DLY', {})):
        f = R.connect(n_, SIG + (['In1.Cu'] if n_ == 'V12_SW' else []), **dict(sig, **kw))
        if f:
            print('  FAILED', n_, f)



def fix3(R):
    """J11 pin 65 (CARD1_SDA): the old root-bus via south of pin 63 is free now ('fix' joined CARD_SCL to the switch
    from further down the trunk), so the trunk is cut back to that tap and pin 65 gets a via there. Channel 0 SDA is
    then joined to its route from 'fix' and to the bypass R1209."""
    near = lambda a, b: abs(a[0] - b[0]) < 0.01 and abs(a[1] - b[1]) < 0.01
    delete(R, [p for p in exact(R, 'CARD_SCL') if p.key[0] == 'via' and near(p.key[1:3], (180.6, 177.23))])
    delete(R, [p for p in exact(R, 'CARD_SCL', 'In3.Cu', vias=False)
               if near(p.key[2:4], (180.6, 201.4)) and near(p.key[4:6], (180.6, 177.23))])
    n0 = len(R.prims)
    R.add_track('CARD_SCL', 'In3.Cu', 0.12, [(180.6, 201.4), (180.6, 193.1)], check=False)
    R.add_track('CARD1_SDA', 'F.Cu', 0.12, [(181.0, 176.5705), (181.0, 176.96), (180.68, 177.28)])
    R.add_via('CARD1_SDA', 180.68, 177.28)
    fixed(R, n0)
    f = R.connect('CARD1_SDA', SIG + ['In1.Cu'], lcost=[1.0, 1.0, 1.4, 1.4, 2.0], margin=8, via_cost=50, hweight=1.2)
    if f:
        print('  FAILED CARD1_SDA', f)


def fix4(R):
    """The first channel 0 SDA route from 'fix' (vias at y 172.2 between J11 and R1209, B.Cu/In3) is left without an
    end once pin 65 is joined in 'fix3'; it is removed."""
    def orphan(p):
        k = p.key
        pts = [k[1:3]] if k[0] == 'via' else [k[2:4], k[4:6]]
        return all(182.9 < x < 204.0 and 172.0 < y < 172.6 for x, y in pts) and \
            (k[0] == 'via' or k[1] in ('B.Cu', 'In3.Cu'))
    delete(R, [p for p in exact(R, 'CARD1_SDA') if orphan(p)])


def gnd2(R):
    """J13 GND pins 8/14/20/26 sit on pour pieces between the contact rows with no via (J11's have one each):
    a short F.Cu stub to the nearest free GND via spot, searched on a 0.05 mm grid."""
    import math
    # LCD1_BKLT_EN crossed south of the even row on F.Cu (y 110, x 245-252.75): off F.Cu there, re-routed below
    def bklt(p):
        k = p.key
        pts = [k[1:3]] if k[0] == 'via' else [k[2:4], k[4:6]]
        return all(237.0 < x < 253.5 and 109.0 < y < 118.0 for x, y in pts)
    gone = [p for p in exact(R, 'LCD1_BKLT_EN') if bklt(p)]
    delete(R, gone)
    c = R.clearance('GND')
    vias = [p.key[1:3] for p in R.prims if p.key and p.key[0] == 'via']
    for num, px in (('8', 247.4), ('14', 248.6), ('20', 249.8), ('26', 251.0)):
        py = 109.2805
        best = None
        for i in range(-30, 31):
            for j in range(-40, 41):
                x, y = round(px + i * 0.05, 3), round(py + j * 0.05, 3)
                d = math.hypot(x - px, y - py)
                if best and d >= best[0]:
                    continue
                if any(math.hypot(x - vx, y - vy) < 0.2 + 0.25 for vx, vy in vias):
                    continue
                if any(R.conflict('GND', L, ('circ', (x, y, 0.225)), c) for L in M.CU):
                    continue
                if d > 0.01 and R.conflict('GND', 'F.Cu', ('seg', (px, py, x, y, 0.15)), c):
                    continue
                best = (d, x, y)
        if not best:
            print(f'  !! no via spot for J13.{num}')
            continue
        _, x, y = best
        print(f'  J13.{num}: via at {x}, {y} ({best[0]:.2f} mm)')
        R.add_track('GND', 'F.Cu', 0.15, [(px, py), (x, y)])
        R.add_via('GND', x, y)
        vias.append((x, y))
    f = R.connect('LCD1_BKLT_EN', SIG, lcost=[1.5, 1.5, 1.0, 1.0], margin=8, via_cost=50)
    if f:
        print('  FAILED LCD1_BKLT_EN', f)


def fix5(R):
    """Left-overs DRC reports as dangling after 'gnd2' and tidy.py: the old CARD_SDA trunk to J11 pin 65 (B.Cu, x 179.8,
    31 mm, and its diagonal), a 0.5 mm CARD1_SCL stub, and a USB_VID2_N via used only on F.Cu (a track instead)."""
    near = lambda a, b: abs(a[0] - b[0]) < 0.01 and abs(a[1] - b[1]) < 0.01
    def seg(net, layer, a, b):
        return [p for p in exact(R, net, layer, vias=False)
                if {tuple(p.key[2:4]), tuple(p.key[4:6])} and
                ((near(p.key[2:4], a) and near(p.key[4:6], b)) or (near(p.key[2:4], b) and near(p.key[4:6], a)))]
    gone = seg('CARD_SDA', 'B.Cu', (179.816, 206.629), (179.816, 175.557)) + \
        seg('CARD_SDA', 'B.Cu', (169.89, 216.555), (179.816, 206.629)) + \
        seg('CARD1_SCL', 'F.Cu', (194.9, 177.3), (194.9, 176.8)) + \
        [p for p in exact(R, 'USB_VID2_N') if p.key[0] == 'via' and near(p.key[1:3], (253.0, 105.04))]
    print('  fix5 deletes', len(gone))
    delete(R, gone)
    R.add_track('USB_VID2_N', 'F.Cu', 0.12, [(253.0, 105.04), (252.85, 104.9)])


def fix6(R):
    """After 'fix5': the CARD_SDA piece west of x 180 (B.Cu y 187) hung on the old trunk; it is joined to the switch
    side again. The CARD1_SCL diagonal (193.55, 175.45)-(194.9, 176.8) was the rest of the stub 'fix5' cut."""
    near = lambda a, b: abs(a[0] - b[0]) < 0.01 and abs(a[1] - b[1]) < 0.01
    delete(R, [p for p in exact(R, 'CARD1_SCL', 'F.Cu', vias=False)
               if {(round(p.key[2], 2), round(p.key[3], 2)), (round(p.key[4], 2), round(p.key[5], 2))} ==
               {(193.55, 175.45), (194.9, 176.8)}])
    f = R.connect('CARD_SDA', SIG + ['In1.Cu'], lcost=[1.0, 1.0, 1.4, 1.4, 2.0], margin=8, via_cost=50, hweight=1.2)
    if f:
        print('  FAILED CARD_SDA', f)


def fix7(R):
    """'fix6' joined the west CARD_SDA piece by a new path; its old path to the cut trunk (vias 166.85/188.9,
    170.6/185.15, 173.8/187.0 and the tracks between them) is a spur now, and its first via sat 0.16 mm from the
    new one. Removed."""
    pts_in = lambda k: [k[1:3]] if k[0] == 'via' else [k[2:4], k[4:6]]
    olds = {(166.85, 188.9), (170.6, 185.15), (173.8, 187.0)}
    on = lambda xy: any(abs(xy[0] - a) < 0.01 and abs(xy[1] - b) < 0.01 for a, b in olds | {(172.45, 187.0), (179.8, 187.0), (165.3, 188.9)})
    gone = [p for p in exact(R, 'CARD_SDA') if all(on(xy) for xy in pts_in(p.key))]
    print('  fix7 deletes', len(gone), [p.key for p in gone])
    delete(R, gone)


if __name__ == '__main__':
    what = sys.argv[1]
    R = M.Router(PCB)
    if what == 'gnd':
        import expansion_route as E
        E.gnd(R, sys.argv[2:])
    else:
        {'dsi': dsi, 'hub': hub, 'j13': j13, 'nets': nets, 'fix': fix, 'fix2': fix2, 'fix3': fix3, 'fix4': fix4, 'gnd2': gnd2, 'fix5': fix5, 'fix6': fix6, 'fix7': fix7}[what](R)
    R.save(OUT, what)
