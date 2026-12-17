"""Generate hw/nova-light-2.kicad_pcb: outline, stackup, rules, placement, zones (no tracks).

Driftwood Buoy 2 (internal name Nova Light 2), rev A. Run with the system python3 (KiCad 10.0.8,
`import pcbnew` works), from anywhere:
    python3 light2/hw/tools/gen_pcb.py
Inputs : nova-light-2.net (kicad-cli sch export netlist), fp-lib-table, KiCad's footprint libraries.
Outputs: nova-light-2.kicad_pcb (overwritten; NO tracks), nova-light-2.kicad_dru, design rules
         in nova-light-2.kicad_pro (the net classes written by gen_schematic.py are kept).

Board: 100 x 84 mm, 4 layers (JLC04161H-7628, as v0.2), everything SMD on the top side.
Coordinates are board-local mm, origin at the top-left corner, x right, y down.

Floor plan (DESIGN.md 15):
  * left edge: J5 (CH1-4) and J7 (CH5-8), JST GH 10-way, mating face on the edge, pin 1 (+12 V) up;
  * CAN block x 8-47: eight identical rows at 8.8 mm pitch (y 13-83.4): ESD -> transceiver
    (rot 180, bus pins toward the ESD) -> MCP2518FD (rot 90) -> 40 MHz crystal -> passives;
  * top band y 0-13: 12 V input chain (v0.2 order) -> U1 always-on buck -> U5 awake buck ->
    U7 3V3_CAN buck -> Q4 CAN power switch, GNSS bias near J2;
  * top right: U3 nRF9151 (rot 90 as v0.2: SPI/CS toward the CAN block, ANT toward the right
    edge), J1 LTE U.FL on the right edge, J2 GNSS U.FL on the top edge, J3 SIM below U3 with
    the card slot on the right edge, J4 TC2030 (no part) at U3's SWD corner;
  * bottom right: U20 ESP32-C3-WROOM-02U (module U.FL near the right edge), U9/U10 Wi-Fi power;
  * bottom middle: J6 USB-C on the bottom edge, U34 ESD, U30 RP2040 programmer, U33 isolation.

Placement = explicit table (PLACE, can_row) for ICs, connectors, inductors, RF parts and the
parts whose spot matters, plus a deterministic greedy placer for the remaining passives: each
goes to the free spot nearest its HINT pad (or the centroid of the pads it connects to), on a
0.1 mm occupancy grid of courtyards (+0.1 mm gap). Re-running throws away anything done by hand.
"""
import json
import math
import os
import re
import sys
from pathlib import Path

import numpy as np
import pcbnew

HW = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(HW / "tools"))
from netlist_read import read_netlist  # noqa: E402

PROJECT = "nova-light-2"
NET = HW / f"{PROJECT}.net"
PCB = HW / f"{PROJECT}.kicad_pcb"
PRO = HW / f"{PROJECT}.kicad_pro"
DRU = HW / f"{PROJECT}.kicad_dru"
KFP = Path(os.environ.get("KICAD10_FOOTPRINT_DIR", "/usr/share/kicad/footprints"))

# ----------------------------------------------------------------------------- board geometry
BW, BH = 100.0, 84.0
OX, OY = 100.0, 60.0           # page position of the board's top-left corner
CORNER_R = 1.0
HOLES = [(4.0, 4.0), (BW - 4.0, 4.0), (4.0, BH - 4.0), (BW - 4.0, BH - 4.0)]   # M3, enclosure TBD
MM = pcbnew.FromMM
RULES = dict(clearance=0.15, track=0.15, via=0.6, drill=0.3, edge=0.3, hole_clear=0.25,
             hole_to_hole=0.25, annular=0.13, min_via=0.5, min_drill=0.3)

TOP_BAND = 13.0                 # y of the first CAN row's top
ROW_PITCH = 8.8
ROW_Y = {n: TOP_BAND + ROW_PITCH * (n - 0.5) for n in range(1, 9)}

# ----------------------------------------------------------------------------- explicit placement
U3X, U3Y = 83.0, 24.0                      # nRF9151 centre (rot 90)
LTE_Y = U3Y - 2.25                         # ANT pin 35 row -> J1
GPS_X = U3X + 4.25                         # GPS pin 42 column -> J2
U20X, U20Y = BW - 10.5, BH - 15.2              # ESP32-C3 module (U.FL corner near the right edge)
J6X = 58.0                                 # USB-C on the bottom edge
U30X, U30Y = 59.0, BH - 20.4                   # RP2040 (rot 180: USB pins face J6)

PLACE = {
    # --- harness connectors, left edge (pin 1 = +12 V at the top of each)
    "J5": (3.25, (ROW_Y[1] + ROW_Y[4]) / 2, -90),
    "J7": (3.25, (ROW_Y[5] + ROW_Y[8]) / 2, -90),
    # --- 12 V input chain along the top edge (v0.2 order): R8 link -> F1 PTC -> D1 TVS / Q1 -> pi
    "R8": (10.2, 11.6, 0), "F1": (12.0, 7.4, 0), "D1": (20.6, 3.9, 180), "Q1": (17.9, 10.7, 180),
    "C31": (31.0, 4.2, 0),                     # DNP damping electrolytic (footprint only)
    "FB2": (24.8, 10.9, 0),
    # --- U1 always-on buck (LMR36506R5): C2 at VIN/GND, L1 straight off SW
    "U1": (40.6, 9.6, 0), "L1": (45.9, 9.6, 0),
    # --- U5 awake buck (LMR38020, SO-8 PowerPAD) and its inductor
    "U5": (56.2, 5.0, 0), "L2": (63.6, 5.0, 0),
    # --- U7 3V3_CAN buck and Q4 CAN power switch (feed the In2 islands under the CAN block)
    "U7": (71.0, 3.2, 0), "L3": (75.6, 4.2, 0), "Q4": (70.6, 8.6, 90),
    # --- nRF9151 and RF
    "U3": (U3X, U3Y, 90),
    "J1": (BW - 3.5, LTE_Y, 0),
    "R11": (U3X + 8.3, LTE_Y, 0), "C19": (U3X + 6.9, LTE_Y - 1.5, 90), "C20": (U3X + 9.7, LTE_Y - 1.5, 90),
    "J2": (GPS_X, 3.0, 90),
    "C24": (GPS_X, 8.2, 90), "R65": (GPS_X, 13.0, 90),
    "C21": (GPS_X + 1.55, 15.4, 0), "C23": (GPS_X + 1.55, 10.6, 0), "L5": (GPS_X + 1.55, 6.4, 180),
    # --- nRF support (v0.2 offsets where they still apply)
    "C15": (U3X + 6.9, U3Y + 4.0, -90),        # DEC0, pad 1 level with pin 24
    "C12": (U3X + 2.6, U3Y + 10.2, 0), "C34": (U3X - 1.1, U3Y + 10.2, 0), "C13": (U3X + 6.3, U3Y + 10.2, 0),
    "J3": (BW - 8.2, 44.8, 90),                # SIM, card slot on the right edge
    "J4": (73.6, 37.0, 0),                     # TC2030-FP, legged (no part fitted)
    "U15": (67.6, 26.4, 0),                    # log flash on bus A
    "U11": (50.0, 44.2, 90),                   # HC21 interrupt AND gates, between the two buses
    # --- Wi-Fi
    "U20": (U20X, U20Y, 0),
    "U10": (76.0, BH - 18.4, 90), "L4": (76.0, BH - 13.6, 0), "U9": (75.0, BH - 5.8, 0),
    "U21": (77.0, BH - 24.6, 0), "U22": (77.0, BH - 21.9, 0),
    # --- USB-C programmer
    "J6": (J6X, BH - 3.9, 0), "U34": (J6X, BH - 11.8, 0), "U32": (J6X - 9.0, BH - 7.4, 0),
    "U30": (U30X, U30Y, 180), "Y30": (U30X - 1.0, U30Y - 7.4, 0), "U31": (U30X + 6.4, U30Y + 6.6, 0),
    "U33": (U30X + 11.6, U30Y - 3.6, 0),
    # --- LEDs at the bottom edge next to J6
    "D6": (J6X + 8.5, BH - 1.6, 0), "D30": (J6X - 8.0, BH - 1.6, 0),
}


def can_row(n):
    y = ROW_Y[n]
    return {
        f"D{n}01": (9.8, y, 0),                   # NUP2105L: pins 1/2 toward the connector
        f"U{n}02": (17.6, y, 180),                # CA-IF1051VS: bus pins 6/7 on the left
        f"U{n}01": (29.4, y, 90),                 # MCP2518FD: pins 1-7 bottom, 8-14 top
        f"Y{n}01": (37.4, y + 1.6, 0),
    }


for _n in range(1, 9):
    PLACE.update(can_row(_n))

# hints for the greedy placer: ref -> (anchor ref, anchor pad)  [the part goes as close as it can]
HINT = {
    # input chain / U1
    "TP1": ("R8", "1"), "TP2": ("R8", "2"), "D2": ("Q1", "1"), "R3": ("Q1", "1"),
    "C32": ("FB2", "1"), "C1": ("FB2", "2"), "TP3": ("FB2", "2"),
    "C2": ("U1", "3"), "C3": ("U1", "7"), "C4": ("U1", "6"), "R22": ("U1", "5"), "C33": ("U1", "5"),
    "C5": ("L1", "2"), "C6": ("L1", "2"), "TP4": ("L1", "2"),
    # always-on 5 V -> USB/12 V mux U6 -> 5V_SYS
    "U6": ("L1", "2"), "R40": ("U6", "4"), "R41": ("U6", "4"), "C40": ("U6", "6"), "C42": ("U6", "7"),
    "C7": ("U6", "7"), "TP10": ("U6", "7"),
    # U5 awake buck
    "C45": ("U5", "3"), "C43": ("U5", "3"), "C44": ("U5", "3"), "C46": ("U5", "7"), "R42": ("U5", "4"),
    "R43": ("U5", "5"), "R44": ("U5", "5"), "R46": ("U5", "2"), "R45": ("U5", "2"), "D3": ("U5", "2"),
    "C47": ("L2", "2"), "C48": ("L2", "2"), "TP11": ("L2", "2"),
    # U7 3V3_CAN, Q4/Q5 5V_CAN switch
    "C36": ("U7", "4"), "R55": ("U7", "1"), "R47": ("U7", "5"), "R48": ("U7", "5"), "C25": ("L3", "2"),
    "TP9": ("L3", "2"), "R15": ("Q4", "1"), "C30": ("Q4", "1"), "R20": ("Q4", "1"), "Q5": ("Q4", "1"),
    "R16": ("Q5", "1"), "C22": ("Q4", "3"), "C49": ("Q4", "3"), "TP8": ("Q4", "3"),
    "C38": ("U101", "14"), "C39": ("U801", "14"),
    # nRF9151
    "FB1": ("U3", "14"), "C10": ("FB1", "1"), "C11": ("FB1", "1"), "R10": ("U3", "10"), "C14": ("U3", "10"),
    "R19": ("U3", "9"), "U2": ("U3", "65"), "C8": ("U2", "2"), "C17": ("U3", "65"), "C16": ("U3", "65"),
    "TP5": ("U2", "2"), "R64": ("U3", "57"), "C18": ("J3", "C1"), "U8": ("J3", "C7"),
    "R1": ("U3", "2"), "R2": ("U3", "2"), "C9": ("U3", "2"), "TP6": ("U3", "2"), "D5": ("U3", "2"),
    "Q2": ("R1", "1"), "Q3": ("Q2", "1"), "R4": ("Q2", "1"), "R5": ("Q2", "1"), "R9": ("U3", "58"),
    "R23": ("U3", "61"), "R24": ("U3", "62"), "R25": ("U3", "78"), "R29": ("U3", "79"),
    "R26": ("U15", "1"), "R27": ("U15", "1"), "R28": ("U15", "3"), "C35": ("U15", "8"), "C37": ("U15", "8"),
    "C27": ("U11", "14"), "R12": ("D6", "2"), "TP30": ("U3", "11"),
    "R61": ("U3", "6"), "R62": ("U3", "6"),
    # GNSS bias (near J2)
    "C26": ("L5", "1"), "R68": ("L5", "1"), "Q6": ("R68", "1"), "R66": ("Q6", "1"), "Q7": ("Q6", "1"),
    "R67": ("Q7", "1"),
    # Wi-Fi
    "C53": ("U20", "1"), "C54": ("U20", "1"), "R56": ("U20", "2"), "C55": ("U20", "2"), "Q30": ("U20", "2"),
    "R34": ("Q30", "1"), "R57": ("U20", "8"), "Q31": ("U20", "8"), "R35": ("Q31", "1"), "R58": ("U20", "7"),
    "R59": ("U20", "16"), "TP20": ("U20", "13"), "TP21": ("U20", "14"), "C56": ("U21", "5"), "C57": ("U22", "5"),
    "R60": ("U33", "11"), "TP12": ("L4", "2"),
    "C51": ("U10", "4"), "C52": ("L4", "2"), "R51": ("U10", "5"), "R52": ("U10", "5"), "R54": ("U10", "1"),
    "R53": ("U10", "1"), "D4": ("U10", "1"), "R49": ("U9", "4"), "R50": ("U9", "4"), "TP15": ("U9", "7"),
    # USB-C / RP2040
    "R30": ("J6", "A5"), "R31": ("J6", "B5"), "C58": ("J6", "A4"), "TP13": ("J6", "A4"),
    "R32": ("U30", "47"), "R33": ("U30", "46"), "C59": ("U32", "3"), "C60": ("U32", "2"), "TP14": ("U32", "2"),
    "C61": ("U30", "1"), "C62": ("U30", "10"), "C63": ("U30", "22"), "C64": ("U30", "33"),
    "C65": ("U30", "42"), "C66": ("U30", "49"), "C67": ("U30", "44"), "C68": ("U30", "45"),
    "C69": ("U30", "23"), "C70": ("U30", "50"), "C71": ("U30", "48"), "C72": ("U30", "43"),
    "C73": ("Y30", "1"), "C74": ("Y30", "3"), "R36": ("U30", "21"), "R37": ("U30", "26"), "TP34": ("U30", "26"),
    "R38": ("U31", "1"), "TP32": ("R38", "2"), "TP33": ("R38", "2"), "C75": ("U31", "8"), "TP35": ("U30", "2"),
    "R39": ("D30", "2"), "C76": ("U33", "20"), "R63": ("U33", "19"),
    "TP7": ("J5", "2"),
}
for _n in range(1, 9):
    HINT.update({
        f"C{_n}01": (f"Y{_n}01", "1"), f"C{_n}02": (f"Y{_n}01", "3"),
        f"C{_n}03": (f"U{_n}01", "14"), f"C{_n}04": (f"U{_n}02", "3"), f"C{_n}05": (f"U{_n}02", "5"),
        f"R{_n}03": (f"U{_n}01", "13"), f"R{_n}04": (f"U{_n}01", "13"), f"R{_n}09": (f"U{_n}01", "12"),
        f"R{_n}06": (f"U{_n}02", "1"), f"R{_n}07": (f"U{_n}02", "8"), f"R{_n}08": (f"U{_n}02", "8"),
    })

FIDUCIALS = [(8.6, 1.6), (BW - 12.0, BH - 1.6), (BW - 2.0, 29.0)]
GAP = 0.20                     # extra courtyard-to-courtyard gap for the greedy placer
GRID = 0.1
GAP_DENSE = 0.6                # round the fine-pitch ICs: leave a routing channel between passives
DENSE_ANCHORS = {"U3", "U30", "U31", "U33", "U2", "U15", "U21", "U22", "U10", "U9"}

# greedy placer keep-outs (board-local rects): RF lines, U.FL areas, inside the CAN pair fan-out
NO_PLACE = [
    (U3X + 5.6, LTE_Y - 0.6, BW, LTE_Y + 0.6),            # LTE line
    (GPS_X - 0.6, 4.0, GPS_X + 0.6, U3Y - 5.6),           # GNSS line
    (5.0, TOP_BAND, 8.0, BH),                             # harness pad / CAN fan-out column
    # nRF9151 escape ring (left: SPI/CS, top: UARTs/GPIO, bottom: SWD/SIM/VDD)
    (U3X - 9.4, U3Y - 7.4, U3X - 6.0, U3Y + 7.4),
    (U3X - 7.4, U3Y - 9.0, GPS_X - 0.7, U3Y - 5.8),
    (U3X - 7.4, U3Y + 5.8, U3X + 6.4, U3Y + 9.0),
    # routing channels between the transceiver and the controller columns
]
NO_PLACE += [(22.9, ROW_Y[n] - 1.2, 24.6, ROW_Y[n] + 1.2) for n in range(1, 9)]
NO_PLACE_OK = set()


# ----------------------------------------------------------------------------- helpers
def P(x, y):
    return pcbnew.VECTOR2I(MM(OX + x), MM(OY + y))


def loc(v):
    return (pcbnew.ToMM(v.x) - OX, pcbnew.ToMM(v.y) - OY)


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


SILK_REF_KEEP = re.compile(r"^(U|J|D1$|Y|F1$|L[1-4]$|TP)")


def quiet_refs(fp, ref):
    r = fp.Reference()
    r.SetTextSize(pcbnew.VECTOR2I(MM(0.8), MM(0.8)))
    r.SetTextThickness(MM(0.12))
    if not SILK_REF_KEEP.match(ref):
        r.SetLayer(pcbnew.F_Fab)
    else:
        r.SetPosition(fp.GetPosition())
        r.SetTextAngleDegrees(0)
        if ref.startswith("TP") or re.match(r"^U\d0[12]$|^Y\d01$|^U(2[12]|3[1-4]|[2-9]|1[01])$", ref):
            r.SetLayer(pcbnew.F_Fab)       # dense areas: reference on the assembly drawing only


def add_text(board, text, x, y, layer, size=0.8, rot=0, mirror=False, thick=0.15):
    t = pcbnew.PCB_TEXT(board)
    t.SetText(text)
    t.SetPosition(P(x, y))
    t.SetLayer(layer)
    t.SetTextSize(pcbnew.VECTOR2I(MM(size), MM(size)))
    t.SetTextThickness(MM(thick))
    t.SetTextAngleDegrees(rot)
    if mirror:
        t.SetMirrored(True)
    board.Add(t)
    return t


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


def poly_outline(poly, pts):
    idx = poly.NewOutline()
    for x, y in pts:
        poly.Append(MM(OX + x), MM(OY + y), idx)
    poly.Outline(idx).SetClosed(True)


def rect_pts(x0, y0, x1, y1):
    return [(x0, y0), (x1, y0), (x1, y1), (x0, y1)]


def add_zone(board, net, layer, pts, priority=0, name="", clearance=None, rule=None):
    z = pcbnew.ZONE(board)
    z.SetLayer(layer)
    if len(pts) == 4 and not isinstance(pts[0], (tuple, list)):
        pts = rect_pts(*pts)
    poly_outline(z.Outline(), pts)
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
        z.SetLocalClearance(MM(clearance if clearance is not None else RULES["clearance"]))
    if name:
        z.SetZoneName(name)
    board.Add(z)
    return z


def lset(*layers):
    s = pcbnew.LSET()
    for ly in layers:
        s.AddLayer(ly)
    return s


# ----------------------------------------------------------------------------- greedy placer
class Occ:
    """0.1 mm occupancy grid of courtyard boxes; O(1) rectangle queries via an integral image."""

    def __init__(self):
        self.nx, self.ny = int(round(BW / GRID)), int(round(BH / GRID))
        self.g = np.zeros((self.ny, self.nx), dtype=np.int32)
        self.dirty = True

    def _idx(self, x0, y0, x1, y1):
        return (max(0, int(math.floor(x0 / GRID))), max(0, int(math.floor(y0 / GRID))),
                min(self.nx, int(math.ceil(x1 / GRID))), min(self.ny, int(math.ceil(y1 / GRID))))

    def mark(self, box):
        i0, j0, i1, j1 = self._idx(*box)
        self.g[j0:j1, i0:i1] = 1
        self.dirty = True

    def free(self, box):
        x0, y0, x1, y1 = box
        if x0 < 0.25 or y0 < 0.25 or x1 > BW - 0.25 or y1 > BH - 0.25:
            return False
        if self.dirty:
            self.ii = np.zeros((self.ny + 1, self.nx + 1), dtype=np.int64)
            self.ii[1:, 1:] = self.g.cumsum(0).cumsum(1)
            self.dirty = False
        i0, j0, i1, j1 = self._idx(*box)
        s = self.ii[j1, i1] - self.ii[j0, i1] - self.ii[j1, i0] + self.ii[j0, i0]
        return s == 0


def fp_geom(fp, rot):
    """Courtyard box (relative to the footprint origin) and pad offsets at `rot`."""
    fp.SetPosition(pcbnew.VECTOR2I(0, 0))
    fp.SetOrientationDegrees(rot)
    cy = fp.GetCourtyard(pcbnew.F_CrtYd)
    if cy.OutlineCount():
        bb = cy.BBox()
        box = (pcbnew.ToMM(bb.GetLeft()), pcbnew.ToMM(bb.GetTop()), pcbnew.ToMM(bb.GetRight()), pcbnew.ToMM(bb.GetBottom()))
    else:
        bb = fp.GetBoundingBox(False)
        box = (pcbnew.ToMM(bb.GetLeft()), pcbnew.ToMM(bb.GetTop()), pcbnew.ToMM(bb.GetRight()), pcbnew.ToMM(bb.GetBottom()))
    pads = {}
    for p in fp.Pads():
        v = p.GetPosition()
        pads.setdefault(p.GetNumber(), (pcbnew.ToMM(v.x), pcbnew.ToMM(v.y)))
    return box, pads


def place_all(comps, pin_net, fps):
    occ = Occ()
    for x0, y0, x1, y1 in NO_PLACE:
        occ.mark((x0, y0, x1, y1))
    for (hx, hy) in HOLES:
        occ.mark((hx - 3.5, hy - 3.5, hx + 3.5, hy + 3.5))
    for fx, fy in FIDUCIALS:
        occ.mark((fx - 1.1, fy - 1.1, fx + 1.1, fy + 1.1))
    pos = {}                                     # ref -> (x, y, rot)
    padxy = {}                                   # (ref, pad) -> (x, y)

    def commit(ref, x, y, rot, mark=True, gap=GAP):
        box, pads = fp_geom(fps[ref], rot)
        pos[ref] = (x, y, rot)
        for k, (px, py) in pads.items():
            padxy[(ref, k)] = (x + px, y + py)
        if mark:
            occ.mark((x + box[0] - gap / 2, y + box[1] - gap / 2, x + box[2] + gap / 2, y + box[3] + gap / 2))

    for ref, (x, y, rot) in PLACE.items():
        commit(ref, x, y, rot)

    net_pads = {}
    for (r, p), n in pin_net.items():
        net_pads.setdefault(n, []).append((r, p))

    def target(ref):
        if ref in HINT:
            a = HINT[ref]
            if a in padxy:
                return padxy[a], a
        pts = []
        for (r, p), n in pin_net.items():
            if r != ref or n == "/GND" or n.startswith("unconnected"):
                continue
            others = [padxy[k] for k in net_pads[n] if k[0] != ref and k in padxy]
            if others and len(net_pads[n]) <= 8:
                pts.append((sum(o[0] for o in others) / len(others), sum(o[1] for o in others) / len(others)))
        if pts:
            return (sum(p[0] for p in pts) / len(pts), sum(p[1] for p in pts) / len(pts)), None
        return None, None

    todo = [r for r in comps if r not in PLACE]
    order = [r for r in HINT if r in todo] + sorted((r for r in todo if r not in HINT),
                                                    key=lambda r: (-sum(1 for (a, _p) in pin_net if a == r), r))
    pending = list(order)
    for _round in range(3):
        later = []
        for ref in pending:
            t, anchor = target(ref)
            if t is None:
                later.append(ref)
                continue
            # the pad that should face the anchor: the one on the anchor's net
            want = None
            if anchor:
                an = pin_net.get(anchor)
                for (r, p), n in pin_net.items():
                    if r == ref and n == an:
                        want = p
            geo = {rot: fp_geom(fps[ref], rot) for rot in (0, 90, 180, 270)}
            best = None
            for ring in range(0, 300):
                r0, r1 = ring * 0.3, ring * 0.3 + 0.3
                cands = []
                steps = max(8, int(2 * math.pi * r1 / GRID / 2))
                for k in range(steps):
                    a = 2 * math.pi * k / steps
                    for rr in (r0, (r0 + r1) / 2):
                        x = round((t[0] + rr * math.cos(a)) / GRID) * GRID
                        y = round((t[1] + rr * math.sin(a)) / GRID) * GRID
                        for rot, (box, pads) in geo.items():
                            gp = GAP_DENSE if anchor and anchor[0] in DENSE_ANCHORS else GAP
                            b = (x + box[0] - gp / 2, y + box[1] - gp / 2, x + box[2] + gp / 2, y + box[3] + gp / 2)
                            if not occ.free(b):
                                continue
                            if want and want in pads:
                                px, py = x + pads[want][0], y + pads[want][1]
                            else:
                                px, py = x, y
                            score = math.hypot(px - t[0], py - t[1]) + 0.3 * math.hypot(x - t[0], y - t[1])
                            cands.append((score, x, y, rot))
                if cands:
                    best = min(cands)
                    break
            if best is None:
                raise SystemExit(f"no room for {ref}")
            commit(ref, best[1], best[2], best[3], gap=(GAP_DENSE if anchor and anchor[0] in DENSE_ANCHORS else GAP))
        if not later:
            break
        pending = later
    else:
        raise SystemExit(f"no target for {later}")
    return pos


# ----------------------------------------------------------------------------- build
def build():
    comps, nets = read_netlist(NET)
    extra = sorted(set(PLACE) - set(comps)) + sorted(r for r in HINT if r not in comps)
    if extra:
        raise SystemExit(f"placement table names unknown refs: {extra}")
    pin_net = {(r, p): n["name"] for n in nets for r, p in n["nodes"]}
    fps = {ref: load_fp(comps[ref]["footprint"]) for ref in comps}
    pos = place_all(comps, pin_net, fps)

    board = pcbnew.BOARD()
    ds = board.GetDesignSettings()
    board.SetCopperLayerCount(4)
    board.SetLayerName(pcbnew.In1_Cu, "In1.Cu")
    board.SetLayerName(pcbnew.In2_Cu, "In2.Cu")
    board.SetLayerType(pcbnew.In1_Cu, pcbnew.LT_POWER)
    board.SetLayerType(pcbnew.In2_Cu, pcbnew.LT_MIXED)
    ds.SetBoardThickness(MM(1.6))
    ds.m_MinClearance = MM(RULES["clearance"])
    ds.m_TrackMinWidth = MM(RULES["track"])
    ds.m_ViasMinSize = MM(RULES["min_via"])
    ds.m_MinThroughDrill = MM(RULES["min_drill"])
    ds.m_ViasMinAnnularWidth = MM(RULES["annular"])
    ds.m_CopperEdgeClearance = MM(RULES["edge"])
    ds.m_HoleClearance = MM(RULES["hole_clear"])
    ds.m_HoleToHoleMin = MM(RULES["hole_to_hole"])

    netinfo = {}
    for n in sorted(nets, key=lambda n: n["code"]):
        ni = pcbnew.NETINFO_ITEM(board, n["name"])
        board.Add(ni)
        netinfo[n["name"]] = ni

    for ref in sorted(comps):
        c = comps[ref]
        fp = fps[ref]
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
        if fp.GetField("Description"):
            fp.GetField("Description").SetText(desc)
        else:
            fp.SetField("Description", desc)
        fp.SetDNP(c["dnp"])
        if ref == "U20":  # ESP module EP: the footprint's 0.2 mm thermal holes are below the JLC
            for pad in fp.Pads():   # 0.3 mm rule used here; the EP is soldered to the F.Cu GND pour instead
                if pad.GetAttribute() == pcbnew.PAD_ATTRIB_PTH and pcbnew.ToMM(pad.GetDrillSize().x) < 0.3:
                    pad.SetAttribute(pcbnew.PAD_ATTRIB_SMD)
                    pad.SetDrillSize(pcbnew.VECTOR2I(0, 0))
                    pad.SetLayerSet(lset(pcbnew.F_Cu, pcbnew.F_Mask))
        if ref == "U3":   # LGA module: solid pour connection (0.3 x 0.45 mm pads cannot take spokes)
            fp.SetLocalZoneConnection(pcbnew.ZONE_CONNECTION_FULL)
        fp.SetExcludedFromBOM(False)
        x, y, rot = pos[ref]
        fp.SetPosition(P(x, y))
        fp.SetOrientationDegrees(rot)
        quiet_refs(fp, ref)
        for pad in fp.Pads():
            net = pin_net.get((ref, pad.GetNumber()))
            if net:
                pad.SetNet(netinfo[net])
        board.Add(fp)

    for i, (x, y) in enumerate(HOLES, 1):
        fp = load_fp("MountingHole:MountingHole_3.2mm_M3")
        fp.SetReference(f"H{i}")
        fp.SetValue("M3")
        fp.SetBoardOnly(True)
        fp.SetExcludedFromBOM(True)
        fp.SetExcludedFromPosFiles(True)
        fp.SetPosition(P(x, y))
        fp.Reference().SetLayer(pcbnew.F_Fab)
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
    return board, pos


def silk(board):
    FS, BS = pcbnew.F_SilkS, pcbnew.B_SilkS
    # bottom side (mirrored): name, revision, harness pinouts, USB note
    add_text(board, "DRIFTWOOD BUOY 2", 55.0, 30.0, BS, size=2.0, mirror=True, thick=0.3)
    add_text(board, "Nova Light 2 rev A  2026-12", 50.0, 33.5, BS, size=1.0, mirror=True, thick=0.15)
    add_text(board, "8x CAN FD (silent until firmware enables TX) / nRF9151 LTE-M GNSS / Wi-Fi",
             50.0, 35.6, BS, size=0.8, mirror=True)
    add_text(board, "No CAN termination on board", 50.0, 37.4, BS, size=0.8, mirror=True)
    j5 = ["J5: 1 +12V  2 GND  3/4 CH1 H/L  5/6 CH2 H/L  7/8 CH3 H/L  9/10 CH4 H/L",
          "J7: 1 +12V  2 GND  3/4 CH5 H/L  5/6 CH6 H/L  7/8 CH7 H/L  9/10 CH8 H/L"]
    for i, line in enumerate(j5):
        add_text(board, line, 50.0, 40.5 + i * 1.4, BS, size=0.8, mirror=True)
    add_text(board, "USB-C: flashing only. No LTE TX / CAN on USB power", 50.0, 44.6, BS, size=0.8, mirror=True)
    # top side
    add_text(board, "Driftwood Buoy 2", 58.0, 38.0, FS, size=1.5, thick=0.25)
    add_text(board, "Nova Light 2 rev A  2026-12", 58.0, 40.2, FS, size=0.8)
    add_text(board, "No CAN termination", 58.0, 41.8, FS, size=0.8)
    add_text(board, "USB-C: flashing only", 58.0, 43.6, FS, size=0.8)
    add_text(board, "No LTE TX on USB power", 58.0, 44.9, FS, size=0.8)
    add_text(board, "J5 CH1-4", 4.2, ROW_Y[1] - 1.6, FS, size=0.8, rot=90)
    add_text(board, "J7 CH5-8", 4.2, ROW_Y[8] - 3.2, FS, size=0.8, rot=90)
    for n in range(1, 9):
        add_text(board, f"CH{n}", 41.6, ROW_Y[n] - 2.9, FS, size=0.8)
    add_text(board, "LTE", BW - 3.5, LTE_Y + 3.4, FS, size=0.8)
    add_text(board, "GNSS", GPS_X - 3.6, 2.4, FS, size=0.8)
    add_text(board, "SIM", BW - 3.0, 52.3, FS, size=0.8)
    add_text(board, "WiFi U.FL", U20X + 2.0, U20Y - 8.4, FS, size=0.8)


def zones(board, netinfo):
    gnd = netinfo["/GND"]
    full = (0.3, 0.3, BW - 0.3, BH - 0.3)
    add_zone(board, gnd, pcbnew.In1_Cu, full, 0, "GND_In1")
    add_zone(board, gnd, pcbnew.In2_Cu, full, 0, "GND_In2")
    # In2 power islands under the CAN block (v0.2 scheme, 8 rows): 5V_CAN under the transceivers,
    # 3V3_CAN under the controllers / crystals / passives, both up to the top band where Q4 / U7 feed in
    add_zone(board, netinfo["/5V_CAN"], pcbnew.In2_Cu, (12.6, TOP_BAND, 22.6, BH - 0.6), 1, "5V_CAN_In2")
    add_zone(board, netinfo["/3V3_CAN"], pcbnew.In2_Cu, (23.0, TOP_BAND, 35.2, BH - 0.6), 1, "3V3_CAN_In2")
    # (x 35.2-48: In2 left free for the SPI spines / CS / INT lines along the CAN block)
    # (no other In2 islands: outside the CAN block In2 is the third routing layer, GND-filled round
    #  the tracks; In1 stays one solid GND plane under everything)
    add_zone(board, gnd, pcbnew.F_Cu, full, 0, "GND_F")
    add_zone(board, gnd, pcbnew.B_Cu, full, 0, "GND_B")
    # RF keep-outs: no tracks on In2 / B.Cu along the LTE and GNSS lines; vias allowed (GND only,
    # .kicad_dru) for the via fences
    ls = lset(pcbnew.In2_Cu, pcbnew.B_Cu)
    add_zone(board, None, pcbnew.In2_Cu, (U3X + 5.4, LTE_Y - 3.2, BW - 0.3, LTE_Y + 3.0), name="RF_KEEPOUT",
             rule={"layers": ls, "tracks": True, "vias": False})
    add_zone(board, None, pcbnew.In2_Cu, (GPS_X - 2.6, 0.3, GPS_X + 2.6, U3Y - 5.9), name="RF_KEEPOUT_GNSS",
             rule={"layers": ls, "tracks": True, "vias": False})
    # U.FL signal pads: void In1 under them (v0.2 judgement)
    ls1 = lset(pcbnew.In1_Cu)
    jx, jy = BW - 3.5 - 1.52, LTE_Y
    add_zone(board, None, pcbnew.In1_Cu, (jx - 0.75, jy - 0.75, jx + 0.75, jy + 0.75), name="UFL_PAD_VOID",
             rule={"layers": ls1, "tracks": True, "vias": True, "fills": True})
    gx, gy = GPS_X, 3.0 + 1.52
    add_zone(board, None, pcbnew.In1_Cu, (gx - 0.75, gy - 0.75, gx + 0.75, gy + 0.75), name="UFL_PAD_VOID_GNSS",
             rule={"layers": ls1, "tracks": True, "vias": True, "fills": True})
    # buck switch nodes: no other signals on B.Cu right under SW / inductor
    lsb = lset(pcbnew.B_Cu)
    for name, (x0, y0, x1, y1) in {
        "U1_SW_KEEPOUT": (39.0, 7.0, 48.4, 12.0),
        "U5_SW_KEEPOUT": (57.8, 2.4, 66.2, 7.6),
        "U7_SW_KEEPOUT": (69.4, 1.4, 78.2, 6.8),
        "U10_SW_KEEPOUT": (74.2, BH - 20.4, 78.6, BH - 11.2),
    }.items():
        add_zone(board, None, pcbnew.B_Cu, (x0, y0, x1, y1), name=name,
                 rule={"layers": lsb, "tracks": True, "vias": False})
    # ESP module U.FL corner: no copper other than the GND pours under the connector
    ux, uy = U20X + 6.25, U20Y - 5.1
    add_zone(board, None, pcbnew.F_Cu, (ux - 1.6, uy - 1.6, ux + 1.6, uy + 1.6), name="ESP_UFL_KEEPOUT",
             rule={"layers": lset(pcbnew.F_Cu, pcbnew.B_Cu), "tracks": True, "vias": True})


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
\t\t\t(copper_finish "ENIG")
\t\t\t(dielectric_constraints no)
\t\t)
"""


def insert_stackup():
    t = PCB.read_text(encoding="utf-8")
    t = re.sub(r"\(stackup.*?\n\t\t\)\n", "", t, flags=re.S)
    t = t.replace("\t(setup\n", "\t(setup\n" + STACKUP, 1)
    PCB.write_text(t, encoding="utf-8")


DRU_TEXT = """(version 1)

# Written by tools/gen_pcb.py. The RF keep-out areas allow vias so the 50 ohm lines can be
# fenced with GND vias; any other net's via there is an error.
(rule "RF area: GND vias only"
	(constraint disallow via)
	(condition "A.Type == 'Via' && A.NetName != '/GND' && (A.intersectsArea('RF_KEEPOUT') || A.intersectsArea('RF_KEEPOUT_GNSS'))"))
"""


def write_project():
    pro = json.loads(PRO.read_text(encoding="utf-8"))
    dset = pro.setdefault("board", {}).setdefault("design_settings", {})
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
    dset["track_widths"] = [0.0, 0.15, 0.2, 0.3, 0.32, 0.4, 0.5, 0.8, 1.0]
    dset["via_dimensions"] = [{"diameter": 0.0, "drill": 0.0}, {"diameter": 0.6, "drill": 0.3},
                              {"diameter": 0.8, "drill": 0.4}]
    dset["diff_pair_dimensions"] = [{"width": 0.0, "gap": 0.0, "via_gap": 0.0},
                                    {"width": 0.2, "gap": 0.45, "via_gap": 0.45},
                                    {"width": 0.2, "gap": 0.15, "via_gap": 0.15}]
    PRO.write_text(json.dumps(pro, indent=2), encoding="utf-8")


def main():
    board, pos = build()
    print("filling zones ...")
    pcbnew.ZONE_FILLER(board).Fill(board.Zones())
    pcbnew.SaveBoard(str(PCB), board)
    insert_stackup()
    write_project()
    DRU.write_text(DRU_TEXT, encoding="utf-8")
    (HW / "autoroute").mkdir(exist_ok=True)
    (HW / "autoroute" / "placement.json").write_text(json.dumps(pos, indent=0, sort_keys=True), encoding="utf-8")
    n_fp = len(list(board.GetFootprints()))
    print(f"wrote {PCB.name}: {n_fp} footprints, {board.GetNetCount()} nets, {BW} x {BH} mm")


if __name__ == "__main__":
    main()
