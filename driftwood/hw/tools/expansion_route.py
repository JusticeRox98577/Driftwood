#!/usr/bin/python3
"""Route the expansion connector (gold fingers J12, sheet 10) on the routed Nova Core (2026-11-30).

Run after reoutline.py and addparts.py have put the outline and the new parts on the board:
  /usr/bin/python3 expansion_route.py usb       then  addtracks.py nova-core expansion_routes.json usb
  /usr/bin/python3 expansion_route.py fingers   then  addtracks.py nova-core expansion_routes.json fingers
  /usr/bin/python3 expansion_route.py nets      then  addtracks.py nova-core expansion_routes.json nets
  /usr/bin/python3 expansion_route.py gnd U1009.3 ...   (ground pads DRC still lists)   then  addtracks.py ... gnd
  /usr/bin/python3 expansion_route.py tidy drc.json [drc2.json]   (reports made with --severity-all)   then  addtracks.py ... tidy
  /usr/bin/python3 expansion_route.py interlock   (after addparts.py nova-core R1033=...)   then  addtracks.py ... interlock
Each step reads the board as the step before left it. KiCad DRC (--refill-zones) is the judge after each one.
The nets step takes about 40 minutes and its result depends on the order of the nets: expansion_routes.json is
the record of what is on the board, this script is how it was made. The part positions are in layout.ADDED.
"""
import json
import os
import sys

import mazeroute as M
from usb_pairs import dogleg, report, SWITCHERS, W, GAP, OFF

HERE = os.path.dirname(os.path.abspath(__file__))
PCB = os.path.join(HERE, '..', 'nova-core', 'nova-core.kicad_pcb')
OUT = os.path.join(HERE, 'expansion_routes.json')
Y_NOFILL = 104.6      # layout.EXP_NOFILL_Y
PAD_END = 104.1       # lower end of the finger pads


def usb(R):
    """SMARC USB0 (P60/P61) to fingers A14/A13: coupled pair on B.Cu, one via per line at the SMARC connector.
    The ESD part U1009 is on top: each line has one more via under it (a 1.6 mm stub to the ESD pin)."""
    P, N = 'EXP_USB_P', 'EXP_USB_N'
    pp, pn = R.pad('J4', 'P60'), R.pad('J4', 'P61')
    vp, vn = (136.7, 162.6), (137.3, 162.6)       # clear of SMARC_BOOT0_N on In1 (y 163.16) and the GND via at 136.21
    a = (137.0, 161.8, 6)
    f_p = [pp, (pp[0], 164.4), vp]; f_n = [pn, (pn[0], 164.4), vn]
    ba_p = dogleg(vp, (a[0] - OFF, a[1])); ba_n = dogleg(vn, (a[0] + OFF, a[1]))
    qp, qn = R.pad('J12', 'A14'), R.pad('J12', 'A13')          # 134.5 / 135.5, B.Cu
    b = (135.0, 108.1, 6)
    bb_p = dogleg((b[0] - OFF, b[1]), (qp[0], PAD_END), axis_first=False) + [qp]
    bb_n = dogleg((b[0] + OFF, b[1]), (qn[0], PAD_END), axis_first=False) + [qn]
    for net, v1, f1, b1, b2 in ((P, vp, f_p, ba_p, bb_p), (N, vn, f_n, ba_n, bb_n)):
        R.add_via(net, *v1)
        R.add_track(net, 'F.Cu', W, f1); R.add_track(net, 'B.Cu', W, b1); R.add_track(net, 'B.Cu', W, b2)
    # ESD stubs: a via on each line where it runs straight below its finger, then F.Cu to U1009 and across it
    e1, e10 = R.pad('U1009', '1'), R.pad('U1009', '10')        # N
    e2, e9 = R.pad('U1009', '2'), R.pad('U1009', '9')          # P
    sv_n, sv_p = (qn[0], 107.3), (qp[0], 107.3)
    R.add_via(N, *sv_n); R.add_via(P, *sv_p)
    R.add_track(N, 'F.Cu', W, [sv_n, e1, e10])
    R.add_track(P, 'F.Cu', W, [sv_p, (sv_p[0], 107.55), (e2[0], 107.55 + (e2[0] - sv_p[0])), e2, e9])
    for box in SWITCHERS:
        R.block((box[0] - box[4], box[1] - box[4], box[2] + box[4], box[3] + box[4]), ['B.Cu'], 'switcher')
    r = R.pair(P, N, 'B.Cu', a, b, W, GAP, ref_layers=['In4.Cu'], p_left=True, soft_cost=2)
    R.unblock('switcher')
    if r is None:
        sys.exit('no path')
    report('EXP_USB (SMARC pad to finger pad centre)', {'P': [f_p, ba_p, r[0], bb_p], 'N': [f_n, ba_n, r[1], bb_n]})
    print('stitching vias put back:', R.restitch())


def fingers(R):
    """Ground and power contacts: a short track from every pad out of the no-pour area, vias that tie the two
    sides together, one bar per rail. Reserved contacts get no copper."""
    pins = {p['ref']: p for p in json.load(open(os.path.join(HERE, '..', 'nova-core', 'parts.json')))}['J12']['pins']
    pos = {k: R.pad('J12', k) for k in pins}
    lay = lambda k: 'F.Cu' if k[0] == 'B' else 'B.Cu'
    yb = 104.95                       # bar / stub end: 0.35 mm into the pour
    # ground: stub from each pad; a via where both sides are ground; neighbours joined by a bar otherwise
    for k, net in pins.items():
        if net != 'GND':
            continue
        x = pos[k][0]
        R.add_track('GND', lay(k), 0.4, [(x, pos[k][1]), (x, yb)])
    for i in range(1, 33):
        if pins.get(f'A{i}') == 'GND' and pins.get(f'B{i}') == 'GND':
            x = pos[f'A{i}'][0]
            R.add_track('GND', 'F.Cu', 0.4, [(x, yb), (x, 105.4)]); R.add_track('GND', 'B.Cu', 0.4, [(x, yb), (x, 105.4)])
            R.add_via('GND', x, 105.4)
    # ground pads with a signal or a rail on the other side: bar to the next ground contact that has a via
    R.add_track('GND', 'F.Cu', 0.3, [(pos['B12'][0], 104.4), (pos['B15'][0], 104.4)])      # B13, B14 over the USB pair
    R.add_track('GND', 'B.Cu', 0.3, [(pos['A24'][0], yb), (pos['A26'][0], yb)])            # A24 under INT#
    R.add_track('GND', 'B.Cu', 0.3, [(pos['A31'][0], yb), (pos['A32'][0], yb)])            # A31 under PRSNT#
    # rails
    for net, ks, w, vias in (('EXP_12V', ('B1', 'B2', 'B3', 'A2', 'A3'), 0.6, [(148.5, 105.6), (147.5, 105.6)]),
                             ('EXP_5V', ('B5', 'B6', 'A5', 'A6'), 0.6, [(145.0, 105.7)]),
                             ('EXP_3V3', ('B8', 'A8'), 0.5, [(142.5, 105.6)]),
                             ('V3V3_EXP', ('B10',), 0.4, [])):
        for L in ('F.Cu', 'B.Cu'):
            xs = sorted(pos[k][0] for k in ks if lay(k) == L)
            if not xs:
                continue
            for k in ks:
                if lay(k) == L:
                    R.add_track(net, L, min(w, 0.5), [pos[k], (pos[k][0], yb)])
            if len(xs) > 1:
                R.add_track(net, L, w, [(xs[0], yb), (xs[-1], yb)])
            for vx, vy in vias:
                R.add_track(net, L, w, [(vx, yb), (vx, vy)])
        for vx, vy in vias:
            R.add_via(net, vx, vy, 0.6, 0.3)


SIG = ['F.Cu', 'B.Cu', 'In3.Cu', 'In2.Cu']


def nets(R):
    # other tracks keep 0.25 mm from the three USB pairs, not just the class clearance
    for p in R.prims:
        if p.net and ('USB' in p.net) and p.net.endswith(('_P', '_N')):
            p.clear = 0.25
    lc = [1.0, 1.0, 1.4, 1.4]
    plan, failed = {}, {}

    def go(net, layers=SIG, **kw):
        plan[net] = (layers, kw)
        f = R.connect(net, layers, **kw)
        if f:
            failed[net] = f
        else:
            failed.pop(net, None)

    sig = dict(lcost=lc, margin=6, via_cost=50, hweight=1.2)
    # 1. finger -> ESD pin -> pad opposite -> series resistor (all on top, short)
    for n in ('EXP_UART_TX', 'EXP_UART_RX', 'EXP_GP_SCL', 'EXP_GP_SDA', 'EXP_MGMT_SCL', 'EXP_MGMT_SDA', 'EXP_INT_N',
              'EXP_RST_N', 'EXP_PRSNT_N'):
        go(n, lcost=lc, via_cost=80, first=('J12', [k for k, v in PINS.items() if v == n][0]))
    # 1a. escape stubs on the fine-pitch parts, so no pin is boxed in by its neighbours' tracks
    # (the expander's signal pins end in a via each: the lane in front of its pin rows fills up with other tracks)
    # (no via at pins 1, 3, 22, 23: the V12_SW trunk on In1 runs under them)
    for pin in ('4', '5', '6', '7', '8', '9', '10', '11', '13', '14'):
        R.stub('U1001', pin, beyond=0.33, via=True)
    for pin in ('1', '3', '22', '23', '24'):
        R.stub('U1001', pin)
    for pin in ('2', '3', '4', '5', '6', '7', '8'):
        R.stub('U1006', pin, beyond=0.3)
    for ref in ('U1003', 'U1004', 'U1007', 'U1008'):
        for pin in ('1', '3', '4', '5', '6'):
            R.stub(ref, pin, beyond=0.3, w=0.2)
    for pin in ('1', '3', '4'):
        R.stub('U1002', pin, beyond=0.3)
    # Ground pins that the pour cannot reach once the signals are in: tied by hand before anything is routed.
    # U1001: its ground pins (2 = A1, 12 = GND, 15..21 = unused port pins and A0) joined under the body, one via.
    n0 = len(R.prims)
    u = {k: R.pad('U1001', str(k)) for k in (2, 12, 15, 17, 18, 19, 21)}
    bx = u[2][0] + 3.4                                   # centre line of the body
    R.add_track('GND', 'F.Cu', 0.25, [u[2], (u[2][0] + 1.3, u[2][1]), (bx, u[2][1] + bx - u[2][0] - 1.3), (bx, u[18][1])])
    R.add_track('GND', 'F.Cu', 0.25, [u[12], (u[12][0] + 1.3, u[12][1]), (bx, u[12][1] - (bx - u[12][0] - 1.3)), (bx, u[18][1])])
    R.add_track('GND', 'F.Cu', 0.25, [(u[21][0] - 0.6, u[21][1]), (u[15][0] - 0.6, u[15][1])])     # across pins 15..21
    for k in (17, 18, 19):
        R.add_track('GND', 'F.Cu', 0.25, [u[k], (bx, u[k][1])])
    R.add_via('GND', bx, u[18][1])
    # every other ground pad of the new parts gets its own via now (in the pad, or beside it on a straight
    # track): two rails run on In1 right under these parts, so later there is no place left for one
    for ref, num, x, y, L in sorted(R.net_pads('GND')):
        if ref in NEW and ref not in ('J12', 'U1001') and num:
            if not gnd_via(R, ref, num):
                print(f'  !! no ground via for {ref}.{num}')
    for p in R.prims[n0:]:
        p.new = False
    pw = dict(via=(0.6, 0.3), lcost=lc, hweight=1.2)
    # U1002 pins 7 and 8 are 0.15 mm apart (0.65 mm pitch): their first millimetres are drawn by hand, on the pad axis
    p7, p8, d2, c1 = R.pad('U1002', '7'), R.pad('U1002', '8'), R.pad('D1001', '2'), R.pad('C1003', '1')
    R.add_track('EXP_12V_SW', 'F.Cu', 0.4, [p7, (p7[0] + 1.25, p7[1]), (p7[0] + 1.25, d2[1]), d2])
    R.add_track('V12_SW', 'F.Cu', 0.4, dogleg(p8, (c1[0] - 0.3, c1[1])) + [c1])
    for p in R.prims:
        if p.new and p.net in ('EXP_12V_SW', 'V12_SW'):
            p.new = False           # hand-made: never ripped up below
    # 1b. taps onto the rails that are already on the board (short, and they need a via site near the trunk).
    # Only the pads of the new parts are joined (NEW); the trunk is the copper at least min_w wide.
    go('V12_SW', SIG + ['In1.Cu'], w=0.6, min_w=1.0, refs={'C1003'}, via=(0.6, 0.3), lcost=lc + [1.2], margin=8)
    go('V3V3M', SIG + ['In1.Cu'], w=0.4, min_w=0.45, refs=NEW, via=(0.6, 0.3), lcost=lc + [1.4], margin=10)
    go('V5', SIG + ['In1.Cu'], w=0.5, min_w=0.45, refs=NEW, via=(0.6, 0.3), lcost=lc + [1.4], margin=8)
    go('V5_AON', w=0.3, min_w=0.45, refs=NEW, margin=8, **pw)
    go('V3V3_AON', w=0.25, min_w=0.45, refs=NEW, lcost=lc, margin=8)
    go('V1V8', w=0.25, min_w=0.45, refs=NEW, lcost=lc, margin=8)
    # 1c. pins that are easily boxed in: the expander's pins on the supervisor's nets, the two module
    # pins in the S row, the gate network of the always-on switch
    for n in ('CARD_INT_N', 'CARD_SCL', 'CARD_SDA', 'SUP_NRST', 'SMARC_I2C_GP_DAT', 'SMARC_I2C_GP_CK', 'EXPA_G', 'EXPA_GD'):
        go(n, refs=NEW if n in OLD else None, **sig)
    # 1d. the short nets inside the blocks, before the wide rails take the room
    for n in ('EXP_GP_REF', 'EXP_12V_EN', 'EXP_12V_ON', 'EXP_12V_CL', 'EXP_12V_DLY', 'EXP_5V_EN', 'EXP_5V_ON',
              'EXP_5V_ILIM', 'EXP_3V3_EN', 'EXP_3V3_ON', 'EXP_3V3_ILIM', 'EXP_AON_EN', 'EXP_AON_ON', 'EXP_FAULT_N'):
        go(n, **sig)
    # 2. the new rails: switches and the long runs to the fingers
    # the 12 V and 3.3 V runs start right of the expander block: keep them off its outer layers
    R.block((146.5, 182.0, 164.6, 200.5), ['F.Cu', 'B.Cu'], 'expander block')
    go('EXP_12V', w=0.6, margin=8, via_cost=120, first=('D1001', '1'), **pw)
    go('EXP_3V3', w=0.4, margin=8, via_cost=120, first=('U1004', '6'), **pw)
    R.unblock('expander block')
    go('EXP_5V', w=0.5, margin=8, via_cost=120, first=('U1003', '6'), **pw)
    for n in ('EXP_AON_SW', 'EXP_AON_D'):
        go(n, w=0.3, lcost=lc)
    go('V3V3_EXP', w=0.3, margin=8, via_cost=120, first=('U1005', '2'), lcost=lc, hweight=1.2)
    # 3. the long runs between the blocks
    for n in ('EXP_PRSNT_N_I', 'EXP_INT_N_I', 'EXP_RST_N_I', 'EXP_MGMT_SCL_I', 'EXP_MGMT_SDA_I',
              'EXP_GP_SCL_I', 'EXP_GP_SDA_I', 'EXP_UART_TX_I', 'EXP_UART_RX_I', 'SMARC_SER3_TX', 'SMARC_SER3_RX'):
        go(n, first=('U1001', FIRST[n]) if n in FIRST else None, **sig)
    # 4. a pad that ended up boxed in: take back the nets routed around it, route it first, then those again
    order = list(plan)
    for rnd in range(10):
        if not failed:
            break
        net, fl = next(iter(failed.items()))
        victims = set()
        for _, x, y in fl:
            victims |= R.new_nets_near(x, y, 1.0 + 0.3 * rnd)
        victims = (victims - {net}) & set(plan)
        print(f'retry {net}: taking back {sorted(victims)}')
        for v in victims | {net}:
            R.unroute(v)
        go(net, plan[net][0], **plan[net][1])
        for v in sorted(victims, key=order.index):
            go(v, plan[v][0], **plan[v][1])
    print('stitching vias put back:', R.restitch())
    if failed:
        print('SOME NETS FAILED', {k: [f[0] for f in v] for k, v in failed.items()})


def gnd_via(R, ref, num, reach=1.5):
    """A via for one ground pad: in the pad if it fits on every layer (filled and capped, as elsewhere on this
    board), else the nearest spot within `reach` that a straight top-side track can get to. Returns the spot."""
    x, y = R.pad(ref, num)
    pad = next(p for p in R.prims if p.key and p.key[:3] == ('pad', ref, num))
    cands = sorted(((dx * 0.05, dy * 0.05) for dx in range(-30, 31) for dy in range(-30, 31)), key=lambda d: d[0] ** 2 + d[1] ** 2)
    for inside in (True, False):
        for dx, dy in cands:
            px, py = round(x + dx, 3), round(y + dy, 3)
            inpad = pad.bbox[0] + 0.1 <= px <= pad.bbox[2] - 0.1 and pad.bbox[1] + 0.1 <= py <= pad.bbox[3] - 0.1
            if inpad != inside or dx * dx + dy * dy > reach * reach:
                continue
            if any(R.conflict('GND', L, ('circ', (px, py, 0.225)), 0.1) for L in M.CU):
                continue
            if not inside and R.conflict('GND', 'F.Cu', ('seg', (x, y, px, py, 0.2)), 0.1):
                continue
            if not inside:
                R.add_track('GND', 'F.Cu', 0.2, [(x, y), (px, py)])
            R.add_via('GND', px, py)
            return px, py
    return None


def gnd(R, pads):
    """Ground pads that the pours do not reach (KiCad DRC lists them after the refill): a short track to the
    nearest ground via, or a new via and a few mm inside the In1 plane to the next one. If the pad is boxed in,
    a via in the pad (filled and capped, as elsewhere on this board), else a track to any ground pad that is
    not on the list. pads: REF.PAD ..."""
    listed = {tuple(i.split('.')) for i in pads}
    for item in pads:
        ref, num = item.split('.')
        x, y = R.pad(ref, num)
        vias = [p for p in R.prims if p.net == 'GND' and p.kind == 'circ' and not p.hole]     # a via reaches the planes
        if R.route('GND', (x, y), 'net', ['F.Cu', 'In1.Cu'], w=0.25, margin=3, via_cost=4, soft_cost=0, goal=vias,
                   quiet=True) is not None:
            print('  GND', item, 'track to a via')
            continue
        if gnd_via(R, ref, num):
            print('  GND', item, 'via in or beside the pad')
            continue
        good = [p for p in R.prims if p.net == 'GND' and not p.hole and not (p.key and p.key[0] == 'pad' and p.key[1:3] in listed)]
        if R.route('GND', (x, y), 'net', ['F.Cu'], w=0.2, margin=4, soft_cost=0, goal=good, quiet=True) is not None:
            print('  GND', item, 'track to other ground copper')
        else:
            print('  GND', item, 'FAILED')


def tidy(R, reports):
    """After everything is routed: take out the escape stubs and vias nobody used (KiCad lists them as dangling
    in a DRC report made with --severity-all; a second report, made after the first pass, catches what the
    first pass uncovered), and put KL30_MEAS on one inner layer between its two old vias
    (the first try in usb_routes.json dropped a second via 0.36 mm from the old one).
    Only copper of the nets this change touched is removed."""
    import pcbnew
    mine = ('EXP', 'SMARC_SER3', 'SMARC_I2C_GP', 'V1V8', 'V3V3', 'SUP_NRST', 'CARD_', 'V5', 'V12_SW')
    by = {t.m_Uuid.AsString(): t for t in R.board.GetTracks()}
    n = 0
    seen = set()
    for v in [v for r in reports for v in json.load(open(r))['violations']]:
        if v['type'] not in ('track_dangling', 'via_dangling'):
            continue
        t = by.get(v['items'][0]['uuid'])
        if t is None or not t.GetNetname().startswith(mine) or v['items'][0]['uuid'] in seen:
            continue
        seen.add(v['items'][0]['uuid'])
        if t.GetClass() == 'PCB_VIA':
            c = t.GetPosition()
            R.ops['delete'].append({'via': [pcbnew.ToMM(c.x), pcbnew.ToMM(c.y)]})
        else:
            a, e = t.GetStart(), t.GetEnd()
            R.ops['delete'].append({'track': [pcbnew.ToMM(a.x), pcbnew.ToMM(a.y), pcbnew.ToMM(e.x), pcbnew.ToMM(e.y)],
                                    'layer': t.GetLayerName()})
        n += 1
    print(f'  {n} unused stubs and vias removed')
    if any(p.net == 'KL30_MEAS' and p.key and p.key[0] == 'track' and p.key[1] in ('In2.Cu', 'In3.Cu') for p in R.prims):
        a, b = (139.5116, 240.7217), (149.5863, 221.3654)
        extra = [p for p in R.prims if p.net == 'KL30_MEAS' and p.key and p.key[0] == 'via'
                 and min(abs(p.key[1] - q[0]) + abs(p.key[2] - q[1]) for q in (a, b)) > 0.01]
        R.ops['rip'] = [{'net': 'KL30_MEAS', 'layer': 'In2.Cu'}, {'net': 'KL30_MEAS', 'layer': 'In3.Cu'}]
        for p in extra:
            R.ops['delete'].append({'via': [p.key[1], p.key[2]]})
        R.prims = [p for p in R.prims if not (p.net == 'KL30_MEAS' and p.key and (p in extra or p.key[0] == 'track'
                                                                               and p.key[1] in ('In2.Cu', 'In3.Cu')))]
        for L in ('In3.Cu', 'In2.Cu'):
            if R.route('KL30_MEAS', a, b, [L], w=0.3) is not None:
                break
        else:
            sys.exit('KL30_MEAS: no single-layer path')


def interlock(R, x_cut=None):
    """Review fix: the expander pin P00 (U1001 pin 4) no longer sits on the gate node of the four clamp
    transistors. R1033 (100k) is between the two. Pin 4 is boxed in on the top side, so it keeps its stub and
    its via, which change net to EXP_PRSNT_SENSE. That via was also the place where the two halves of the gate
    node met (In2 from Q1003/Q1005, In3 from R1014/Q1004/Q1006/R1015): both let go of it, the In2 track is cut
    back to x_cut and the halves are joined again by a new route. Then R1033 is wired: pad 2 to the old via,
    pad 1 to the gate node. Run after addparts.py has added R1033 (position in layout.ADDED)."""
    x_cut = INTERLOCK_CUT if x_cut is None else x_cut
    G, S = 'EXP_PRSNT_N_I', 'EXP_PRSNT_SENSE'
    px, py = R.pad('U1001', '4')
    vx, vy = 155.87, 192.425                      # the old junction via beside pin 4
    old = {('track', 'F.Cu', px, py, vx, vy), ('via', vx, vy),
           ('track', 'In2.Cu', 166.05, 192.3, 156.0, 192.3), ('track', 'In3.Cu', 155.35, 192.85, 155.7, 192.5),
           # the In3 run that only led up to the old via: it would be a 5 mm dead end now
           ('track', 'In3.Cu', 155.35, 197.85, 155.35, 192.85), ('track', 'In3.Cu', 155.45, 197.95, 155.35, 197.85)}
    hit = [p for p in R.prims if p.net == G and p.key and
           any(p.key[:2] == o[:2] and len(p.key) == len(o) and all(abs(a - b) < 0.011 for a, b in zip(p.key[2:], o[2:]))
               if o[0] == 'track' else p.key[0] == 'via' and abs(p.key[1] - o[1]) + abs(p.key[2] - o[2]) < 0.02
               for o in old)]
    if len(hit) != len(old):
        sys.exit(f'expected the {len(old)} old pieces at U1001 pin 4, found {len(hit)}')
    for p in hit:
        R.prims.remove(p)
        R.ops['delete'].append({'via': list(p.key[1:3])} if p.key[0] == 'via' else {'track': list(p.key[2:6]), 'layer': p.key[1]})
    n0 = len(R.prims)
    R.add_via(S, vx, vy)
    R.add_track(S, 'F.Cu', 0.12, [(px, py), (vx, vy)])
    R.add_track(G, 'In2.Cu', 0.12, [(166.05, 192.3), (x_cut, 192.3)])
    for p in R.prims[n0:]:
        p.new = False
    lay = ['F.Cu', 'In2.Cu', 'In3.Cu', 'B.Cu', 'In1.Cu', 'In4.Cu']
    sig = dict(lcost=[1.0, 1.3, 1.3, 1.2, 3.0, 3.0])        # the two plane layers only if nothing else works
    left = next(c for c in R.components(G) if any(p.key and p.key[:3] == ('pad', 'R1014', '1') for p in c))
    ok = R.route(G, (x_cut, 192.3), 'net', lay, src_layer='In2.Cu', goal=left, margin=6, **sig)
    bad = [] if ok is not None else ['gate node halves']
    bad += R.connect(G, lay, first=('R1014', '1'), refs={'R1033'}, **sig)
    bad += R.connect(S, lay, first=('U1001', '4'), **sig)
    print('stitching vias put back:', R.restitch())
    if bad:
        sys.exit(f'FAILED {bad}')


INTERLOCK_CUT = 159.5      # where the In2 half of the gate node is cut back to (x, on y = 192.3)

PINS = {}
NEW = {'J12'} | {f'{p}{n}' for p in 'URCQD' for n in range(1001, 1040)}
OLD = {'CARD_SCL', 'CARD_SDA', 'CARD_INT_N', 'SUP_NRST'}
# long nets start at the expander pin, so the far end (the strip behind the fingers) is routed to a grown tree
FIRST = {'EXP_PRSNT_N_I': '4', 'EXP_INT_N_I': '5', 'EXP_RST_N_I': '6', 'EXP_MGMT_SCL_I': '13', 'EXP_MGMT_SDA_I': '14'}

if __name__ == '__main__':
    what = sys.argv[1]
    PINS.update({p['ref']: p for p in json.load(open(os.path.join(HERE, '..', 'nova-core', 'parts.json')))}['J12']['pins'])
    R = M.Router(PCB)
    if what == 'gnd':
        gnd(R, sys.argv[2:])
    elif what == 'tidy':
        tidy(R, sys.argv[2:])
    else:
        {'usb': usb, 'fingers': fingers, 'nets': nets, 'interlock': interlock}[what](R)
    R.save(OUT, what)
