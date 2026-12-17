#!/usr/bin/python3
"""Build video-card.kicad_pcb from hw/video-card/parts.json: outline, rules, placement, planes.

Run with the system Python that has KiCad's pcbnew module: /usr/bin/python3 card_layout.py
The card is drawn in the Nova Core's own coordinates: J1 (card underside) sits exactly over the Nova Core's
J11, so the two boards can be checked against each other directly. Reuses the helpers in layout.py.
"""
import json
import math
import os

import pcbnew

import layout as L

HERE = os.path.dirname(os.path.abspath(__file__))
PROJ = os.path.join(HERE, '..', 'video-card')
MM = pcbnew.FromMM

L.BOARD = (146.0, 170.0, 218.0, 226.0)          # 72 x 56 mm; clear of the SIM holder J7 and the U.FL J8/J9
L.CLASSES = {
    'Default': (0.12, 0.1, 0.45, 0.2, None),
    'Power': (0.4, 0.1, 0.6, 0.3, None),
    'LVDS_100R': (0.10, 0.1, 0.45, 0.2, (0.10, 0.16)),    # FPD-Link III and MIPI DSI pairs
    'USB_90R': (0.11, 0.1, 0.45, 0.2, (0.11, 0.13)),
    # the display wake wire and its 12 V feed: up to 16 V, about 45 V in a clamped transient (as on the Nova Core)
    'Wake12V': (0.25, 0.15, 0.45, 0.2, None),
}
L.PATTERNS = [('GND', 'Power'), ('V5', 'Power'), ('V3V3', 'Power'), ('V1V8', 'Power'), ('V1V2', 'Power'),
              ('V1V1', 'Power'), ('*_L0P', 'LVDS_100R'), ('*_L0N', 'LVDS_100R'), ('*_L1P', 'LVDS_100R'),
              ('*_L1N', 'LVDS_100R'), ('DES_RIN*', 'LVDS_100R'), ('SER_DOUT*', 'LVDS_100R'),
              ('DSI*', 'LVDS_100R'), ('CSI_*', 'LVDS_100R'), ('USB_VID_*', 'USB_90R'), ('WAKE_12V', 'Wake12V'), ('TAP_A', 'Wake12V')]
POWER = {'GND', 'V5', 'V3V3', 'V1V8', 'V1V2', 'V1V1'}
X1, Y1, X2, Y2 = L.BOARD
HSD_EDGE = 9.4          # footprint origin to the board edge along the mating axis

FIXED = {
    # ref: (x, y, rotation)
    # Under the card, over Nova Core J11. Flipped left-right below, so 180 here is what puts every J1 pad over the
    # J11 pad with the same number (KiCad's DF40 plug and receptacle footprints mate when one is flipped
    # top-bottom). matecheck.py (run by fab.py) compares the two boards pad by pad.
    'J1': (176.0, 177.93, 180),
    'J2': (X2 - HSD_EDGE, 180.0, 90),      # HSD from the ICC, mating face out of the right edge
    'J3': (X2 - HSD_EDGE, 212.0, 90),      # HSD display cable
    'J4': (149.0, 190.0, 270),             # display wake line #28 (tap + 12 V output), left edge
    'SW1': (166.0, 220.0, 0),              # DIP switch, bottom edge
}
BOTTOM = {'J1'}
# Parts added to the routed board later (addparts.py + addtracks.py). Placed after the automatic placement and
# kept out of it, so every earlier part keeps the position the routed board has.
# Display wake output for cable #28 (2026-11-29, wake_routes.json): diode and TVS above J4, interlock gate beside.
ADDED = {'D405': (154.4, 178.3, 90), 'D406': (150.3, 180.3, 180),
         'U403': (158.6, 182.6, 0), 'C408': (159.3, 180.9, 180), 'R409': (155.9, 183.25, 180),
         'C409': (156.44, 188.0, 0),      # read-back filter beside R406
         # round 2 (2026-12-02): C110/C109 turned and moved so the CSI pairs leave U201's bottom row (card2_route.py)
         'C110': (182.8, 196.0, 270), 'C109': (189.8, 197.5, 270),
         # FPD-Link lane 1 serializer AC cap beside its N twin, so the pair leaves both caps together
         'C245': (181.3, 223.6, 0),
         # 2026-12-02 review: pull-down arrays on U201's unused GPIOs and the extra VDD12 decoupling
         'RN201': (179.75, 189.45, 180), 'RN202': (179.75, 192.05, 180),
         'C247': (179.6, 186.75, 270), 'C248': (181.25, 195.15, 90), 'C249': (190.6, 194.7, 0),
         'C250': (191.7, 192.6, 90), 'C251': (192.15, 188.3, 90), 'C252': (189.25, 183.3, 0),
         'C253': (190.0, 180.0, 180), 'C254': (184.6, 180.2, 0), 'C255': (180.15, 182.8, 90),
         'C256': (192.0, 190.4, 90), 'C257': (194.55, 188.3, 180), 'C258': (194.0, 196.8, 90),
         # 2026-12-03 touch passthrough: 1k links MCU -> 940N GPIOs (bc_route.py, bc_routes.json)
         'R410': (165.5, 195.2, 90), 'R411': (176.0, 190.0, 90), 'R412': (159.3, 194.0, 90),
         'R413': (175.7, 187.5, 90)}
PLACE_GAP = 0.8
CHIP_RING = 1.2      # mm kept free of other parts around the FPD-Link chips
HOLES = ((149.5, 173.5), (149.5, 222.5), (X2 - 4.0, 196.0))


def main():
    parts = json.load(open(os.path.join(PROJ, 'parts.json')))
    board = pcbnew.BOARD()
    L.setup_rules(board)
    nets = {}

    def net(name):
        if name not in nets:
            n = pcbnew.NETINFO_ITEM(board, name)
            board.Add(n)
            nets[name] = n
        return nets[name]
    fps = {}
    for p in parts:
        fp = L.load_fp(p['footprint'])
        fp.SetReference(p['ref']); fp.SetValue(p['value'])
        for k, v in (('LCSC', p['lcsc']), ('MPN', p['mpn']), ('Manufacturer', p['mfr']), ('Fit', p['fit'])):
            f = pcbnew.PCB_FIELD(fp, pcbnew.FIELD_T_USER, k)
            f.SetText(v); f.SetVisible(False); f.SetLayer(pcbnew.F_Fab)
            fp.Add(f)
        for pad in fp.Pads():
            n = p['pins'].get(pad.GetNumber())
            if n:
                pad.SetNet(net(n))
        L.nc_nets(board, fp, net)
        fp.Reference().SetTextSize(pcbnew.VECTOR2I_MM(0.6, 0.6)); fp.Reference().SetTextThickness(MM(0.1))
        board.Add(fp)
        fps[p['ref']] = (fp, p)

    occupied = []

    def place(ref, x, y, rot):
        fp = fps[ref][0]
        fp.SetOrientationDegrees(rot)
        fp.SetPosition(pcbnew.VECTOR2I_MM(x, y))
        if ref in BOTTOM:
            fp.Flip(fp.GetPosition(), pcbnew.FLIP_DIRECTION_LEFT_RIGHT)
        else:
            occupied.append((ref, L.courtyard_box(fp)))
    for ref, (x, y, rot) in FIXED.items():
        place(ref, x, y, rot)
    # the relay pairs and the two FPD-Link chips go where the signal flow wants them
    k = sorted(r for r in fps if r.startswith('K'))
    by_side = {}
    for r in k:
        pins = fps[r][1]['pins']
        side = 'ICC' if pins.get('11', '').startswith('ICC') else 'DSP'
        lane = pins['11'][5]
        by_side[(side, lane)] = r
    place(by_side[('ICC', '0')], 202.0, 176.5, 0)
    place(by_side[('ICC', '1')], 202.0, 187.0, 0)
    place(by_side[('DSP', '0')], 202.0, 205.5, 0)
    place(by_side[('DSP', '1')], 202.0, 216.0, 0)
    u948 = next(r for r in fps if fps[r][1]['value'] in ('DS90UB940N-Q1', 'DS90UB948-Q1'))
    u941 = next(r for r in fps if fps[r][1]['value'] == 'DS90UB941AS-Q1')
    umcu = next(r for r in fps if fps[r][1]['value'] == 'STM32G0B1CBT6')
    place(u948, 186.0, 189.0, 0)
    place(u941, 182.0, 207.0, 0)
    place(umcu, 161.0, 204.0, 0)
    # keep a ring free around the two FPD-Link chips so every pin can escape (0.5 mm pitch QFN-64)
    for i, (ref, bx) in enumerate(occupied):
        if ref in (u948, u941):
            occupied[i] = (ref, (bx[0] - CHIP_RING, bx[1] - CHIP_RING, bx[2] + CHIP_RING, bx[3] + CHIP_RING))
    placed = set(FIXED) | set(k) | {u948, u941, umcu}

    def anchor_for(ref, p):
        sig = [n for n in p['pins'].values() if n not in POWER]
        best = None
        for n in sig:
            for oref, (ofp, op) in fps.items():
                if oref in placed and oref != ref and oref not in BOTTOM and n in op['pins'].values():
                    if oref[0] in 'UJYK' or best is None:
                        best = oref
                        if oref[0] in 'UJYK':
                            return best
        if best:
            return best
        # pure power parts (bulk caps, bucks): near the chip that uses that rail
        for n in p['pins'].values():
            if n in ('V1V2',):
                return u948
            if n in ('V1V1', 'V1V8'):
                return u941
        return umcu
    for ref, (fp, p) in fps.items():
        if ref in placed or ref in ADDED:
            continue
        a = anchor_for(ref, p)
        ax, ay = (pcbnew.ToMM(v) for v in (fps[a][0].GetPosition().x, fps[a][0].GetPosition().y))
        # parts wired to an FPD-Link chip pin go as close to that pin as the keep-clear ring allows
        for n in p['pins'].values():
            if n in POWER:
                continue
            hit = [pd for pd in fps[u948][0].Pads()] + [pd for pd in fps[u941][0].Pads()]
            hit = [pd for pd in hit if pd.GetNetname() == n]
            if hit:
                ax, ay = pcbnew.ToMM(hit[0].GetPosition().x), pcbnew.ToMM(hit[0].GetPosition().y)
                break
        fp.SetOrientationDegrees(0)
        fp.SetPosition(pcbnew.VECTOR2I_MM(0, 0))
        bx = L.courtyard_box(fp)
        found = None
        for rr in [i * 0.5 for i in range(0, 160)]:
            steps = max(8, int(2 * math.pi * rr / 0.5))
            for s in range(steps):
                t = 2 * math.pi * s / steps
                cx, cy = round((ax + rr * math.cos(t)) * 4) / 4, round((ay + rr * math.sin(t)) * 4) / 4
                box = (cx + bx[0], cy + bx[1], cx + bx[2], cy + bx[3])
                if box[0] < X1 + 1.0 or box[1] < Y1 + 1.0 or box[2] > X2 - 1.0 or box[3] > Y2 - 1.0:
                    continue
                if any(L.overlap(box, ob, PLACE_GAP) for _, ob in occupied):
                    continue
                if any(math.hypot(cx - hx, cy - hy) < 4.5 for hx, hy in HOLES):
                    continue
                found = (cx, cy)
                break
            if found:
                break
        if not found:
            raise RuntimeError(f'no room for {ref}')
        place(ref, *found, 0)
        placed.add(ref)

    for ref, (x, y, rot) in ADDED.items():
        if ref in fps:
            place(ref, x, y, rot)

    L.outline(board)
    for i, (hx, hy) in enumerate(HOLES):
        mh = L.load_fp('MountingHole:MountingHole_2.7mm_M2.5_Pad_Via')
        mh.SetReference(f'MH{i + 1}'); mh.SetPosition(pcbnew.VECTOR2I_MM(hx, hy))
        for pad in mh.Pads():
            pad.SetNet(net('GND'))
        board.Add(mh)
    gnd = net('GND')
    for layer in (pcbnew.In1_Cu, pcbnew.In4_Cu, pcbnew.F_Cu, pcbnew.B_Cu):
        L.zone(board, gnd, layer)
    out = os.path.join(PROJ, 'video-card.kicad_pcb')
    board.SetFileName(out)
    pcbnew.SaveBoard(out, board)
    L.write_project_file(os.path.join(PROJ, 'video-card.kicad_pro'))
    # sanity: HSD contacts on the board, mating face at the edge
    for r in ('J2', 'J3'):
        xs = [pcbnew.ToMM(p.GetPosition().x) for p in fps[r][0].Pads()]
        print(r, 'pad x range', round(min(xs), 2), round(max(xs), 2), 'board edge', X2)
    print(f'placed {len(fps)} footprints; saved {out}')


if __name__ == '__main__':
    main()
