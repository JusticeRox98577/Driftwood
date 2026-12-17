#!/usr/bin/python3
"""Build nova-xpi.kicad_pcb (Nova Box add-on for the Geniatech XPI-3576) from hw/nova-xpi/parts.json.

Run with the system Python that has KiCad's pcbnew module: /usr/bin/python3 xpi_layout.py
Outline, 4-layer rules, placement, power pours and GND planes; routing is separate (xpi_route.py).
Adapted from hat_layout.py (the ROCK 5B+ add-on); reuses layout.py helpers.

Orientation (top view, as the board sits on the XPI): the 40-pin socket J2 (underside) runs along the TOP edge over the
XPI's header, pin 1 at the right end, numbers rising to the left, the odd row at the top edge (toward the XPI's
centre and its heatsink), the even (5 V) row below it. Everything else overhangs DOWNWARD, outward past the XPI's
edge, so nothing hangs over the heatsink. J1 (car) and J3 (12 V to the XPI) face out of the bottom edge; the
DWM3001C sits in the bottom-left corner with its antenna end at the left edge.

Power (lessons from the ROCK version): In1 is a solid GND plane with no tracks of any net. V12_RAW, V12_F, V12 and
V12_XPI are F.Cu (outer, 1 oz) pours and none changes layer (IPC-2221, 3 A at 20 C rise on 1 oz outer copper needs
0.9 mm; xpi_check.py measures the narrowest neck of each). GND is the In1 plane plus F.Cu/In2/B.Cu pours.

LMR36510 (U101) per its data sheet, section 11: the buck cluster is placed pad by pad (BUCK_PADS) and its short
connections are fixed F.Cu tracks (BUCK_TRACKS, locked; xpi_route.py keeps them): 100 nF + 10 uF right at VIN/PGND,
the BOOT and VCC caps beside their pins, L101 and the output caps in one tight loop back to PGND over a local F.Cu
GND pour with five vias, FB divider at the FB pin. No SW, BOOT or FB copper leaves F.Cu.

Mounting holes: no tracks or vias within 3.3 mm of either hole centre, and no pour within 4.0 mm of MH2 on F.Cu (it
sits beside the V12_XPI pour; a 6 mm washer or a 5 mm hex standoff must land on GND or bare laminate only).
"""
import json
import math
import os

import pcbnew

import layout as L

HERE = os.path.dirname(os.path.abspath(__file__))
PROJ = os.path.join(HERE, '..', 'nova-xpi')
MM = pcbnew.FromMM

W, H = 68.0, 64.0
X1, Y1 = 100.0, 100.0
X2, Y2 = X1 + W, Y1 + H
L.BOARD = (X1, Y1, X2, Y2)

# name: (track, clearance, via, drill, diff pair). JLC standard: 0.15/0.15 mm, vias 0.3 mm drill / 0.6 mm pad.
L.CLASSES = {
    'Default': (0.15, 0.15, 0.6, 0.3, None),
    'Power': (0.4, 0.15, 0.6, 0.3, None),
    'HighCurrent': (1.5, 0.2, 0.6, 0.3, None),
    'CAN_120R': (0.2, 0.15, 0.6, 0.3, (0.2, 0.2)),
}
L.PATTERNS = [('GND', 'Power'), ('V12', 'HighCurrent'), ('V12_F', 'HighCurrent'), ('V12_RAW', 'HighCurrent'),
              ('V12_XPI', 'HighCurrent'), ('V5', 'Power'), ('V5_AON', 'Power'), ('V3V3*', 'Power'),
              ('UAON_SW', 'Power'), ('CAN?_H', 'CAN_120R'), ('CAN?_L', 'CAN_120R')]
POWER = {'GND', 'V5', 'V5_AON', 'V3V3_AON', 'V3V3_CAN', 'V3V3_UWB', 'V12', 'V12_F', 'V12_RAW', 'V12_XPI'}
POURED = ('V12_RAW', 'V12_F', 'V12', 'V12_XPI')     # carried only by F.Cu pours (xpi_route.py keeps the router off them)


def R(x, y):
    return (X1 + x, Y1 + y)


def place2(fp, p1, p2):
    """(x, y, rotation) that puts a two-pad footprint's pad 1 on p1 with pad 2 toward p2 (absolute mm)."""
    want = math.atan2(p2[1] - p1[1], p2[0] - p1[0])
    for rot in (0, 90, 180, 270):
        fp.SetOrientationDegrees(rot)
        fp.SetPosition(pcbnew.VECTOR2I_MM(0, 0))
        pads = {pd.GetNumber(): pd.GetPosition() for pd in fp.Pads()}
        a, b = pads['1'], pads['2']
        got = math.atan2(b.y - a.y, b.x - a.x)
        if abs(math.remainder(got - want, 2 * math.pi)) < 0.01:
            span = math.hypot(pcbnew.ToMM(b.x - a.x), pcbnew.ToMM(b.y - a.y))
            if abs(span - math.hypot(p2[0] - p1[0], p2[1] - p1[1])) > 0.02:
                raise RuntimeError(f'{fp.GetReference()}: pads {span:.3f} mm apart, not as given')
            return p1[0] - pcbnew.ToMM(a.x), p1[1] - pcbnew.ToMM(a.y), rot
    raise RuntimeError(f'{fp.GetReference()}: no quarter turn fits')


# ---- fixed parts: (x, y) relative to the top-left corner, rotation ----
J2_C = (34.0, 4.4)          # socket centre; odd-row pads end 0.38 mm from the top edge
FIXED_REL = {
    'U502': (18.9, H - 11.5, 90),           # DWM3001C: antenna end (footprint -y) at the left edge
    'J1': (48.6, H - 9.1, 180),             # Micro-Fit 12: mating face flush with the bottom edge, pin 1 right
    'J3': (60.3, H - 9.1, 180),             # Micro-Fit 4: the same
    # power chain, short and wide: J1 -> F1 -> Q1 (reverse polarity) -> V12 / C104 -> Q2 -> J3
    'F1': (48.6, 45.0, 90), 'D101': (55.4, 45.0, 270),
    'Q1': (49.6, 34.0, 270), 'Q2': (61.5, 34.0, 270),
    'C104': (52.5, 14.0, 90), 'C101': (58.2, 14.5, 90), 'C102': (60.7, 14.5, 90), 'C103': (46.0, 18.0, 180),
    'D102': (50.6, 23.0, 0), 'R101': (53.7, 26.3, 90),                        # Q1 gate, in its notch
    'D103': (60.6, 21.4, 0), 'R102': (61.2, 23.6, 0), 'C105': (61.2, 25.0, 0),  # Q2 gate, on the pour's edge
    'R103': (65.0, 25.0, 90), 'Q101': (65.0, 18.0, 0), 'R104': (66.3, 21.6, 90),
    'R109': (46.75, 16.3, 180),
    'U101': (39.4, 22.0, 180),              # LMR36510: VIN/EN on the V12 pour's tongue (cluster: BUCK_PADS)
    # Q2 soft start: Miller cap R111 + C116 (gate -> drain), on the gate-drive side of Q2
    'MH1': (3.5, 26.0, 0), 'MH2': (64.7, 44.5, 0),
    # CAN: controllers in a row on top of the socket (SPI), transceivers 2 x 2 above the car plug, ESD at its pins
    'U402': (43.0, 5.0, 90), 'U404': (32.5, 5.0, 90), 'U406': (22.0, 5.0, 90), 'U408': (11.5, 5.0, 90),
    'U403': (41.5, 43.4, 0), 'U405': (33.0, 43.4, 0), 'U407': (41.5, 36.0, 0), 'U409': (33.0, 36.0, 0),
    'D401': (43.0, 48.6, 90), 'D402': (39.0, 48.6, 90), 'D403': (35.0, 48.6, 90), 'D404': (31.0, 48.6, 90),
    'U201': (21.0, 22.5, 0),
}
FIXED = {k: (X1 + x, Y1 + y, r) for k, (x, y, r) in FIXED_REL.items()}
# two-pad parts placed by where pad 1 and pad 2 must land (relative mm); U101 pins: right column x 42.28
# (1 PGND 23.91, 2 VIN 22.64, 3 EN 21.36, 4 PG 20.09), left column x 36.53 (5 FB 20.09, 6 VCC 21.36, 7 BOOT 22.64,
# 8 SW 23.91); exposed pad x 37.93..40.88, y 19.55..24.45
BUCK_PADS = {
    'C118': ((44.15, 22.95), (44.15, 23.91)),     # 100 nF/50 V: VIN pin 2 / PGND pin 1, 0.4 mm from the pins
    'C117': ((45.8, 21.9), (45.8, 24.85)),        # 10 uF/50 V 1206 beside it
    'C109': ((34.6, 22.64), (34.6, 23.60)),       # BOOT cap across pins 7 / 8
    'C108': ((34.6, 21.36), (34.6, 20.40)),       # VCC cap at pin 6, GND via beside it
    'R108': ((36.6, 18.7), (36.6, 17.68)),        # FB divider at pin 5
    'R107': ((34.58, 18.7), (35.6, 18.7)),
    'L101': ((35.6, 25.75), (35.6, 29.45)),       # SW pad straight below pin 8
    'C110': ((39.35, 29.45), (39.35, 27.55)),     # output caps: GND ends toward PGND, over the local GND pour
    'C111': ((41.35, 29.45), (41.35, 27.55)),
    # Q2 Miller cap: C116 V12_XPI end on the V12_XPI pour, R111 to the gate
    'C116': ((66.3, 30.85), (66.3, 32.4)),
    'R111': ((66.3, 28.58), (66.3, 29.6)),
    # V12_XPI decoupling beside J3, off the Q2 -> J3 current path (GND ends toward the board edge)
    'C106': ((65.7, 50.5), (65.7, 53.45)),
    'C107': ((65.7, 55.4), (65.7, 56.95)),
}
# fixed F.Cu tracks (net, width, points) and GND vias of the buck cluster, relative mm; locked
BUCK_TRACKS = [
    ('UAON_SW', 0.8, [(36.9, 23.91), (36.9, 25.75)]),             # pin 8 -> L101
    ('UAON_SW', 0.3, [(34.6, 23.6), (35.5, 23.91)]),              # C109 -> pin 8
    ('UAON_BOOT', 0.3, [(34.6, 22.64), (35.5, 22.64)]),           # C109 -> pin 7
    ('UAON_VCC', 0.3, [(34.6, 21.36), (35.5, 21.36)]),            # C108 -> pin 6
    ('GND', 0.3, [(34.6, 20.40), (33.6, 20.40)]),                 # C108 -> its via
    ('UAON_FB', 0.2, [(36.6, 20.09), (36.6, 18.7)]),              # pin 5 -> R108
    ('UAON_FB', 0.2, [(35.6, 18.7), (36.6, 18.7)]),               # R107 -> R108
    ('GND', 0.3, [(36.6, 17.68), (36.6, 16.85)]),                 # R108 -> its via
    ('V5_AON', 0.25, [(34.58, 18.7), (32.6, 18.7), (32.6, 29.45), (33.6, 29.45)]),   # FB sense from L101 pad 2
    ('V5_AON', 1.0, [(35.6, 29.45), (41.35, 29.45)]),            # L101 -> C110 -> C111
    ('GND', 0.5, [(42.28, 23.91), (44.15, 23.91), (45.8, 24.85)]),   # PGND -> C118 -> C117
]
BUCK_VIAS = [('GND', (33.6, 20.40)), ('GND', (36.6, 16.85)),
             ('GND', (39.35, 26.2)), ('GND', (41.35, 26.2)), ('GND', (43.0, 25.6)), ('GND', (44.8, 26.1)),
             ('GND', (45.8, 26.1))]
# local F.Cu GND pour under/below U101: exposed pad, PGND, the input caps' and output caps' GND ends (priority 3;
# xpi_route.py turns it into a router keep-out)
BUCK_GND = [(37.95, 19.6), (40.85, 19.6), (40.85, 23.35), (46.3, 23.35), (46.3, 28.6), (37.95, 28.6)]   # meets the V12 tongue
BUCK_BOX = (32.2, 16.3, 46.4, 30.5)       # nothing auto-placed in here
BOTTOM = {'J2'}
# DWM3001C antenna (data sheet 7.1): no copper on any layer over the antenna end and 10 mm beside it, to the edge.
# The module's antenna end is x 0.35..9.8; its side is at y H-21.1; the other side is off the board.
UWB_KEEPOUT = (X1, Y1 + H - 11.5 - 9.62 - 10.0, X1 + 9.8, Y2)
HOLES = (R(3.5, 26.0), R(64.7, 44.5))
HOLE_KEEP = 3.3             # no tracks or vias this close to a mounting hole centre (any layer)
MH2_NOFILL = 4.1            # no F.Cu pour this close to MH2 (V12_XPI beside it; >= 4.0 with the polygon chords)
PLACE_GAP = 0.6
EDGE_BAND = 0.5             # no tracks or vias this close to the edge (Freerouting's edge rule is looser than KiCad's)

# ---- F.Cu power pours (outline polygons, relative mm) ----
POURS = {
    'V12_RAW': [(45.9, 46.3), (52.5, 46.3), (52.5, H - 0.3), (47.0, H - 0.3), (47.0, 50.4), (45.9, 50.4)],
    'V12_F': [(46.0, 31.4), (56.9, 31.4), (56.9, 43.0), (46.0, 43.0)],
    # V12: Q1 source, C104/C101/C102, Q2 source, U101 VIN/EN (tongue), R109; notch for Q1's gate parts
    'V12': [(46.4, 14.0), (61.2, 14.0), (61.2, 30.6), (54.6, 30.6), (54.6, 21.5), (50.9, 21.5), (50.9, 30.6),
            (46.4, 30.6), (46.4, 23.35), (41.9, 23.35), (41.9, 20.85), (46.4, 20.85)],
    'V12_XPI': [(57.3, 31.6), (W - 0.3, 31.6), (W - 0.3, H - 0.3), (54.0, H - 0.3), (54.0, 53.3), (57.3, 53.3)],
}


def pour(board, net, pts, layer=pcbnew.F_Cu, prio=2, name=None):
    z = pcbnew.ZONE(board)
    z.SetLayer(layer); z.SetNet(net); z.SetAssignedPriority(prio)
    z.SetLocalClearance(MM(0.25)); z.SetMinThickness(MM(0.2))
    z.SetPadConnection(pcbnew.ZONE_CONNECTION_FULL)
    z.SetIslandRemovalMode(pcbnew.ISLAND_REMOVAL_MODE_ALWAYS)
    z.SetZoneName(name or f'{net.GetNetname()} pour')
    o = z.Outline(); o.NewOutline()
    for x, y in pts:
        o.Append(MM(X1 + x), MM(Y1 + y))
    board.Add(z)
    return z


def sch_nc_names():
    """(ref, pad) -> the schematic's name for each unconnected pin's net, e.g. unconnected-(U101-PG-Pad4), so the
    board's nets match the schematic (parity)."""
    import re
    import subprocess
    import tempfile
    out = tempfile.mktemp(suffix='.net')
    subprocess.run(['kicad-cli', 'sch', 'export', 'netlist', '--format', 'kicadsexpr', '-o', out,
                    os.path.join(PROJ, 'nova-xpi.kicad_sch')], check=True, capture_output=True)
    t = open(out).read()
    os.remove(out)
    res = {}
    for blk in re.split(r'\(net\s', t)[1:]:
        m = re.search(r'\(name "(unconnected-[^"]*)"\)', blk)
        if m:
            for ref, pin in re.findall(r'\(ref "([^"]+)"\)\s*\(pin "([^"]+)"\)', blk):
                res[(ref, pin)] = m.group(1)
    return res


def write_pro():
    """Net classes and board rules into nova-xpi.kicad_pro, keeping the schematic's settings in the same file
    (layout.write_project_file writes a fresh file; merge its board/net parts into the existing one)."""
    path = os.path.join(PROJ, 'nova-xpi.kicad_pro')
    tmp = path + '.tmp'
    L.write_project_file(tmp)
    new = json.load(open(tmp))
    os.remove(tmp)
    try:
        pro = json.load(open(path))
    except (OSError, ValueError):
        pro = new
    ds = pro.setdefault('board', {}).setdefault('design_settings', {})
    for k in ('track_widths', 'via_dimensions'):
        ds[k] = new['board']['design_settings'][k]
    ds.setdefault('rules', {}).update(new['board']['design_settings']['rules'])
    ds['rules'].update({'min_clearance': 0.15, 'min_track_width': 0.15, 'min_via_diameter': 0.6,
                        'min_through_hole_diameter': 0.3, 'min_via_annular_width': 0.15})
    # drill and via faults are errors, so DRC 'clean' covers them (they were warnings by default)
    ds.setdefault('rule_severities', {}).update({k: 'error' for k in (
        'hole_to_hole', 'holes_co_located', 'via_dangling', 'net_conflict', 'extra_footprint', 'missing_footprint',
        'footprint_symbol_mismatch')})
    ds['track_widths'] = [0.0, 0.15, 0.2, 0.25, 0.3, 0.4, 0.5, 0.8, 1.0, 1.5]
    ds['via_dimensions'] = [{'diameter': 0.0, 'drill': 0.0}, {'diameter': 0.6, 'drill': 0.3}]
    ns = pro.setdefault('net_settings', {})
    ns['classes'] = new['net_settings']['classes']
    ns['netclass_patterns'] = new['net_settings']['netclass_patterns']
    ns['netclass_assignments'] = None
    json.dump(pro, open(path, 'w'), indent=2)


def main():
    parts = json.load(open(os.path.join(PROJ, 'parts.json')))
    board = pcbnew.BOARD()
    L.setup_rules(board)
    board.SetCopperLayerCount(4)
    ds = board.GetDesignSettings()
    ds.m_MinClearance = MM(0.15); ds.m_TrackMinWidth = MM(0.15)
    ds.m_ViasMinSize = MM(0.6); ds.m_MinThroughDrill = MM(0.3)
    nets = {}

    def net(name):
        if name not in nets:
            n = pcbnew.NETINFO_ITEM(board, name)
            board.Add(n)
            nets[name] = n
        return nets[name]
    fps = {}
    ncnames = sch_nc_names()
    for p in parts:
        fp = L.load_fp(p['footprint'])
        fp.SetReference(p['ref']); fp.SetValue(p['value'])
        for k, v in (('LCSC', p['lcsc']), ('MPN', p['mpn']), ('Manufacturer', p['mfr']), ('Fit', p['fit']),
                     ('Note', p['note'])):
            f = pcbnew.PCB_FIELD(fp, pcbnew.FIELD_T_USER, k)
            f.SetText(v); f.SetVisible(False); f.SetLayer(pcbnew.F_Fab)
            fp.Add(f)
        # the schematic's attributes: in the BOM, DNP when fitted in no build (fit '')
        fp.SetDNP(p['fit'] == ''); fp.SetExcludedFromBOM(False)
        if p['fit'] == '':
            fp.SetExcludedFromPosFiles(True)
        for pad in fp.Pads():
            n = p['pins'].get(pad.GetNumber())
            if n:
                pad.SetNet(net(n))
        L.nc_nets(board, fp, net)
        for pad in fp.Pads():       # unconnected pins: the schematic's net names (nc_nets names the rest)
            n = ncnames.get((p['ref'], pad.GetNumber()))
            if n and not p['pins'].get(pad.GetNumber()):
                pad.SetNet(net(n))
        fp.Reference().SetTextSize(pcbnew.VECTOR2I_MM(0.6, 0.6)); fp.Reference().SetTextThickness(MM(0.1))
        board.Add(fp)
        fps[p['ref']] = (fp, p)

    occupied = []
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
    for ref, (p1, p2) in BUCK_PADS.items():
        place(ref, *place2(fps[ref][0], R(*p1), R(*p2)))
    # J2: the quarter turn that puts the odd row at the top edge and pin 1 at the right end, seen from the top
    for rot in (0, 90, 180, 270):
        fp = fps['J2'][0]
        if fp.IsFlipped():
            fp.Flip(fp.GetPosition(), pcbnew.FLIP_DIRECTION_LEFT_RIGHT)
        place('J2', X1 + J2_C[0], Y1 + J2_C[1], rot)
        pads = {pd.GetNumber(): pd.GetPosition() for pd in fp.Pads()}
        if pads['2'].y > pads['1'].y and pads['3'].x < pads['1'].x:
            break
    else:
        raise RuntimeError('J2 orientation')
    placed = set(FIXED) | set(BUCK_PADS) | {'J2'}
    # no auto-placed part in the antenna keep-out or on the power pours (their parts are fixed above)
    occupied.append(('keepout', UWB_KEEPOUT))
    for pts in POURS.values():
        xs, ys = [p[0] for p in pts], [p[1] for p in pts]
        occupied.append(('pour', (X1 + min(xs), Y1 + min(ys), X1 + max(xs), Y1 + max(ys))))
    occupied.append(('gate', R(61.2, 13.0) + R(W, 31.0)))     # Q2 gate drive corner (fixed parts)
    occupied.append(('buck', R(*BUCK_BOX[:2]) + R(*BUCK_BOX[2:])))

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
        sheet = {'power': 'U101', 'supervisor': 'U201', 'header': 'J2', 'can': 'U404', 'uwb': 'U502'}
        if ref == 'U401' or 'V3V3_CAN' in p['pins'].values():
            return 'U404'
        if 'V12_XPI' in p['pins'].values():
            return 'Q2'
        return sheet.get(p['sheet'], 'U201')

    order = sorted((r for r in fps if r not in placed),
                   key=lambda r: -(lambda b: (b[2] - b[0]) * (b[3] - b[1]))(L.courtyard_box(fps[r][0])))
    for ref in order:
        fp, p = fps[ref]
        a = anchor_for(ref, p)
        ax, ay = (pcbnew.ToMM(v) for v in (fps[a][0].GetPosition().x, fps[a][0].GetPosition().y))
        if a == 'U502':          # the module's pad side, not its antenna
            ax += 6.0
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
    # mounting holes (MH1/MH2 are schematic parts now): no tracks or vias near them on any layer, and no F.Cu
    # pour within MH2_NOFILL of MH2 (washer / standoff footprint beside the V12_XPI pour)
    def circle_area(c, rad, layers, name, fill=False):
        z = pcbnew.ZONE(board)
        z.SetIsRuleArea(True); z.SetDoNotAllowTracks(not fill); z.SetDoNotAllowVias(not fill)
        z.SetDoNotAllowPads(False); z.SetDoNotAllowFootprints(False); z.SetDoNotAllowZoneFills(fill)
        ls = pcbnew.LSET()
        for layer in layers:
            ls.AddLayer(layer)
        z.SetLayerSet(ls); z.SetZoneName(name)
        o = z.Outline(); o.NewOutline()
        for k in range(48):
            a = 2 * math.pi * k / 48
            o.Append(MM(c[0] + rad * math.cos(a)), MM(c[1] + rad * math.sin(a)))
        board.Add(z)
    allcu = (pcbnew.F_Cu, pcbnew.In1_Cu, pcbnew.In2_Cu, pcbnew.B_Cu)
    for i, c in enumerate(HOLES):
        circle_area(c, HOLE_KEEP, allcu, f'MH{i + 1} keep-out')
    circle_area(HOLES[1], MH2_NOFILL, (pcbnew.F_Cu,), 'MH2: no pour (washer)', fill=True)
    # buck cluster: fixed tracks and vias (locked; the router keeps them)
    for name, w, pts in BUCK_TRACKS:
        for a, b in zip(pts, pts[1:]):
            t = pcbnew.PCB_TRACK(board)
            t.SetStart(pcbnew.VECTOR2I_MM(*R(*a))); t.SetEnd(pcbnew.VECTOR2I_MM(*R(*b)))
            t.SetWidth(MM(w)); t.SetLayer(pcbnew.F_Cu); t.SetNet(net(name)); t.SetLocked(True)
            board.Add(t)
    for name, pos in BUCK_VIAS:
        v = pcbnew.PCB_VIA(board)
        v.SetPosition(pcbnew.VECTOR2I_MM(*R(*pos))); v.SetWidth(MM(0.6)); v.SetDrill(MM(0.3))
        v.SetViaType(pcbnew.VIATYPE_THROUGH); v.SetNet(net(name)); v.SetLocked(True)
        board.Add(v)
    z = pour(board, net('GND'), BUCK_GND, prio=3, name='buck GND')
    z.SetLocalClearance(MM(0.15))       # as the main GND pour: no slivers of it left beside this one
    # UWB antenna keep-out, all four copper layers (the layout.uwb_keepout rule area)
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
    # In1: solid GND plane, nothing else on it (no tracks, no other zone)
    L.keepout(board, (X1, Y1, X2, Y2), (pcbnew.In1_Cu,), tracks=True, vias=False, name='In1: GND plane only')
    gnd = net('GND')
    # In2: signals plus a GND pour in the space they leave (stitched; a reference for the B.Cu signals)
    for layer in (pcbnew.In1_Cu, pcbnew.F_Cu, pcbnew.In2_Cu, pcbnew.B_Cu):
        z = L.zone(board, gnd, layer)
        z.SetIslandRemovalMode(pcbnew.ISLAND_REMOVAL_MODE_ALWAYS)
        if layer != pcbnew.In1_Cu:      # outer GND pours: solid pad joints, 0.15 mm gap (fewer cut-off pieces)
            z.SetLocalClearance(MM(0.15)); z.SetPadConnection(pcbnew.ZONE_CONNECTION_FULL)
    for name, pts in POURS.items():
        pour(board, net(name), pts)
    # no tracks or vias in a band along the edges
    e = EDGE_BAND
    for rect, nm in (((X1, Y1, X2, Y1 + e), 'top'), ((X1, Y2 - e, X2, Y2), 'bottom'),
                     ((X1, Y1, X1 + e, Y2), 'left'), ((X2 - e, Y1, X2, Y2), 'right')):
        L.keepout(board, rect, allcu, tracks=True, vias=True, name=f'{nm} edge')
    out = os.path.join(PROJ, 'nova-xpi.kicad_pcb')
    board.SetFileName(out)
    pcbnew.SaveBoard(out, board)
    write_pro()
    print(f'placed {len(fps)} footprints on {W} x {H} mm; saved {out}')


if __name__ == '__main__':
    import sys
    if sys.argv[1:] == ['--pro']:
        write_pro()
    else:
        main()
