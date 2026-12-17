"""SuperNova ALUMINIUM enclosure: lid (which is also the heatsink and the chassis) + base cover,
for metal 3D printing at JLC3DP (SLM, "Aluminum 6061").

Run:  python3 supernova_aluminium.py            (needs manifold3d, numpy, matplotlib)
      python3 supernova_aluminium.py --no-previews
Writes supernova-aluminium-base.stl, supernova-aluminium-lid.stl and preview-aluminium-*.png
next to this file, prints size / volume / mass / price / thermal estimates and runs a FIT CHECK
against the board model in supernova_board.py. Exits with an error if anything is closer to
the metal than the stated clearance, or if a printing rule is broken.

Coordinates are the ones of supernova_board.py (read its docstring first):
  x from the Nova Core left edge, y from its TOP edge toward the connector edge, z up from
  the board top. "Front" = connector edge (y = 156), "rear" = module end (y = 0, the SMA wall),
  "right" = HSD side (x = 204; 126 before the second video card).

SECOND VIDEO CARD (J13, 2026-12-02). The board is 204 wide. Card 2 sits at the rear right, its HSD housings pass
through the right wall in two notches. Card 1's HSD plugs are inside the case now and its two cables leave through
notches in the right wall. The low, finned rear ceiling covers only x < X_LOW_END (the module and the modem); the
lid is at full height over card 2. Card 2's tap lead leaves through a notch in the rear wall. MH5 (next to card 2's
edge) has no post: a post there would come 1.0 from the card edge, under the 1.5 this case keeps; the board hangs
on the other five.

HOW THIS CASE IS BUILT (it is not the plastic case in metal)
  * The LID is the chassis. Both boards are screwed to posts that come down from the lid:
    the Nova Core with four M2.5 screws through its M3 holes (the 3.2 holes give 0.35 of float),
    the video card with three M2.5 screws. Pedestals come down from the same lid to the RK3568,
    the modem and the 5 V inductor, each with a soft thermal pad in the gap. Posts and
    pedestals are on ONE printed part, so the pad gap does not depend on how well two shells meet.
  * The BASE is a plain cover, held by six M3 countersunk screws from below.
  * The rear half of the lid is lower and carries fins on the outside. The fin tips are level
    with the front half of the lid, so the lid prints top-face-down with nothing hanging.
  * Every wall opening is a notch that crosses the joint between lid and base, so no opening
    has a roof to print.
  * The case is metal: it blocks radio (six SMA holes in the rear wall) and it conducts
    (bigger clearances than the plastic case, case bonded to board ground through the posts).
  * NO EXPANSION PORT. The Nova Core's gold-finger tongue stays inside, behind a closed rear
    wall (the fit check measures its distance to the metal). An add-on board cannot be fitted:
    its socket would need a slot in the rear wall right under three of the SMA connectors.
    Use the printed case and its extension section for add-on boards.

All sizes in mm. Every number that is not a free design choice says where it comes from.
"JLC" = stated on a JLC3DP page on 2026-11-29; "rule" = design rule collected from JLC3DP and
other SLM guides in the same research; "est." = estimate, nobody has measured it.
"""
import math
import os
import sys

import numpy as np
from manifold3d import CrossSection, FillRule, JoinType, Manifold

import supernova_board as sb
from supernova_board import B, C, CX, CY, RB, box, cone_z, union, yr

HERE = os.path.dirname(os.path.abspath(__file__))

# =====================================================================================
# Switches
# =====================================================================================
FINS = True              # False: flat lid at full height, no fins. Saves metal, costs about 1 K (see the thermal printout)
REG_PEDESTAL = True      # third pedestal, onto the 5 V inductor L101 (the regulator area is 11 mm below the lid)
LED_HOLES = True         # 3 mm sight holes over the card LED and the status LED
SMA_DFLAT = True         # D-shaped SMA holes so the connectors cannot turn

# =====================================================================================
# JLC3DP SLM aluminium rules (from the research file jlc_metal.json, 2026-11-29)
# =====================================================================================
MATERIAL = "SLM Aluminum 6061"       # JLC. JLC3DP does NOT list AlSi10Mg; its SLM aluminium is "Aluminum 6061"
BUILD = (420.0, 380.0, 400.0)        # JLC, largest part
TOL_100 = 0.3                        # JLC: +/-0.3 within 100 mm
TOL_PCT = 0.4                        # JLC: +/-0.4 % above 100 mm
MIN_WALL = 1.5                       # JLC hard minimum
WALL = 2.0                           # JLC recommended wall; used for all side walls, fins and ribs
PLATE_T = 2.5                        # JLC table: 2.5 for a face of 200 x 200 (floor and lid plates are 135 x 167)
ENGRAVE = 1.0                        # JLC: engraved text at least 1.0 deep ...
ENGRAVE_W = 1.0                      # ... and 1.0 wide
MIN_COLUMN = 2.0                     # JLC: thinnest free-standing post
HOLE_RULES = {1.5: (1.5, 4.5), 2.0: (2.0, 6.0)}   # JLC: printable depth range of a 1.5 / 2.0 hole. Nothing under 1.5
HOLE_TOL = 0.5                       # JLC: holes can come out 0.5 off, usually small
OVERHANG_DEG = 45.0                  # rule: faces flatter than this (from horizontal) need supports
BRIDGE_MAX = 2.0                     # rule: widest flat roof without support
ARCH_MAX = 8.0                       # rule: widest round horizontal hole without a teardrop top
FIN_GAP_MIN = 3.0                    # rule: powder and blasting must reach between fins
FIN_ASPECT_MAX = 8.0                 # rule: fin height at most 8 to 10 times its thickness
DENSITY = 2.70                       # g/cm3 (third-party figure for SLM 6061; JLC does not state it)
K_AL_JLC = 172.0                     # W/mK, JLC figure, test method not stated
K_AL_LOW = 110.0                     # W/mK, as-printed AlSi10Mg (EOS): the cautious value used for the estimate
PRICE_PER_G = (0.3, 0.7)             # USD per gram. NOT a JLC figure: JLC publishes only "from $5". Derived from its
                                     # $0.21/g for SLM steel and other shops' aluminium prices. Upload for a real quote.
# threads: nothing below M6 can be printed; print a small pilot, then drill and tap by hand
M3_PILOT, M3_PILOT_DEPTH, M3_TAP_DRILL = 2.0, 6.0, 2.5       # rule: model 2.0 (6 deep at most), drill 2.5, tap M3
M25_PILOT, M25_PILOT_DEPTH, M25_TAP_DRILL = 1.5, 4.5, 2.05   # rule: model 1.5 (4.5 deep at most), drill 2.05, tap M2.5
M3_ENGAGE, M25_ENGAGE = 6.0, 5.0     # rule: at least 2 x diameter of thread in aluminium

# =====================================================================================
# Electrical clearances. The plastic case uses 0.3 (parts to base) and 1.0 (parts to lid).
# =====================================================================================
CLEAR_PART = 1.5     # metal to any soldered part, board edge or pad. More than the +/-0.7 the print can be off
CLEAR_UNDER = 2.0    # metal to the (assumed) pin ends under the board
CLEAR_PLUG = 1.0     # metal to the plastic body of a mated plug
CLEAR_CABLE = 0.5
CLEAR_HW = 0.5       # metal to grounded screws and connectors that are bolted to the case anyway
CLEAR_PAD = 0.5      # smallest as-printed gap at a thermal pad (the pad itself is an insulator)

# =====================================================================================
# Layout (report frame)
# =====================================================================================
GAP_FRONT = 1.6      # board edge to the inside of each wall. Front and right: as small as CLEAR_PART allows,
GAP_RIGHT = 1.6      # so plugs still reach. The 12 V header (1.385 past the board edge) just stays inside.
GAP_LEFT = 3.0       # room for the tap lead
GAP_REAR = 5.0       # room for the SMA connector bodies (12 long, est.) to end before the modem card
R_OUT = 5.0          # outside corner radius (rule: 3 or more)

XL_IN, XR_IN = -GAP_LEFT, sb.BOARD_W + GAP_RIGHT
YR_IN, YF_IN = -GAP_REAR, sb.BOARD_H + GAP_FRONT
XL_OUT, XR_OUT = XL_IN - WALL, XR_IN + WALL
YR_OUT, YF_OUT = YR_IN - WALL, YF_IN + WALL

# ---- heights (z above the Nova Core top) ----
BOARD_SCREW = (5.0, 2.1, 6.0, 0.5)   # M2.5 pan head under the board: head dia, head height, washer dia, washer thickness
Z_BOARD_BOT = -sb.BOARD_T
Z_FLOOR = -6.2       # floor top: 2.1 below the assumed 2.5 mm pins of the 12 V header, 2.0 below the board screw heads
Z_BOT = Z_FLOOR - PLATE_T
SPLIT = 2.0          # joint between base and lid. Every connector opening crosses it
SMA_Z = 7.5          # SMA hole centre: its body (6.5 dia) clears the M.2 socket (3.2 high) by 1.05
SMA_NUT_AC = 9.3     # 8 mm hex across corners (5/16 in nut is 7.94 across flats)
Z_CEIL_F = sb.HSD_PLUG_Z[1] + CLEAR_PART      # 17.7: front ceiling, set by the mated HSD plugs (16.2, est.)
Z_BAND = SMA_Z + SMA_NUT_AC / 2 + 0.55        # 12.7: just over the SMA hex inside. The rear wall is thicker above this
Z_CEIL_R = Z_BAND if FINS else Z_CEIL_F       # rear (low) ceiling
Z_REAR_TOP = Z_CEIL_R + PLATE_T               # 15.2: bottom of the fin troughs
Z_TOP = Z_CEIL_F + PLATE_T                    # 20.2: lid top and fin tips
Y_STEP = 68.0        # the step between the low rear half and the high front half: wall from y 68 to 70,
                     # behind the video card (y 70) and 4.0 behind the first HSD connector (y 74)
X_LOW_END = 122.0    # ... and the low part ends here in x: wall from x 122 to 124, beside card 2 (x 124)

# ---- fins: troughs cut into the rear half of the lid top ----
FIN_T = WALL                                  # fin thickness
N_TROUGH = 15
FIN_PITCH = (X_LOW_END - XL_IN + FIN_T) / N_TROUGH
TROUGH_W = FIN_PITCH - FIN_T                  # 6.3: wide enough for natural convection (rule: 6 to 8), and for blasting
FIN_H = Z_TOP - Z_REAR_TOP                    # 5.0
TROUGH_FLAT = BRIDGE_MAX                      # trough floor: 2.0 flat in the middle, 45 degree sides (prints as a roof)
REAR_BAND = 3.0                               # rear wall is 3.0 thick above the ceiling: room for the engraved SMA labels
TROUGH_Y = (YR_OUT + REAR_BAND, Y_STEP)
TROUGH_R = 2.0                                # plan corner radius of each trough

# ---- lid-to-base screws: six M3 x 16 countersunk from below, into tapped bosses on the lid's side walls ----
PIL_D = 9.5                                   # leaves 1.55 of metal round the 6.4 countersink
PIL_OFF = 3.2                                 # boss centre outside the inner wall face (3.0 or more keeps 1.5 of metal round the thread)
PIL_LEFT_Y = (8.0, 78.0, 148.0)
PIL_RIGHT_Y = (26.0, 96.0, 148.0)             # 26: between card 2's HSD notches
PIL_LID_H = 10.0                              # tapped part of the lid boss above the joint
PIL_CORBEL = 1.2                              # the boss runs out into the wall at 50 degrees (height = 1.2 x overhang)
M3_CLEAR = 3.4
CSK_D, CSK_REC = 6.4, 0.8                     # countersink for an M3 flat head, sunk 0.8 so the head is below the surface
LID_SCREW_LEN = 16.0

# ---- posts from the lid: boards are screwed to these from below ----
BOARD_POST_D = 6.0                            # on the 6.4 ground pads of the Nova Core's four M3 holes
CARD_POST_D, CARD_POST_TIP = 5.5, 5.0         # on the 5.4 ground pads of the card's three M2.5 holes
POST_WEB_Z = 4.0                              # webs tying the board posts to the nearest wall start this high
CARD_HEAD = (5.0, 1.0)                        # wafer-head M2.5 under the card: must be 1.0 high or less (3.0 gap to the Nova Core)
MODULE_HEAD = (5.0, 2.1)                      # M2.5 x 4 pan heads holding the SMARC module (the plastic case uses the plate screws)

# ---- thermal pedestals (heights from the module research; see README for what is estimated) ----
PAD_GAP = 1.5        # designed gap between a dressed pedestal face and the part: buy 2.0 mm soft pad, it is squeezed to 1.5
PAD_STOCK = 0.4      # pedestals are printed this much too long; file or sand them flat (the face prints rough)
PAD_BUY_T = 2.0
PAD_K = 6.0          # W/mK of the pad to buy
SOC_TOP_NOM, SOC_TOP_TOL = 4.1, 0.3           # RK3568 top above the board top: 1.5 + 1.2 + 1.4, est. (+/-0.3 at least)
SOC_SIDE = 19.0                               # package size, from memory; it sits turned 45 degrees (seen on the photo)
POCKET_Z = SOC_TOP_NOM + PAD_GAP - PAD_STOCK - CLEAR_PART   # 3.7: see the note in main() about the module blanket
PED_SOC_SIDE = 18.0                           # pedestal: square, turned 45 degrees like the chip, a little smaller than it
PED_MODEM = (95.5, 15.0, 115.5, 34.0)         # land over the modem's shield can (position est.)
PED_REG = (17.0, 77.2, 27.0, 87.2)            # on the 5 V inductor L101 (15.7..28.3 x 75.98..88.48, top 6.5)
REG_TOP = 6.5

# ---- openings: mated plug size from supernova_board.py plus clearance ----
MF_SIDE, MF_BELOW, MF_TOP = 1.6, 1.6, 2.5     # 12 V header is a soldered part: 1.6 all round; 2.5 above for the latch
USB_CLEAR = 1.1                               # USB-C: largest plug overmold 12.35 x 6.5
GH_SIDE, GH_BELOW, GH_TOP = 2.2, 1.2, 3.65    # car harness plug sits 3 mm inside the wall: room for tweezers
HSD_SIDE, HSD_BELOW = 1.6, 1.6                # HSD housing 12 wide -> notch 15.2
TAP_Y, TAP_W, TAP_Z1 = 90.0, 7.0, 10.5  # tap lead notch in the left wall (a 4-pin GH plug, 6.25, passes)
TAP2_X, TAP2_Z1 = sb.TAP2_EXIT_X, 12.2  # card 2's tap lead: notch in the rear wall, up to just under the low ceiling
HSD_CABLE_W = sb.HSD_CABLE_D + 2 * CLEAR_CABLE    # card 1's HSD cables: notch 7.0 wide, round top over the cable
POST_SKIP = ("MH5",)                    # no lid post at MH5 (see the docstring)
FLARE = WALL - MIN_WALL                       # 0.5: 45 degree chamfer round every opening on the outside; the edge keeps 1.5
OPEN_R = 1.0                                  # corner radius of the openings (rule: inside corners 1.0 or more)

# ---- SMA bulkhead holes in the rear wall (1/4-36 thread). x positions chosen so each engraved label fits over its hole,
#      the connector bodies miss the two rear board posts (x 1..7 and 57.5..63.5), and nuts are 16 or more apart ----
SMA = [("WIFI 1", 11.5), ("WIFI 2", 33.5), ("DIV", 52.0), ("MAIN", 70.0), ("LTE-M", 90.0), ("GNSS", 110.5)]
assert len(SMA) == sb.N_COAX
SMA_D = 6.5                                   # finished hole
SMA_D_PRINT = 6.1                             # printed 0.4 small; drill or ream to 6.5 (rule: holes come out small)
SMA_FLAT = 2.75                               # flat this far above the centre: 6.0 across the flat
SMA_PITCH_MIN = 12.0                          # rule
SMA_BODY = (6.5, 12.0, 2.5)                   # inside the case: body dia, length, hex thickness (est.)

# ---- small things ----
DIP_WIN = (60.0, 115.5, 72.0, 124.5)          # same 12 x 9 window as the plastic case (its TPU dust plug fits)
DIP_WINS = (DIP_WIN, sb.card2_box(DIP_WIN))    # card 1, card 2
CARD_HOLES_ALL = list(sb.CARD_HOLES.values()) + list(sb.CARD2_HOLES.values())
DIP_CHIMNEY_Z = 9.0                           # guide walls end 1.95 above the switch
LED_D, RECOVERY_D = 3.0, 2.5
RIB_X = (30.0, 62.0, 94.0)                    # ribs under the front lid plate (rule: a rib every 30 to 40 mm on big panels)
RIB_X_FULL = (170.0,)                         # and over the right part, front to rear (card 1's HSD plugs end at x 157.6)
RIB_H = 2.0
FLOOR_RIB_X = (32.0, 66.0, 99.0, 124.0, 167.0)   # 124: clear of J1301's shell legs (was 133)   # low ribs on the floor
FLOOR_RIB_Y = (40.0, 79.0, 118.0)
FLOOR_RIB_H = 1.5
CH_FACE = 0.5        # chamfer on every edge of the two faces that lie on the build plate (lid top, base bottom)
CH_RIM = 0.3         # chamfer on the joint edges
CH_STEP = 0.1        # chamfers are drawn as steps this high
EAR_L, EAR_W, EAR_T = 12.0, 22.0, 3.0
EAR_SLOT = (3.2, 6.5)                         # zip tie up to 5 mm wide
EAR_HOLE = 4.4                                # M4 / #8 screw
EAR_LEFT_Y = (41.0, 119.0)
EAR_RIGHT_Y = (64.0, 131.0)                   # 64: not under card 2's DISPLAY cable plug
LUG_T, LUG_OUT, LUG_TOP = 3.0, 9.5, 0.9       # tie lugs next to the cable exits: upright tabs with a slot for a zip tie
LUG_CAR_X = 82.0
LUG_TAP_Y = 96.5
# ---- UWB window (2026-12-02): metal blocks the DWM3001C (U1305, x 166.9..186.1, y 128.4..155.6, antenna end at the
#      front). The lid top gets a window over the module's front end, closed by a printed plastic plug (PC or ASA)
#      glued in from the inside: a 1.0 plate in a pocket plus a boss that fills the window flush with the lid top ----
UWB_WIN = (165.0, 142.0, 188.0, 155.0)        # through window in the lid top (report x0, y0, x1, y1); board keep-out is y 146..156.5
UWB_LEDGE = 1.5                               # pocket this much bigger all round ...
UWB_POCKET_D = 0.8                            # ... and this deep from the ceiling: 1.7 of lid plate is left at the ledge
UWB_PLAY = 0.15                               # plug to metal, each side
LABEL_CAP = 4.5                               # capital height of the labels; strokes are thickened to ENGRAVE_W where needed
REAR_CAP = 4.0                                # the six SMA names, so each fits over its own hole with a clear gap to the next

# ---- thermal estimate inputs (module research; every wattage is an estimate, +/-30 %) ----
Q_TOTAL = (8.25 + 2.5, 13.75 + 2.75)   # W in the box: typical streaming, sustained maximum; + the second video card (0.5 A at 5 V)
P_SOC = (2.0, 3.5)            # W in the RK3568 itself
P_PED = (3.0, 5.0)            # W that takes the pedestal path into the lid (SoC plus what its neighbours add)
P_MODEM = (1.5, 2.5)
THETA_JC = 1.0                # K/W junction to package top, est.
H_BARE, H_BLACK = 5.0, 8.0    # W/m2K still air + radiation: bare printed aluminium, and painted or anodised black
FIN_EFF = 0.6                 # share of the extra trough surface that counts (troughs are closed at both ends), est.
STAGNANT = 1.5                # behind trim the air barely moves: outside resistance x 1.5 (same factor as the module research)
T_AMB = 40.0
T_THROTTLE = 85.0             # Rockchip kernel throttle target (from memory)

FEATURES = {}
LABEL_BOXES = []
_TEXT = {}


# =====================================================================================
# Helpers
# =====================================================================================
def pilasters():
    return [("L", XL_IN - PIL_OFF, y) for y in PIL_LEFT_Y] + [("R", XR_IN + PIL_OFF, y) for y in PIL_RIGHT_Y]


def low_region():
    """True where the lid has its low, finned ceiling (report x, y)."""
    return lambda x, y: FINS and y < Y_STEP and x < X_LOW_END


def body(z0, z1):
    return RB(XL_OUT, YR_OUT, XR_OUT, YF_OUT, z0, z1, R_OUT)


def cavity(z0, z1, y0=None, y1=None):
    return RB(XL_IN, YR_IN if y0 is None else y0, XR_IN, YF_IN if y1 is None else y1, z0, z1, R_OUT - WALL)


def pil_root(side, y, z0, z1, depth=1.0):
    if side == "L":
        return B(XL_OUT - 0.01, y - PIL_D / 2, XL_OUT + depth, y + PIL_D / 2, z0, z1)
    return B(XR_OUT - depth, y - PIL_D / 2, XR_OUT + 0.01, y + PIL_D / 2, z0, z1)


def pil_column(side, xc, y, z0, z1):
    col = Manifold.batch_hull([C(xc, y, z0, z1, PIL_D), pil_root(side, y, z0, z1)])
    keep = B(XL_OUT - 20, y - PIL_D, XL_OUT + 1.0, y + PIL_D, z0 - 1, z1 + 1) if side == "L" else \
        B(XR_OUT - 1.0, y - PIL_D, XR_OUT + 20, y + PIL_D, z0 - 1, z1 + 1)
    return col ^ keep                 # never inside the case


def pil_out():
    """How far a screw boss stands out from the wall."""
    return PIL_OFF - WALL + PIL_D / 2


def rrect(u0, v0, u1, v1, r):
    r = min(r, (u1 - u0) / 2 - 0.01, (v1 - v0) / 2 - 0.01)
    return CrossSection.square((u1 - u0 - 2 * r, v1 - v0 - 2 * r)).translate((u0 + r, v0 + r)).offset(r, JoinType.Round, 2.0, sb.SEG)


def _ext_y(cs, ya, yb):
    """2D shape in (X, Z), extruded along model Y from ya to yb."""
    return Manifold.extrude(cs, yb - ya).transform([[1, 0, 0, 0], [0, 0, -1, yb], [0, 1, 0, 0]])


def _ext_x(cs, xa, xb):
    """2D shape in (model Y, Z), extruded along X from xa to xb."""
    return Manifold.extrude(cs, xb - xa).transform([[0, 0, 1, xa], [1, 0, 0, 0], [0, 1, 0, 0]])


def wall_cut(wall, a0, a1, z0, z1, flare=FLARE, r=OPEN_R):
    """Opening through one wall, rounded corners, with a 45 degree chamfer on the outside.
    a0, a1 are report x (front / rear wall) or report y (left / right wall)."""
    if wall in ("front", "rear"):
        cs = rrect(a0, z0, a1, z1, r)
        big = cs.offset(flare, JoinType.Round, 2.0, sb.SEG)
        if wall == "front":
            yi, yo = yr(YF_IN), yr(YF_OUT)             # model Y of the inside and outside face (yo < yi)
            main = _ext_y(cs, yo - 1, yi + 1)
            fl = Manifold.batch_hull([_ext_y(cs, yo + flare - 0.01, yo + flare), _ext_y(big, yo - 0.02, yo)])
        else:
            yi, yo = yr(YR_IN), yr(YR_OUT)
            main = _ext_y(cs, yi - 1, yo + 1)
            fl = Manifold.batch_hull([_ext_y(cs, yo - flare, yo - flare + 0.01), _ext_y(big, yo, yo + 0.02)])
    else:
        cs = rrect(yr(a1), z0, yr(a0), z1, r)
        big = cs.offset(flare, JoinType.Round, 2.0, sb.SEG)
        if wall == "left":
            main = _ext_x(cs, XL_OUT - 1, XL_IN + 1)
            fl = Manifold.batch_hull([_ext_x(cs, XL_OUT + flare - 0.01, XL_OUT + flare), _ext_x(big, XL_OUT - 0.02, XL_OUT)])
        else:
            main = _ext_x(cs, XR_IN - 1, XR_OUT + 1)
            fl = Manifold.batch_hull([_ext_x(cs, XR_OUT - flare, XR_OUT - flare + 0.01), _ext_x(big, XR_OUT, XR_OUT + 0.02)])
    return main + fl


def mf_open():
    p = sb.MICROFIT_PLUG
    return (p[0] - MF_SIDE, p[2] + MF_SIDE, p[4] - MF_BELOW, p[5] + MF_TOP)       # x0, x1, z0, z1


def usb_open():
    p = sb.USBC_PLUG
    return (p[0] - USB_CLEAR, p[2] + USB_CLEAR, p[4] - USB_CLEAR, p[5] + USB_CLEAR)


def car_usb_open():
    p = sb.CAR_USBC_PLUG                       # J1301, car USB-C device port: same plug and notch as USB-C service
    return (p[0] - USB_CLEAR, p[2] + USB_CLEAR, p[4] - USB_CLEAR, p[5] + USB_CLEAR)


def usba_open():
    p = sb.USBA_PLUG                           # J1302, CarPlay USB-A: plug overmold 17 x 8 (est.)
    return (p[0] - USB_CLEAR, p[2] + USB_CLEAR, p[4] - USB_CLEAR, p[5] + USB_CLEAR)


def uwb_cut():
    x0, y0, x1, y1 = UWB_WIN
    e = UWB_LEDGE
    return RB(x0, y0, x1, y1, Z_CEIL_F - 1, Z_TOP + 1, OPEN_R) + \
        RB(x0 - e, y0 - e, x1 + e, y1 + e, Z_CEIL_F - RIB_H - 1, Z_CEIL_F + UWB_POCKET_D, OPEN_R + e)


def uwb_plug():
    """Printed plastic window: plate in the pocket, boss through the window (flush with the lid top)."""
    x0, y0, x1, y1 = UWB_WIN
    e, p = UWB_LEDGE, UWB_PLAY
    plate = RB(x0 - e + p, y0 - e + p, x1 + e - p, y1 + e - p, Z_CEIL_F, Z_CEIL_F + UWB_POCKET_D, OPEN_R + e - p)
    boss = RB(x0 + p, y0 + p, x1 - p, y1 - p, Z_CEIL_F + UWB_POCKET_D - 0.01, Z_TOP, max(OPEN_R - p, 0.3))
    return plate + boss


def gh_open():
    p = sb.GH11_PLUG
    return (p[0] - GH_SIDE, p[2] + GH_SIDE, p[4] - GH_BELOW, p[5] + GH_TOP)


def opening_cuts():
    """All wall openings, as one solid. The same solid is cut from the lid and from the base."""
    cuts = []
    for o, fl in ((mf_open(), FLARE), (usb_open(), FLARE), (gh_open(), FLARE), (car_usb_open(), FLARE), (usba_open(), FLARE)):
        cuts.append(wall_cut("front", o[0], o[1], o[2], o[3], fl))
    for ay in sb.HSD2_AXIS_Y.values():          # card 2's HSD housings
        cuts.append(wall_cut("right", ay - sb.HSD_HALF_W - HSD_SIDE, ay + sb.HSD_HALF_W + HSD_SIDE,
                             sb.HSD_HOUSING_Z[0] - HSD_BELOW, Z_CEIL_F))
    for ay in sb.HSD_AXIS_Y.values():           # card 1's HSD cables: from below the joint to over the cable, round top
        cuts.append(wall_cut("right", ay - HSD_CABLE_W / 2, ay + HSD_CABLE_W / 2, SPLIT - 3.0,
                             sb.HSD_AXIS_Z + HSD_CABLE_W / 2, FLARE, HSD_CABLE_W / 2 - 0.05))
    # card 2's tap lead: rear wall, from below the joint up to just under the low ceiling
    cuts.append(wall_cut("rear", TAP2_X - TAP_W / 2, TAP2_X + TAP_W / 2, SPLIT - 3.0, TAP2_Z1, FLARE, TAP_W / 2 - 0.05))
    # tap lead: in the lid only (it starts at the joint), round at its far end
    cuts.append(wall_cut("left", TAP_Y - TAP_W / 2, TAP_Y + TAP_W / 2, SPLIT - 3.0, TAP_Z1, FLARE, TAP_W / 2 - 0.05)
                ^ box(XL_OUT - 5, -50, SPLIT, XL_IN + 5, 250, 50))
    return union(cuts)


def sma_cut(x):
    hole = CY(x, YR_OUT - 1, YR_IN + 1, SMA_Z, SMA_D_PRINT)
    if SMA_DFLAT:
        hole = hole - B(x - 5, YR_OUT - 2, x + 5, YR_IN + 2, SMA_Z + SMA_FLAT, SMA_Z + 6)
    return hole


def sma_bodies():
    """What an SMA bulkhead pigtail takes up inside the case (est.): the hex against the wall and the crimp body."""
    d, length, hexl = SMA_BODY
    return {"SMA %s (x %.1f)" % (n, x): CY(x, YR_IN + 0.05, YR_IN + hexl, SMA_Z, SMA_NUT_AC) + CY(x, YR_IN + 0.05, YR_IN + length, SMA_Z, d)
            for (n, x) in SMA}


def fat_text(s, cap):
    """Text outline whose thinnest stroke is ENGRAVE_W or more. DejaVu Bold has thin cross strokes
    (about 0.18 x the capital height), so small text is thickened evenly until a 1.0 mm tool
    fits everywhere. Returns (CrossSection with its lower-left corner at 0, 0; how much it was thickened)."""
    if (s, cap) not in _TEXT:
        base = sb.text_cs(s, cap)
        d_open = ENGRAVE_W / 2 - 0.01
        for grow in (0.0, 0.05, 0.1, 0.15, 0.2, 0.25, 0.3):
            cs = base.offset(grow, JoinType.Round, 2.0, 16) if grow else base
            opened = cs.offset(-d_open, JoinType.Miter, 4.0).offset(d_open, JoinType.Miter, 4.0)
            if 1 - opened.area() / cs.area() < 0.01:
                break
        else:
            raise SystemExit("text %r at %.1f cannot reach a %.1f stroke" % (s, cap, ENGRAVE_W))
        b = cs.bounds()
        _TEXT[(s, cap)] = (cs.translate((-b[0], -b[1])), grow)
    return _TEXT[(s, cap)]


def top_label(text, cap, x, y, anchor="c", turn=0):
    """Engraving cutter for text on the lid top. (x, y) report frame. turn=0 reads with the
    connector edge toward you (y = middle of the capitals); turn=90 reads from the HSD side,
    turn=-90 from the left side ((x, y) = centre of the text)."""
    cs, _g = fat_text(text, cap)
    _b0, _b1, w, h = cs.bounds()
    if turn == 0:
        X0 = {"l": x, "c": x - w / 2, "r": x - w}[anchor]
        cs = cs.translate((X0, yr(y) - h / 2))
    else:
        cs = cs.translate((-w / 2, -h / 2)).rotate(turn).translate((x, yr(y)))
    b = cs.bounds()
    LABEL_BOXES.append((text, b[0], yr(b[3]), b[2], yr(b[1])))
    return Manifold.extrude(cs, ENGRAVE + 0.5).translate((0, 0, Z_TOP - ENGRAVE))


LOGO_FRAME = (61.0, 128.5, 125.0, 150.5)
SMA_LABEL_Z = (Z_BAND + Z_TOP) / 2 - 0.3        # middle of the capitals on the rear band


def lid_engraving():
    """Every engraved mark on the lid: port labels, DIP legend, logo panel (top face) and the six
    SMA names (rear wall, over each hole)."""
    del LABEL_BOXES[:]
    cuts = []
    mf, us, gh = mf_open(), usb_open(), gh_open()
    yf = YF_OUT - 2.6 - LABEL_CAP / 2
    cuts.append(top_label("POWER 12V", LABEL_CAP, (mf[0] + mf[1]) / 2, yf))
    cuts.append(top_label("SERVICE", LABEL_CAP, (us[0] + us[1]) / 2, yf - LABEL_CAP - 2.6))
    cuts.append(top_label("CAR", LABEL_CAP, (gh[0] + gh[1]) / 2, yf))
    cu, ua = car_usb_open(), usba_open()
    cuts.append(top_label("CAR USB", LABEL_CAP, (cu[0] + cu[1]) / 2, yf))
    cuts.append(top_label("CARPLAY", LABEL_CAP, (ua[0] + ua[1]) / 2, yf - LABEL_CAP - 2.6))   # second row: clear of the logo panel
    xr_ = XR_OUT - 2.6 - LABEL_CAP / 2
    cuts.append(top_label("ICC", LABEL_CAP, xr_, sb.HSD_AXIS_Y["J2 ICC"], turn=90))
    cuts.append(top_label("DISPLAY", LABEL_CAP, xr_, sb.HSD_AXIS_Y["J3 DISPLAY"], turn=90))
    cuts.append(top_label("ICC 2", LABEL_CAP, xr_, sb.HSD2_AXIS_Y["J2 ICC"], turn=90))
    cuts.append(top_label("DISPLAY 2", LABEL_CAP, xr_, sb.HSD2_AXIS_Y["J3 DISPLAY"], turn=90))
    d2 = DIP_WINS[1]
    cuts.append(top_label("DIP SWITCH 2", LABEL_CAP, d2[0], d2[1] - 4.0, "l"))
    cuts.append(top_label("TAP", LABEL_CAP, XL_OUT + 2.6 + LABEL_CAP / 2, TAP_Y, turn=-90))
    lx = 53.0
    for i, t in enumerate(("DIP SWITCH", "1 COAX", "2 20M", "3 SINGLE", "4 TAKEOVER OFF")):
        cuts.append(top_label(t, LABEL_CAP, lx, 85.0 + 6.2 * i, "l"))
    # logo panel: a 1.0 wide groove as a frame, product name and maker inside
    fx0, fy0, fx1, fy1 = LOGO_FRAME
    cx = (fx0 + fx1) / 2
    cuts.append(top_label("SUPERNOVA", 6.0, cx, 136.3))
    cuts.append(top_label("OCEAN LIVE", LABEL_CAP, cx, 144.9))
    cuts.append(RB(fx0, fy0, fx1, fy1, Z_TOP - ENGRAVE, Z_TOP + 0.5, 3.0)
                - RB(fx0 + ENGRAVE_W, fy0 + ENGRAVE_W, fx1 - ENGRAVE_W, fy1 - ENGRAVE_W, Z_TOP - 2, Z_TOP + 1, 2.0))
    LABEL_BOXES.append(("logo frame", fx0, fy0, fx1, fy1))
    # SMA names on the rear wall. Seen from behind, +x is to the LEFT, so the text is mirrored in x.
    yo = yr(YR_OUT)
    for (name, x) in SMA:
        cs, _g = fat_text(name, REAR_CAP)
        _b0, _b1, w, h = cs.bounds()
        cs = cs.mirror((1, 0)).translate((x + w / 2, SMA_LABEL_Z - h / 2))
        cuts.append(_ext_y(cs, yo - ENGRAVE, yo + 0.5))
        LABEL_BOXES.append(("rear: " + name, x - w / 2, SMA_LABEL_Z - h / 2, x + w / 2, SMA_LABEL_Z + h / 2))
    return union(cuts)


def lid_top_holes():
    out = [("DIP window",) + DIP_WIN, ("DIP window 2",) + DIP_WINS[1], ("UWB window",) + UWB_WIN]
    names = ["RECOVERY button SW501"] + (["card LED D401", "card 2 LED D401", "status LED D201"] if LED_HOLES else [])
    for n in names:
        ax, ay, _z = sb.ACCESS[n]
        out.append((n, ax - 1.5, ay - 1.5, ax + 1.5, ay + 1.5))
    return out


def soc_square(side, z0, z1):
    """Square turned 45 degrees, centred on the RK3568."""
    cs = CrossSection.square((side, side)).translate((-side / 2, -side / 2)).rotate(45)
    return Manifold.extrude(cs, z1 - z0).translate((sb.SOC_CENTRE[0], yr(sb.SOC_CENTRE[1]), z0))


def ped_z(top_nom):
    """(z of the pedestal face as printed, z after dressing) for a part whose top is at top_nom."""
    return top_nom + PAD_GAP - PAD_STOCK, top_nom + PAD_GAP


def trough_profile(x0, x1):
    """Cross-section of one fin trough in (X, Z): 2.0 flat floor, 45 degree sides, then straight up."""
    xm = (x0 + x1) / 2
    zv = Z_REAR_TOP + ((x1 - x0) - TROUGH_FLAT) / 2
    return [(x0, Z_TOP + 1), (x0, zv), (xm - TROUGH_FLAT / 2, Z_REAR_TOP), (xm + TROUGH_FLAT / 2, Z_REAR_TOP), (x1, zv), (x1, Z_TOP + 1)]


def trough_x(i):
    x0 = XL_IN + i * FIN_PITCH
    return x0, x0 + TROUGH_W


# =====================================================================================
# Base: a cover. Floor, low walls, six screw bosses, four ears, two tie lugs.
# =====================================================================================
def lug(wall, pos):
    """Upright tab with a zip-tie slot, next to a cable exit. The slot has a pointed top so it
    prints without support. wall "front": pos = x of its middle; "left": pos = y."""
    outline = [(-0.5, Z_BOT), (LUG_OUT, Z_BOT), (LUG_OUT, LUG_TOP - 3.0), (LUG_OUT - 3.0, LUG_TOP), (-0.5, LUG_TOP)]
    zb = Z_BOT + 2.5
    slot = [(1.5, zb), (7.5, zb), (7.5, zb + 2.0), (4.5, zb + 5.0), (1.5, zb + 2.0)]
    if wall == "front":      # local "out" = report +y = model -Y
        f = lambda pts: [(yr(YF_OUT + o), z) for (o, z) in pts]
        s = sb.prism_x(f(outline), pos - LUG_T / 2, pos + LUG_T / 2) - sb.prism_x(f(slot), pos - LUG_T, pos + LUG_T)
    else:                    # left wall: out = -x
        f = lambda pts: [(XL_OUT - o, z) for (o, z) in pts]
        s = sb.prism_y(f(outline), yr(pos + LUG_T / 2), yr(pos - LUG_T / 2)) - sb.prism_y(f(slot), yr(pos + LUG_T), yr(pos - LUG_T))
    return s


def make_base():
    shell = body(Z_BOT, SPLIT) - cavity(Z_FLOOR, SPLIT + 1)
    shell = shell + union([pil_column(s, xc, y, Z_BOT, SPLIT) for (s, xc, y) in pilasters()])
    for side, ys in (("L", EAR_LEFT_Y), ("R", EAR_RIGHT_Y)):
        for y in ys:
            if side == "L":
                ear = RB(XL_OUT - EAR_L, y - EAR_W / 2, XL_OUT + 2.5, y + EAR_W / 2, Z_BOT, Z_BOT + EAR_T, 2.5)
                cx = XL_OUT - EAR_L / 2 - 0.5
            else:
                ear = RB(XR_OUT - 2.5, y - EAR_W / 2, XR_OUT + EAR_L, y + EAR_W / 2, Z_BOT, Z_BOT + EAR_T, 2.5)
                cx = XR_OUT + EAR_L / 2 + 0.5
            ear = ear - RB(cx - EAR_SLOT[0] / 2, y + 1.5, cx + EAR_SLOT[0] / 2, y + 1.5 + EAR_SLOT[1], Z_BOT - 1, Z_BOT + EAR_T + 1, 1.0)
            ear = ear - C(cx, y - 5.0, Z_BOT - 1, Z_BOT + EAR_T + 1, EAR_HOLE)
            shell = shell + (ear - cavity(Z_FLOOR, SPLIT + 1))
    shell = shell + lug("front", LUG_CAR_X) + lug("left", LUG_TAP_Y)
    FEATURES["base walls and floor"] = shell
    ribs = union([B(x - WALL / 2, YR_IN - 0.1, x + WALL / 2, YF_IN + 0.1, Z_FLOOR - 0.01, Z_FLOOR + FLOOR_RIB_H) for x in FLOOR_RIB_X] +
                 [B(XL_IN - 0.1, y - WALL / 2, XR_IN + 0.1, y + WALL / 2, Z_FLOOR - 0.01, Z_FLOOR + FLOOR_RIB_H) for y in FLOOR_RIB_Y])
    FEATURES["floor ribs"] = ribs
    base = shell + ribs
    base = sb.bed_chamfer(base, SPLIT, False, CH_RIM, CH_STEP)
    base = base - opening_cuts()
    for (_s, xc, y) in pilasters():
        base = base - C(xc, y, Z_BOT - 1, SPLIT + 1, M3_CLEAR)
        base = base - C(xc, y, Z_BOT - 1, Z_BOT + CSK_REC, CSK_D)
        base = base - cone_z(xc, yr(y), Z_BOT + CSK_REC - 0.001, Z_BOT + CSK_REC + (CSK_D - M3_CLEAR) / 2, CSK_D, M3_CLEAR)
    return sb.bed_chamfer(base, Z_BOT, True, CH_FACE, CH_STEP)


# =====================================================================================
# Lid: chassis and heatsink
# =====================================================================================
def make_lid():
    """Returns (lid, lid without engraving, dict of the pieces used by the fit check)."""
    # ---- shell: low rear half, high front half, fins ----
    shell = body(SPLIT, Z_TOP) - cavity(SPLIT - 1, Z_CEIL_R)
    if FINS:
        high = B(XL_IN - 1, Y_STEP + WALL, XR_IN + 1, YF_IN + 1, Z_CEIL_R - 1, Z_CEIL_F + 1) \
            + B(X_LOW_END + WALL, YR_IN - 1, XR_IN + 1, YF_IN + 1, Z_CEIL_R - 1, Z_CEIL_F + 1)
        shell = shell - (cavity(Z_CEIL_R - 0.01, Z_CEIL_F) ^ high)
    else:       # flat lid: only the label band of the rear wall stays thick
        shell = shell + (B(XL_IN - 0.1, YR_IN - 0.1, XR_IN + 0.1, YR_OUT + REAR_BAND, Z_BAND, Z_CEIL_F + 0.01) ^ body(SPLIT, Z_TOP))
    ty0, ty1 = TROUGH_Y
    for i in range(N_TROUGH if FINS else 0):
        x0, x1 = trough_x(i)
        shell = shell - (sb.prism_y(trough_profile(x0, x1), yr(ty1) - 1, yr(ty0) + 1)
                         ^ RB(x0, ty0, x1, ty1, Z_REAR_TOP - 1, Z_TOP + 2, TROUGH_R))
    # six tapped screw bosses on the side walls; they run out into the wall at 50 degrees
    zc = SPLIT + PIL_LID_H
    zt = zc + PIL_CORBEL * pil_out()
    for (s, xc, y) in pilasters():
        col = pil_column(s, xc, y, SPLIT, zc)
        corbel = Manifold.batch_hull([pil_column(s, xc, y, zc - 0.01, zc), pil_root(s, y, zt - 0.01, zt)])
        shell = shell + col + corbel
    # ribs under the front plate
    rib_y0 = Y_STEP + WALL - 0.1 if FINS else YR_OUT + REAR_BAND - 0.1
    ribs = union([B(x - WALL / 2, rib_y0, x + WALL / 2, YF_IN + 0.1, Z_CEIL_F - RIB_H, Z_CEIL_F + 0.01) for x in RIB_X] +
                 [B(x - WALL / 2, YR_IN - 0.1, x + WALL / 2, YF_IN + 0.1, Z_CEIL_F - RIB_H, Z_CEIL_F + 0.01) for x in RIB_X_FULL])
    # guide walls round the two DIP windows
    chim = union([RB(dx0 - WALL, dy0 - WALL, dx1 + WALL, dy1 + WALL, DIP_CHIMNEY_Z, Z_CEIL_F + 0.01, OPEN_R + WALL)
                  for (dx0, dy0, dx1, dy1) in DIP_WINS])
    shell = shell + ribs + chim
    shell = sb.bed_chamfer(shell, SPLIT, True, CH_RIM, CH_STEP)
    # ---- cuts in the shell ----
    shell = shell - opening_cuts()
    for (_n, x) in SMA:
        shell = shell - sma_cut(x)
    dwin = union([RB(dx0, dy0, dx1, dy1, DIP_CHIMNEY_Z - 1, Z_TOP + 1, OPEN_R) for (dx0, dy0, dx1, dy1) in DIP_WINS])
    shell = shell - dwin
    for n in ["RECOVERY button SW501"] + (["card LED D401", "card 2 LED D401", "status LED D201"] if LED_HOLES else []):
        ax, ay, _z = sb.ACCESS[n]
        shell = shell - C(ax, ay, Z_CEIL_F - RIB_H - 1, Z_TOP + 1, RECOVERY_D if n.startswith("RECOVERY") else LED_D)
    for (_s, xc, y) in pilasters():
        shell = shell - C(xc, y, SPLIT - 1, SPLIT + M3_PILOT_DEPTH, M3_PILOT)
    FEATURES["DIP window walls"] = chim - dwin
    FEATURES["lid ribs"] = ribs

    # ---- posts: the boards hang on these ----
    posts, webs = [], []
    low = low_region()
    for name, (hx, hy) in sb.M3_HOLES.items():
        if name in POST_SKIP:
            continue
        ceil = Z_CEIL_R if low(hx, hy) else Z_CEIL_F
        posts.append(C(hx, hy, 0.0, ceil + 0.01, BOARD_POST_D))
        # a web to the nearest wall keeps the long thin post from bending
        if hx > sb.BOARD_W - 10:
            webs.append(B(hx, hy - WALL / 2, XR_IN + 0.1, hy + WALL / 2, POST_WEB_Z, ceil + 0.01))
        elif hy < Y_STEP:
            webs.append(B(hx - WALL / 2, YR_IN - 0.1, hx + WALL / 2, hy, POST_WEB_Z, ceil + 0.01))
        elif hx < 60:
            webs.append(B(XL_IN - 0.1, hy - WALL / 2, hx, hy + WALL / 2, POST_WEB_Z, ceil + 0.01))
        elif hy > sb.BOARD_H - 10:     # MH2: short web to the front wall (a web to the right wall would cross J1301 / J1302 / U1305)
            webs.append(B(hx - WALL / 2, hy, hx + WALL / 2, YF_IN + 0.1, POST_WEB_Z, ceil + 0.01))
        else:
            webs.append(B(hx, hy - WALL / 2, XR_IN + 0.1, hy + WALL / 2, POST_WEB_Z, ceil + 0.01))
    for (hx, hy) in CARD_HOLES_ALL:
        posts.append(C(hx, hy, sb.CARD_TOP + 0.25, Z_CEIL_F + 0.01, CARD_POST_D))
        posts.append(cone_z(hx, yr(hy), sb.CARD_TOP, sb.CARD_TOP + 0.251, CARD_POST_TIP, CARD_POST_D))
        # too close to a step wall for powder to leave: join them
        if FINS and hx < X_LOW_END + WALL and 0 < hy - CARD_POST_D / 2 - (Y_STEP + WALL) < 2.5:
            webs.append(B(hx - CARD_POST_D / 2, Y_STEP + WALL - 0.1, hx + CARD_POST_D / 2, hy, Z_CEIL_R, Z_CEIL_F + 0.01))
        if FINS and hy < Y_STEP + WALL and 0 < hx - CARD_POST_D / 2 - (X_LOW_END + WALL) < 2.5:
            webs.append(B(X_LOW_END + WALL - 0.1, hy - CARD_POST_D / 2, hx, hy + CARD_POST_D / 2, Z_CEIL_R, Z_CEIL_F + 0.01))
    posts = union(posts)
    for (hx, hy) in sb.M3_HOLES.values():
        posts = posts - C(hx, hy, -1, M25_PILOT_DEPTH, M25_PILOT)
    for (hx, hy) in CARD_HOLES_ALL:
        posts = posts - C(hx, hy, sb.CARD_TOP - 1, sb.CARD_TOP + M25_PILOT_DEPTH, M25_PILOT)
    webs = union(webs)

    # ---- thermal pedestals (printed PAD_STOCK too long) ----
    peds = {"SoC": soc_square(PED_SOC_SIDE, ped_z(SOC_TOP_NOM)[0], Z_CEIL_R + 0.01)}
    x0, y0, x1, y1 = PED_MODEM
    peds["modem"] = RB(x0, y0, x1, y1, ped_z(sb.M2_Z1)[0], Z_CEIL_R + 0.01, 1.0)
    if REG_PEDESTAL:
        x0, y0, x1, y1 = PED_REG
        peds["regulator"] = RB(x0, y0, x1, y1, ped_z(REG_TOP)[0], Z_CEIL_F + 0.01, 1.0)
    pedestals = union(list(peds.values()))

    shell = sb.bed_chamfer(shell + webs, Z_TOP, False, CH_FACE, CH_STEP)     # posts and pedestals end far below this face
    shell = shell - uwb_cut()          # UWB window and its pocket (cuts the x 170 rib there too); square edges, the plug fills it
    plain = shell + posts + pedestals
    lid = plain - lid_engraving()
    pieces = {"shell": shell, "posts": posts, "pedestals": pedestals, "peds": peds}
    return lid, plain, pieces


# =====================================================================================
# Printing checks that can be computed
# =====================================================================================
def print_frame(solid, part):
    """The part as it lies on the build plate: base floor down, lid top face down (a real turn, not a mirror)."""
    return solid if part == "base" else solid.rotate((180, 0, 0))


def unsupported_flat(solid_print, bridge=BRIDGE_MAX, limit_deg=OVERHANG_DEG):
    """Area (mm2) of down-facing surface flatter than limit_deg that is wider than `bridge`
    and is not on the build plate. Triangles facing down are projected onto the plate, merged,
    and shrunk by half the bridge width: what is left cannot print without supports."""
    mesh = solid_print.to_mesh()
    v = np.asarray(mesh.vert_properties)[:, :3]
    tri = v[np.asarray(mesh.tri_verts)]
    n = np.cross(tri[:, 1] - tri[:, 0], tri[:, 2] - tri[:, 0])
    ln = np.linalg.norm(n, axis=1)
    ok = ln > 1e-9
    tri, n = tri[ok], n[ok] / ln[ok, None]
    zmin = v[:, 2].min()
    down = (n[:, 2] < -math.cos(math.radians(limit_deg)) - 0.01) & (tri[:, :, 2].min(axis=1) > zmin + 0.05)
    polys = [t[::-1, :2].tolist() for t in tri[down]]
    if not polys:
        return 0.0, 0.0, []
    cs = CrossSection(polys, FillRule.NonZero)
    left = cs.offset(-(bridge / 2 + 0.02), JoinType.Miter, 4.0)
    spots = []
    for c in left.decompose():
        b = c.bounds()
        spots.append((c.area(), (b[0] + b[2]) / 2, (b[1] + b[3]) / 2))
    return cs.area(), left.area(), sorted(spots, reverse=True)[:5]


def thin_spots(solid, t, z_skip, step_z=0.5, step_xy=1.5, area_min=0.2):
    """Look for metal thinner than t.
    Horizontal slices: anything narrower than t in plan (walls, fins, ribs, posts, rims of holes).
    Vertical slices (along x and along y): anything thinner than t in HEIGHT (plates, the metal
    left over and under holes and openings). Horizontal slices in the bands of z listed in z_skip
    are left out: they hold the chamfers, whose feather edges are thin on purpose.
    Returns the worst spots as (area mm2, text)."""
    d = t / 2 - 0.02
    found = []
    b = solid.bounding_box()
    z = b[2] + 0.13
    while z < b[5]:
        if not any(a <= z <= c for (a, c) in z_skip):
            sec = solid.slice(z)
            res = sec - sec.offset(-d, JoinType.Miter, 8.0).offset(d, JoinType.Miter, 8.0)
            for c in res.decompose():
                if c.area() > area_min:
                    q = c.bounds()
                    found.append((c.area(), "plan, z %.2f, x %.1f y %.1f" % (z, (q[0] + q[2]) / 2, sb.BOARD_H - (q[1] + q[3]) / 2)))
        z += step_z
    stretch = 50.0
    for axis, m, lo, hi in (("x", [[0, 1, 0, 0], [0, 0, 1, 0], [1, 0, 0, 0]], b[0], b[3]),
                            ("y", [[1, 0, 0, 0], [0, 0, 1, 0], [0, -1, 0, 0]], -b[4], -b[1])):
        turned = solid.transform(m)          # the slicing direction becomes z; the old z becomes the 2D "v"
        c0 = lo + 0.37
        while c0 < hi:
            sec = turned.slice(c0)
            wide = sec.scale((stretch, 1.0))                                   # stretch sideways: only height is tested
            res = (wide - wide.offset(-d, JoinType.Miter, 8.0).offset(d, JoinType.Miter, 8.0)).scale((1 / stretch, 1.0))
            for cc in res.decompose():
                if cc.area() > area_min:
                    q = cc.bounds()
                    where = c0 if axis == "x" else sb.BOARD_H + c0
                    found.append((cc.area(), "height, %s %.1f, at %.1f, z %.2f" % (axis, where, (q[0] + q[2]) / 2, (q[1] + q[3]) / 2)))
            c0 += step_xy
    return sorted(found, reverse=True)


def closed_voids(solid):
    """Number of closed hollows inside a part (powder could never leave them)."""
    return sum(1 for p in solid.decompose() if p.volume() < 0)


# =====================================================================================
# Estimates: thermal, mass, price
# =====================================================================================
def thermal_estimate(out):
    W, L, H = XR_OUT - XL_OUT, YF_OUT - YR_OUT, Z_TOP - Z_BOT
    a_box = 2 * W * L + 2 * (W + L) * H
    vd = (TROUGH_W - TROUGH_FLAT) / 2
    perim = 2 * (FIN_H - vd) + 2 * math.sqrt(2) * vd + TROUGH_FLAT
    a_fin = N_TROUGH * (perim - TROUGH_W) * (TROUGH_Y[1] - TROUGH_Y[0]) if FINS else 0.0
    a_eff = (a_box + FIN_EFF * a_fin) * 1e-6
    r1 = math.sqrt(PED_SOC_SIDE ** 2 / math.pi) / 1000
    r2 = math.sqrt(W * L / math.pi) / 1000
    ped_h = (Z_CEIL_R - ped_z(SOC_TOP_NOM)[1]) / 1000
    a_ped = PED_SOC_SIDE ** 2 * 1e-6
    r_pad = (PAD_GAP / 1000) / (PAD_K * a_ped)
    out("\nTHERMAL ESTIMATE (a hand calculation, not a measurement and not a simulation)")
    out("  Formulas:  R_case = 1 / (h x A)          case to air, h = %.0f bare aluminium, %.0f painted or anodised black (W/m2K)" % (H_BARE, H_BLACK))
    out("             A = box surface %.0f cm2 + %.1f x extra fin surface %.0f cm2 = %.0f cm2" % (a_box / 100, FIN_EFF, a_fin / 100, a_eff * 1e4))
    out("             T_case = T_air + Q_total x R_case (x %.1f when the air behind the trim does not move)" % STAGNANT)
    out("             T_soc = T_case + P_ped x R_spread + P_soc x (R_jc + R_pad + R_pedestal)")
    out("             R_pad = gap / (k x area) = %.1f mm / (%.0f W/mK x %.0f mm2) = %.2f K/W" % (PAD_GAP, PAD_K, a_ped * 1e6, r_pad))
    out("             R_spread = ln(r2 / r1) / (2 pi k t): heat spreading in the %.1f mm lid plate from the pedestal (r1 %.0f mm) to the whole lid (r2 %.0f mm); fins ignored"
        % (PLATE_T, r1 * 1000, r2 * 1000))
    out("  Heat: %.2f W typical streaming, %.2f W sustained maximum; RK3568 %.1f / %.1f W; into the SoC pedestal %.1f / %.1f W"
        % (Q_TOTAL + P_SOC + P_PED))
    rows = {}
    for kname, k in (("k = %.0f W/mK (cautious, as printed)" % K_AL_LOW, K_AL_LOW), ("k = %.0f W/mK (JLC's figure)" % K_AL_JLC, K_AL_JLC)):
        r_sp = math.log(r2 / r1) / (2 * math.pi * k * PLATE_T / 1000)
        r_ped = ped_h / (k * a_ped)
        out("  %s: R_spread %.2f, R_pedestal %.2f, R_jc %.1f, R_pad %.2f K/W" % (kname, r_sp, r_ped, THETA_JC, r_pad))
        out("    %-34s %7s %9s %9s %9s %11s" % ("surface, air", "R_case", "case typ", "SoC typ", "SoC max", "verdict typ"))
        for sname, h in (("bare aluminium", H_BARE), ("black paint or anodise", H_BLACK)):
            for aname, f in (("free air", 1.0), ("still air behind trim", STAGNANT)):
                r_case = f / (h * a_eff)
                t = []
                for i in (0, 1):
                    tc = T_AMB + Q_TOTAL[i] * r_case
                    t.append((tc, tc + P_PED[i] * r_sp + P_SOC[i] * (THETA_JC + r_pad + r_ped)))
                verdict = "ok, %2.0f K spare" % (T_THROTTLE - t[0][1]) if t[0][1] < T_THROTTLE - 5 else ("marginal" if t[0][1] < T_THROTTLE else "THROTTLES")
                out("    %-34s %7.2f %8.0f C %8.0f C %8.0f C   %s" % (sname + ", " + aname, r_case, t[0][0], t[0][1], t[1][1], verdict))
                rows[(k, sname, aname)] = (r_case, t[0][0], t[0][1], t[1][1])
    # what the fins buy, and the air inside
    r_nofin = 1 / (H_BLACK * a_box * 1e-6)
    r_fin = 1 / (H_BLACK * a_eff)
    out("  Fins: they lower R_case from %.2f to %.2f K/W (black, free air): %.1f K at typical load." % (r_nofin, r_fin, Q_TOTAL[0] * (r_nofin - r_fin)))
    q_air = Q_TOTAL[0] - P_PED[0] - P_MODEM[0] * 0.7
    r_in = 1 / (5.0 * 0.9 * a_box * 1e-6)
    out("  Air inside: about %.1f W does not go through a pad. It warms the inside air by roughly %.0f K above the case (1 / (5 W/m2K x inside surface))."
        % (q_air, q_air * r_in))
    out("  Each degree of cabin air above %.0f C adds one degree to every number. The throttle point is %.0f C (from memory)." % (T_AMB, T_THROTTLE))
    return rows, a_eff


def tol_on(length):
    return TOL_100 if length <= 100 else length * TOL_PCT / 100


# =====================================================================================
# Main
# =====================================================================================
def main():
    out = print
    previews = "--no-previews" not in sys.argv
    base = make_base()
    lid, lid_plain, pieces = make_lid()
    shell, posts, pedestals = pieces["shell"] - lid_engraving(), pieces["posts"], pieces["pedestals"]

    # ---- the board stack for this case: no spreader plate and no bought heatsink; the lid does that job ----
    model = sb.make_board_model(cooling=False)
    soc_max = SOC_TOP_NOM + SOC_TOP_TOL
    zt = sb.MODULE_Z0 + sb.MODULE_T
    # The board model covers the whole module with a 3.0 mm blanket (the tallest part the SMARC standard allows).
    # The pedestal has to come down inside it, onto the RK3568. So the blanket gets a pocket round the pedestal,
    # and the chip itself is added at its highest estimated top. ASSUMPTION: within 1.5 mm of the pedestal's
    # outline no other module part is taller than z 3.7 (1.0 above the module board). Small capacitors are
    # lower than that; nobody has checked it on a real module.
    name = "SMARC module parts (3.0 max)"
    pocket = soc_square(PED_SOC_SIDE + 2 * CLEAR_PART, POCKET_Z, 30.0) + soc_square(SOC_SIDE, zt - 0.01, 30.0)
    model[name] = sb.Part(name, model[name].solid - pocket, "part", "blanket, with a pocket for the SoC pedestal (assumed free)")
    model["RK3568 SoC (top est. %.1f +%.1f)" % (SOC_TOP_NOM, SOC_TOP_TOL)] = sb.Part(
        "RK3568 SoC", soc_square(SOC_SIDE, zt, soc_max), "part", "height and position estimated")
    model["module screw heads M2.5 (4)"] = sb.Part(
        "module screw heads", union([C(hx, hy, zt, zt + MODULE_HEAD[1], MODULE_HEAD[0]) for (hx, hy) in sb.MODULE_HOLES]), "bought", "M2.5 x 4 pan head")
    hd, hh, wd, wt = BOARD_SCREW
    model["board screws under the board (5)"] = sb.Part(
        "board screws", union([C(hx, hy, Z_BOARD_BOT - wt, Z_BOARD_BOT, wd) + C(hx, hy, Z_BOARD_BOT - wt - hh, Z_BOARD_BOT - wt + 0.01, hd)
                               for n, (hx, hy) in sb.M3_HOLES.items() if n not in POST_SKIP]), "bought", "M2.5 x 8 pan head + washer")
    model["card screw heads under the cards (6)"] = sb.Part(
        "card screws", union([C(hx, hy, sb.CARD_Z0 - CARD_HEAD[1], sb.CARD_Z0, CARD_HEAD[0]) for (hx, hy) in CARD_HOLES_ALL]),
        "bought", "wafer head, 1.0 high or less")
    smas = sma_bodies()
    for n, s in smas.items():
        model[n] = sb.Part(n, s, "bought", "size est.")

    W, L, H = XR_OUT - XL_OUT, YF_OUT - YR_OUT, Z_TOP - Z_BOT
    bb, lb = base.bounding_box(), lid.bounding_box()
    out("SuperNova aluminium case (%s at JLC3DP)" % MATERIAL)
    out("Outside, body only:          %.1f x %.1f x %.1f mm" % (W, L, H))
    out("Outside, over screw bosses:  %.1f wide; over the ears: %.1f wide; with the front tie lug: %.1f long"
        % (lb[3] - lb[0], bb[3] - bb[0], bb[4] - bb[1]))
    out("Base is %.1f high, lid %.1f high (plus %.1f of posts below its rim). Joint at z %.1f; board top is %.1f above the underside."
        % (SPLIT - Z_BOT, Z_TOP - SPLIT, SPLIT, SPLIT, -Z_BOT))
    if FINS:
        out("Lid: rear half ceiling at z %.1f with %d fin troughs (%.1f wide, %.1f deep, fins %.1f thick); front half ceiling at z %.1f."
            % (Z_CEIL_R, N_TROUGH, TROUGH_W, FIN_H, FIN_T, Z_CEIL_F))
    else:
        out("Lid: FINS = False, flat lid, ceiling at z %.1f everywhere." % Z_CEIL_F)

    ok = True

    def verdict(cond, text):
        nonlocal ok
        ok = ok and bool(cond)
        out("  %-5s %s" % ("OK" if cond else "FAIL", text))

    # ---- 1 ----
    out("\nFIT CHECK 1: every board part, plug and cable against the metal (base, lid shell, lid posts, lid pedestals)")
    out("  (needs: soldered parts and board edges %.1f, pins under the board %.1f, plug bodies %.1f, cables %.1f, screws and SMA %.1f;"
        % (CLEAR_PART, CLEAR_UNDER, CLEAR_PLUG, CLEAR_CABLE, CLEAR_HW))
    out("   the plastic case asks 0.3 to the base and 1.0 to the lid. Lines with a gap over 6 mm are not printed.)")
    min_gap = {"part": CLEAR_PART, "pcb": CLEAR_PART, "under": CLEAR_UNDER, "plug": CLEAR_PLUG, "cable": CLEAR_CABLE,
               "bought": CLEAR_HW, "default": CLEAR_PART}
    soc_name = [n for n in model if n.startswith("RK3568")][0]
    allow = {
        ("Nova Core PCB", "posts"): (0.0, 0.01, "four posts stand on the board's ground pads"),
        ("video card PCB", "posts"): (0.0, 0.01, "three posts stand on the card's ground pads"),
        ("all other Nova Core parts (1.6 blanket)", "posts"): (0.45, 0.01, "post 6.0 on a 6.4 ground pad; the model keeps parts out of a 7.0 circle"),
        ("all other card parts (1.6 blanket)", "posts"): (0.2, 0.01, "post 5.5 / 5.0 tip on a 5.4 ground pad; parts stay out of a 6.0 circle"),
        (soc_name, "peds"): (CLEAR_PAD, 0.01, "thermal pad gap, as printed (pedestal %.1f too long)" % PAD_STOCK),
        ("M.2 modem card", "peds"): (CLEAR_PAD, 0.01, "thermal pad gap, as printed"),
        ("card screw heads under the cards (6)", "posts"): (0.0, 0.01, "screwed into the posts"),
        ("video card PCB" + sb.CARD2_SUFFIX, "posts"): (0.0, 0.01, "three posts stand on card 2's ground pads"),
        ("all other card parts (1.6 blanket)" + sb.CARD2_SUFFIX, "posts"): (0.2, 0.01, "as on card 1"),
        ("board screws under the board (5)", "posts"): (0.0, 0.01, "screwed into the posts"),
    }
    if REG_PEDESTAL:
        allow[("L101 5V inductor", "peds")] = (CLEAR_PAD, 0.01, "thermal pad gap, as printed")
    for n in smas:
        allow[(n, "lid")] = (0.0, 0.01, "bolted through the rear wall")
    shells = {"base": base, "lid": shell, "posts": posts, "peds": pedestals}
    ok1, rows = sb.fit_check(model, shells, min_gap, allow, out=out, quiet_ok=True)
    ok = ok and ok1
    out("  %d pairs checked, %d failed" % (len(rows), sum(not r["ok"] for r in rows)))

    # ---- 2 ----
    out("\nFIT CHECK 2: thermal pedestals and posts")
    peds = pieces["peds"]
    targets = [("SoC", soc_name, soc_max, SOC_TOP_NOM), ("modem", "M.2 modem card", sb.M2_Z1, sb.M2_Z1)]
    if REG_PEDESTAL:
        targets.append(("regulator", "L101 5V inductor", REG_TOP, REG_TOP))
    for pname, tname, top_max, top_nom in targets:
        g = model[tname].solid.min_gap(peds[pname], 6.0)
        zp, zd = ped_z(top_nom)
        verdict(g >= CLEAR_PAD and abs(g - (zp - top_max)) < 0.02,
                "%-9s pedestal: face printed at z %.2f, dressed to %.2f; part top %.2f (highest estimate): gap as printed %.2f, designed pad gap %.1f"
                % (pname, zp, zd, top_max, g, PAD_GAP))
        worst = min(((p.solid.min_gap(peds[pname], 6.0), n) for n, p in model.items() if n != tname and p.kind in ("part", "pcb", "plug")),
                    key=lambda q: q[0])
        verdict(worst[0] >= CLEAR_PART - 1e-6, "%-9s pedestal: nearest other part is %s at %.2f (need %.1f)" % (pname, worst[1], worst[0], CLEAR_PART))
    out("        pad to buy: %.1f mm thick, soft, %.0f W/mK or better. It fits a real gap of 1.0 to 1.8 mm; measure the gap before closing (see README)."
        % (PAD_BUY_T, PAD_K))
    g = model["Nova Core PCB"].solid.min_gap(posts, 3.0)
    verdict(g < 0.01, "board posts touch the Nova Core top: gap %.2f (nominal 0). They bond the case to board ground." % g)
    g = max(model["video card PCB" + sfx].solid.min_gap(posts, 3.0) for sfx in ("", sb.CARD2_SUFFIX))
    verdict(g < 0.01, "card posts touch both card tops: gap %.2f (nominal 0)" % g)
    verdict(BOARD_POST_D <= 6.4 and CARD_POST_TIP <= 5.4, "post faces stay on the ground pads: %.1f on 6.4, %.1f on 5.4" % (BOARD_POST_D, CARD_POST_TIP))

    # ---- 3 ----
    out("\nFIT CHECK 3: tightest places (metal to anything that is not an intended contact)")
    for r in sb.smallest_gaps([r for r in rows if not r["why"]], 10):
        out("  %.2f  (need %.1f)  %-42s to %s" % (r["gap"], r["need"], r["part"], r["shell"]))
    g = model["Nova Core PCB"].solid.min_gap(FEATURES["base walls and floor"], 6.0)
    verdict(g >= CLEAR_PART, "Nova Core edge to the base walls: %.2f (need %.1f)" % (g, CLEAR_PART))
    g = min(p.solid.min_gap(FEATURES["floor ribs"], 6.0) for p in model.values() if p.kind in ("pcb", "under", "part"))
    verdict(g >= CLEAR_UNDER, "floor ribs to the board underside and its pins: %.2f (need %.1f)" % (g, CLEAR_UNDER))
    # expansion tongue: bare gold contacts, five of them carry 12 V. This case has no port for it; it must just clear the metal.
    tongue = B(sb.EXP_TONGUE[0], sb.EXP_TIP_Y, sb.EXP_TONGUE[1], 0.5, -sb.BOARD_T, 0)
    g = min(tongue.min_gap(base, 8.0), tongue.min_gap(lid, 8.0))
    gs = min(tongue.min_gap(q, 8.0) for q in smas.values())
    verdict(g >= CLEAR_PART and gs >= CLEAR_PART,
            "expansion tongue (gold fingers) behind the closed rear wall: %.2f to the case, %.2f to the nearest SMA connector (need %.1f)"
            % (g, gs, CLEAR_PART))
    ap = sb.addon_parts()
    sock, addon = ap[0][1], ap[2][1]
    out("        no expansion port in this case: an add-on board would have to pass through the rear wall (%.0f mm3 of metal in its way),"
        % ((addon ^ lid).volume() + (addon ^ base).volume()))
    out("        and its mated socket would sit %.2f from the SMA nuts above it" % min(sock.min_gap(q, 8.0) for q in smas.values()))
    tall = sorted(((p.ztop, n) for n, p in model.items() if p.kind in ("part", "plug")), reverse=True)[:3]
    out("        tallest things under the front ceiling (z %.1f): %s" % (Z_CEIL_F, "; ".join("%s %.2f" % (n, z) for z, n in tall)))

    # ---- 4 ----
    out("\nFIT CHECK 4: SMA connectors (connector size is an estimate)")
    for sname, s in smas.items():
        worst = min(((p.solid.min_gap(s, 6.0), n) for n, p in model.items() if n not in smas and p.kind != "bought"), key=lambda q: q[0])
        gp = min(s.min_gap(posts, 6.0), s.min_gap(pedestals, 6.0))
        clash = sum((p.solid ^ s).volume() for n, p in model.items() if n not in smas) + (s ^ posts).volume()
        verdict(clash < 0.01 and worst[0] >= 1.0 and gp >= CLEAR_HW, "%-20s closest part %s at %.2f (need 1.0); posts and pedestals at %.2f"
                % (sname, worst[1], worst[0], gp))
    xs = sorted(x for _n, x in SMA)
    pitch = min(b - a for a, b in zip(xs, xs[1:]))
    verdict(pitch >= SMA_PITCH_MIN, "smallest distance between SMA holes %.1f (need %.0f; %.1f between two hex nuts)" % (pitch, SMA_PITCH_MIN, pitch - SMA_NUT_AC))
    verdict(WALL <= 2.2, "rear wall at the SMA holes is %.1f thick (short bulkhead connectors take up to 2.2)" % WALL)

    # ---- 5 ----
    out("\nFIT CHECK 5: the two printed parts")
    ov = (base ^ lid).volume()
    verdict(ov < 0.01, "base and lid overlap %.3f mm3" % ov)
    counts = [(n, len(p.decompose())) for n, p in (("base", base), ("lid", lid))]
    verdict(all(c == 1 for _n, c in counts), "each part is one piece: " + ", ".join("%s %d" % c for c in counts))
    verdict(closed_voids(base) == 0 and closed_voids(lid) == 0, "no closed hollow that could trap powder (base %d, lid %d)" % (closed_voids(base), closed_voids(lid)))
    lid_print = print_frame(lid, "lid")
    back = lid_print.rotate((180, 0, 0))
    diff = (back - lid).volume() + (lid - back).volume()
    verdict(diff < 0.01, "exported lid, turned back over, is the designed lid (difference %.3f mm3)" % diff)

    # ---- 6 ----
    out("\nFIT CHECK 6: SLM rules that can be computed")
    out("  Print orientation. BASE: floor on the plate, open side up. LID: top face (fin tips and logo face) on the plate, open side up.")
    for pname, p in (("base", base), ("lid", lid)):
        pf = print_frame(p, pname)
        fits, size = sb.fits_build_volume(pf, BUILD, 0.0)
        verdict(fits, "%s as printed: %.1f x %.1f x %.1f, build height %.1f (machine %.0f x %.0f x %.0f)" % ((pname,) + size + (size[2],) + BUILD))
        a_down, a_bad, spots = unsupported_flat(pf)
        verdict(a_bad < 1.0, "%s: down-facing surface flatter than %.0f degrees: %.0f mm2 in all, of which wider than a %.1f bridge: %.1f mm2%s"
                % (pname, OVERHANG_DEG, a_down, BRIDGE_MAX, a_bad, ("  at " + "; ".join("x %.0f y %.0f (%.0f mm2)" % (sx, sy, a) for a, sx, sy in spots)) if a_bad >= 1.0 else ""))
    skip_base = [(Z_BOT - 1, Z_BOT + CH_FACE + 0.05), (SPLIT - CH_RIM - 0.05, SPLIT + 1)]
    skip_lid = [(Z_TOP - CH_FACE - 0.05, Z_TOP + 1), (SPLIT - 1, SPLIT + CH_RIM + 0.05), (sb.CARD_TOP - 0.1, sb.CARD_TOP + 0.3)]
    for pname, p, skip in (("base", base, skip_base), ("lid (before engraving)", lid_plain, skip_lid)):
        thin = thin_spots(p, MIN_WALL, skip)
        verdict(not thin, "%s: no metal thinner than %.1f in %s%s" % (pname, MIN_WALL, "plan or in height",
                (": %d spots, worst " % len(thin)) + "; ".join("%.1f mm2 (%s)" % q for q in thin[:6]) if thin else ""))
    verdict(PLATE_T - ENGRAVE >= MIN_WALL - 1e-9 and REAR_BAND - ENGRAVE >= MIN_WALL,
            "metal left behind the engraving: %.1f on the lid top, %.1f on the rear wall (need %.1f)" % (PLATE_T - ENGRAVE, REAR_BAND - ENGRAVE, MIN_WALL))
    grow = max(g for (_cs, g) in _TEXT.values())
    verdict(True, "engraving %.1f deep; every stroke is %.1f wide or more (small text thickened by up to %.2f per side to get there)" % (ENGRAVE, ENGRAVE_W, grow))
    verdict(FIN_T >= MIN_WALL and TROUGH_W >= FIN_GAP_MIN and FIN_H <= FIN_ASPECT_MAX * FIN_T,
            "fins %.1f thick (min %.1f), %.1f apart (min %.1f), %.1f high (max %.0f x thickness); trough floor flat %.1f wide (max bridge %.1f)"
            % (FIN_T, MIN_WALL, TROUGH_W, FIN_GAP_MIN, FIN_H, FIN_ASPECT_MAX, TROUGH_FLAT, BRIDGE_MAX))
    holes = [("M3 pilot in the lid bosses (6)", M3_PILOT, M3_PILOT_DEPTH), ("M2.5 pilot in the board posts (5)", M25_PILOT, M25_PILOT_DEPTH),
             ("M2.5 pilot in the card posts (6)", M25_PILOT, M25_PILOT_DEPTH)]
    for hn, hd_, hdepth in holes:
        lo, hi = HOLE_RULES[hd_]
        verdict(lo <= hdepth <= hi, "%-34s %.1f dia, %.1f deep (printable depth %.1f to %.1f)" % (hn, hd_, hdepth, lo, hi))
    small = min(RECOVERY_D, LED_D, M3_CLEAR, EAR_SLOT[0], EAR_HOLE)
    verdict(small >= 2.0, "smallest through hole or slot %.1f (need 2.0 or more to print and to let powder out)" % small)
    verdict(SMA_D_PRINT <= ARCH_MAX, "SMA holes lie sideways as printed: %.1f round is under the %.0f limit; the flat is at the bottom as printed" % (SMA_D_PRINT, ARCH_MAX))
    verdict(BOARD_POST_D >= MIN_COLUMN and BOARD_POST_D - M25_TAP_DRILL - 0.45 >= 2 * MIN_WALL - 1e-9 and CARD_POST_D - 2.5 >= 2 * MIN_WALL - 1e-9
            and PIL_D - 3.0 >= 2 * MIN_WALL,
            "metal round the tapped threads: M2.5 in %.1f and %.1f posts, M3 in %.1f bosses (need %.1f each side)" % (BOARD_POST_D, CARD_POST_D, PIL_D, MIN_WALL))
    verdict(M3_ENGAGE <= LID_SCREW_LEN - (SPLIT - Z_BOT - CSK_REC) + 1e-9,
            "lid screw M3 x %.0f: %.1f of thread in the lid boss (need %.1f)" % (LID_SCREW_LEN, LID_SCREW_LEN - (SPLIT - Z_BOT - CSK_REC), M3_ENGAGE))
    out("        size tolerance from JLC: +/-%.2f on the %.0f width, +/-%.2f on the %.0f length, +/-%.1f on anything under 100"
        % (tol_on(W), W, tol_on(L), L, TOL_100))
    verdict(min(CLEAR_PART, GAP_FRONT, GAP_RIGHT) > tol_on(L) + 0.5, "smallest board clearance %.1f is more than the worst size error %.2f plus 0.5"
            % (min(CLEAR_PART, GAP_FRONT, GAP_RIGHT), tol_on(L)))

    # ---- 7 ----
    out("\nFIT CHECK 7: labels")
    bad = []
    holes_top = lid_top_holes()
    top_boxes = [b for b in LABEL_BOXES if not b[0].startswith("rear: ")]
    for i, a in enumerate(top_boxes):
        if a[0] == "logo frame":
            continue
        for b in top_boxes[i + 1:] + holes_top:
            if b[0] == "logo frame" and a[0] in ("SUPERNOVA", "OCEAN LIVE"):
                continue
            if a[1] < b[3] + 0.8 and b[1] < a[3] + 0.8 and a[2] < b[4] + 0.8 and b[2] < a[4] + 0.8:
                bad.append((a[0], b[0]))
        if a[1] < XL_OUT + 1.5 or a[3] > XR_OUT - 1.5 or a[2] < YR_OUT + 1.5 or a[4] > YF_OUT - 1.5 or \
                (FINS and a[2] < Y_STEP + WALL + 1.5 and a[1] < X_LOW_END + WALL + 1.5):
            bad.append((a[0], "edge of the front lid face"))
    f = LOGO_FRAME
    for b in holes_top:
        if f[0] < b[3] and b[1] < f[2] and f[1] < b[4] and b[2] < f[3]:
            bad.append(("logo frame", b[0]))
    rear = sorted([b for b in LABEL_BOXES if b[0].startswith("rear: ")], key=lambda q: q[1])
    for a, b in zip(rear, rear[1:]):
        if b[1] - a[3] < 2.5:
            bad.append((a[0], b[0]))
    for a in rear:
        if a[1] < XL_OUT + R_OUT - 1.0 or a[3] > XR_OUT - R_OUT + 1.0 or a[2] < Z_BAND + 0.3 or a[4] > Z_TOP - CH_FACE - 0.5 \
                or a[2] < SMA_Z + SMA_NUT_AC / 2 + 0.3:
            bad.append((a[0], "edge of the rear band or the SMA nut"))
    verdict(not bad, "%d labels on the lid top and %d on the rear wall: none overlaps another label, a hole, an edge or a nut%s"
            % (len(top_boxes) - 1, len(rear), (": " + str(bad)) if bad else ""))

    # ---- 8 ----
    out("\nFIT CHECK 8: UWB window (plastic plug in the lid top over the DWM3001C)")
    plug = uwb_plug()
    ovp = (plug ^ lid).volume()
    x0, y0, x1, y1 = UWB_WIN
    boss = plug ^ B(x0 - 0.5, y0 - 0.5, x1 + 0.5, y1 + 0.5, Z_CEIL_F + UWB_POCKET_D, Z_TOP + 1)
    gpl = boss.min_gap(lid, 2.0)          # side play in the window; the plate's top face rests on the ledge (glue face)
    dwm = model["U1305 DWM3001C UWB module"].solid
    gd = dwm.min_gap(plug, 20.0)
    verdict(ovp < 0.01 and gpl >= UWB_PLAY - 0.02 and gd >= CLEAR_PART,
            "plug overlap with the lid %.3f mm3, play %.2f; window %.0f x %.1f over the module's front end; module top to the plug %.2f (need %.1f)"
            % (ovp, gpl, x1 - x0, y1 - y0, gd, CLEAR_PART))

    # ---- estimates ----
    vb, vl = base.volume() / 1000, lid.volume() / 1000
    mass = (vb + vl) * DENSITY
    out("\nVOLUME, MASS, PRICE")
    out("  base %.1f cm3 = %.0f g;  lid %.1f cm3 = %.0f g;  set %.1f cm3 = %.0f g (density %.2f)" % (vb, vb * DENSITY, vl, vl * DENSITY, vb + vl, mass, DENSITY))
    out("  of the lid: fins and trough floors %.1f cm3, the three pedestals %.1f cm3, posts %.1f cm3"
        % ((body(Z_REAR_TOP, Z_TOP) ^ B(XL_IN, TROUGH_Y[0], X_LOW_END, TROUGH_Y[1], Z_REAR_TOP, Z_TOP) ^ lid).volume() / 1000,
           pedestals.volume() / 1000, posts.volume() / 1000))
    out("  rough price at USD %.1f to %.1f per gram: USD %.0f to %.0f per set, before shipping and tax." % (PRICE_PER_G + (mass * PRICE_PER_G[0], mass * PRICE_PER_G[1])))
    out("  This is NOT a JLC price. JLC3DP publishes only \"from $5\" for SLM aluminium. Upload both STL files for the real figure.")
    thermal_estimate(out)

    out("\nKnown board problems (reported, not counted in the result):")
    for text, ovp, gap in sb.known_board_conflicts(model):
        out("  %-62s overlap %6.2f mm3, gap %.2f  %s" % (text, ovp, gap, "CONFLICT" if ovp > 0.01 else "ok"))

    out("\nFIT: %s" % ("PASS" if ok else "FAIL"))

    # ================= files =================
    def path(n):
        return os.path.join(HERE, n)

    sb.write_stl(sb.place(base, 0, 0), path("supernova-aluminium-base.stl"), b"Ocean Live SuperNova aluminium base")
    sb.write_stl(sb.place(lid_print, 0, 0), path("supernova-aluminium-lid.stl"), b"Ocean Live SuperNova aluminium lid")
    sb.write_stl(sb.place(uwb_plug().rotate((180, 0, 0)), 0, 0), path("supernova-aluminium-uwb-window.stl"),
                 b"Ocean Live SuperNova UWB window plug (print in PC or ASA)")
    written = ["supernova-aluminium-base.stl", "supernova-aluminium-lid.stl", "supernova-aluminium-uwb-window.stl"]

    if previews:
        ALU, ALU2, PAD = "#b9bec4", "#8f969e", "#e91e63"
        board = sb.model_render_list(model)
        pads = []
        for pname, top in (("SoC", SOC_TOP_NOM), ("modem", sb.M2_Z1)) + ((("regulator", REG_TOP),) if REG_PEDESTAL else ()):
            b = peds[pname].bounding_box()
            pads.append((box(b[0], b[1], top, b[3], b[4], ped_z(top)[0]) if pname != "SoC" else soc_square(PED_SOC_SIDE, top, ped_z(top)[0]), PAD))
        views = [
            ("preview-aluminium-assembled.png", [(base, ALU2), (lid, ALU)] + [(model[n].solid, sb.PART_COLOURS[model[n].kind]) for n in model if model[n].kind in ("plug", "cable")],
             32, -58, "SuperNova aluminium case: closed, plugs in (fins over the module, labels engraved)"),
            ("preview-aluminium-top.png", [(base, ALU2), (lid, ALU)], 62, -90, "Lid top: fin troughs at the rear, labels, logo panel, UWB window (front right, plastic plug)"),
            ("preview-aluminium-rear-sma.png", [(base, ALU2), (lid, ALU)], 14, 68, "Rear wall: six SMA holes with their names, fin ends above"),
            ("preview-aluminium-connector-end.png", [(base, ALU2), (lid, ALU)] + board, 12, -90, "Connector edge: 12 V, USB-C service, car harness, car USB-C, CarPlay USB-A (boards inside)"),
            ("preview-aluminium-hsd-side.png", [(base, ALU2), (lid, ALU)] + board, 12, -12, "HSD side: two notches open to the joint, plugs mated"),
            ("preview-aluminium-lid-inside.png", [(lid_print, ALU)], 48, -62, "Lid as printed (top face down): posts, three pedestals, DIP guide, SMA holes"),
            ("preview-aluminium-lid-with-boards.png", [(lid_print, ALU)] + [(s.rotate((180, 0, 0)), c) for s, c in sb.model_render_list(model, ("plug", "cable"))],
             48, -62, "Assembly view: lid upside down, card and Nova Core screwed to its posts"),
            ("preview-aluminium-base.png", [(base, ALU2)], 50, -60, "Base as printed: floor ribs, six screw bosses, four ears, two tie lugs"),
            ("preview-aluminium-exploded.png", [(base.translate((0, 0, -30)), ALU2)] + board + [(lid.translate((0, 0, 38)), ALU)], 22, -58,
             "Exploded: base, board stack, lid"),
        ]
        cutter = box(-50, yr(sb.SOC_CENTRE[1]), -50, 200, 300, 60)          # keep the rear part: report y < SoC centre
        sec = [(base ^ cutter, ALU2), (lid ^ cutter, ALU)] + [(s ^ cutter, c) for s, c in sb.model_render_list(model, ("cable",))] + [(s ^ cutter, c) for s, c in pads]
        views.append(("preview-aluminium-section.png", sec, 8, -90, "Section through the RK3568 (y %.1f): pedestals, pads (pink), fins, SMA bodies behind" % sb.SOC_CENTRE[1]))
        for fname, parts, elev, azim, title in views:
            sb.render([(s, c) for s, c in parts if not s.is_empty()], path(fname), elev, azim, title)
            written.append(fname)
    out("Wrote: " + ", ".join(written))
    return ok


if __name__ == "__main__":
    raise SystemExit(0 if main() else 1)
