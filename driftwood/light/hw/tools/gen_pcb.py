"""Generate hw/ocean-live-device.kicad_pcb: outline, stackup, rules, net classes, placement, zones.

Run with KiCad's own Python (has pcbnew), from anywhere:
    "C:\\Program Files\\KiCad\\10.0\\bin\\python.exe" tools\\gen_pcb.py
Inputs : ocean-live-device.net (kicad-cli sch export netlist), fp-lib-table (project lib) and
         KiCad's standard footprint libraries.
Outputs: ocean-live-device.kicad_pcb (overwritten; NO tracks are generated), net classes and
         design rules written into ocean-live-device.kicad_pro.

Board: 86 x 48 mm, 4 layers (JLC04161H-7628), for a Hammond 1591XXBBK box (four PCB posts on a
77.5 x 36.5 mm pattern, #4 self-tapping screws). Coordinates below are board-local mm with the
origin at the board's top-left corner; J5 (harness) is on the left edge, the u.FL on the right.
Everything is SMD on the top side. See design-v0.1.md section 8 for the reasoning.

Placement is a table (PLACE) plus a per-channel function (can_row), so it can be edited and
re-run. Re-running throws away anything done by hand in pcbnew, including routing.
"""
import json
import os
import re
import sys
from pathlib import Path

import pcbnew

HW = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(HW / "tools"))
from netlist_read import read_netlist  # noqa: E402

NET = HW / "ocean-live-device.net"
PCB = HW / "ocean-live-device.kicad_pcb"
PRO = HW / "ocean-live-device.kicad_pro"
KFP = Path(os.environ.get("KICAD10_FOOTPRINT_DIR", r"C:\Program Files\KiCad\10.0\share\kicad\footprints"))

# ----------------------------------------------------------------------------- board geometry
BW, BH = 86.0, 48.0            # board size, mm
OX, OY = 100.0, 60.0           # page position of the board's top-left corner
CORNER_R = 1.0                 # outline corner radius
# Hammond 1591XXB PCB posts: 77.50 x 36.50 mm pattern, centred in the box (drawing 1591XXB,
# "BOX AND LID PCB POSTS ACCEPT #4 X 1/4 SELF-TAPPING SCREW"). Board centred on the posts.
POST_DX, POST_DY = 77.5, 36.5
HOLES = [(BW / 2 + sx * POST_DX / 2, BH / 2 + sy * POST_DY / 2) for sx in (-1, 1) for sy in (-1, 1)]

# ----------------------------------------------------------------------------- rules / classes
MM = pcbnew.FromMM
RULES = dict(clearance=0.15, track=0.15, via=0.6, drill=0.3, edge=0.3, hole_clear=0.25,
             hole_to_hole=0.25, annular=0.13, min_via=0.5, min_drill=0.3)
# RF: 50 ohm CPWG over In1 (h = 0.2104 mm 7628, er 4.4): w 0.32 mm, gap 0.20 mm -> 51.8 ohm bare,
# about 50 ohm with solder mask (tools/impedance.py). The gap is enforced as the class clearance.
# CAN: edge-coupled pair on F.Cu over In1: w 0.20 / gap 0.45 -> about 120 ohm differential.
NETCLASSES = {
    #  name     clear  track  via   drill  dp_w  dp_gap
    "Power":   (0.20, 0.50, 0.80, 0.40, None, None),
    "GND":     (0.15, 0.40, 0.60, 0.30, None, None),
    "CAN":     (0.20, 0.20, 0.60, 0.30, 0.20, 0.45),
    "RF":      (0.20, 0.32, 0.60, 0.30, None, None),
}
POWER_NETS = ["/OBD16", "/OBD16_B", "/VIN_F", "/VBAT_RP", "/VBAT_P", "/5V0", "/5V_CAN", "/3V3_CAN",
              "/3V3", "/VDD_SIP"]   # BUCK_SW stays Default: U1's SW/BOOT pads are 0.18 mm apart
CAN_NETS = [f"/CAN{n}_{s}" for n in range(1, 5) for s in ("H", "L", "HC", "LC")]
RF_NETS = ["/ANT_RF", "/ANT_UFL"]


# ----------------------------------------------------------------------------- placement
# ref: (x, y, rotation_deg) in board-local mm. KiCad rotation is counter-clockwise on screen.
PLACE = {
    # --- harness connector, left edge, mating face on the edge, pin 1 (OBD16 +12V) at the top
    "J5": (3.25, 24.0, -90),
    # --- CAN ESD right at J5: one column, pins 1/2 toward the connector, 3.55 mm pitch. Each pair
    # runs straight through its ESD pads (1.9 mm apart, under the SOT-23 body past pin 3) and the
    # pin-3 GND via sits between H and L just east of the package (tools/route_critical.py)
    "D101": (9.6, 20.55, 0), "D201": (9.6, 24.1, 0), "D301": (9.6, 27.65, 0), "D401": (9.6, 31.2, 0),
    # --- input chain along the top edge: R8 link -> F1 PTC -> D1 TVS / Q1 reverse FET -> pi filter
    "R8": (8.3, 16.2, 90), "TP1": (11.3, 17.6, 0), "TP2": (10.8, 15.4, 0),
    "F1": (11.5, 11.2, 0),
    "D1": (13.6, 4.0, 180),
    # Q1 turned 180 so VIN_F enters from F1 on the left and VBAT_RP leaves on the right; D2 (G-S
    # zener) stands between Q1 pins 2/1, R3 (gate pull-down) under Q1. Pi filter in one line at y 5.4.
    "Q1": (17.0, 10.8, 180), "D2": (20.3, 10.8, -90), "R3": (17.4, 13.6, 0),
    "C32": (21.0, 4.0, 90), "FB2": (24.2, 5.4, 0), "C1": (27.4, 4.0, 90),
    "C31": (34.0, 4.3, 0),                     # DNP damping electrolytic
    "TP3": (25.5, 9.0, 0),
    # --- buck: C2 right at VIN/GND, C3/C4 at VCC/BOOT, L1 straight off SW, C5/C6/C7 output
    "C2": (28.6, 11.0, 90), "U1": (31.0, 11.0, 0),
    "C3": (33.1, 9.9, 90), "C4": (33.1, 12.4, -90),     # C4: BOOT pad up, SW pad down
    "L1": (36.5, 11.2, 0),
    "R22": (30.3, 13.5, 180), "C33": (26.6, 12.3, 90),   # DNP snubber, R22 SW pad toward U1
    "C5": (40.6, 11.2, 90), "C6": (42.8, 11.2, 90), "C7": (40.6, 13.9, 0),
    "TP4": (45.3, 11.2, 0),
    # --- CAN power switch and 3V3_CAN LDO
    "Q4": (49.0, 4.0, 0), "Q5": (49.0, 8.6, 0),
    "R15": (52.0, 3.5, 90), "C30": (53.3, 3.5, 90), "R20": (52.0, 7.6, 90), "R16": (53.3, 7.6, 90),
    "U7": (57.5, 5.0, 0), "C36": (57.0, 9.3, 0), "C25": (57.5, 11.2, 0), "C22": (54.5, 11.2, 0),
    "TP8": (47.6, 12.8, 0), "TP9": (50.5, 12.8, 0),
    # --- log flash on the shared SPI, next to the nRF's SPI pins
    "U15": (64.0, 12.0, 0),
    "R26": (57.0, 15.8, 90), "R27": (58.2, 15.8, 90), "R28": (57.0, 18.2, 90), "C35": (58.2, 18.2, 90),
    "C37": (66.12, 8.76, 0),  # U15 VCC decoupling, added 2026-11-18 on the routed board (review)
    "R23": (62.9, 15.6, 180), "R24": (62.9, 17.0, 180),   # pad 1 (nRF side) faces the nRF
    # --- nRF9151: rotated so ANT faces the right edge, SIM/VDD pins face down, SPI faces the CAN rows
    "U3": (71.0, 22.0, 90),
    "C12": (73.5, 30.2, 0), "C34": (77.1, 30.2, 0), "C13": (70.2, 30.2, 0),
    "FB1": (64.3, 30.2, 0), "C10": (61.6, 31.65, 0),   # C10 = FB1 input (5V0) cap, beside FB1
    "C15": (77.9, 26.0, -90),                   # DEC0: pad 1 level with U3 pin 24
    "R10": (62.4, 25.3, 90), "C14": (63.8, 27.4, 90), "R19": (62.4, 27.4, 90),
    # --- RF: ANT -> pi (C19 shunt, R11 series, C20 shunt) -> u.FL on the right edge
    "R11": (78.2, 19.75, 0), "C19": (77.4, 18.2, 90), "C20": (79.0, 18.2, 90),
    "J1": (82.5, 19.75, 0),
    # --- SIM below the nRF, card in/out through the bottom (long) edge
    "J3": (68.0, 39.86, 0), "C18": (67.2, 31.0, 0), "U8": (58.0, 35.5, 0),
    # --- SWD Tag-Connect, bottom right
    "J4": (82.0, 31.5, 90),
    # --- 12V divider at AIN0 (nRF left side), away from the buck
    # R1 pad 1 (DIV_TOP) up, VBAT_SENSE node (R1.2/R2/C9/TP6/D5) kept in one column at x 60-62,
    # clear of the nRF left-side escapes; one trace runs to AIN0 (pin 73)
    "R1": (60.2, 20.5, -90), "R2": (61.0, 22.85, 0), "C9": (61.0, 24.05, 0),
    "TP6": (60.3, 25.65, 0), "D5": (60.5, 28.8, 90),
    # --- divider switch, LED, optional ADC, VDD_GPIO LDO (top right)
    "Q2": (62.0, 2.6, 0), "Q3": (62.0, 6.6, 0),
    "R4": (64.6, 2.6, 90), "R5": (64.6, 6.6, 90), "R9": (65.8, 6.6, 90),
    "U4": (69.0, 3.0, 0), "R13": (68.0, 6.6, 90), "R14": (69.2, 6.6, 90),
    "D4": (73.5, 2.0, 0), "R12": (73.5, 4.2, 0),
    "TP5": (76.5, 6.5, 0), "C21": (72.0, 9.6, 0),
    "U2": (75.0, 12.5, 0), "C8": (71.6, 12.5, 90), "C17": (70.3, 12.5, 90),
    "C16": (64.6, 19.5, -90),                   # 100 nF at VDD_GPIO (U3 pin 65), GND pad on pin 66
    "C11": (78.0, 12.5, 90),
    "TP7": (15.4, 44.0, 0),                     # GND probe point between the CH4 test pads
}

ROW_Y = {1: 18.5, 2: 27.0, 3: 35.5, 4: 44.0}   # CAN channel row centres


def can_row(n):
    """One CAN channel as a row: ESD at J5 (above) -> CMC/bypass -> test pads -> transceiver ->
    TX link / pull-ups -> controller -> crystal -> SPI series/pull-up resistors."""
    y = ROW_Y[n]
    p = {
        # test pads in line with the HC/LC approach (connector side), then CMC + 0R bypasses;
        # the H/L swap for the transceiver (L above H) happens at x 25.6-27.4 with one via pair
        f"TP{n}01": (17.7, y - 2.6, 0), f"TP{n}02": (17.7, y + 2.6, 0),
        f"L{n}01": (22.2, y, 0), f"R{n}01": (22.2, y - 2.6, 0), f"R{n}02": (22.2, y + 2.6, 0),
        f"U{n}02": (31.6, y, 180),
        f"C{n}05": (29.4, y - 3.45, 0), f"C{n}04": (33.6, y - 3.45, 0),
        f"C{n}03": (36.1, y - 3.0, 90),
        f"U{n}01": (42.4, y, 90),
        f"Y{n}01": (49.4, y + 0.4, 0),
        f"C{n}01": (52.3, y + 1.2, 90), f"C{n}02": (52.3, y - 1.2, 90),
        f"R{n}03": (53.6, y - 1.2, 90), f"R{n}04": (54.8, y - 1.2, 90), f"R{n}09": (53.6, y + 1.2, 90),
    }
    if n != 4:   # CH4 has no TX link footprint and no S control (hard listen-only)
        p.update({
            f"R{n}07": (29.4, y + 3.45, 0), f"R{n}08": (33.6, y + 3.45, 0),
            f"R{n}06": (36.1, y - 1.0, 90), f"R{n}05": (36.1, y + 1.9, 90),
        })
    return p


for _n in range(1, 5):
    PLACE.update(can_row(_n))

FIDUCIALS = [(11.5, 46.4), (43.5, 1.6), (77.0, 1.8)]


# ----------------------------------------------------------------------------- helpers
def P(x, y):
    return pcbnew.VECTOR2I(MM(OX + x), MM(OY + y))


def fp_lib_paths():
    libs = {}
    t = (HW / "fp-lib-table").read_text(encoding="utf-8")
    for name, uri in re.findall(r'\(lib \(name "([^"]+)"\)\(type "[^"]+"\)\(uri "([^"]+)"\)', t):
        libs[name] = uri.replace("${KIPRJMOD}", str(HW))
    return libs


PRJ_LIBS = fp_lib_paths()


def load_fp(lib_id):
    lib, name = lib_id.split(":", 1)
    path = PRJ_LIBS.get(lib, str(KFP / f"{lib}.pretty"))
    fp = pcbnew.FootprintLoad(path, name)
    if fp is None:
        raise SystemExit(f"footprint not found: {lib_id} in {path}")
    fp.SetFPID(pcbnew.LIB_ID(lib, name))
    return fp


SILK_REF_KEEP = re.compile(r"^(U(?!1$)|J(?!3$)|D1$|Y|F1$)")
SILK_REF_CENTRE = re.compile(r"^U(1\d\d|2\d\d|3\d\d|4\d\d|15)$")


def quiet_refs(fp, ref):
    """Small passives: move the reference to F.Fab (the assembly drawing) so the silkscreen stays
    legible on a dense board; ICs, connectors, crystals and test pads keep a silk reference."""
    r = fp.Reference()
    r.SetTextSize(pcbnew.VECTOR2I(MM(0.8), MM(0.8)))
    r.SetTextThickness(MM(0.12))
    if not SILK_REF_KEEP.match(ref):
        r.SetLayer(pcbnew.F_Fab)
    elif SILK_REF_CENTRE.match(ref):
        r.SetPosition(fp.GetPosition())       # on the package body, clear of the pads
        r.SetTextAngleDegrees(0)


def add_text(board, text, x, y, layer, size=0.8, rot=0, mirror=False, thick=0.15, just_left=False):
    t = pcbnew.PCB_TEXT(board)
    t.SetText(text)
    t.SetPosition(P(x, y))
    t.SetLayer(layer)
    t.SetTextSize(pcbnew.VECTOR2I(MM(size), MM(size)))
    t.SetTextThickness(MM(thick))
    t.SetTextAngleDegrees(rot)
    if mirror:
        t.SetMirrored(True)
    if just_left:
        t.SetHorizJustify(pcbnew.GR_TEXT_H_ALIGN_LEFT)
    board.Add(t)
    return t


def add_rect(board, x0, y0, x1, y1, layer, w=0.12):
    s = pcbnew.PCB_SHAPE(board)
    s.SetShape(pcbnew.SHAPE_T_RECT)
    s.SetStart(P(x0, y0))
    s.SetEnd(P(x1, y1))
    s.SetLayer(layer)
    s.SetWidth(MM(w))
    board.Add(s)


def outline(board):
    r = CORNER_R
    segs = [((r, 0), (BW - r, 0)), ((BW, r), (BW, BH - r)), ((BW - r, BH), (r, BH)), ((0, BH - r), (0, r))]
    for a, b in segs:
        s = pcbnew.PCB_SHAPE(board)
        s.SetShape(pcbnew.SHAPE_T_SEGMENT)
        s.SetStart(P(*a))
        s.SetEnd(P(*b))
        s.SetLayer(pcbnew.Edge_Cuts)
        s.SetWidth(MM(0.1))
        board.Add(s)
    k = r * (1 - 0.70710678)
    arcs = [((0, r), (k, k), (r, 0)), ((BW - r, 0), (BW - k, k), (BW, r)),
            ((BW, BH - r), (BW - k, BH - k), (BW - r, BH)), ((r, BH), (k, BH - k), (0, BH - r))]
    for a, m, b in arcs:
        s = pcbnew.PCB_SHAPE(board)
        s.SetShape(pcbnew.SHAPE_T_ARC)
        s.SetArcGeometry(P(*a), P(*m), P(*b))
        s.SetLayer(pcbnew.Edge_Cuts)
        s.SetWidth(MM(0.1))
        board.Add(s)


def rect_outline(poly, x0, y0, x1, y1):
    """Add a closed rectangle (board-local mm) as a new outline of a SHAPE_POLY_SET."""
    idx = poly.NewOutline()
    for x, y in ((x0, y0), (x1, y0), (x1, y1), (x0, y1)):
        poly.Append(MM(OX + x), MM(OY + y), idx)
    poly.Outline(idx).SetClosed(True)


def poly_outline(poly, pts):
    """Add a closed polygon (board-local mm points) as a new outline of a SHAPE_POLY_SET."""
    idx = poly.NewOutline()
    for x, y in pts:
        poly.Append(MM(OX + x), MM(OY + y), idx)
    poly.Outline(idx).SetClosed(True)


def add_zone(board, net, layer, rect, priority=0, name="", clearance=None, rule=None):
    z = pcbnew.ZONE(board)
    z.SetLayer(layer)
    if len(rect) == 4 and not isinstance(rect[0], (tuple, list)):
        rect_outline(z.Outline(), *rect)
    else:
        poly_outline(z.Outline(), rect)
    if rule:
        z.SetIsRuleArea(True)
        z.SetLayerSet(rule["layers"])
        z.SetDoNotAllowTracks(rule.get("tracks", True))
        z.SetDoNotAllowVias(rule.get("vias", True))
        z.SetDoNotAllowPads(rule.get("pads", False))
        z.SetDoNotAllowFootprints(rule.get("footprints", False))
        z.SetDoNotAllowZoneFills(rule.get("fills", False))
    else:
        z.SetNet(net)
        z.SetAssignedPriority(priority)
        z.SetFillMode(pcbnew.ZONE_FILL_MODE_POLYGONS)
        z.SetThermalReliefGap(MM(0.25))
        z.SetThermalReliefSpokeWidth(MM(0.3))
        z.SetMinThickness(MM(0.15))
        z.SetIslandRemovalMode(pcbnew.ISLAND_REMOVAL_MODE_ALWAYS)
        # KiCad's default zone clearance is 0.5 mm, which would keep the GND pours off the nRF's
        # 0.5 mm-pitch GND pins and turn the RF CPWG gap into 0.5 mm. Use the board minimum and let
        # the net classes (RF/CAN/Power 0.2 mm) set the larger gaps.
        z.SetLocalClearance(MM(clearance if clearance is not None else RULES["clearance"]))
    if name:
        z.SetZoneName(name)
    board.Add(z)
    return z


# ----------------------------------------------------------------------------- build
def build():
    comps, nets = read_netlist(NET)
    missing = sorted(set(comps) - set(PLACE))
    extra = sorted(set(PLACE) - set(comps))
    if missing or extra:
        raise SystemExit(f"placement table mismatch: missing={missing} extra={extra}")

    board = pcbnew.BOARD()
    ds = board.GetDesignSettings()
    board.SetCopperLayerCount(4)
    board.SetLayerName(pcbnew.In1_Cu, "In1.Cu")
    board.SetLayerName(pcbnew.In2_Cu, "In2.Cu")
    board.SetLayerType(pcbnew.In1_Cu, pcbnew.LT_POWER)
    board.SetLayerType(pcbnew.In2_Cu, pcbnew.LT_MIXED)
    ds.SetBoardThickness(MM(1.6))

    # design rules (also mirrored into the .kicad_pro below)
    ds.m_MinClearance = MM(RULES["clearance"])
    ds.m_TrackMinWidth = MM(RULES["track"])
    ds.m_ViasMinSize = MM(RULES["min_via"])
    ds.m_MinThroughDrill = MM(RULES["min_drill"])
    ds.m_ViasMinAnnularWidth = MM(RULES["annular"])
    ds.m_CopperEdgeClearance = MM(RULES["edge"])
    ds.m_HoleClearance = MM(RULES["hole_clear"])
    ds.m_HoleToHoleMin = MM(RULES["hole_to_hole"])

    # nets
    netinfo = {}
    for n in sorted(nets, key=lambda n: n["code"]):
        ni = pcbnew.NETINFO_ITEM(board, n["name"])
        board.Add(ni)
        netinfo[n["name"]] = ni
    pin_net = {(r, p): n["name"] for n in nets for r, p in n["nodes"]}

    # footprints
    for ref in sorted(comps):
        c = comps[ref]
        fp = load_fp(c["footprint"])
        fp.SetReference(ref)
        fp.SetValue(c["value"])
        fp.SetPath(pcbnew.KIID_PATH("/" + c["tstamp"]))
        for key, val in c["props"].items():
            if key in ("Sheetname", "Sheetfile", "dnp") or key.startswith("ki_"):
                continue
            fp.SetField(key, val)
            f = fp.GetField(key)
            f.SetVisible(False)
            f.SetLayer(pcbnew.F_Fab)
        desc = c["fields"].get("Description", "")
        fp.GetField("Description").SetText(desc) if fp.GetField("Description") else fp.SetField("Description", desc)
        fp.SetDNP(c["dnp"])
        if ref == "U3":   # LGA module: solid GND pour connection (0.3 x 0.45 mm pads cannot take spokes)
            fp.SetLocalZoneConnection(pcbnew.ZONE_CONNECTION_FULL)
        fp.SetExcludedFromBOM(False)        # every symbol is in_bom yes (library TP/Tag-Connect default to excluded)
        quiet_refs(fp, ref)
        x, y, rot = PLACE[ref]
        fp.SetPosition(P(x, y))
        fp.SetOrientationDegrees(rot)
        for pad in fp.Pads():
            net = pin_net.get((ref, pad.GetNumber()))
            if net:
                pad.SetNet(netinfo[net])
        board.Add(fp)

    # board-only mechanicals: mounting holes + fiducials
    for i, (x, y) in enumerate(HOLES, 1):
        fp = load_fp("MountingHole:MountingHole_3.2mm_M3")
        fp.SetReference(f"H{i}")
        fp.SetValue("#4 screw, Hammond 1591XXB post")
        fp.SetBoardOnly(True)
        fp.SetExcludedFromBOM(True)
        fp.SetExcludedFromPosFiles(True)
        fp.SetPosition(P(x, y))
        board.Add(fp)
    for i, (x, y) in enumerate(FIDUCIALS, 1):
        fp = load_fp("Fiducial:Fiducial_1mm_Mask2mm")
        fp.SetReference(f"FID{i}")
        fp.SetValue("Fiducial")
        fp.Reference().SetLayer(pcbnew.F_Fab)
        fp.SetBoardOnly(True)
        fp.SetExcludedFromBOM(True)
        fp.SetPosition(P(x, y))
        board.Add(fp)

    outline(board)
    silk(board)
    zones(board, netinfo)
    return board


def silk(board):
    FS, BS = pcbnew.F_SilkS, pcbnew.B_SilkS
    # DNP TX links CH1-3: boxed on the top, label next to each, full text on both sides
    for n in (1, 2, 3):
        x, y, _ = PLACE[f"R{n}05"]
        add_rect(board, x - 0.75, y - 1.25, x + 0.75, y + 1.25, FS)
        add_text(board, f"TX ENABLE CH{n} - DO NOT FIT", x, y, BS, size=0.8, mirror=True)
    # top-side legend in the free strip right of the CAN rows
    for i, line in enumerate(("TX ENABLE CH1", "TX ENABLE CH2", "TX ENABLE CH3", "- DO NOT FIT", "(boxed 0R links)")):
        add_text(board, line, 8.6 + i * 1.15, 38.6, FS, size=0.8, rot=90)
    # J5 pin legend (bottom side, mirrored), board name
    j5 = ["1 OBD16 +12V", "2 GND", "3 GND", "4/5 CH1 H/L (EV or OBD 6/14)", "6/7 CH2 H/L Thermal",
          "8/9 CH3 H/L Body", "10/11 CH4 H/L Inverter (RX only)"]
    for i, line in enumerate(j5):
        add_text(board, line, 66.0, 36.0 + i * 1.4, BS, size=0.8, mirror=True)
    add_text(board, "OCEAN LIVE DEVICE v0.2", 43.0, 4.0, BS, size=1.2, mirror=True, thick=0.2)
    add_text(board, "4x CAN FD listen-only / nRF9151 LTE-M", 43.0, 6.0, BS, size=0.8, mirror=True)
    add_text(board, "J5", 3.4, 34.2, FS, size=0.8)
    add_text(board, "ANT", 82.5, 23.2, FS, size=0.8)
    add_text(board, "SIM", 60.0, 46.7, FS, size=0.8)
    add_text(board, "SWD", 82.0, 36.0, FS, size=0.8)
    for n in range(1, 5):
        add_text(board, f"CH{n}", 20.2, ROW_Y[n] - 4.25, FS, size=0.8)


def zones(board, netinfo):
    gnd = netinfo["/GND"]
    full = (0.3, 0.3, BW - 0.3, BH - 0.3)
    # In1: solid GND reference plane under everything (no splits)
    add_zone(board, gnd, pcbnew.In1_Cu, full, 0, "GND_In1")
    # In2: GND fill, with 5V0 under the buck output, 5V_CAN under the transceivers,
    # 3V3_CAN under the controllers/flash. No power pour under the RF path (stays GND).
    add_zone(board, gnd, pcbnew.In2_Cu, full, 0, "GND_In2")
    # 5V0 on In2: under the buck output, east along y 9.4-13.8 to U2 (3V3 LDO) and down x 59.3-61.3
    # to FB1/C10 (nRF VDD_SIP feed), so the 0.5 A modem supply never crosses the signal layers.
    # U1's FB/VOUT pin senses this plane through a via next to the pin.
    add_zone(board, netinfo["/5V0"], pcbnew.In2_Cu,
             [(31.0, 0.5), (47.0, 0.5), (47.0, 9.4), (79.0, 9.4), (79.0, 13.8), (61.3, 13.8),
              (61.3, 32.0), (59.3, 32.0), (59.3, 13.8), (31.0, 13.8)], 1, "5V0_In2")
    # VDD_SIP island on In2 under the bulk caps (C13/C12/C34) and FB1: ties them together through
    # vias so no VDD_SIP copper has to cross the SIM/SWD escape area on F.Cu. Pin 14 -> C12 is direct.
    add_zone(board, netinfo["/VDD_SIP"], pcbnew.In2_Cu, (65.8, 29.2, 77.0, 32.2), 1, "VDD_SIP_In2")
    add_zone(board, netinfo["/5V_CAN"], pcbnew.In2_Cu, (27.6, 14.2, 35.4, 47.6), 1, "5V_CAN_In2")
    add_zone(board, netinfo["/3V3_CAN"], pcbnew.In2_Cu, (35.8, 14.2, 59.0, 47.6), 1, "3V3_CAN_In2")
    # outer layers: GND pour (stitched later during routing)
    add_zone(board, gnd, pcbnew.F_Cu, full, 0, "GND_F")
    add_zone(board, gnd, pcbnew.B_Cu, full, 0, "GND_B")
    # RF keepout (Nordic nRF91 HW guidance: continuous GND under/around the 50 ohm line, no other
    # signals crossing it): no tracks on In2/B.Cu from the ANT pin to the u.FL. Vias are allowed
    # here so the line can be fenced with GND stitching vias; ocean-live-device.kicad_dru rejects
    # any non-GND via in this area.
    ls = pcbnew.LSET()
    ls.AddLayer(pcbnew.In2_Cu)
    ls.AddLayer(pcbnew.B_Cu)
    add_zone(board, None, pcbnew.In2_Cu, (75.6, 16.4, BW - 0.3, 23.3), name="RF_KEEPOUT",
             rule={"layers": ls, "tracks": True, "vias": False})
    # u.FL signal pad: void In1 under it so the 1 mm pad references In2 GND (pad capacitance over
    # 0.21 mm prepreg would otherwise pull the connector well below 50 ohm). Judgement, not Nordic text.
    jx, jy, _ = PLACE["J1"]
    ls1 = pcbnew.LSET()
    ls1.AddLayer(pcbnew.In1_Cu)
    add_zone(board, None, pcbnew.In1_Cu, (jx - 1.52 - 0.75, jy - 0.75, jx - 1.52 + 0.75, jy + 0.75),
             name="UFL_PAD_VOID", rule={"layers": ls1, "tracks": True, "vias": True, "fills": True})
    # buck switch node: keep other signals off B.Cu right under SW/L1
    ls2 = pcbnew.LSET()
    ls2.AddLayer(pcbnew.B_Cu)
    add_zone(board, None, pcbnew.B_Cu, (29.5, 8.5, 39.2, 14.0), name="BUCK_SW_KEEPOUT",
             rule={"layers": ls2, "tracks": True, "vias": False})


STACKUP = """\t\t(stackup
\t\t\t(layer "F.SilkS" (type "Top Silk Screen"))
\t\t\t(layer "F.Paste" (type "Top Solder Paste"))
\t\t\t(layer "F.Mask" (type "Top Solder Mask") (thickness 0.01))
\t\t\t(layer "F.Cu" (type "copper") (thickness 0.035))
\t\t\t(layer "dielectric 1" (type "prepreg") (thickness 0.2104) (material "7628") (epsilon_r 4.4) (loss_tangent 0.02))
\t\t\t(layer "In1.Cu" (type "copper") (thickness 0.0152))
\t\t\t(layer "dielectric 2" (type "core") (thickness 1.065) (material "FR4 NP155F") (epsilon_r 4.43) (loss_tangent 0.02))
\t\t\t(layer "In2.Cu" (type "copper") (thickness 0.0152))
\t\t\t(layer "dielectric 3" (type "prepreg") (thickness 0.2104) (material "7628") (epsilon_r 4.4) (loss_tangent 0.02))
\t\t\t(layer "B.Cu" (type "copper") (thickness 0.035))
\t\t\t(layer "B.Mask" (type "Bottom Solder Mask") (thickness 0.01))
\t\t\t(layer "B.Paste" (type "Bottom Solder Paste"))
\t\t\t(layer "B.SilkS" (type "Bottom Silk Screen"))
\t\t\t(copper_finish "HAL lead-free")
\t\t\t(dielectric_constraints no)
\t\t)
"""


def insert_stackup():
    t = PCB.read_text(encoding="utf-8")
    t = re.sub(r"\(stackup.*?\n\t\t\)\n", "", t, flags=re.S)
    t = t.replace("\t(setup\n", "\t(setup\n" + STACKUP, 1)
    PCB.write_text(t, encoding="utf-8")


DRU = HW / "ocean-live-device.kicad_dru"
DRU_TEXT = """(version 1)

# Written by tools/gen_pcb.py. The RF_KEEPOUT rule area allows vias so the 50 ohm line can be
# fenced with GND vias; any other net's via there is an error.
(rule "RF area: GND vias only"
	(constraint disallow via)
	(condition "A.Type == 'Via' && A.NetName != '/GND' && A.intersectsArea('RF_KEEPOUT')"))
"""


def write_dru():
    DRU.write_text(DRU_TEXT, encoding="utf-8")


def write_project():
    pro = json.loads(PRO.read_text(encoding="utf-8")) if PRO.exists() else {}
    classes = [{"name": "Default", "clearance": RULES["clearance"], "track_width": RULES["track"],
                "via_diameter": RULES["via"], "via_drill": RULES["drill"],
                "diff_pair_width": 0.2, "diff_pair_gap": 0.25, "diff_pair_via_gap": 0.25,
                "microvia_diameter": 0.3, "microvia_drill": 0.1, "bus_width": 12, "line_style": 0,
                "pcb_color": "rgba(0, 0, 0, 0.000)", "schematic_color": "rgba(0, 0, 0, 0.000)",
                "wire_width": 6, "priority": 2147483647}]
    for i, (name, (cl, tw, vd, vdr, dpw, dpg)) in enumerate(NETCLASSES.items()):
        d = dict(classes[0])
        d.update(name=name, clearance=cl, track_width=tw, via_diameter=vd, via_drill=vdr, priority=i)
        if dpw:
            d.update(diff_pair_width=dpw, diff_pair_gap=dpg, diff_pair_via_gap=dpg)
        classes.append(d)
    patterns = ([{"netclass": "Power", "pattern": n} for n in POWER_NETS]
                + [{"netclass": "GND", "pattern": "/GND"}]
                + [{"netclass": "CAN", "pattern": n} for n in CAN_NETS]
                + [{"netclass": "RF", "pattern": n} for n in RF_NETS])
    pro["net_settings"] = {"classes": classes, "meta": {"version": 4}, "net_colors": None,
                           "netclass_assignments": None, "netclass_patterns": patterns}
    board = pro.setdefault("board", {})
    dset = board.setdefault("design_settings", {})
    dset["rules"] = {
        "min_clearance": RULES["clearance"], "min_track_width": RULES["track"],
        "min_via_diameter": RULES["min_via"], "min_through_hole_diameter": RULES["min_drill"],
        "min_via_annular_width": RULES["annular"], "min_copper_edge_clearance": RULES["edge"],
        "min_hole_clearance": RULES["hole_clear"], "min_hole_to_hole": RULES["hole_to_hole"],
        "min_microvia_diameter": 0.2, "min_microvia_drill": 0.1, "min_silk_clearance": 0.0,
        "min_text_height": 0.8, "min_text_thickness": 0.12, "solder_mask_to_copper_clearance": 0.0,
        "min_connection": 0.0, "min_resolved_spokes": 1, "min_groove_width": 0.0,
        "max_error": 0.005, "solder_mask_clearance": 0.0, "solder_mask_min_width": 0.0,
        "use_height_for_length_calcs": True, "allow_blind_buried_vias": False, "allow_microvias": False,
    }
    dset["track_widths"] = [0.0, 0.15, 0.2, 0.32, 0.4, 0.5, 0.8]
    dset["via_dimensions"] = [{"diameter": 0.0, "drill": 0.0}, {"diameter": 0.6, "drill": 0.3},
                              {"diameter": 0.8, "drill": 0.4}]
    dset["diff_pair_dimensions"] = [{"width": 0.0, "gap": 0.0, "via_gap": 0.0},
                                    {"width": 0.2, "gap": 0.45, "via_gap": 0.45}]
    PRO.write_text(json.dumps(pro, indent=2), encoding="utf-8")


def report_pads(board):
    """Print a few pad positions so the orientation choices can be checked."""
    chk = [("J5", "1"), ("J5", "11"), ("U3", "35"), ("U3", "14"), ("U3", "61"), ("U3", "73"),
           ("U101", "1"), ("U101", "14"), ("U102", "7"), ("U102", "4"), ("J1", "1"), ("J3", "C1")]
    for ref, pad in chk:
        fp = board.FindFootprintByReference(ref)
        for p in fp.Pads():
            if p.GetNumber() == pad:
                v = p.GetPosition()
                print(f"  {ref}.{pad}: ({pcbnew.ToMM(v.x) - OX:.2f}, {pcbnew.ToMM(v.y) - OY:.2f})")
                break


def main():
    board = build()
    print("filling zones ...")
    pcbnew.ZONE_FILLER(board).Fill(board.Zones())
    pcbnew.SaveBoard(str(PCB), board)
    insert_stackup()
    write_project()
    write_dru()
    n_fp = len(list(board.GetFootprints()))
    print(f"wrote {PCB.name}: {n_fp} footprints, {board.GetNetCount()} nets, {BW} x {BH} mm")
    report_pads(board)


if __name__ == "__main__":
    main()
