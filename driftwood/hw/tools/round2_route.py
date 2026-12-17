#!/usr/bin/python3
"""Route the round-2 additions on the routed Nova Core (2026-12-02): OTG switch and car USB-C (J1301), dongle USB-A
(J1302), UWB module (U1305), CSI-2 input from J11 to the SMARC CSI pins.

Run after addparts.py (sheet 13 parts at the positions in layout.ADDED) and reoutline.py (car notch, UWB keep-out).
Each step reads the board as the step before left it; KiCad DRC (--refill-zones) is the judge:
  /usr/bin/python3 round2_route.py <section>   then   /usr/bin/python3 addtracks.py nova-core round2_routes.json <section>
Sections, in order: prep, csi, usb, nets (then fixes, if any). round2_routes.json is the record of what is on the
board; this script is how it was made.

prep: the SMARC OTG pair (USB0, bottom layer from S68/S69 to J5) is cut at y 235 and taken up to the switch U1301
  (common side); the old bottom-layer run from there to J5 now leaves the switch's port 1 (SVC_USB, J5). J5's
  escape copper (pads, ESD part, the bridge on In3) is copied 92 mm to the right for J1301 (same part, same ESD
  part position). J11: the 100 nF decoupler C904 and its ground copper go out of the way of the CSI via field (C904
  moved, layout.ADDED); the even ground pins 20 and 26 are joined to the odd ground pins across the row gap instead.
csi: five 100-ohm pairs (0.10/0.16) from the SMARC P row (P3-P17) to J11's even row (pins 4-30): fan-out vias south
  of the P row, coupled pairs on the inner layers (mazeroute.pair), a via field south of J11, top stubs into the pads.
usb: the car pair (switch port 2 to J1301, In2) and the dongle pair (hub port 3 to J1302, In3) as 90-ohm pairs.
nets: everything else with the maze router.
"""
import json
import math
import os
import sys

import mazeroute as M
from video2_route import exact, delete, fixed, plen, renet

HERE = os.path.dirname(os.path.abspath(__file__))
PCB = os.path.join(HERE, '..', 'nova-core', 'nova-core.kicad_pcb')
OUT = os.path.join(HERE, 'round2_routes.json')
UW, UGAP = 0.11, 0.13             # USB_90R
UOFF = (UW + UGAP) / 2
CW, CGAP = 0.10, 0.16             # LVDS_100R (CSI)
COFF = (CW + CGAP) / 2
SIG = ['F.Cu', 'B.Cu', 'In3.Cu', 'In2.Cu']
NEW = {f'{p}{n}' for p in 'URCYQDJ' for n in range(1301, 1320)}

# switch U1301 (turned 90): north side S / D+ / D- / OE at y 237.075, south side 1D+ 1D- 2D+ 2D- at y 238.425
MUX_VIA = {'USB0_P': (146.85, 236.15), 'USB0_N': (147.4, 235.65), 'CAR_USB_SEL': (146.05, 236.35),
           'SVC_USB_P': (146.0, 239.4), 'SVC_USB_N': (146.75, 239.4),
           'CAR_USB_P': (147.4, 240.25), 'CAR_USB_N': (148.1, 239.85)}


def prep(R):
    # ---- 0. J5's copper was routed as USB0 (pads re-netted by addparts): it is SVC_USB now; R603's stub is
    #         SVC_VBUS_R (D1301 joins it to USB0_VBUS_DET), the In3 run from its via to the SMARC stays DET ----
    for n_ in ('USB0_P', 'USB0_N'):
        renet(R, exact(R, n_, None, (138.0, 240.0, 143.5, 248.5)), 'SVC_USB_' + n_[-1])
    renet(R, exact(R, 'USB0_VBUS_DET', 'F.Cu', (148.5, 247.5, 149.0, 248.6)), 'SVC_VBUS_R')
    # the rest of the old VBUS-detect run (an In3 line across the whole CSI path) goes; 'nets' routes D1301 -> S37
    delete(R, exact(R, 'USB0_VBUS_DET', None))
    # ---- 2. J1301: J5's escape copper, 92 mm to the right ----
    for n_ in ('SVC_USB_P', 'SVC_USB_N'):
        for p in exact(R, n_, None, (139.5, 241.3, 142.3, 247.7)):
            new = 'CAR_USB_' + n_[-1]
            if p.key[0] == 'via':
                R.add_via(new, p.key[1] + 92.0, p.key[2], 2 * p.geom[2], 0.2)
            else:
                R.add_track(new, p.key[1], p.geom[4], [(p.key[2] + 92.0, p.key[3]), (p.key[4] + 92.0, p.key[5])])
    # ---- 1. OTG pair: cut the old bottom-layer run, new ends to the switch ----
    for n_ in ('USB0_P', 'USB0_N'):
        delete(R, exact(R, n_, 'B.Cu', (141.3, 219.2, 146.0, 243.6), vias=False))
    n0 = len(R.prims)
    R.add_track('USB0_P', 'B.Cu', UW, [(145.48, 219.45), (145.48, 234.78), MUX_VIA['USB0_P']])
    R.add_track('USB0_N', 'B.Cu', UW, [(145.72, 219.35), (145.72, 233.97), MUX_VIA['USB0_N']])
    pads = {n: R.pad('U1301', n) for n in ('1', '2', '3', '4', '7', '8', '9')}
    R.add_track('USB0_P', 'F.Cu', UW, [pads['8'], (146.75, 236.7), MUX_VIA['USB0_P']])
    R.add_track('USB0_N', 'F.Cu', UW, [pads['7'], (147.25, 236.6), (147.4, 236.45), MUX_VIA['USB0_N']])
    R.add_track('CAR_USB_SEL', 'F.Cu', 0.12, [pads['9'], (146.25, 236.75), MUX_VIA['CAR_USB_SEL']])
    R.add_track('SVC_USB_P', 'F.Cu', UW, [pads['1'], (146.25, 238.9), (146.0, 239.15), MUX_VIA['SVC_USB_P']])
    R.add_track('SVC_USB_N', 'F.Cu', UW, [pads['2'], MUX_VIA['SVC_USB_N']])
    R.add_track('CAR_USB_P', 'F.Cu', UW, [pads['3'], (147.25, 238.9), (147.4, 239.05), MUX_VIA['CAR_USB_P']])
    R.add_track('CAR_USB_N', 'F.Cu', UW, [pads['4'], (147.75, 238.85), (148.1, 239.2), MUX_VIA['CAR_USB_N']])
    for n_, v in MUX_VIA.items():
        R.add_via(n_, *v)
    # port 1 (J5): bottom layer from the switch vias to the old run's ends beside the ESD part
    R.add_track('SVC_USB_P', 'B.Cu', UW, [MUX_VIA['SVC_USB_P'], (142.22, 243.18), (141.45, 243.18)])
    R.add_track('SVC_USB_N', 'B.Cu', UW, [MUX_VIA['SVC_USB_N'], (142.73, 243.42), (141.55, 243.42)])
    # from the copied bottom-layer ends (233.45/233.55) east to a via pair, up to In2
    R.add_track('CAR_USB_P', 'B.Cu', UW, [(233.45, 243.18), (234.6, 243.18), (235.0, 242.78)])
    R.add_track('CAR_USB_N', 'B.Cu', UW, [(233.55, 243.42), (235.58, 243.42), (235.7, 243.3)])
    R.add_via('CAR_USB_P', 235.0, 242.78); R.add_via('CAR_USB_N', 235.7, 243.3)
    # ---- 3. J11: C904's old copper out, even ground pins 20/26 across to the odd row ----
    gone = []
    for p in R.prims:
        if p.net in ('GND', 'V3V3M') and p.key and p.key[0] in ('track', 'via'):
            pts = [(p.key[1], p.key[2])] if p.key[0] == 'via' else [(p.key[2], p.key[3]), (p.key[4], p.key[5])]
            if p.key[0] == 'track' and p.key[1] != 'F.Cu':
                continue
            if all(171.3 < x < 174.8 and 179.9 < y < 182.0 for x, y in pts):
                gone.append(p)
    print('  J11 south: removed', [(p.net, p.key) for p in gone])
    delete(R, gone)
    # the In1 V3V3M track that ran through C904's via: out (the router joins V3V3M again in 'nets')
    delete(R, [p for p in exact(R, 'V3V3M', 'In1.Cu', vias=False)
               if any(169.7 < x < 177.0 and 179.7 < y < 184.3 for x, y in ((p.key[2], p.key[3]), (p.key[4], p.key[5])))])
    # In3 SMARC_PWRBTN_N and In4 VID_SEL pass through the field: their pieces there go (rejoined in 'nets')
    delete(R, [p for p in exact(R, 'SMARC_PWRBTN_N', 'In3.Cu', vias=False)
               if any(172.5 < x < 175.0 and 177.5 < y < 183.5 for x, y in ((p.key[2], p.key[3]), (p.key[4], p.key[5])))])
    delete(R, [p for p in exact(R, 'VID_SEL', 'In4.Cu', vias=False)
               if any(172.5 < x < 177.0 and 179.5 < y < 181.5 for x, y in ((p.key[2], p.key[3]), (p.key[4], p.key[5])))])
    n1 = len(R.prims)
    for x in (171.8, 173.0):
        R.add_track('GND', 'F.Cu', 0.2, [(x, 179.2805), (x, 176.5705)])
    fixed(R, n0)
    print('stitching vias put back:', R.restitch())


# ---------------------------------------------------------------------------------------------------------------
# CSI: SMARC P row -> J11 even row. Same order at both ends (CLK, D0..D3 west to east, P west). South of J11 there is
# room for the via field but not for leaving it (U1002 and the expansion switches sit there on every layer), so the
# pairs leave the field northwards and run west under J11's even row on the inner layers, two per layer (the west
# pair of a layer on the south lane), to ports at x = 165.5; from there the maze router takes them to the SMARC.
LANES = ['CK', '0', '1', '2', '3']
SMARC_PINS = {'CK': ('P3', 'P4'), '0': ('P7', 'P8'), '1': ('P10', 'P11'), '2': ('P13', 'P14'), '3': ('P16', 'P17')}
J11_PINS = {'CK': ('4', '6'), '0': ('10', '12'), '1': ('16', '18'), '2': ('22', '24'), '3': ('28', '30')}   # (P, N)
CSI_LAYER = {'CK': 'In2.Cu', '1': 'In3.Cu', '3': 'In3.Cu', '0': 'In2.Cu', '2': 'In2.Cu'}
LANE_Y = {'CK': 179.9, '1': 179.2, '3': 178.5, '0': 179.2, '2': 178.5}
J11_PORT_X = 165.5
J11_VP_Y, J11_VN_Y = 180.65, 181.25            # via rows south of J11's even row (P west-up, N east-down)
SM_VP_Y, SM_VN_Y = 167.05, 167.75              # via rows south of the SMARC P row (P west-up, N east-down)
SM_PORT_Y = 168.6
SM_GND = ('P2', 'P9', 'P15', 'P18')            # ground pins between the pairs: their vias go north of the row
# signal nets near the lanes that may be ripped up for them (re-routed in 'nets'); never power
RIPPABLE = {'SMARC_TX_SUP', 'SUP_TX_SMARC', 'EXP_RST_N_I', 'EXP_GP_SDA_I', 'NRF_CON_RX', 'NRF_CON_TX',
            'SMARC_SER2_RX', 'SMARC_SER2_TX', 'EXP_UART_RX_I', 'EXP_MGMT_SCL_I', 'EXP_MGMT_SDA_I', 'EXP_INT_N_I',
            'EXP_PRSNT_N_I', 'SMARC_SER3_TX', 'SMARC_SER3_RX', 'EN_WWAN', 'SMARC_RST_N'}
REF = {'In3.Cu': ['In4.Cu'], 'In2.Cu': ['In1.Cu'], 'B.Cu': ['In4.Cu'], 'F.Cu': ['In1.Cu']}


def cnet(l, s):
    return f'CSI_{l}_{s}'


def csi_ends(R):
    """Fan-out copper at both ends (top stubs, vias, inner-layer stubs to the ports). Returns the ports and the
    copper of each lane (for the lengths)."""
    out = {}
    for l in LANES:
        L = CSI_LAYER[l]
        pp, pn = R.pad('J4', SMARC_PINS[l][0]), R.pad('J4', SMARC_PINS[l][1])
        xc = round((pp[0] + pn[0]) / 2, 2)
        svp, svn = (xc - 0.25, SM_VP_Y), (xc + 0.25, SM_VN_Y)
        jp, jn = R.pad('J11', J11_PINS[l][0]), R.pad('J11', J11_PINS[l][1])
        xj = round((jp[0] + jn[0]) / 2, 2)
        jvp, jvn = (xj - 0.3, J11_VP_Y), (xj + 0.3, J11_VN_Y)
        segs = {'P': [], 'N': []}

        def t(s, layer, pts):
            R.add_track(cnet(l, s), layer, CW, pts)
            segs[s].append(pts)
        t('P', 'F.Cu', [pp, svp]); t('N', 'F.Cu', [pn, svn])
        t('P', 'F.Cu', [jp, (jp[0], 179.95), jvp]); t('N', 'F.Cu', [jn, (jn[0], 180.3), (jvn[0], 180.6), jvn])
        for s, v in (('P', svp), ('N', svn), ('P', jvp), ('N', jvn)):
            R.add_via(cnet(l, s), *v)
        # SMARC: vias -> port (xc, SM_PORT_Y) heading south (P west)
        t('P', L, [svp, (xc - COFF, svp[1] + 0.25 - COFF), (xc - COFF, SM_PORT_Y)])
        t('N', L, [svn, (xc + COFF, svn[1] + 0.25 - COFF), (xc + COFF, SM_PORT_Y)])
        # J11: port (J11_PORT_X, lane) heading east, along the lane, south into the vias (P south, then west)
        y = LANE_Y[l]
        c = min(0.5, 180.3 - y - 0.1)
        cl = [(J11_PORT_X, y), (xj - c, y), (xj, y + c), (xj, 180.3)]
        P, N = M.offset(cl, COFF), M.offset(cl, -COFF)
        P = M.simplify(P + [(xj - COFF, 180.48), jvp])
        N = M.simplify(N + [(xj + COFF, 181.08), jvn])
        t('P', L, P); t('N', L, N)
        out[l] = ((xc, SM_PORT_Y, 2), (J11_PORT_X, y, 0), segs)
    return out


def csi(R):
    # the P-row ground pins' stubs and vias south of the row go (the CSI vias take that strip); new vias north
    dead = []
    for pin in SM_GND:
        x = R.pad('J4', pin)[0]
        for p in exact(R, 'GND', None, (x - 0.5, 165.4, x + 0.9, 168.2)):
            if p.key[0] == 'via' or p.key[1] == 'F.Cu':
                dead.append(p)
    # C501/C503 extra ground vias in front of the CK and D2 ports (C501 gets one below its pad instead), and J11
    # pin 2's via under the lanes (pin 2 is joined to pin 1 across the row gap instead)
    dead += [p for p in exact(R, 'GND', None, (107.9, 167.8, 109.2, 169.1))]
    dead += [p for p in exact(R, 'GND', None, (112.6, 168.7, 113.95, 169.3))]
    dead += [p for p in exact(R, 'GND', None, (168.1, 179.5, 168.5, 180.1))]
    # even ground pins 8 and 14: their own vias under the lanes go, they join the odd pins' vias in the row gap
    dead += [p for p in exact(R, 'GND', None, (168.9, 177.9, 170.95, 179.4)) if p.key[0] == 'via' or
             (p.key[1] == 'F.Cu' and min(p.key[3], p.key[5]) > 177.8)]
    print('  ground copper removed:', [p.key for p in dead])
    delete(R, dead)
    n0 = len(R.prims)
    for pin in SM_GND:
        x, y = R.pad('J4', pin)
        R.add_track('GND', 'F.Cu', 0.25, [(x, y), (x, 163.75)])
        R.add_via('GND', x, 163.75)
    R.add_track('GND', 'F.Cu', 0.3, [(107.95, 169.0), (107.6, 169.35), (107.6, 170.4)])
    R.add_via('GND', 107.6, 170.4)
    R.add_track('GND', 'F.Cu', 0.2, [R.pad('J11', '8'), (169.4, 177.8), (169.27, 177.53)])
    R.add_track('GND', 'F.Cu', 0.2, [R.pad('J11', '14'), (170.6, 178.0), (170.32, 177.68)])
    R.add_track('GND', 'F.Cu', 0.2, [R.pad('J11', '2'), R.pad('J11', '1')])
    # EXP_3V3's In2 diagonal from (141.4, 173.85) to (152.05, 184.5) is a wall across every In2 lane (its north end
    # only leaves room for one pair to turn round it): it hops over the lanes on B.Cu, between the USB0 pair and
    # EXP_INT_N_I there
    delete(R, [p for p in exact(R, 'EXP_3V3', 'In2.Cu', (141.3, 173.8, 152.1, 184.6), vias=False)
               if (p.key[2], p.key[3], p.key[4], p.key[5]) == (141.4, 173.85, 152.05, 184.5)])
    d1, d2 = (143.1, 177.75), (143.1, 180.85)
    R.add_track('EXP_3V3', 'B.Cu', 0.4, [d1, d2])
    R.add_via('EXP_3V3', *d1, d=0.5, drill=0.25)
    R.add_via('EXP_3V3', *d2, d=0.5, drill=0.25)
    R.block((141.0, 178.1, 166.0, 180.6), ['In2.Cu'], 'csi_corr')      # the lanes' corridor stays free
    R.block((143.6, 178.1, 166.0, 181.6), ['In2.Cu'], 'csi_corr')
    R.route('EXP_3V3', (141.4, 173.85), d1, ['In2.Cu'], w=0.4, win=(138.0, 171.0, 147.0, 179.0))
    R.route('EXP_3V3', d2, (152.05, 184.5), ['In2.Cu'], w=0.4, win=(140.0, 178.0, 155.0, 187.0))
    R.unblock('csi_corr')
    ends = csi_ends(R)
    fixed(R, n0)
    lens = {}
    ripped = []
    # In2: the strip between the SMARC row and the V1V8 via at (120.5, 169.4) would let a pair run along the row
    # and shut the other In2 ports in; the In2 lanes go south first, under the V1V8 track's east end
    for l in ['3', '1', '2', '0', 'CK']:  # ORDER
        R.unblock('csi_in2')
        if l in ('CK', '0'):
            R.block((119.0, 168.2, 122.0, 170.5), ['In2.Cu'], 'csi_in2')
        if l == '0':        # D0 through the north half of the gap at the hop (CK takes the south half)
            R.block((141.5, 179.75, 145.0, 181.2), ['In2.Cu'], 'csi_in2')
        if l == '2':        # D2 takes the strip north of the V1V8 via; the gap at the EXP_3V3 hop is for D0 and CK
            R.block((142.4, 177.4, 143.8, 181.2), ['In2.Cu'], 'csi_in2')
        a, b, segs = ends[l]
        L = CSI_LAYER[l]
        r = None
        for clear, ref in ((0.2, REF[L]), (0.15, REF[L]), (0.15, ()), ('rip', REF[L]), ('rip', ())):
            if clear == 'rip':
                # the pair may run over these signal nets' copper (at a cost); the nets it touches are ripped
                # whole and re-routed in the 'nets' section
                for p in R.prims:
                    if p.net in RIPPABLE and p.key and p.key[0] in ('track', 'via'):
                        p.soft = True
                r = R.pair(cnet(l, 'P'), cnet(l, 'N'), L, a, b, CW, CGAP, win=(104.0, 168.2, 166.0, 200.0),
                           clear=0.15, ref_layers=ref, p_left=False, soft_cost=40)
                for p in R.prims:
                    if p.net in RIPPABLE:
                        p.soft = False
                if r:
                    hit = set()
                    for line in r[:2]:
                        for q, e in zip(line, line[1:]):
                            for net in (cnet(l, 'P'), cnet(l, 'N')):
                                while True:
                                    h = R.conflict(net, L, ('seg', (q[0], q[1], e[0], e[1], CW)), 0.15)
                                    if not h or h[0] not in RIPPABLE:
                                        break
                                    hit.add(h[0])
                                    R.rip([h[0]])
                    print(f'  CSI_{l}: ripped {sorted(hit)}')
                    ripped += sorted(hit)
            else:
                r = R.pair(cnet(l, 'P'), cnet(l, 'N'), L, a, b, CW, CGAP, win=(104.0, 168.2, 166.0, 200.0),
                           clear=clear, ref_layers=ref, p_left=False, soft_cost=2)
            if r:
                break
        if r is None:
            print(f'CSI lane {l}: no path')
            continue
        segs['P'].append(r[0]); segs['N'].append(r[1])
        lens[l] = (round(sum(plen(x) for x in segs['P']), 3), round(sum(plen(x) for x in segs['N']), 3))
        print(f'  CSI_{l}: P {lens[l][0]:.2f} mm, N {lens[l][1]:.2f} mm')
    R.unblock('csi_in2')
    print('stitching vias put back:', R.restitch())
    # a put-back via next to the moved C501 via (hole to hole)
    delete(R, [p for p in exact(R, 'GND', None, (107.3, 170.1, 108.0, 170.8), tracks=False)
               if (p.key[1], p.key[2]) != (107.6, 170.4)])
    json.dump(ripped, open(os.path.join(HERE, 'round2_ripped.json'), 'w'))
    json.dump(lens, open(os.path.join(HERE, '..', 'nova-core', 'csi_lengths.json'), 'w'), indent=1)


# ---------------------------------------------------------------------------------------------------------------
# USB: the car pair (mux U1301 -> J1301, In2 under the In1 ground) and the dongle pair (hub U1205 port 3 -> U1303 /
# J1302, In3 over the In4 ground). Both are coupled 0.11 / 0.13 mm (90 ohm), one via per line at each end.
def usb_report(name, segs):
    tot = {k: round(sum(plen(x) for x in v), 3) for k, v in segs.items()}
    print(f'  {name}: P {tot["P"]:.2f} mm, N {tot["N"]:.2f} mm, difference {abs(tot["P"] - tot["N"]):.2f} mm')
    return tot


def usb(R):
    lens = {}
    UOFF = (UW + UGAP) / 2
    # car: the mux-end vias (P 147.4/240.25 west, N 148.1/239.85 east) and the J1301-end vias (P 235.0/242.78
    # west, N 235.7/243.3 east): the pair leaves the mux heading south and arrives at J1301 heading south, P west
    P, N = 'CAR_USB_P', 'CAR_USB_N'
    segs = {'P': [[(147.4, 239.05), (147.4, 240.25)], [(232.75, 246.555), (232.75, 247.108)]],
            'N': [[(148.1, 239.2), (148.1, 239.85)], [(233.25, 246.555)]]}
    a, b = (147.8, 241.8, 2), (235.4, 241.6, 2)
    sp = [(147.4, 240.25), (147.68, 240.53), (147.68, 241.8)]
    sn = [(148.1, 239.85), (147.92, 240.03), (147.92, 241.8)]
    ep = [(235.28, 241.6), (235.28, 242.5), (235.0, 242.78)]
    en = [(235.52, 241.6), (235.52, 243.12), (235.7, 243.3)]
    for net, pts in ((P, sp), (N, sn), (P, ep), (N, en)):
        R.add_track(net, 'In2.Cu', UW, pts)
    segs['P'] += [sp, ep]; segs['N'] += [sn, en]
    r = None
    # (the QMEAS_D track on In1 runs diagonally under the mux end: the pair crosses it once, at right angles)
    for clear, ref in ((0.2, ['In1.Cu']), (0.15, ['In1.Cu']), (0.2, [])):
        r = R.pair(P, N, 'In2.Cu', a, b, UW, UGAP, win=(144.0, 226.0, 240.0, 250.0), clear=clear,
                   ref_layers=ref, p_left=False, soft_cost=2)
        if r:
            break
    if r:
        segs['P'].append(r[0]); segs['N'].append(r[1])
        lens['car'] = usb_report('car', segs)
    # dongle: hub pins 5 (N) / 6 (P) south side -> vias -> In3 pair heading east -> ... -> U1303 -> J1302
    P, N = 'DONGLE_USB_P', 'DONGLE_USB_N'
    hp, hn = R.pad('U1205', '6'), R.pad('U1205', '5')
    hvp, hvn = (110.05, 111.9), (109.2, 112.25)
    a = (111.0, 112.2, 0)                      # heading east on In3, P north (left)
    sp = [hp, hvp]
    sn = [hn, (hn[0], 111.6), (hvn[0], 111.95), hvn]
    bp = [hvp, (110.18, a[1] - UOFF), (a[0], a[1] - UOFF)]
    bn = [hvn, (109.27, a[1] + UOFF), (a[0], a[1] + UOFF)]
    # U1303 is a flow-through part: I/O1 (P) runs along its top row (pin 1 west, pin 6 east), I/O2 (N) along its
    # bottom row (3 west, 4 east). The pair arrives from the west heading east (P north), goes through the part on
    # F.Cu and turns south to J1302 (P outside, N crossing over in front of the connector's GND pin 7).
    jvp, jvn = (246.4, 237.4), (246.4, 238.6)
    b = (245.8, 238.0, 0)
    ep = [(b[0], b[1] - UOFF), (246.1, b[1] - UOFF), (246.4, 237.58), jvp]
    en = [(b[0], b[1] + UOFF), (246.1, b[1] + UOFF), (246.4, 238.42), jvn]
    fp = [jvp, (246.75, 237.05), R.pad('U1303', '1')]
    fn = [jvn, (246.75, 238.95), R.pad('U1303', '3')]
    cp = [R.pad('U1303', '6'), (250.4, 237.05), (250.9, 237.55), (250.9, 240.7), (249.5, 241.4), R.pad('J1302', '3')]
    cn = [R.pad('U1303', '4'), (249.9, 239.21), (249.9, 240.4), (247.5, 240.4), R.pad('J1302', '2')]
    for net, L, pts in ((P, 'F.Cu', sp), (N, 'F.Cu', sn), (P, 'In3.Cu', bp), (N, 'In3.Cu', bn), (P, 'In3.Cu', ep),
                        (N, 'In3.Cu', en), (P, 'F.Cu', fp), (N, 'F.Cu', fn), (P, 'F.Cu', cp), (N, 'F.Cu', cn)):
        R.add_track(net, L, UW, pts)
    for net, v in ((P, hvp), (N, hvn), (P, jvp), (N, jvn)):
        R.add_via(net, *v)
    segs = {'P': [sp, bp, ep, fp, cp], 'N': [sn, bn, en, fn, cn]}
    r = None
    for clear in (0.2, 0.15):
        r = R.pair(P, N, 'In3.Cu', a, b, UW, UGAP, win=(100.0, 105.0, 258.0, 246.0), clear=clear,
                   ref_layers=['In4.Cu'], p_left=True, soft_cost=2)
        if r:
            break
    if r:
        segs['P'].append(r[0]); segs['N'].append(r[1])
        lens['dongle'] = usb_report('dongle (hub to J1302)', segs)
    print('stitching vias put back:', R.restitch())
    json.dump(lens, open(os.path.join(HERE, '..', 'nova-core', 'usb_lengths.json'), 'w'), indent=1)


# ---------------------------------------------------------------------------------------------------------------
# Everything else: the round-2 parts' nets, the two nets the CSI pairs ripped, and the pieces prep cut.
NETS = [
    # (net, width, layers)
    ('DONGLE_VBUS', 0.6, ['F.Cu', 'In2.Cu', 'In3.Cu']),
    ('V5', 0.6, ['F.Cu', 'In2.Cu', 'In3.Cu', 'B.Cu']),
    ('CAR_VBUS', 0.3, ['F.Cu', 'In2.Cu', 'In3.Cu']),
    ('V3V3_AON', 0.3, ['F.Cu', 'In2.Cu', 'In3.Cu', 'B.Cu']),
    ('V3V3M', 0.3, ['F.Cu', 'In2.Cu', 'In3.Cu', 'B.Cu']),
]
SIGNALS = ['DONGLE_ILIM', 'DONGLE_EN', 'DONGLE_FLT_N', 'CAR_CC1', 'CAR_CC2', 'CAR_VBUS_SNS', 'CAR_VBUS_R',
           'SVC_VBUS_R', 'USB0_VBUS_DET', 'CAR_USB_SEL', 'UWB_IRQ', 'UWB_RST_N', 'UWB_SWDIO', 'UWB_SWCLK',
           'CARD_SCL', 'CARD_SDA', 'SMARC_PWRBTN_N', 'VID_SEL', 'WAKE2_IN']


def nets(R):
    ripped = json.load(open(os.path.join(HERE, 'round2_ripped.json')))
    fails = {}
    n0 = len(R.prims)
    # R1312 (1k) between J13 pin 78 (WAKE2_ON) and U1201 IN / R1203 (now WAKE2_IN): the old track through its pads
    # is cut and the U1201 side becomes WAKE2_IN
    delete(R, [p for p in exact(R, 'WAKE2_ON', 'F.Cu', (261.3, 109.2, 261.5, 111.4), vias=False)])
    R.add_track('WAKE2_ON', 'F.Cu', 0.12, [(261.4, 109.281), R.pad('R1312', '1')])
    R.add_track('WAKE2_IN', 'F.Cu', 0.12, [R.pad('R1312', '2'), (261.4, 111.3)])
    renet(R, exact(R, 'WAKE2_ON', 'F.Cu', (260.4, 111.2, 261.5, 113.1), vias=False), 'WAKE2_IN')
    # V3V3M: the 0.5 mm In1 feed from U102 to J11 lost its east end with the old C904 (prep): put the long run
    # back; connect() then joins it to J11 pin 50 / C904
    R.add_track('V3V3M', 'In1.Cu', 0.5, [(144.788, 184.245), (169.814, 184.245)])
    # VID_SEL: the In4 run from the J11 pin-53 via to the supervisor side went under the CSI via field; it now
    # goes round its east end
    R.block((150.0, 176.0, 175.2, 182.0), ['In4.Cu'], 'vidsel')
    R.route('VID_SEL', (178.347, 178.623), (160.845, 193.508), ['In4.Cu'], w=0.12, win=(158.0, 176.0, 182.0, 197.0))
    R.unblock('vidsel')
    # V3V3M: the east end of that feed climbs to the J11 pin-50 via between the CSI vias
    R.route('V3V3M', (169.814, 184.245), (177.866, 178.643), ['In1.Cu'], w=0.4, win=(167.0, 176.0, 180.0, 187.0))
    # SUP_TX_SMARC (ripped by csi): pin-18 via as before, then B.Cu south to U201 pin 45
    R.add_track('SUP_TX_SMARC', 'F.Cu', 0.12, [R.pad('U501', '18'), (153.938, 175.439)])
    R.add_via('SUP_TX_SMARC', 153.938, 175.439)
    R.route('SUP_TX_SMARC', (153.938, 175.439), R.pad('U201', '45'), ['B.Cu', 'F.Cu'], src_layer='B.Cu',
            win=(150.0, 174.0, 160.0, 214.0))
    fixed(R, n0)
    for net, w, layers in NETS:
        f = R.connect(net, layers, w=w, via=(0.6, 0.3) if w >= 0.5 else (0.45, 0.2), margin=6.0)
        if f:
            fails[net] = f
    for net in SIGNALS + ripped:
        f = R.connect(net, ['F.Cu', 'In2.Cu', 'In3.Cu', 'B.Cu'], w=0.12, margin=6.0)
        if f:
            fails[net] = f
    for net in list(fails):            # a wider window for what did not make it
        w = next((x[1] for x in NETS if x[0] == net), 0.12)
        f = R.connect(net, ['F.Cu', 'In2.Cu', 'In3.Cu', 'B.Cu'], w=w, margin=15.0)
        if not f:
            del fails[net]
    print('FAILED:', fails)
    print('stitching vias put back:', R.restitch())


def fix(R):
    """After nets: R1312 moved off the J13 / R1203 courtyards, SUP_TX_SMARC dropped to F.Cu at U201,
    the USBLC6 flow-through pins tied under the part."""
    n0 = len(R.prims)
    delete(R, [p for p in exact(R, 'WAKE2_ON', 'F.Cu', (261.3, 109.2, 261.5, 110.2), vias=False)])
    delete(R, [p for p in exact(R, 'WAKE2_IN', 'F.Cu', (260.75, 111.1, 261.45, 111.95), vias=False)])
    R.add_track('WAKE2_ON', 'F.Cu', 0.12, [(261.4, 109.281), (261.4, 110.6), (262.09, 111.29), R.pad('R1312', '1')])
    R.add_track('WAKE2_IN', 'F.Cu', 0.12, [R.pad('R1312', '2'), (263.11, 112.25), (261.07, 112.25),
                                          R.pad('R1203', '1')])
    delete(R, [p for p in exact(R, 'SUP_TX_SMARC', 'B.Cu', (156.6, 205.0, 157.8, 212.6), vias=False)])
    # the pin-45 escape of the first layout (via above Q103, F.Cu round its pin 3)
    R.add_track('SUP_TX_SMARC', 'B.Cu', 0.12, [(156.7, 205.1), (156.7, 207.82), (156.884, 208.004)])
    R.add_via('SUP_TX_SMARC', 156.884, 208.004)
    R.add_track('SUP_TX_SMARC', 'F.Cu', 0.12, [(156.884, 208.004), (157.958, 208.004), (158.353, 208.399),
                                              (158.353, 209.651), (156.75, 211.254), R.pad('U201', '45')])
    # USBLC6 U1303: pins 1/6 and 3/4 are the same line inside the part; tie them under the body. The VBUS tap
    # (pin 5) that ran between the pin rows now drops through a via in the middle of the part to B.Cu
    delete(R, [p for p in exact(R, 'DONGLE_VBUS', 'F.Cu', (248.1, 237.6, 249.7, 239.75), vias=False)])
    R.add_track('DONGLE_VBUS', 'F.Cu', 0.3, [R.pad('U1303', '5'), (248.5, 238.0)])
    R.add_via('DONGLE_VBUS', 248.5, 238.0)
    R.add_via('DONGLE_VBUS', 248.15, 239.7)
    R.add_track('DONGLE_VBUS', 'B.Cu', 0.3, [(248.5, 238.0), (248.15, 238.35), (248.15, 239.7)])
    R.add_track('DONGLE_USB_P', 'F.Cu', 0.11, [R.pad('U1303', '1'), R.pad('U1303', '6')])
    R.add_track('DONGLE_USB_N', 'F.Cu', 0.11, [R.pad('U1303', '3'), R.pad('U1303', '4')])
    fixed(R, n0)


def fix2(R):
    """DONGLE_EN had wrapped round the ground end of R1309: route it under the part instead, then ground R1309."""
    import expansion_route as E
    n0 = len(R.prims)
    delete(R, [p for p in exact(R, 'DONGLE_EN', 'F.Cu', (240.4, 231.9, 241.8, 236.5), vias=False)])
    E.gnd(R, ['R1309.2'])
    print('EN', R.route('DONGLE_EN', R.pad('R1309', '1'), R.pad('U1304', '3'), ['F.Cu', 'B.Cu', 'In2.Cu'],
                        win=(236.0, 229.0, 246.0, 240.0), dst_layer='F.Cu'))
    fixed(R, n0)


def fix3(R):
    """DWM3001C lands lengthened to the data sheet pattern (2026-12-02 review): clear the copper they now reach and
    keep top-side copper out from under the module body."""
    n0 = len(R.prims)
    # UWB_RST_N: via off pad 46, now west of pad 47
    delete(R, [p for p in exact(R, 'UWB_RST_N', None, (267.5, 243.9, 268.3, 244.6))])
    delete(R, [p for p in exact(R, 'UWB_RST_N', 'In3.Cu', (267.9, 244.1, 291.0, 244.3), vias=False)])
    R.add_via('UWB_RST_N', 265.0, 244.55)
    R.add_track('UWB_RST_N', 'F.Cu', 0.12, [(265.0, 244.55), (266.45, 244.55)])
    R.add_track('UWB_RST_N', 'In3.Cu', 0.12, [(265.0, 244.55), (265.6, 245.15), (290.0, 245.15), (290.95, 244.2)])
    # V3V3_AON: the feed under the module and the pieces now touching pads 11 and 13
    for seg in ((273.5, 234.55, 267.8, 228.85), (286.05, 234.55, 273.5, 234.55), (289.0, 235.3, 287.4, 235.3),
                (287.4, 235.3, 286.75, 234.65), (288.5, 232.7, 286.75, 234.45), (288.5, 232.25, 288.5, 232.7),
                (288.52, 232.25, 288.5, 232.25), (289.0, 235.275, 289.0, 235.3)):
        delete(R, [p for p in R.prims if p.net == 'V3V3_AON' and p.key and p.key[0] == 'track' and
                   all(abs(a - b) < 0.01 for a, b in zip(p.key[2:6], seg))])
    R.block((265.4, 227.2, 287.6, 246.0), ['F.Cu'], 'dwm')
    R.block((268.5, 229.9, 284.5, 246.0), M.CU, 'dwmv')
    f = R.connect('V3V3_AON', ['F.Cu', 'In2.Cu', 'In3.Cu', 'B.Cu'], w=0.3, margin=8.0)
    print('V3V3_AON', f)
    R.unblock('dwm'); R.unblock('dwmv')
    fixed(R, n0)


def fix4(R):
    """fix3 follow-up: no via in the DWM3001C VDD land, UWB_RST_N clear of pad 46, stubs trimmed."""
    n0 = len(R.prims)

    def seg(net, layer, *xy):
        delete(R, [p for p in R.prims if p.net == net and p.key and p.key[0] == 'track' and p.key[1] == layer and
                   all(abs(a - b) < 0.01 for a, b in zip(p.key[2:6], xy))])
    delete(R, [p for p in exact(R, 'V3V3_AON', None, (285.8, 234.4, 286.0, 234.7), tracks=False)])
    seg('V3V3_AON', 'In3.Cu', 285.9, 234.55, 285.9, 230.95)
    R.add_track('V3V3_AON', 'In3.Cu', 0.3, [(286.0, 232.25), (285.9, 232.15), (285.9, 230.95)])
    R.add_track('V3V3_AON', 'F.Cu', 0.3, [R.pad('U1305', '12'), (288.2, 234.55)])
    seg('V3V3_AON', 'F.Cu', 267.8, 228.85, 247.1, 228.85)
    R.add_track('V3V3_AON', 'F.Cu', 0.3, [(265.15, 228.85), (247.1, 228.85)])
    R.add_track('V3V3_AON', 'F.Cu', 0.3, [(265.15, 228.85), (265.15, 228.95)])
    seg('V3V3_AON', 'F.Cu', 287.9, 242.25, 287.9, 235.4)
    seg('V3V3_AON', 'F.Cu', 289.05, 243.4, 287.9, 242.25)
    seg('UWB_RST_N', 'F.Cu', 266.45, 244.55, 251.25, 229.35)
    R.block((265.4, 227.2, 287.6, 246.0), ['F.Cu'], 'dwm')
    print('RST', R.route('UWB_RST_N', (265.0, 244.55), (251.25, 229.35), ['F.Cu', 'In3.Cu'], src_layer='F.Cu',
                         dst_layer='F.Cu', win=(246.0, 225.0, 268.0, 248.0)))
    R.unblock('dwm')
    fixed(R, n0)


def fix5(R):
    """U1306: USBLC6 on the car port CC lines (2026-12-02 review)."""
    import expansion_route as E
    n0 = len(R.prims)
    R.add_track('CAR_CC1', 'F.Cu', 0.12, [R.pad('U1306', '1'), R.pad('U1306', '6')])
    R.add_track('CAR_CC2', 'F.Cu', 0.12, [R.pad('U1306', '3'), R.pad('U1306', '4')])
    E.gnd(R, ['U1306.2'])
    for net, w in (('CAR_CC1', 0.12), ('CAR_CC2', 0.12), ('CAR_VBUS', 0.3)):
        print(net, R.connect(net, ['F.Cu', 'In2.Cu', 'In3.Cu', 'B.Cu'], w=w, margin=6.0))
    fixed(R, n0)


def atecc(R):
    """U1307 ATECC608B + C1309 on the supervisor I2C root bus (Nova Key, 2026-12-02)."""
    import expansion_route as E
    n0 = len(R.prims)
    E.gnd(R, ['U1307.4', 'C1309.2'])
    R.add_track('V3V3_AON', 'F.Cu', 0.3, [R.pad('U1307', '8'), R.pad('C1309', '1')])
    for net, w in (('CARD_SCL', 0.12), ('CARD_SDA', 0.12), ('V3V3_AON', 0.3)):
        print(net, R.connect(net, ['F.Cu', 'In2.Cu', 'In3.Cu', 'B.Cu'], w=w, margin=8.0))
    fixed(R, n0)


if __name__ == '__main__':
    what = sys.argv[1]
    R = M.Router(PCB)
    if what == 'gnd':
        import expansion_route as E
        E.gnd(R, sys.argv[2:])
    else:
        {'prep': prep, 'csi': csi, 'usb': usb, 'nets': nets, 'fix': fix, 'fix2': fix2, 'fix3': fix3, 'fix4': fix4, 'fix5': fix5, 'atecc': atecc}[what](R)
    R.save(OUT, what)
