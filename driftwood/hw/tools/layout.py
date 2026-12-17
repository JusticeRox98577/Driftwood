#!/usr/bin/python3
"""Build nova-core.kicad_pcb from parts.json: footprints, nets, outline, rules, placement, planes.

Run with the system Python that has KiCad's pcbnew module: /usr/bin/python3 layout.py
Main parts are pinned in FIXED; every other part is placed next to the part it shares a signal
net with (or the last main part on its sheet), at the nearest free spot. Routing is separate
(route.sh: Freerouting). Treat the placement as a reviewed starting point, not final.
"""
import json
import math
import os

import pcbnew

HERE = os.path.dirname(os.path.abspath(__file__))
PROJ = os.path.join(HERE, '..', 'nova-core')
FPROOT = '/usr/share/kicad/footprints'
NOVA = os.path.join(HERE, '..', 'lib', 'nova.pretty')
MM = pcbnew.FromMM

BOARD = (100.0, 100.0, 304.0, 256.0)          # x1, y1, x2, y2 (204 x 156 mm; 126 x 156 before J13, 2026-12-02)
SMARC = (106.0, 162.0)                        # J4 origin = module left edge / connector centreline
M2 = (205.5, 110.0)                           # J6 origin = mid-point of the socket peg holes

FIXED = {
    # ref: (x, y, rotation, comment)
    'J4': (SMARC[0], SMARC[1], 0),
    'H1': (SMARC[0] + 4, SMARC[1] - 12.13, 0), 'H2': (SMARC[0] + 78, SMARC[1] - 12.13, 0),
    'H3': (SMARC[0] + 4, SMARC[1] - 46.13, 0), 'H4': (SMARC[0] + 78, SMARC[1] - 46.13, 0),
    'J6': (M2[0], M2[1], 0), 'H5': (M2[0], M2[1] + 40.25, 0),
    'J1': (119.0, 211.0, 180),      # Micro-Fit, mating face to the bottom edge
    'J5': (141.0, 216.6, 0),        # USB-C, opening to the bottom edge
    'U601': (141.0, 209.5, 0),      # USB ESD right at the connector
    'J2': (171.0, 217.0, 0),        # car harness (GH 11)
    'J3': (195.0, 217.0, 0),        # to Nova Light (GH 11)
    'J11': (176.0, 172.5, 0),       # video card DF40, under the LVDS pins
    'U501': (150.0, 172.0, 0),      # TXS0108E next to SER0/SER2
    'U106': (143.0, 172.0, 0),      # 1.8 V LDO
    'U201': (158.0, 195.0, 0),      # supervisor
    'J201': (150.0, 205.0, 0),
    'U101': (122.0, 186.0, 0), 'L101': (122.0, 175.0, 0), 'D103': (133.5, 183.5, 90),
    'Q1': (106.5, 199.0, 90), 'F1': (106.0, 188.5, 90), 'D101': (106.0, 178.5, 90),
    'U104': (134.0, 200.0, 0), 'L104': (141.0, 200.0, 0), 'U105': (140.0, 192.0, 0),
    'U102': (140.0, 180.0, 0), 'L102': (140.0, 185.5, 0),
    'U103': (196.5, 168.0, 0), 'L103': (201.5, 168.0, 0),
    'U301': (168.5, 186.0, 90), 'U302': (168.5, 198.0, 90),
    'U303': (178.0, 186.0, 90), 'U304': (178.0, 198.0, 90),
    'U305': (187.5, 186.0, 90), 'U306': (187.5, 198.0, 90),
    'U307': (197.0, 186.0, 90), 'U308': (197.0, 198.0, 90),
    'U309': (160.0, 209.0, 0), 'U310': (164.5, 211.0, 0), 'U311': (160.0, 213.0, 0),
    'U801': (215.0, 186.0, 0), 'J8': (223.0, 178.0, 0), 'J9': (223.0, 194.0, 0),
    'J10': (214.0, 207.0, 0), 'J801': (209.0, 176.5, 0),
    'J7': (215.5, 162.0, 0), 'U701': (205.0, 158.0, 0),
}
# The band below the SMARC connector was drawn for a 122 mm board; stretch it to the 156 mm board
# so the router has channels between parts. Edge connectors move with the edge.
EDGE_REFS = {'J1', 'J5', 'U601', 'J2', 'J3'}
for _r, (_x, _y, _a) in list(FIXED.items()):
    if _r in EDGE_REFS:
        FIXED[_r] = (_x, _y + 34.0, _a)
    elif _y > 165.0:
        FIXED[_r] = (_x, 165.0 + (_y - 165.0) * (BOARD[3] - 165.0 - 10) / (222.0 - 165.0 - 10), _a)
FIXED['U311'] = (154.0, FIXED['U311'][1], 0)   # clear of the J2 harness connector
# Parts added to the routed board later (addparts.py + addtracks.py). They are placed after the automatic
# placement and do not take part in it, so every earlier part keeps the position the routed board has.
# Display wake supply for the video card (TPS1H000-Q1, 2026-11-29, wake_routes.json): beside J11 pins 77/78,
# over the V12_SW track.
ADDED = {'U901': (185.6, 183.4, 0), 'R901': (181.3, 184.4, 180), 'R902': (187.35, 180.8, 180),
         'R903': (181.3, 182.4, 180), 'C905': (187.86, 178.6, 90)}
# Expansion gold fingers on the top edge (2026-11-30). The footprint J12 is turned 180 degrees: its tip points up.
# All numbers of the cut-out are here; hw/enclosure must use the same ones.
EXP_PIN1 = (149.5, 101.95)        # centre of contact 1 (B1 on top, A1 below)
EXP_TIP_Y = 98.5                  # tongue tip: 1.5 mm proud of the old edge at y = 100, so only the tongue is bevelled
EXP_TONGUE = (115.85, 150.15)     # tongue sides (34.3 mm wide)
EXP_KEY = (137.05, 138.95)        # key slot between contacts 11 and 12, round end
EXP_DEPTH = 8.4                   # how far the socket walls reach in from the tip (PCIe card edge; check the socket drawing)
EXP_NOTCH_W = 3.5                 # notch beside the tongue for the socket's end wall
EXP_RELIEF = 0.5                  # notches are this much deeper, with this corner radius, so a square wall seats
EXP_NOFILL_Y = 104.6              # no pour on any layer between the tip and this line (0.5 mm behind the pads)
# Expansion connector (2026-11-30, expansion_route.py / expansion_routes.json): the gold fingers on the top edge
# (turned 180 degrees: tip up), ESD and series resistors in the strip behind them, level shifters below the SMARC
# connector, expander and supply switches at x 147-181, y 181-201.
ADDED.update({
    'J12': (EXP_PIN1[0], EXP_PIN1[1], 180),
    'C1001': (163.55, 187.55, 0), 'C1002': (175, 186.2, 0), 'C1003': (174.05, 183.95, 270),
    'C1004': (165.5, 187.3, 90), 'C1005': (157.3, 183.3, 90), 'C1006': (163.7, 183.4, 90),
    'C1007': (165.4, 190.75, 90), 'C1008': (168.35, 191.1, 90), 'C1009': (153.05, 196.75, 0),
    'C1010': (156.85, 199.2, 0), 'C1011': (133.5, 169.5, 0), 'C1012': (133.5, 173.55, 0),
    'C1013': (133.5, 170.85, 0), 'D1001': (170.05, 187.45, 0), 'D1002': (154.55, 188.7, 90),
    'Q1001': (149.95, 195.5, 0), 'Q1002': (153.75, 199.15, 0), 'Q1003': (178.4, 187.4, 0),
    'Q1004': (154.4, 184.15, 0), 'Q1005': (178.35, 191.65, 0), 'Q1006': (150, 186.6, 0),
    'R1001': (165.25, 183.95, 90), 'R1002': (161.8, 181.75, 0), 'R1003': (174.2, 190.8, 90),
    'R1004': (154.3, 192.25, 90), 'R1005': (152.65, 188.55, 90), 'R1006': (152.65, 190.65, 90),
    'R1007': (175, 187.4, 0), 'R1008': (175, 188.6, 0), 'R1009': (159.4, 187.05, 0),
    'R1010': (159.4, 188.25, 0), 'R1011': (175.4, 190.8, 90), 'R1012': (175.2, 193.65, 0),
    'R1013': (151.2, 183.6, 0), 'R1014': (154.85, 196.1, 90), 'R1015': (117.6, 110.45, 0),
    'R1016': (158.95, 199, 0), 'R1017': (149, 183.6, 0), 'R1018': (121.8, 110.45, 0), 'R1019': (148.6, 191, 0),
    'R1020': (119.7, 110.45, 0), 'R1021': (159.65, 181.75, 0), 'R1022': (157.3, 188.8, 0),
    'R1023': (126, 110.45, 0), 'R1024': (123.9, 110.45, 0), 'R1025': (133.55, 168.2, 0),
    'R1026': (128.2, 168, 0), 'R1027': (128.25, 169.3, 0), 'R1028': (130.2, 110.45, 0),
    'R1029': (128.1, 110.45, 0), 'R1030': (130.7, 173.1, 0), 'R1031': (134.4, 110.45, 0),
    'R1032': (132.3, 110.45, 0), 'U1001': (159.8, 194.05, 0), 'U1002': (169.15, 183.6, 0),
    'U1003': (160.6, 184.2, 0), 'U1004': (171.4, 191.15, 0), 'U1005': (149.5, 199.25, 0),
    'U1006': (131, 170, 90), 'U1007': (136.8, 171.6, 0), 'U1008': (127.35, 172.45, 0),
    'U1009': (134.5, 108.8, 270), 'U1010': (127.5, 108.8, 270), 'U1011': (121, 108.8, 270),
    # review fix: 100k between the presence node and expander pin P00 (expansion_routes.json, section interlock)
    'R1033': (153.95, 193.85, 0),
})
# Case fan header (2026-12-01, fan_route.py / fan_routes.json): beside the M.2 socket's end, right of the SMARC
# connector (not under the module), next to D106 whose anode pad is V12_SW.
ADDED.update({'J1101': (197.9, 155.6, 90), 'F1101': (205.5, 162.5, 90)})
# Second video card position J13 (2026-12-02, video2_route.py / video2_routes.json). Card 2 is card 1 moved by
# CARD2_OFFSET (same orientation): x 224-296, y 100-156, HSD plugs out of the right edge like card 1's. The board
# grew 78 mm to the right for it (BOARD). Card-2 control parts (I2C switch, expander, AND gate) sit under card 1
# beside the nRF9151 block; the wake switch for card 2 under card 2; the USB hub left of the expansion fingers.
CARD2_OFFSET = (78.0, -70.0)
ADDED.update({
    'J13': (176.0 + CARD2_OFFSET[0], 177.9255 + CARD2_OFFSET[1], 0),
    'C1201': (254.0, 111.7, 90), 'C1202': (252.7, 111.2, 90), 'C1203': (255.8, 111.7, 90), 'C1204': (257.1, 111.2, 90),
    'U1201': (263.6, 114.2, 0), 'R1201': (263.2, 117.6, 0), 'R1202': (268.0, 113.0, 90), 'R1203': (260.6, 111.6, 90),
    'C1205': (268.2, 116.4, 90),
    'U1202': (208.6, 176.8, 0), 'C1206': (210.6, 172.9, 0),
    'R1204': (206.6, 181.3, 90), 'R1205': (207.6, 181.3, 90), 'R1206': (209.6, 181.3, 90), 'R1207': (210.6, 181.3, 90),
    'R1208': (205.6, 172.9, 90), 'R1209': (206.6, 172.9, 90),
    'U1203': (217.8, 177.0, 0), 'C1207': (217.8, 171.7, 0),
    'U1204': (224.4, 175.2, 0), 'C1208': (224.4, 172.6, 0),
    'R1210': (222.2, 180.4, 90), 'R1211': (223.2, 180.4, 90), 'R1212': (224.2, 180.4, 90), 'R1213': (225.2, 180.4, 90),
    'U1205': (110.3, 109.6, 0), 'Y1201': (106.0, 109.6, 90),
    'C1209': (110.3, 106.5, 90), 'C1210': (109.3, 106.5, 90), 'C1211': (108.3, 106.5, 90),
})
# Round 2 (2026-12-02, round2_route.py / round2_routes.json): car USB-C J1301 and dongle USB-A J1302 on the front
# edge between MH2 and the UWB module; the OTG switch U1301 beside J5; the UWB module U1305 at the front-right with
# its antenna end 0.5 mm inside the front edge (turned 180 degrees: antenna toward +y).
CAR_NOTCH = (226.25, 239.75)      # notch in the front edge for the car USB-C plug, as J5's
UWB_CENTRE = (276.5, 237.0)       # pad-field centre of U1305 (antenna from y 246.2 to 255.4)
UWB_KEEPOUT = (UWB_CENTRE[0] - 9.47 - 10.0, 246.0, UWB_CENTRE[0] + 9.47 + 10.0, 256.5)
ADDED.update({
    'J1301': (233.0, 250.6, 0), 'J1302': (248.5, 248.4, 0), 'U1305': (UWB_CENTRE[0], UWB_CENTRE[1], 180),
    'U1301': (147.0, 237.75, 90), 'U1302': (233.0, 243.5, 0), 'R1303': (229.5, 243.0, 90),
    'R1304': (236.5, 243.0, 90), 'R1305': (229.5, 239.5, 90), 'C1302': (236.5, 239.5, 90), 'R1306': (233.0, 239.0, 0),
    'R1307': (233.0, 237.5, 0), 'U1303': (248.5, 238.0, 0), 'U1304': (242.0, 235.5, 0), 'C1303': (238.75, 235.5, 90),
    'R1308': (242.0, 238.5, 0), 'C1304': (246.0, 235.0, 0), 'C1305': (246.0, 232.75, 0), 'C1306': (245.25, 236.75, 0),
    'R1309': (240.75, 232.5, 0), 'R1310': (243.0, 232.5, 0), 'C1307': (289.0, 234.5, 90), 'C1308': (289.0, 232.25, 0),
    'R1311': (289.0, 239.5, 0), 'J1303': (292.0, 242.5, 0), 'C1301': (144.0, 233.0, 0), 'R1301': (144.0, 231.75, 0),
    'D1301': (146.5, 243.5, 0), 'R1302': (149.0, 246.0, 0),
    # J11's 100 nF V3V3M decoupler moved out of the way of the CSI via field south of J11's even row
    'C904': (178.25, 183.3, 0), 'R1312': (262.6, 111.5, 0), 'U1306': (239.0, 242.5, 90),
    'U1307': (271.0, 219.0, 0), 'C1309': (275.6, 216.0, 90),
})
# mounting holes (MH1..): the first four are the 126 mm board's; MH5/MH6 hold the new right-hand part
HOLES = ((104, 104), (222, 252), (104, 252), (160.5, 104), (300, 126), (300, 252))
PLACE_GAP = 0.8      # mm between auto-placed courtyards: room for 2-3 tracks

KEEPOUT_PARTS = [  # (x1, y1, x2, y2): no auto-placed parts
    (SMARC[0] - 1, SMARC[1] - 50.5, SMARC[0] + 83, SMARC[1] - 3),    # SMARC module (1.5 mm stack)
    (M2[0] - 15.5, M2[1] - 2, M2[0] + 15.5, M2[1] + 42),             # M.2 card
]
POWER = {'GND', 'V5', 'V5_AON', 'V3V3_AON', 'V3V3_CAN', 'V5_CAN', 'V3V3M', 'V3V3_WWAN', 'V1V8',
         'V12_SW', 'V12_AON', 'NRF_VDD', 'NRF_VIO', 'EXP_12V', 'EXP_5V', 'EXP_3V3', 'V3V3_EXP'}
MAJOR = ('U', 'J', 'Q1', 'Y')


def load_fp(fpid):
    lib, name = fpid.split(':')
    path = NOVA if lib == 'nova' else os.path.join(FPROOT, lib + '.pretty')
    fp = pcbnew.FootprintLoad(path, name)
    if fp is None:
        raise RuntimeError(f'footprint {fpid} not found')
    fp.SetFPID(pcbnew.LIB_ID(lib, name))
    return fp


def courtyard_box(fp):
    poly = fp.GetCourtyard(pcbnew.F_CrtYd)
    if poly.OutlineCount():
        b = poly.BBox()
        return (pcbnew.ToMM(b.GetLeft()), pcbnew.ToMM(b.GetTop()), pcbnew.ToMM(b.GetRight()), pcbnew.ToMM(b.GetBottom()))
    xs, ys = [], []
    for p in fp.Pads():
        bb = p.GetBoundingBox()
        xs += [pcbnew.ToMM(bb.GetLeft()), pcbnew.ToMM(bb.GetRight())]
        ys += [pcbnew.ToMM(bb.GetTop()), pcbnew.ToMM(bb.GetBottom())]
    return (min(xs) - 0.25, min(ys) - 0.25, max(xs) + 0.25, max(ys) + 0.25)


def overlap(a, b, m=0.0):
    return not (a[2] + m <= b[0] or b[2] + m <= a[0] or a[3] + m <= b[1] or b[3] + m <= a[1])


def setup_rules(board):
    board.SetCopperLayerCount(6)
    ds = board.GetDesignSettings()
    ds.SetBoardThickness(MM(1.6))
    ds.m_MinClearance = MM(0.09)
    ds.m_TrackMinWidth = MM(0.09)
    ds.m_ViasMinSize = MM(0.35)
    ds.m_MinThroughDrill = MM(0.2)
    ds.m_HoleToHoleMin = MM(0.25)
    ds.m_CopperEdgeClearance = MM(0.3)
    ns = ds.m_NetSettings
    def cls(name, width, clear, via=0.45, drill=0.2, dp=None):
        nc = pcbnew.NETCLASS(name)
        nc.SetTrackWidth(MM(width)); nc.SetClearance(MM(clear))
        nc.SetViaDiameter(MM(via)); nc.SetViaDrill(MM(drill))
        if dp:
            nc.SetDiffPairWidth(MM(dp[0])); nc.SetDiffPairGap(MM(dp[1]))
        return nc
    d = ns.GetDefaultNetclass()
    d.SetTrackWidth(MM(0.12)); d.SetClearance(MM(0.1)); d.SetViaDiameter(MM(0.45)); d.SetViaDrill(MM(0.2))
    for name, (w, c, via, drill, dp) in CLASSES.items():
        if name != 'Default':
            ns.SetNetclass(name, cls(name, w, c, via, drill, dp))
    for pat, c in PATTERNS:
        ns.SetNetclassPatternAssignment(pat, c)


# name: (track, clearance, via, drill, (diff width, gap)); impedances assume the JLC06161H-1080 stack (README):
# check the pair widths in JLC's impedance calculator before ordering.
CLASSES = {
    'Default': (0.12, 0.1, 0.45, 0.2, None),
    'Power': (0.5, 0.1, 0.6, 0.3, None),
    'HighCurrent': (1.2, 0.15, 0.8, 0.4, None),
    # 12 V to the expansion fingers, 1 A limit: the clearance of the other 12 V nets
    'ExpPower': (0.6, 0.15, 0.6, 0.3, None),
    'USB_90R': (0.11, 0.1, 0.45, 0.2, (0.11, 0.13)),
    'LVDS_100R': (0.10, 0.1, 0.45, 0.2, (0.10, 0.16)),
    'CAN_120R': (0.2, 0.15, 0.45, 0.2, (0.2, 0.2)),
    # 12 V that leaves the box on the display wake wire (cable #28): the clearance of the other 12 V nets
    'Wake12V': (0.25, 0.15, 0.45, 0.2, None),
    'RF_50R': (0.13, 0.2, 0.45, 0.2, None),
    # 12 V to the case fan header J1101 behind its PTC (0.46 A trip): the clearance of the other 12 V nets
    'Fan12V': (0.4, 0.15, 0.6, 0.3, None),
}
PATTERNS = [('GND', 'Power'), ('V5', 'HighCurrent'), ('V5_SW', 'HighCurrent'), ('V12_SW', 'HighCurrent'),
                ('SW12_RAW', 'HighCurrent'), ('SW12_F', 'HighCurrent'), ('U5V_*', 'Default'), ('WAKE_12V', 'Wake12V'),
                ('V5_*', 'Power'), ('V3V3*', 'Power'), ('V1V8', 'Power'), ('V12_AON', 'Power'), ('KL30*', 'Power'),
                ('NRF_VDD', 'Power'), ('NRF_VIO', 'Power'), ('U33*_SW', 'Power'), ('UAON_SW', 'Power'),
                ('USB0_*', 'USB_90R'), ('WWAN_USB_*', 'USB_90R'), ('USB_VID_*', 'USB_90R'),
                ('EXP_USB_*', 'USB_90R'), ('EXP_12V', 'ExpPower'), ('EXP_12V_SW', 'ExpPower'), ('EXP_5V', 'Power'),
                ('EXP_3V3', 'Power'), ('EXP_AON_SW', 'Power'), ('EXP_AON_D', 'Power'),
                ('FAN_12V', 'Fan12V'), ('HUB_USB_*', 'USB_90R'), ('USB_VID2_*', 'USB_90R'),
                ('SVC_USB_*', 'USB_90R'), ('CAR_USB_*', 'USB_90R'), ('DONGLE_USB_*', 'USB_90R'), ('CSI_*', 'LVDS_100R'),
                ('DONGLE_VBUS', 'Power'), ('WAKE2_12V', 'Wake12V'),
                ('LVDS*', 'LVDS_100R'), ('CAN?_H', 'CAN_120R'), ('CAN?_L', 'CAN_120R'),
                ('NRF_ANT*', 'RF_50R'), ('NRF_GPS', 'RF_50R'), ('GNSS_RF', 'RF_50R')]


def write_project_file(path):
    """KiCad keeps rules and net classes in the .kicad_pro; pcbnew's Python API does not save it."""
    classes = []
    for i, (name, (w, c, via, drill, dp)) in enumerate(CLASSES.items()):
        classes.append({'name': name, 'clearance': c, 'track_width': w, 'via_diameter': via, 'via_drill': drill,
                        'microvia_diameter': 0.3, 'microvia_drill': 0.1,
                        'diff_pair_width': dp[0] if dp else 0.2, 'diff_pair_gap': dp[1] if dp else 0.25,
                        'diff_pair_via_gap': 0.25, 'wire_width': 6, 'bus_width': 12, 'line_style': 0,
                        'schematic_color': 'rgba(0, 0, 0, 0.000)', 'pcb_color': 'rgba(0, 0, 0, 0.000)',
                        'priority': 2147483647 if name == 'Default' else i})
    pro = {
        'meta': {'filename': os.path.basename(path), 'version': 3},
        'board': {'design_settings': {
            'rules': {'min_clearance': 0.09, 'min_copper_edge_clearance': 0.3, 'min_hole_clearance': 0.2,
                      'min_hole_to_hole': 0.25, 'min_microvia_diameter': 0.2, 'min_microvia_drill': 0.1,
                      'min_resolved_spokes': 1, 'min_silk_clearance': 0.0, 'min_text_height': 0.5,
                      'min_text_thickness': 0.08, 'min_through_hole_diameter': 0.2, 'min_track_width': 0.09,
                      'min_via_annular_width': 0.075, 'min_via_diameter': 0.35,
                      'solder_mask_to_copper_clearance': 0.0, 'use_height_for_length_calcs': True},
            'track_widths': [0.0, 0.12, 0.2, 0.3, 0.5, 0.8, 1.2],
            'via_dimensions': [{'diameter': 0.0, 'drill': 0.0}, {'diameter': 0.45, 'drill': 0.2},
                               {'diameter': 0.6, 'drill': 0.3}, {'diameter': 0.8, 'drill': 0.4}]}},
        'net_settings': {'classes': classes, 'meta': {'version': 4}, 'net_colors': None,
                         'netclass_assignments': None,
                         'netclass_patterns': [{'netclass': c, 'pattern': p} for p, c in PATTERNS]},
        'schematic': {'meta': {'version': 1}},
        'sheets': [], 'text_variables': {},
    }
    json.dump(pro, open(path, 'w'), indent=2)


def outline(board):
    x1, y1, x2, y2 = BOARD
    r = 3.0
    def seg(a, b):
        s = pcbnew.PCB_SHAPE(board, pcbnew.SHAPE_T_SEGMENT)
        s.SetStart(pcbnew.VECTOR2I_MM(*a)); s.SetEnd(pcbnew.VECTOR2I_MM(*b))
        s.SetLayer(pcbnew.Edge_Cuts); s.SetWidth(MM(0.1)); board.Add(s)
    def arc(c, start, ang):
        s = pcbnew.PCB_SHAPE(board, pcbnew.SHAPE_T_ARC)
        s.SetCenter(pcbnew.VECTOR2I_MM(*c)); s.SetStart(pcbnew.VECTOR2I_MM(*start))
        s.SetArcAngleAndEnd(pcbnew.EDA_ANGLE(ang, pcbnew.DEGREES_T), True)
        s.SetLayer(pcbnew.Edge_Cuts); s.SetWidth(MM(0.1)); board.Add(s)
    # top edge with the expansion tongue between MH1 and MH4: notch, tongue (tip chamfered 0.5), key slot, notch
    ta, tb = EXP_TONGUE
    ka, kb = EXP_KEY
    ty, ny, rr = EXP_TIP_Y, EXP_TIP_Y + EXP_DEPTH + EXP_RELIEF, EXP_RELIEF
    ky = EXP_TIP_Y + EXP_DEPTH - (kb - ka) / 2
    na, nb = ta - EXP_NOTCH_W, tb + EXP_NOTCH_W
    seg((x1 + r, y1), (na, y1)); seg((na, y1), (na, ny - rr)); arc((na + rr, ny - rr), (na + rr, ny), 90)
    seg((na + rr, ny), (ta - rr, ny)); arc((ta - rr, ny - rr), (ta, ny - rr), 90)
    seg((ta, ny - rr), (ta, ty + 0.5)); seg((ta, ty + 0.5), (ta + 0.5, ty)); seg((ta + 0.5, ty), (ka - 0.5, ty))
    seg((ka - 0.5, ty), (ka, ty + 0.5)); seg((ka, ty + 0.5), (ka, ky)); arc(((ka + kb) / 2, ky), (kb, ky), 180)
    seg((kb, ky), (kb, ty + 0.5)); seg((kb, ty + 0.5), (kb + 0.5, ty)); seg((kb + 0.5, ty), (tb - 0.5, ty))
    seg((tb - 0.5, ty), (tb, ty + 0.5)); seg((tb, ty + 0.5), (tb, ny - rr)); arc((tb + rr, ny - rr), (tb + rr, ny), 90)
    seg((tb + rr, ny), (nb - rr, ny)); arc((nb - rr, ny - rr), (nb, ny - rr), 90)
    seg((nb, ny - rr), (nb, y1)); seg((nb, y1), (x2 - r, y1)); seg((x2, y1 + r), (x2, y2 - r))
    # bottom edge with a notch in front of the USB-C receptacle (J5), so a plug's overmold clears the board
    # and a second one in front of the car USB-C receptacle J1301 (2026-12-02)
    nx0, nx1, ny = 134.25, 147.75, y2 - 2.0
    cx0, cx1 = CAR_NOTCH
    seg((x2 - r, y2), (cx1, y2)); seg((cx1, y2), (cx1, ny)); seg((cx1, ny), (cx0, ny)); seg((cx0, ny), (cx0, y2))
    seg((cx0, y2), (nx1, y2))
    seg((nx1, y2), (nx1, ny)); seg((nx1, ny), (nx0, ny)); seg((nx0, ny), (nx0, y2))
    seg((nx0, y2), (x1 + r, y2)); seg((x1, y2 - r), (x1, y1 + r))
    arc((x2 - r, y1 + r), (x2 - r, y1), 90); arc((x2 - r, y2 - r), (x2, y2 - r), 90)
    arc((x1 + r, y2 - r), (x1 + r, y2), 90); arc((x1 + r, y1 + r), (x1, y1 + r), 90)


def uwb_keepout(board):
    """DWM3001C antenna keep-out (data sheet 7.1): no copper on any layer (tracks, vias, pads, pours) and no parts
    over the antenna end of U1305 and 10 mm either side of it (the module's own body may stand in it), from the antenna to the board edge."""
    z = pcbnew.ZONE(board)
    z.SetIsRuleArea(True); z.SetDoNotAllowTracks(True); z.SetDoNotAllowVias(True)
    z.SetDoNotAllowPads(True); z.SetDoNotAllowFootprints(False); z.SetDoNotAllowZoneFills(True)
    ls = pcbnew.LSET()
    for l in (pcbnew.F_Cu, pcbnew.In1_Cu, pcbnew.In2_Cu, pcbnew.In3_Cu, pcbnew.In4_Cu, pcbnew.B_Cu):
        ls.AddLayer(l)
    z.SetLayerSet(ls)
    z.SetZoneName('UWB antenna keep-out')
    o = z.Outline(); o.NewOutline()
    x0, y0, x1, y1 = UWB_KEEPOUT
    for x, y in ((x0, y0), (x1, y0), (x1, y1), (x0, y1)):
        o.Append(MM(x), MM(y))
    board.Add(z)


def finger_nofill(board):
    """No copper pour on any layer under and between the gold fingers (and none in the bevel)."""
    z = pcbnew.ZONE(board)
    z.SetIsRuleArea(True); z.SetDoNotAllowTracks(False); z.SetDoNotAllowVias(False)
    z.SetDoNotAllowPads(False); z.SetDoNotAllowFootprints(False); z.SetDoNotAllowZoneFills(True)
    ls = pcbnew.LSET()
    for l in (pcbnew.F_Cu, pcbnew.In1_Cu, pcbnew.In2_Cu, pcbnew.In3_Cu, pcbnew.In4_Cu, pcbnew.B_Cu):
        ls.AddLayer(l)
    z.SetLayerSet(ls)
    z.SetZoneName('expansion fingers: no pour')
    o = z.Outline(); o.NewOutline()
    for x, y in ((EXP_TONGUE[0], EXP_TIP_Y), (EXP_TONGUE[1], EXP_TIP_Y), (EXP_TONGUE[1], EXP_NOFILL_Y),
                 (EXP_TONGUE[0], EXP_NOFILL_Y)):
        o.Append(MM(x), MM(y))
    board.Add(z)


def zone(board, net, layer, inset=0.5, prio=0):
    x1, y1, x2, y2 = BOARD
    z = pcbnew.ZONE(board)
    z.SetLayer(layer); z.SetNet(net); z.SetAssignedPriority(prio)
    z.SetLocalClearance(MM(0.2)); z.SetMinThickness(MM(0.15))
    z.SetPadConnection(pcbnew.ZONE_CONNECTION_THERMAL)
    z.SetThermalReliefGap(MM(0.25)); z.SetThermalReliefSpokeWidth(MM(0.3))
    o = z.Outline(); o.NewOutline()
    for x, y in ((x1 + inset, y1 + inset), (x2 - inset, y1 + inset), (x2 - inset, y2 - inset), (x1 + inset, y2 - inset)):
        o.Append(MM(x), MM(y))
    board.Add(z)
    return z


def keepout(board, rect, layers, tracks=True, vias=False, name=''):
    z = pcbnew.ZONE(board)
    z.SetIsRuleArea(True); z.SetDoNotAllowTracks(tracks); z.SetDoNotAllowVias(vias)
    z.SetDoNotAllowPads(False); z.SetDoNotAllowFootprints(False); z.SetDoNotAllowZoneFills(False)
    ls = pcbnew.LSET()
    for l in layers:
        ls.AddLayer(l)
    z.SetLayerSet(ls)
    z.SetZoneName(name)
    o = z.Outline(); o.NewOutline()
    x1, y1, x2, y2 = rect
    for x, y in ((x1, y1), (x2, y1), (x2, y2), (x1, y2)):
        o.Append(MM(x), MM(y))
    board.Add(z)


def nc_nets(board, fp, net=None):
    """Give every unconnected copper pad its own single-pad net (as KiCad's own netlist update does), so
    the Specctra export lists it and the router keeps vias and tracks off it."""
    def mk(name):
        n = board.FindNet(name)
        if n is None or n.GetNetCode() <= 0:
            n = pcbnew.NETINFO_ITEM(board, name)
            board.Add(n)
        return n
    net = net or mk
    pads = list(fp.Pads())
    nums = [p.GetNumber() for p in pads]
    for i, pad in enumerate(pads):
        name = pad.GetNumber()
        if nums.count(name) > 1 or not name:      # e.g. several 'MP' mounting pads: one net each
            name = f'{name}_{i}'
        cur = pad.GetNetname()
        if pad.GetAttribute() == pcbnew.PAD_ATTRIB_NPTH or (pad.GetNetCode() > 0 and not cur.startswith('unconnected-')):
            continue
        pad.SetNet(net(f'unconnected-({fp.GetReference()}-Pad{name})'))


def main():
    parts = json.load(open(os.path.join(PROJ, 'parts.json')))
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
        for k in ('LCSC', 'MPN', 'Manufacturer', 'Fit'):
            v = {'LCSC': p['lcsc'], 'MPN': p['mpn'], 'Manufacturer': p['mfr'], 'Fit': p['fit']}[k]
            f = pcbnew.PCB_FIELD(fp, pcbnew.FIELD_T_USER, k)
            f.SetText(v); f.SetVisible(False); f.SetLayer(pcbnew.F_Fab)
            fp.Add(f)
        if not p['fit']:
            fp.SetDNP(True)
        for pad in fp.Pads():
            n = p['pins'].get(pad.GetNumber())
            if n:
                pad.SetNet(net(n))
        nc_nets(board, fp, net)
        fp.Reference().SetTextSize(pcbnew.VECTOR2I_MM(0.6, 0.6)); fp.Reference().SetTextThickness(MM(0.1))
        board.Add(fp)
        fps[p['ref']] = (fp, p)

    # placement
    x1, y1, x2, y2 = BOARD
    occupied = []
    def place(ref, x, y, rot):
        fp = fps[ref][0]
        fp.SetOrientationDegrees(rot)
        fp.SetPosition(pcbnew.VECTOR2I_MM(x, y))
        occupied.append((ref, courtyard_box(fp)))
    for ref, (x, y, rot) in FIXED.items():
        if ref in fps:
            place(ref, x, y, rot)
    placed = set(FIXED)
    last_major = {}
    centre = {}
    for ref, (fp, p) in fps.items():
        if ref in FIXED:
            last_major[p['sheet']] = ref
    def anchor_for(ref, p):
        sig = [n for n in p['pins'].values() if n not in POWER]
        best = None
        for n in sig:
            for oref, (ofp, op) in fps.items():
                if oref in placed and oref != ref and n in op['pins'].values():
                    if oref[0] in 'UJY' or best is None:
                        best = oref
                        if oref[0] in 'UJY':
                            return best
        return best or last_major.get(p['sheet'])
    for ref, (fp, p) in fps.items():
        if ref in ADDED:
            continue
        if ref in placed:
            if ref[0] in 'UJ':
                last_major[p['sheet']] = ref
            continue
        a = anchor_for(ref, p)
        ax, ay = pcbnew.ToMM(fps[a][0].GetPosition()) if a else ((x1 + x2) / 2, (y1 + y2) / 2)
        fp.SetOrientationDegrees(0)
        fp.SetPosition(pcbnew.VECTOR2I_MM(0, 0))
        bx = courtyard_box(fp)
        w, h = bx[2] - bx[0], bx[3] - bx[1]
        found = None
        for r in [i * 0.5 for i in range(0, 120)]:
            steps = max(8, int(2 * math.pi * r / 0.5))
            for k in range(steps):
                t = 2 * math.pi * k / steps
                cx, cy = round((ax + r * math.cos(t)) * 4) / 4, round((ay + r * math.sin(t)) * 4) / 4
                box = (cx + bx[0], cy + bx[1], cx + bx[2], cy + bx[3])
                if box[0] < x1 + 1.5 or box[1] < y1 + 1.5 or box[2] > x2 - 1.5 or box[3] > y2 - 1.5:
                    continue
                if any(overlap(box, k2) for k2 in KEEPOUT_PARTS):
                    continue
                if any(overlap(box, ob, PLACE_GAP) for _, ob in occupied):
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

    # board, holes, planes
    outline(board)
    finger_nofill(board)
    uwb_keepout(board)
    for i, (hx, hy) in enumerate(HOLES):
        mh = load_fp('MountingHole:MountingHole_3.2mm_M3_Pad_Via')
        mh.SetReference(f'MH{i + 1}'); mh.SetPosition(pcbnew.VECTOR2I_MM(hx, hy))
        for pad in mh.Pads():
            pad.SetNet(net('GND'))
        board.Add(mh)
    gnd = net('GND')
    zone(board, gnd, pcbnew.In1_Cu); zone(board, gnd, pcbnew.In4_Cu)
    zone(board, gnd, pcbnew.F_Cu, prio=0); zone(board, gnd, pcbnew.B_Cu, prio=0)
    # SMARC spec 5.5: no top-side tracks under the module (pads of J4 excluded by the y range)
    # Under the module: no parts (KEEPOUT_PARTS); top-side tracks are fine under solder mask.
    out = os.path.join(PROJ, 'nova-core.kicad_pcb')
    board.SetFileName(out)
    pcbnew.SaveBoard(out, board)
    write_project_file(os.path.join(PROJ, 'nova-core.kicad_pro'))
    print(f'placed {len(fps)} footprints; saved {out}')


if __name__ == '__main__':
    main()
