#!/usr/bin/python3
"""Build nova-hat.kicad_pcb (Nova Box add-on for the Radxa ROCK 5B+) from hw/nova-hat/parts.json.

Run with the system Python that has KiCad's pcbnew module: /usr/bin/python3 hat_layout.py
Outline, 4-layer rules, placement and GND planes; routing is separate (hat_route.sh). Reuses layout.py helpers.

Orientation (top view, as the board sits on the ROCK): the 40-pin socket J2 (underside) runs along the RIGHT edge
over the ROCK's header, pin 1 at the bottom, the even (5 V) row outside, the odd row toward the ROCK. Everything
else overhangs to the LEFT, off the ROCK, so the RK3588 and its heatsink/fan stay uncovered. J1 (car plug) faces
out of the left edge; the UWB module sits on the top edge with its antenna at the edge.
"""
import json
import math
import os

import pcbnew

import layout as L

HERE = os.path.dirname(os.path.abspath(__file__))
PROJ = os.path.join(HERE, '..', 'nova-hat')
MM = pcbnew.FromMM

W, H = 64.0, 86.0
X1, Y1 = 100.0, 100.0
X2, Y2 = X1 + W, Y1 + H
L.BOARD = (X1, Y1, X2, Y2)

L.CLASSES = {
    'Default': (0.15, 0.15, 0.5, 0.25, None),
    'Power': (0.4, 0.15, 0.6, 0.3, None),
    'HighCurrent': (1.0, 0.2, 0.8, 0.4, None),
    'CAN_120R': (0.2, 0.15, 0.5, 0.25, (0.2, 0.2)),
}
L.PATTERNS = [('GND', 'Power'), ('V12', 'HighCurrent'), ('V12_F', 'HighCurrent'), ('V12_RAW', 'HighCurrent'), ('V5', 'HighCurrent'), ('V5_SW', 'HighCurrent'),
              ('V5_AON', 'Power'), ('V5_ADC', 'Default'), ('V3V3*', 'Power'), ('UAON_SW', 'Power'),
              ('CAN?_H', 'CAN_120R'), ('CAN?_L', 'CAN_120R')]
POWER = {'GND', 'V5', 'V5_AON', 'V3V3_AON', 'V3V3_CAN', 'V3V3_UWB', 'V12', 'V12_F', 'V12_RAW'}

J2_X = X2 - 5.0                     # socket centre: odd row at J2_X + 1.27 (toward the ROCK), even row outside
J2_Y = Y1 + 44.0
FIXED = {
    'J2': (J2_X, J2_Y, 180),                       # flipped below: pin 1 bottom, pin 2 outside (checked in main)
    'U502': (X1 + 12.0, Y1 + 18.9, 0),             # DWM3001C: antenna end (footprint -y) at the top edge
    'J1': (X1 + 9.1, Y2 - 5.5, 90),                # Micro-Fit: mating face flush with the left edge, pin 1 bottom
    'C104': (X1 + 19.5, Y2 - 6.0, 0),
    'L101': (X1 + 33.5, Y2 - 7.5, 0),
    'D103': (X1 + 44.5, Y2 - 5.0, 90),
    'U101': (X1 + 32.0, Y2 - 18.5, 0),
    'U201': (X1 + 33.0, Y1 + 36.0, 0),
    # CAN: controllers in a column beside the socket (SPI), transceivers in a row above the car plug
    'U402': (X2 - 15.0, Y1 + 26.0, 0), 'U404': (X2 - 15.0, Y1 + 38.0, 0),
    'U406': (X2 - 15.0, Y1 + 50.0, 0), 'U408': (X2 - 15.0, Y1 + 62.0, 0),
    'U403': (X1 + 4.5, Y1 + 54.0, 90), 'U405': (X1 + 11.0, Y1 + 54.0, 90),
    'U407': (X1 + 17.5, Y1 + 54.0, 90), 'U409': (X1 + 24.0, Y1 + 54.0, 90),
}
BOTTOM = {'J2'}
# DWM3001C antenna (data sheet 7.1): no copper on any layer over the antenna end and beside it, to the edge
UWB_KEEPOUT = (X1, Y1, X1 + 30.0, Y1 + 9.8)
HOLES = ((X1 + 3.5, Y1 + 33.5), (X2 - 12.0, Y2 - 3.5))
PLACE_GAP = 0.6


def main():
    parts = json.load(open(os.path.join(PROJ, 'parts.json')))
    board = pcbnew.BOARD()
    L.setup_rules(board)
    board.SetCopperLayerCount(4)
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

    occupied = [('keepout', (UWB_KEEPOUT[0], UWB_KEEPOUT[1], UWB_KEEPOUT[2], UWB_KEEPOUT[3]))]
    for hx, hy in HOLES:
        occupied.append(('hole', (hx - 3.0, hy - 3.0, hx + 3.0, hy + 3.0)))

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
    # the DWM3001C's own body may stand in the keep-out; the antenna is its top end
    occupied[:] = [o for o in occupied if o[0] != 'keepout']
    occupied.append(('keepout', (UWB_KEEPOUT[0], UWB_KEEPOUT[1], UWB_KEEPOUT[2], UWB_KEEPOUT[3])))
    # J2 is a surface-mount socket on the underside: nothing comes through, so the top side above it is free
    placed = set(FIXED)

    # each CAN channel's parts belong next to its own controller or transceiver
    def channel_anchor(p):
        for n in p['pins'].values():
            if n and n.startswith('CAN') and n[3:4].isdigit():
                ch = int(n[3])
                tx = {0: 'U403', 1: 'U405', 2: 'U407', 3: 'U409'}[ch]
                mcp = {0: 'U402', 1: 'U404', 2: 'U406', 3: 'U408'}[ch]
                if any(n.endswith(s) for s in ('_H', '_L', '_TERM', '_TXD', 'WAKE')) or n == 'CAN0_STB':
                    return tx
                return mcp
        return None

    def anchor_for(ref, p):
        a = channel_anchor(p)
        if a:
            return a
        sig = [n for n in p['pins'].values() if n not in POWER]
        best = None
        for n in sig:
            for oref, (ofp, op) in fps.items():
                if oref in placed and oref != ref and n in op['pins'].values():
                    if oref[0] in 'UJQ':
                        return oref
                    best = best or oref
        if best:
            return best
        sheet = {'power': 'U101', 'supervisor': 'U201', 'header': 'J2', 'can': 'U406', 'uwb': 'U502'}
        if any(v in ('V12_RAW', 'V12_F') for v in p['pins'].values()):
            return 'J1'
        return sheet.get(p['sheet'], 'U201')

    order = sorted((r for r in fps if r not in placed),
                   key=lambda r: -(lambda b: (b[2] - b[0]) * (b[3] - b[1]))(L.courtyard_box(fps[r][0])))
    for ref in order:
        fp, p = fps[ref]
        a = anchor_for(ref, p)
        ax, ay = (pcbnew.ToMM(v) for v in (fps[a][0].GetPosition().x, fps[a][0].GetPosition().y))
        fp.SetOrientationDegrees(0)
        fp.SetPosition(pcbnew.VECTOR2I_MM(0, 0))
        bx = L.courtyard_box(fp)
        found = None
        for rr in [i * 0.5 for i in range(0, 200)]:
            steps = max(8, int(2 * math.pi * rr / 0.5))
            for s in range(steps):
                t = 2 * math.pi * s / steps
                cx, cy = round((ax + rr * math.cos(t)) * 4) / 4, round((ay + rr * math.sin(t)) * 4) / 4
                box = (cx + bx[0], cy + bx[1], cx + bx[2], cy + bx[3])
                if box[0] < X1 + 0.8 or box[1] < Y1 + 0.8 or box[2] > X2 - 0.8 or box[3] > Y2 - 0.8:
                    continue
                if any(L.overlap(box, ob, PLACE_GAP) for _, ob in occupied):
                    continue
                found = (cx, cy)
                break
            if found:
                break
        if not found:
            raise RuntimeError(f'no room for {ref}')
        place(ref, *found, 0)
        placed.add(ref)

    # outline: plain rectangle, 2 mm corner radius
    r = 2.0
    def seg(a, b):
        s = pcbnew.PCB_SHAPE(board, pcbnew.SHAPE_T_SEGMENT)
        s.SetStart(pcbnew.VECTOR2I_MM(*a)); s.SetEnd(pcbnew.VECTOR2I_MM(*b))
        s.SetLayer(pcbnew.Edge_Cuts); s.SetWidth(MM(0.1)); board.Add(s)
    def arc(c, start):
        s = pcbnew.PCB_SHAPE(board, pcbnew.SHAPE_T_ARC)
        s.SetCenter(pcbnew.VECTOR2I_MM(*c)); s.SetStart(pcbnew.VECTOR2I_MM(*start))
        s.SetArcAngleAndEnd(pcbnew.EDA_ANGLE(90, pcbnew.DEGREES_T), True)
        s.SetLayer(pcbnew.Edge_Cuts); s.SetWidth(MM(0.1)); board.Add(s)
    seg((X1 + r, Y1), (X2 - r, Y1)); seg((X2, Y1 + r), (X2, Y2 - r))
    seg((X2 - r, Y2), (X1 + r, Y2)); seg((X1, Y2 - r), (X1, Y1 + r))
    arc((X2 - r, Y1 + r), (X2 - r, Y1)); arc((X2 - r, Y2 - r), (X2, Y2 - r))
    arc((X1 + r, Y2 - r), (X1 + r, Y2)); arc((X1 + r, Y1 + r), (X1, Y1 + r))
    for i, (hx, hy) in enumerate(HOLES):
        mh = L.load_fp('MountingHole:MountingHole_2.7mm_M2.5_Pad_Via')
        mh.SetReference(f'MH{i + 1}'); mh.SetPosition(pcbnew.VECTOR2I_MM(hx, hy))
        for pad in mh.Pads():
            pad.SetNet(net('GND'))
        board.Add(mh)
    # UWB antenna keep-out, all four copper layers
    z = pcbnew.ZONE(board)
    z.SetIsRuleArea(True); z.SetDoNotAllowTracks(True); z.SetDoNotAllowVias(True)
    z.SetDoNotAllowPads(True); z.SetDoNotAllowFootprints(False); z.SetDoNotAllowZoneFills(True)
    ls = pcbnew.LSET()
    for layer in (pcbnew.F_Cu, pcbnew.In1_Cu, pcbnew.In2_Cu, pcbnew.B_Cu):
        ls.AddLayer(layer)
    z.SetLayerSet(ls); z.SetZoneName('UWB antenna keep-out')
    o = z.Outline(); o.NewOutline()
    x0, y0, x1, y1 = UWB_KEEPOUT
    for x, y in ((x0, y0), (x1, y0), (x1, y1), (x0, y1)):
        o.Append(MM(x), MM(y))
    board.Add(z)
    gnd = net('GND')
    for layer in (pcbnew.In1_Cu, pcbnew.F_Cu, pcbnew.B_Cu):
        L.zone(board, gnd, layer).SetIslandRemovalMode(pcbnew.ISLAND_REMOVAL_MODE_ALWAYS)
    # no tracks or vias within 1 mm of the right edge (the socket side): Freerouting's edge rule is looser than KiCad's
    L.keepout(board, (X2 - 1.0, Y1, X2, Y2), (pcbnew.F_Cu, pcbnew.In1_Cu, pcbnew.In2_Cu, pcbnew.B_Cu),
              tracks=True, vias=True, name='right edge')
    # check the socket against the ROCK's header: pin 2 outside (left) of pin 1, pin 3 above pin 1
    pads = {pd.GetNumber(): pd.GetPosition() for pd in fps['J2'][0].Pads()}
    assert pads['2'].x < pads['1'].x and pads['3'].y < pads['1'].y, 'J2 orientation'
    out = os.path.join(PROJ, 'nova-hat.kicad_pcb')
    board.SetFileName(out)
    pcbnew.SaveBoard(out, board)
    L.write_project_file(os.path.join(PROJ, 'nova-hat.kicad_pro'))
    print(f'placed {len(fps)} footprints on {W} x {H} mm; saved {out}')


if __name__ == '__main__':
    main()
