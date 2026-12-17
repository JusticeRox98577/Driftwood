#!/usr/bin/python3
"""Build icc-adapter.kicad_pcb from parts.json: outline, stack and rules, placement, the hand-drawn power and CAN
copper, keep-outs for them, and the GND pours. Wipes any routing: run icc_route.py afterwards.

Run: /usr/bin/python3 icc_layout.py
"""
import json
import math
import os
import sys

import pcbnew

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import icc_common as C  # noqa: E402

MM = pcbnew.FromMM
V = pcbnew.VECTOR2I_MM
PCB = os.path.join(HERE, 'icc-adapter.kicad_pcb')
FPROOT = '/usr/share/kicad/footprints'

OX, OY = 100.0, 100.0                       # header J1 origin (between the locating pegs)
X1, X2 = OX - 21.5, OX + 46.1               # board edges (7 mm wider than v1 for the GH 11 J6)
Y1, Y2 = OY + C.EDGE_Y, OY + 52.0
CORNER = 1.5
MF_EDGE = 12.7                              # Micro-Fit origin to the board edge (housing face 0.1 mm inside)

# name: (track, clearance, via, drill, (diff pair width, gap))
CLASSES = {
    'Default': (0.25, 0.2, 0.6, 0.3, None),
    # speaker circuits (1.2 mm blades): a few amps
    'Large': (0.8, 0.2, 0.8, 0.4, None),
    # KL30 and GND: the 20 A paths are poured; tracks off them stay wide
    'Power': (1.0, 0.25, 0.8, 0.4, None),
    'KL30F': (1.0, 0.25, 0.8, 0.4, None),
    # I-CAN1 and its tap: 0.5/0.2 mm pair over the GND pour on the far side (1.5 mm FR4): about 120 ohm
    'CAN_120R': (0.5, 0.2, 0.6, 0.3, (0.5, 0.2)),
    # other pairs that leave the ICC: CAN2, A2B, microphones
    'Pair': (0.3, 0.2, 0.6, 0.3, (0.3, 0.25)),
}
# KiCad net-class patterns are wildcards (* and ?), no character classes
PATTERNS = [('GND', 'Power'), ('KL30', 'Power'), ('KL30_F', 'KL30F'), ('*_SPK_*', 'Large'),
            ('A03', 'Large'), ('B03', 'Large'), ('B04', 'Large'), ('B08', 'Large'),
            ('A09_ICAN1_H', 'CAN_120R'), ('A16_ICAN1_L', 'CAN_120R'),
            ('A17_ICAN2_*', 'Pair'), ('A24_ICAN2_*', 'Pair'), ('A19_A2B_*', 'Pair'), ('A26_A2B_*', 'Pair'),
            ('B??_MIC', 'Pair')]

GH_EDGE = 3.5                               # GH 4 origin to the board edge it faces
PLACE = {
    'J1': (OX, OY, 0),
    'J2': (OX, OY + C.PIG_ROWS['PL1'], 0),
    'J3': (X2 - MF_EDGE, OY + 1.0, 270),       # Micro-Fit 2x3 (= Nova J1), mating face to the right edge
    'J6': (X2 - GH_EDGE, OY + 19.5, 90),       # GH 11 (= Nova J2), facing the right edge
    'D1': (OX + 27.0, OY + 17.6, 0),
    'R1': (OX + 33.0, OY + 16.0, 90),
    'F1': (OX + 31.5, OY + 27.0, 0),
    'F2': (OX + 27.5, OY + 41.0, 270),
    'F3': (OX + 23.5, OY + 41.0, 270),
    'J4': (X2 - GH_EDGE, OY + 41.0, 90),       # GH 4 to video card 1, facing the right edge
    'J5': (OX + 25.5, Y2 - GH_EDGE, 0),        # GH 4 to video card 2, facing the rear edge
}

# --------------------------------------------------------------------------- hand-drawn copper (locked)
# 20 A paths: KL30 header A1 -> pigtail A1 and GND header A5 -> pigtail A5, a track plus a solid pour on both layers.
H = lambda bay, n: (OX + C.header_xy(bay, n)[0], OY + C.header_xy(bay, n)[1])           # noqa: E731
PG = lambda bay, n: (OX + C.pigtail_xy(bay, n)[0], OY + C.pigtail_xy(bay, n)[1])        # noqa: E731
KL30_POLY = [(114.44, 124.0), (119.6, 124.0), (119.6, 132.4), (114.44, 132.4)]
GND_POLY = [(115.0, 120.75), (122.9, 120.75), (122.9, 123.75), (115.0, 123.75)]
D1_P1, D1_P2, D1_P3 = (126.0625, 116.65), (126.0625, 118.55), (127.9375, 117.6)
L_X, H_X = 121.5, 122.2                     # I-CAN1 tap pair: 0.5 / 0.2 mm, coupled up the corridor, then right
L_Y, H_Y = 111.0, 111.7                     # ...along under J3 to J6
L_X2, H_X2 = 138.7, 138.0                   # ...and down to J6 pins 5 (L) and 4 (H)
J6_PX = 140.75                              # J6 pad column
J6_L_Y, J6_H_Y = 120.75, 122.0              # J6 pin 5 (CAN1_L), pin 4 (CAN1_H)
KX = 136.5                                  # KL30_F riser F1 -> J3 pins 1-3; hops under the CAN pair on the bottom
J3_X_OUT = 135.715                          # J3 outer row (pins 1-3)
KV_TOP = (113.0, 114.0, 115.0)              # KL30_F vias below the pair
KV_BOT = (107.4, 108.4, 109.4)              # ...and above it
L_VIA = (120.6, 116.3)
TRACKS = [
    # net, layer, width, points
    ('KL30', 'both', 2.6, [H('A', 1), PG('A', 1)]),
    ('KL30', 'F', 1.5, [PG('A', 1), (128.0, 131.0), (129.773, 130.81)]),          # branch to fuse F1 pin 1
    ('GND', 'both', 2.4, [H('A', 5), PG('A', 5)]),
    ('KL30_F', 'F', 1.0, [(133.227, 123.19), (KX, 119.917), (KX, KV_TOP[0])]),
    ('KL30_F', 'B', 1.5, [(KX, KV_TOP[-1]), (KX, KV_BOT[0])]),
    ('KL30_F', 'F', 1.0, [(KX, KV_BOT[-1]), (KX, 104.0), (J3_X_OUT, 104.0)]),
    ('KL30_F', 'F', 1.0, [(J3_X_OUT, 104.0), (J3_X_OUT, 98.0)]),
    # I-CAN1 L: header A16 -> via -> (bottom) pigtail hole; tap up the corridor, right to J6 pin 5; D1 pin 1
    ('A16_ICAN1_L', 'F', 0.5, [H('A', 16), (L_X, H('A', 16)[1]), (L_X, L_Y), (L_X2, L_Y), (L_X2, J6_L_Y),
                               (J6_PX, J6_L_Y)]),
    ('A16_ICAN1_L', 'B', 0.5, [L_VIA, PG('A', 16)]),
    ('A16_ICAN1_L', 'F', 0.5, [PG('A', 16), D1_P1]),
    # I-CAN1 H: header A9 -> pigtail hole; tap up the corridor, right to J6 pin 4; D1 pin 2
    ('A09_ICAN1_H', 'F', 0.5, [H('A', 9), PG('A', 9)]),
    ('A09_ICAN1_H', 'F', 0.5, [(H_X, H('A', 9)[1]), (H_X, H_Y), (H_X2, H_Y), (H_X2, J6_H_Y), (J6_PX, J6_H_Y)]),
    ('A09_ICAN1_H', 'F', 0.5, [PG('A', 9), (125.3, D1_P2[1]), D1_P2]),
    ('GND', 'F', 0.5, [D1_P3, (129.0, D1_P3[1])]),
    # ignition sense R1 -> J3 pin 5: under the CAN pair on the bottom, up between J3 pins 6 and 3
    ('IGN_SENSE', 'F', 0.3, [(133.0, 114.5375), (133.0, 113.2)]),
    ('IGN_SENSE', 'B', 0.3, [(133.0, 113.2), (133.0, 108.6)]),
    ('IGN_SENSE', 'F', 0.3, [(133.0, 108.6), (133.0, 101.0), (131.085, 101.0)]),
    # B26 pass-through: Freerouting's route from the first draft, fixed here (the wider board's run leaves it out)
    ('B26', 'F', 0.25, [(90.27, 113.3), (91.77, 114.8), (96.3361, 114.8), (98.5199, 116.9838), (98.5199, 117.6219)]),
    ('B26', 'B', 0.25, [(98.5199, 117.6219), (99.7481, 118.8501), (99.7481, 121.4427)]),
    ('B26', 'F', 0.25, [(99.7481, 121.4427), (99.9366, 121.6312), (99.9366, 133.2994), (100.3968, 133.7596),
                        (100.3968, 140.7989), (97.4818, 143.7139), (91.1661, 143.7139), (89.38, 145.5)]),
]
CAN_REF_KEEPOUT = [[(120.7, 110.2), (123.0, 110.2), (123.0, 120.2), (120.7, 120.2)],
                   [(116.7, 115.5), (123.0, 115.5), (123.0, 120.2), (116.7, 120.2)],
                   [(120.7, 110.2), (132.3, 110.2), (132.3, 112.5), (120.7, 112.5)],
                   [(KX + 1.0, 110.2), (139.5, 110.2), (139.5, 122.8), (KX + 1.0, 122.8)]]
VIAS = [('A16_ICAN1_L', L_VIA, 0.6, 0.3), ('GND', (129.0, D1_P3[1]), 0.6, 0.3)] + \
    [('KL30_F', (KX, y), 0.8, 0.4) for y in KV_TOP + KV_BOT] + \
    [('IGN_SENSE', (133.0, 113.2), 0.6, 0.3), ('IGN_SENSE', (133.0, 108.6), 0.6, 0.3)] + \
    [('B26', (98.5199, 117.6219), 0.6, 0.3), ('B26', (99.7481, 121.4427), 0.6, 0.3)]


def load_fp(fpid):
    lib, name = fpid.split(':')
    path = os.path.join(HERE, 'icc.pretty') if lib == 'icc' else os.path.join(FPROOT, lib + '.pretty')
    fp = pcbnew.FootprintLoad(path, name)
    if fp is None:
        raise RuntimeError(f'footprint {fpid} not found')
    fp.SetFPID(pcbnew.LIB_ID(lib, name))
    return fp


def setup_rules(board):
    board.SetCopperLayerCount(2)
    ds = board.GetDesignSettings()
    ds.SetBoardThickness(MM(1.6))
    ds.m_MinClearance = MM(0.2)
    ds.m_TrackMinWidth = MM(0.2)
    ds.m_ViasMinSize = MM(0.6)
    ds.m_MinThroughDrill = MM(0.3)
    ds.m_HoleToHoleMin = MM(0.5)
    ds.m_CopperEdgeClearance = MM(0.4)
    ns = ds.m_NetSettings
    d = ns.GetDefaultNetclass()
    w, c, via, drill, _ = CLASSES['Default']
    d.SetTrackWidth(MM(w)); d.SetClearance(MM(c)); d.SetViaDiameter(MM(via)); d.SetViaDrill(MM(drill))
    for name, (w, c, via, drill, dp) in CLASSES.items():
        if name == 'Default':
            continue
        nc = pcbnew.NETCLASS(name)
        nc.SetTrackWidth(MM(w)); nc.SetClearance(MM(c)); nc.SetViaDiameter(MM(via)); nc.SetViaDrill(MM(drill))
        if dp:
            nc.SetDiffPairWidth(MM(dp[0])); nc.SetDiffPairGap(MM(dp[1]))
        ns.SetNetclass(name, nc)
    for pat, cl in PATTERNS:
        ns.SetNetclassPatternAssignment(pat, cl)


def write_project_file(path):
    classes = []
    for i, (name, (w, c, via, drill, dp)) in enumerate(CLASSES.items()):
        classes.append({'name': name, 'clearance': c, 'track_width': w, 'via_diameter': via, 'via_drill': drill,
                        'microvia_diameter': 0.3, 'microvia_drill': 0.1,
                        'diff_pair_width': dp[0] if dp else 0.25, 'diff_pair_gap': dp[1] if dp else 0.25,
                        'diff_pair_via_gap': 0.25, 'wire_width': 6, 'bus_width': 12, 'line_style': 0,
                        'schematic_color': 'rgba(0, 0, 0, 0.000)', 'pcb_color': 'rgba(0, 0, 0, 0.000)',
                        'priority': 2147483647 if name == 'Default' else i})
    pro = {
        'meta': {'filename': os.path.basename(path), 'version': 3},
        'board': {'design_settings': {
            'rules': {'min_clearance': 0.2, 'min_copper_edge_clearance': 0.4, 'min_hole_clearance': 0.25,
                      'min_hole_to_hole': 0.5, 'min_microvia_diameter': 0.2, 'min_microvia_drill': 0.1,
                      'min_resolved_spokes': 1, 'min_silk_clearance': 0.0, 'min_text_height': 0.8,
                      'min_text_thickness': 0.15, 'min_through_hole_diameter': 0.3, 'min_track_width': 0.2,
                      'min_via_annular_width': 0.13, 'min_via_diameter': 0.6,
                      'solder_mask_to_copper_clearance': 0.0, 'use_height_for_length_calcs': True},
            'track_widths': [0.0, 0.25, 0.3, 0.5, 0.8, 1.0, 2.0],
            'via_dimensions': [{'diameter': 0.0, 'drill': 0.0}, {'diameter': 0.6, 'drill': 0.3},
                               {'diameter': 0.8, 'drill': 0.4}, {'diameter': 1.2, 'drill': 0.6}]}},
        'net_settings': {'classes': classes, 'meta': {'version': 4}, 'net_colors': None,
                         'netclass_assignments': None,
                         'netclass_patterns': [{'netclass': c, 'pattern': p} for p, c in PATTERNS]},
        'schematic': {'meta': {'version': 1}},
        'sheets': [], 'text_variables': {},
    }
    json.dump(pro, open(path, 'w'), indent=2)


def outline(board):
    r = CORNER

    def seg(a, b):
        s = pcbnew.PCB_SHAPE(board, pcbnew.SHAPE_T_SEGMENT)
        s.SetStart(V(*a)); s.SetEnd(V(*b)); s.SetLayer(pcbnew.Edge_Cuts); s.SetWidth(MM(0.1)); board.Add(s)

    def arc(c, start, ang):
        s = pcbnew.PCB_SHAPE(board, pcbnew.SHAPE_T_ARC)
        s.SetCenter(V(*c)); s.SetStart(V(*start))
        s.SetArcAngleAndEnd(pcbnew.EDA_ANGLE(ang, pcbnew.DEGREES_T), True)
        s.SetLayer(pcbnew.Edge_Cuts); s.SetWidth(MM(0.1)); board.Add(s)
    seg((X1 + r, Y1), (X2 - r, Y1)); seg((X2, Y1 + r), (X2, Y2 - r))
    seg((X2 - r, Y2), (X1 + r, Y2)); seg((X1, Y2 - r), (X1, Y1 + r))
    arc((X2 - r, Y1 + r), (X2 - r, Y1), 90); arc((X2 - r, Y2 - r), (X2, Y2 - r), 90)
    arc((X1 + r, Y2 - r), (X1 + r, Y2), 90); arc((X1 + r, Y1 + r), (X1, Y1 + r), 90)


def zone(board, net, layer, pts, prio=0, name='', clearance=0.25, thermal=True):
    z = pcbnew.ZONE(board)
    z.SetLayer(layer); z.SetNet(net); z.SetAssignedPriority(prio)
    z.SetLocalClearance(MM(clearance)); z.SetMinThickness(MM(0.25))
    z.SetPadConnection(pcbnew.ZONE_CONNECTION_THERMAL if thermal else pcbnew.ZONE_CONNECTION_FULL)
    z.SetThermalReliefGap(MM(0.3)); z.SetThermalReliefSpokeWidth(MM(0.8))
    z.SetIslandRemovalMode(pcbnew.ISLAND_REMOVAL_MODE_ALWAYS)
    if name:
        z.SetZoneName(name)
    o = z.Outline(); o.NewOutline()
    for x, y in pts:
        o.Append(MM(x), MM(y))
    board.Add(z)
    return z


def keepout(board, pts, layers, name, tracks=True, vias=True):
    z = pcbnew.ZONE(board)
    z.SetIsRuleArea(True); z.SetDoNotAllowTracks(tracks); z.SetDoNotAllowVias(vias)
    z.SetDoNotAllowPads(False); z.SetDoNotAllowFootprints(False); z.SetDoNotAllowZoneFills(False)
    ls = pcbnew.LSET()
    for l in layers:
        ls.AddLayer(l)
    z.SetLayerSet(ls)
    z.SetZoneName(name)
    o = z.Outline(); o.NewOutline()
    for x, y in pts:
        o.Append(MM(x), MM(y))
    board.Add(z)


def rect(x1, y1, x2, y2):
    return [(x1, y1), (x2, y1), (x2, y2), (x1, y2)]


def add_tracks(board, net):
    for name, layer, w, pts in TRACKS:
        for lay in ((pcbnew.F_Cu, pcbnew.B_Cu) if layer == 'both' else (pcbnew.F_Cu if layer == 'F' else pcbnew.B_Cu,)):
            for a, b in zip(pts, pts[1:]):
                t = pcbnew.PCB_TRACK(board)
                t.SetStart(V(*a)); t.SetEnd(V(*b)); t.SetWidth(MM(w)); t.SetLayer(lay)
                t.SetNet(net(name)); t.SetLocked(True)
                board.Add(t)
    for name, (x, y), d, dr in VIAS:
        v = pcbnew.PCB_VIA(board)
        v.SetPosition(V(x, y)); v.SetWidth(MM(d)); v.SetDrill(MM(dr)); v.SetNet(net(name)); v.SetLocked(True)
        board.Add(v)


def in_poly(x, y, pts):
    inside = False
    for (x1, y1), (x2, y2) in zip(pts, pts[1:] + pts[:1]):
        if (y1 > y) != (y2 > y) and x < x1 + (y - y1) * (x2 - x1) / (y2 - y1):
            inside = not inside
    return inside


def board_rect(inset=0.0):
    return rect(X1 + inset, Y1 + inset, X2 - inset, Y2 - inset)


def add_zones(board, net, keepouts=False):
    """Power pours (priority 2, solid) and the GND floods (priority 0) on both layers. With keepouts=True, add
    routing keep-outs over the power pours instead of the GND floods (for the autorouter's DSN)."""
    for layer in (pcbnew.F_Cu, pcbnew.B_Cu):
        if keepouts:
            continue
        zone(board, net('KL30'), layer, KL30_POLY, prio=2, name='KL30 20A', clearance=0.25, thermal=False)
        zone(board, net('GND'), layer, GND_POLY, prio=2, name='GND 20A', clearance=0.25, thermal=False)
        zone(board, net('GND'), layer, board_rect(0.3), prio=0, name='GND flood', clearance=0.3)
    if keepouts:
        keepout(board, KL30_POLY, (pcbnew.F_Cu, pcbnew.B_Cu), 'route-keepout-KL30')
        keepout(board, GND_POLY, (pcbnew.F_Cu, pcbnew.B_Cu), 'route-keepout-GND')
        # keep the bottom under the I-CAN1 pair and its breakout free, so the GND pour stays its reference plane
        for i, pts in enumerate(CAN_REF_KEEPOUT):
            keepout(board, pts, (pcbnew.B_Cu,), f'route-keepout-canref{i}')
        # the autorouter ignores the copper-to-edge and hole clearances: keep it 0.6 mm off the edge and the slots
        e = 0.6
        for i, pts in enumerate((rect(X1, Y1, X2, Y1 + e), rect(X1, Y2 - e, X2, Y2), rect(X1, Y1, X1 + e, Y2),
                                 rect(X2 - e, Y1, X2, Y2))):
            keepout(board, pts, (pcbnew.F_Cu, pcbnew.B_Cu), f'route-keepout-edge{i}')
        for x in C.TIE_SLOTS_X:
            cx, cy = OX + x, OY + C.TIE_SLOTS_Y
            keepout(board, rect(cx - C.TIE_SLOT_W / 2 - 0.5, cy - C.TIE_SLOT_L / 2 - 0.5,
                                cx + C.TIE_SLOT_W / 2 + 0.5, cy + C.TIE_SLOT_L / 2 + 0.5),
                    (pcbnew.F_Cu, pcbnew.B_Cu), f'route-keepout-slot{x}')


def main(dsn=None):
    """Build and save the board; with dsn=path, build it with routing keep-outs instead of the pours and write a
    Specctra DSN for the autorouter instead (the saved board is not touched)."""
    parts = json.load(open(os.path.join(HERE, 'parts.json')))
    board = pcbnew.BOARD()
    setup_rules(board)
    nets = {}

    def net(name):
        if name not in nets:
            n = pcbnew.NETINFO_ITEM(board, name)
            board.Add(n)
            nets[name] = n
        return nets[name]
    fps = {}
    for p in parts:
        fp = load_fp(p['footprint'])
        fp.SetReference(p['ref']); fp.SetValue(p['value'])
        for k, v in (('LCSC', p['lcsc']), ('MPN', p['mpn']), ('Manufacturer', p['mfr']), ('Fit', p['fit']),
                     ('Note', p['note'])):
            f = pcbnew.PCB_FIELD(fp, pcbnew.FIELD_T_USER, k)
            f.SetText(v); f.SetVisible(False); f.SetLayer(pcbnew.F_Fab)
            fp.Add(f)
        for i, pad in enumerate(fp.Pads()):
            n = p['pins'].get(pad.GetNumber())
            if n:
                pad.SetNet(net(n))
            elif pad.GetAttribute() != pcbnew.PAD_ATTRIB_NPTH:
                # KiCad's name for a no-connect pin: unconnected-(REF-PINNAME-PadN), the pin name left out when it
                # is the number
                num = pad.GetNumber()
                pin = p['nc'].get(num, num)
                mid = f'{pin}-' if pin != num else ''
                pad.SetNet(net(f'unconnected-({p["ref"]}-{mid}Pad{num})'))
        x, y, rot = PLACE[p['ref']]
        fp.SetOrientationDegrees(rot)
        fp.SetPosition(V(x, y))
        board.Add(fp)
        fps[p['ref']] = fp
    outline(board)
    # cable-tie slots for the pigtail bundle (one tie per bay)
    sl = load_fp(C.FP_TIES)
    sl.SetReference('H1'); sl.SetValue('Cable tie slots')
    sl.SetPosition(V(OX, OY + C.TIE_SLOTS_Y))
    board.Add(sl)
    add_tracks(board, net)
    add_zones(board, net, keepouts=bool(dsn))
    if dsn:
        if not pcbnew.ExportSpecctraDSN(board, dsn):
            sys.exit('DSN export failed')
        print('DSN', dsn)
        return
    board.SetFileName(PCB)
    pcbnew.SaveBoard(PCB, board)
    write_project_file(os.path.join(HERE, 'icc-adapter.kicad_pro'))
    for ref in ('J3', 'J6', 'J4', 'J5', 'F1', 'F2', 'F3', 'R1', 'D1'):
        for pd in fps[ref].Pads():
            print(ref, pd.GetNumber(), pd.GetNetname(), [round(v, 3) for v in pcbnew.ToMM(pd.GetPosition())])
    print('saved', PCB)


if __name__ == '__main__':
    main(sys.argv[2] if len(sys.argv) > 2 and sys.argv[1] == '--dsn' else None)
