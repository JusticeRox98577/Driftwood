#!/usr/bin/python3
"""Route the modem and service-port USB 2.0 lines as coupled pairs on B.Cu (2026-11-30).

Before: WWAN_USB_P ran 111 mm on In1 and B.Cu, WWAN_USB_N 106 mm on In3 and In1, tens of mm apart.
USB0_P ran on In4, USB0_N on In3 (107 and 95 mm). Now each pair runs side by side on B.Cu (0.11 mm tracks,
0.13 mm gap, net class USB_90R) under the solid In4 ground layer, one via per line at each end.

Writes usb_routes.json. Apply with:  /usr/bin/python3 addtracks.py nova-core usb_routes.json wwan   (then usb0)
Run:  /usr/bin/python3 usb_pairs.py wwan|usb0     (on the board as it is before that section is applied)
"""
import os
import sys

import mazeroute as M

HERE = os.path.dirname(os.path.abspath(__file__))
PCB = os.path.join(HERE, '..', 'nova-core', 'nova-core.kicad_pcb')
OUT = os.path.join(HERE, 'usb_routes.json')
W, GAP = 0.11, 0.13
OFF = (W + GAP) / 2
# switching converters (footprint boxes, mm): the pairs stay 3 mm or more away from them on B.Cu
# (U101/L101/D103, U102/L102, U103/L103 with 3 mm; U104/L104, the small always-on converter, with 1.5 mm:
# the only free lane to the USB-C port passes between it and the supervisor's vias)
SWITCHERS = [(114.6, 175.7, 136.9, 203.9, 3.0), (137.7, 188.7, 142.3, 202.6, 3.0), (194.3, 167.9, 203.8, 172.4, 3.0),
             (129.8, 222.5, 143.8, 228.1, 1.5)]


def dogleg(a, b, axis_first=True):
    """a -> b with one straight run and one 45-degree run."""
    dx, dy = b[0] - a[0], b[1] - a[1]
    m = min(abs(dx), abs(dy))
    sx, sy = (dx > 0) - (dx < 0), (dy > 0) - (dy < 0)
    if axis_first:
        mid = (b[0] - sx * m, b[1] - sy * m)
    else:
        mid = (a[0] + sx * m, a[1] + sy * m)
    return [a, mid, b]


def report(name, parts):
    tot = {k: sum(M.plen(p) for p in v) for k, v in parts.items()}
    print(f'{name}: ' + ', '.join(f'{k} {v:.3f} mm' for k, v in tot.items()) +
          f', difference {abs(tot["P"] - tot["N"]):.3f} mm')


def wwan(R):
    R.rip(['WWAN_USB_P', 'WWAN_USB_N'])
    P, N = 'WWAN_USB_P', 'WWAN_USB_N'
    # J4 end: P65 / P66 pads (F.Cu), vias side by side in the channel between the connector rows
    pp, pn = R.pad('J4', 'P65'), R.pad('J4', 'P66')
    vp, vn = (139.2, 163.9), (139.8, 163.9)
    a = (139.5, 163.0, 6)                      # port: heading north (up)
    fa = {'P': [[pp, (pp[0], 164.4), vp]], 'N': [[pn, (pn[0], 164.4), vn]]}
    ba_p = dogleg(vp, (a[0] - OFF, a[1])); ba_n = dogleg(vn, (a[0] + OFF, a[1]))
    # J6 end: pins 7 / 9 (F.Cu), vias just below the pads
    qp, qn = R.pad('J6', '7'), R.pad('J6', '9')
    wp, wn = (197.6, 106.1), (198.2, 106.1)       # 0.1 mm left of centre: a GND via sits at 198.92
    b = (197.9, 106.9, 6)
    bb_p = dogleg((b[0] - OFF, b[1]), wp, axis_first=False); bb_n = dogleg((b[0] + OFF, b[1]), wn, axis_first=False)
    fb = {'P': [[wp, (qp[0], 105.5), qp]], 'N': [[wn, (qn[0], 105.5), qn]]}
    for net, v1, v2, f1, f2, b1, b2 in ((P, vp, wp, fa['P'], fb['P'], ba_p, bb_p), (N, vn, wn, fa['N'], fb['N'], ba_n, bb_n)):
        R.add_via(net, *v1); R.add_via(net, *v2)
        R.add_track(net, 'F.Cu', W, f1[0]); R.add_track(net, 'F.Cu', W, f2[0])
        R.add_track(net, 'B.Cu', W, b1); R.add_track(net, 'B.Cu', W, b2)
    for box in SWITCHERS:
        R.block((box[0] - box[4], box[1] - box[4], box[2] + box[4], box[3] + box[4]), ['B.Cu'], 'switcher')
    R.block((134.0, 162.6, 138.2, 163.9), ['B.Cu'], 'reserve')     # room for the expansion USB vias at P60/P61
    R.block((140.0, 160.0, 142.2, 163.2), ['B.Cu'], 'reserve')     # and for the service-port USB vias at S68/S69
    r = R.pair(P, N, 'B.Cu', a, b, W, GAP, ref_layers=['In4.Cu'], p_left=True, soft_cost=2)
    R.unblock('switcher'); R.unblock('reserve')
    if r is None:
        sys.exit('no path')
    report('WWAN_USB', {'P': [fa['P'][0], ba_p, r[0], bb_p, fb['P'][0]], 'N': [fa['N'][0], ba_n, r[1], bb_n, fb['N'][0]]})
    print('stitching vias put back:', R.restitch())


def usb0(R):
    P, N = 'USB0_P', 'USB0_N'
    # keep the wiring between the USB-C receptacle, the ESD part and the two vias beside it; rip the long runs
    R.ops['rip'] = [{'net': P, 'layer': 'In4.Cu'}, {'net': N, 'layer': 'In3.Cu'},
                    {'net': P, 'box': [130, 150, 150, 175]}, {'net': N, 'box': [130, 150, 150, 175]}]
    R.prims = [p for p in R.prims if not (
        p.key and (p.net == P and (p.key[0] == 'track' and p.key[1] == 'In4.Cu' or p.key[0] in ('track', 'via') and p.bbox[3] < 175)
                   or p.net == N and (p.key[0] == 'track' and p.key[1] == 'In3.Cu' or p.key[0] in ('track', 'via') and p.bbox[3] < 175)))]
    # KL30_MEAS (the gated 12 V battery measurement, DC) crossed the lane on B.Cu: it moves to an inner layer
    R.ops['rip'].append({'net': 'KL30_MEAS', 'layer': 'B.Cu'})
    R.prims = [p for p in R.prims if not (p.net == 'KL30_MEAS' and p.key and p.key[0] == 'track' and p.key[1] == 'B.Cu')]
    pp, pn = R.pad('J4', 'S68'), R.pad('J4', 'S69')
    vp, vn = (140.6, 160.8), (141.2, 160.8)
    a = (140.9, 161.6, 2)                      # port: heading south (down)
    f_p = [pp, (140.6, 159.4), vp]; f_n = [pn, (141.0, 160.2), vn]
    ba_p = dogleg(vp, (a[0] - OFF, a[1])); ba_n = dogleg(vn, (a[0] + OFF, a[1]))
    # far end: the existing vias beside U601 (P above the part, N below it); the pair arrives heading west
    wp, wn = (140.0136, 241.4631), (139.8625, 245.0775)
    b = (141.4, 243.3, 4)
    bb_p = dogleg((b[0], b[1] - OFF), wp, axis_first=False); bb_n = dogleg((b[0], b[1] + OFF), wn, axis_first=False)
    for net, v1, f1, b1, b2 in ((P, vp, f_p, ba_p, bb_p), (N, vn, f_n, ba_n, bb_n)):
        R.add_via(net, *v1)
        R.add_track(net, 'F.Cu', W, f1); R.add_track(net, 'B.Cu', W, b1); R.add_track(net, 'B.Cu', W, b2)
    for box in SWITCHERS:
        R.block((box[0] - box[4], box[1] - box[4], box[2] + box[4], box[3] + box[4]), ['B.Cu'], 'switcher')
    r = R.pair(P, N, 'B.Cu', a, b, W, GAP, ref_layers=['In4.Cu'], p_left=False, soft_cost=2)
    R.unblock('switcher')
    if r is None:
        sys.exit('no path')
    report('USB0 (new part, J4 to the vias at U601)', {'P': [f_p, ba_p, r[0], bb_p], 'N': [f_n, ba_n, r[1], bb_n]})
    if R.route('KL30_MEAS', (139.5116, 240.7217), (149.5863, 221.3654), ['In3.Cu', 'In2.Cu'], w=0.3, via=(0.6, 0.3)) is None:
        sys.exit('KL30_MEAS: no path')
    print('stitching vias put back:', R.restitch())


if __name__ == '__main__':
    what = sys.argv[1]
    R = M.Router(PCB)
    {'wwan': wwan, 'usb0': usb0}[what](R)
    R.save(OUT, what)
