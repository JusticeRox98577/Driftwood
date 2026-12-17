"""Nova Light enclosure (Ocean Live device v0.2 board): base + snap-on lid, for the Flashforge Creator 5 Pro.

Run:  python3 enclosure.py          (needs manifold3d, numpy; matplotlib for the pictures)

Writes STL files, a plain 3MF with every part laid out on one 256 x 256 mm plate, a second 3MF
with as many complete boxes as fit on one plate, PNG pictures, and runs a FIT CHECK against a
simple model of the board (outline, holes, tallest parts, mated harness plug and wires, u.FL
pigtail, SMA bulkhead, SIM card, TPU parts). The script exits with an error if anything overlaps
or sits closer than MIN_GAP.

Material plan: PLA for a test fit, black ASA for the car (it lets radio through and stays stiff
at the 70-85 degC a parked car reaches behind the dash). No carbon-fibre filament: it blocks the
LTE antenna.

Coordinates: X along the board's long side (J5 harness end at X small, antenna end at X large),
Y across (Y = 0 is the SIM / J3 edge), Z up. Board data comes from
light/hw/ocean-live-device.kicad_pcb (KiCad origin top-left, y down), flipped with
Y = BOARD_H - y so the top view matches KiCad's. All sizes in mm.

enclosure_dev.py (dev box with the debug-probe bay) and spider_cap.py import this file.
"""
import math
import os
import zipfile
from xml.sax.saxutils import quoteattr

import numpy as np
from manifold3d import CrossSection, JoinType, Manifold, OpType

HERE = os.path.dirname(os.path.abspath(__file__))
SEG = 64  # circle segments

# ====================== switches ======================
LABELS = True       # True: the lid text is a separate body for a second colour (toolhead 2).
                    # False: the same text is only engraved 0.4 mm deep, one colour.
TPU_PARTS = True    # True: TPU cable grommet + 4 push-in TPU feet (toolhead 3 / separate print),
                    # and the floor gets 4 small holes for the feet. False: none of that.
BATCH_PLATE = True  # also write a plate with as many complete boxes as fit
# HARDWARE = False: no screws. The board drops onto printed pegs, the lid snaps on.
# HARDWARE = True:  M3 heat-set inserts, M3 x 6 board screws, M3 x 8 lid screws, no snaps.
HARDWARE = False
PROBE_BAY = False   # the dev box sets this (see enclosure_dev.py)
NAME = "ocean-live-enclosure"   # output file name stem (kept from v0.2 so links keep working)
PRE = ""                        # prefix for pictures and test parts
PRODUCT = "NOVA LIGHT"          # big text on the lid

# ====================== printer: Flashforge Creator 5 Pro ======================
# From Flashforge's spec table and the OrcaSlicer "0.20mm Standard @FF C5" profile (2026-11).
PLATE_X, PLATE_Y, PLATE_Z = 256.0, 256.0, 256.0
PLATE_MARGIN = 3.0          # kept free at every plate edge
PART_GAP = 5.0              # between parts on the plate
TOWER = 38.0                # prime tower footprint with brim (needed when LABELS is True)
LINE_OUT, LINE_IN = 0.42, 0.45   # outer / inner line width, 0.4 mm nozzle
LAYER = 0.2


def walls(n):
    """Thickness of exactly n printed lines side by side (no thin gap fill)."""
    return round(LINE_OUT + LINE_IN * (n - 1), 3)


# Holes print small. Added to the diameter (estimates from the printer study; check on a print):
HOLE_COMP_V = 0.2     # hole with a vertical axis, up to 6 mm
HOLE_COMP_V_BIG = 0.3  # vertical, above 6 mm
HOLE_COMP_H = 0.3     # hole with a horizontal axis (through a wall)
FOOT_CHAMFER = 0.4    # 45-degree chamfer on edges that touch the plate (elephant foot)
LIP_CHAMFER = 0.4     # lead-in chamfer on the lid lip
MIN_GAP = 0.15        # fit check: nothing may be closer than this unless it is meant to touch

# ====================== board (from the .kicad_pcb, 2026-11-18) ======================
BOARD_L, BOARD_H, BOARD_T = 86.1, 48.1, 1.6
HOLES = [(4.25, 5.75), (4.25, 42.25), (81.75, 5.75), (81.75, 42.25)]  # KiCad x, y
# (name, x0, y0, x1, y1, height above board top) in KiCad coords. Heights are datasheet values.
PARTS = [
    ("J5 GH header", 0.05, 14.91, 6.55, 33.19, 4.3),
    ("L1 inductor", 34.20, 8.95, 38.89, 13.55, 3.1),
    ("D1 SMC TVS", 8.70, 0.65, 18.59, 7.44, 2.5),
    ("J3 SIM holder", 60.86, 32.27, 75.24, 48.05, 1.6),
    ("U3 nRF9151", 65.20, 15.70, 76.89, 28.39, 1.2),
    ("J1 u.FL + plug", 79.95, 17.25, 84.39, 22.34, 2.6),
    ("SOIC parts", 27.91, 14.80, 47.08, 47.80, 1.8),
    ("U15 flash", 60.30, 9.30, 67.80, 14.80, 1.8),
]
J5_Y = (15.4, 32.7)        # KiCad y span of the GH plug
PLUG_OUT = 9.0             # mated GHR-11 plug + crimps, beyond the board edge (estimate)
J1_Y = 19.8                # u.FL centre (KiCad y)
SIM_X = (60.86 + 75.24) / 2  # SIM card centre (KiCad x)
RAIL = 0.0                 # JLC edge rails: snapped off (standing decision). 11.0 keeps them on.

# ====================== enclosure numbers ======================
WALL = walls(5)   # 2.22 mm = exactly 5 printed lines
FLOOR = 2.4       # 12 layers
LID_T = 2.0       # 10 layers; an antenna stuck inside the lid wants 2 mm or less of plastic
GAP_Y = 0.6       # board edge to long wall
ZONE_L = 17.0     # harness end: plug (9) + zip-tie anchor
ZONE_R = 12.0     # antenna end: u.FL pigtail + SMA bulkhead
STANDOFF_H = 5.0  # board underside clearance
CEIL_CLEAR = 7.0  # board top to lid underside
R_OUT = 3.0       # outer corner radius (plan view)

PEG_D = 2.9       # peg through the 3.2 mm board hole
PEG_UP = 1.0      # peg tip above the board top
PILLAR_D = 5.5    # lid pillars over the pegs
PILLAR_GAP = 0.2  # pillar end to board top. The pillars keep the board on its pegs; they do not squeeze it
STANDOFF_D = 7.0
BOSS_D = 8.0      # corner bosses (lid screws when HARDWARE is True)

# Snap (HARDWARE = False). A ridge on the lid lip clicks into a groove in each long wall.
# Once clicked in, the ridge sits free in the groove, so nothing is under load while the box
# soaks in heat. Flanks at 45 degrees or steeper print without supports.
SNAP_IN = 0.60      # how far the ridge sticks out of the lip
SNAP_LEN = 14.0     # ridge length
SNAP_CREST = 0.30   # flat on the ridge tip
SNAP_LEAD_DEG = 30  # lead-in flank, from the push-in direction
SNAP_HOLD_DEG = 45  # holding flank (45: holds, but still opens by hand at the thumbnail notch)
SNAP_CLEAR = 0.15   # groove is this much bigger than the ridge all round
SNAP_DOWN = 1.0     # top of the ridge below the lid underside
SNAP_KEEP_OFF = 3.0  # grooves stay this far from any opening in the same wall

LIP_T, LIP_GAP = walls(3), 0.25   # lid lip: 1.32 mm = 3 lines; gap to the walls per side

# Heat-set inserts (HARDWARE = True). M3 x 5.7 long, 4.6 OD "Ruthex" type.
INSERT_D = 4.0        # hole for ASA and PLA. 4.1 for PC, 4.2 for glass-filled. Medium confidence: print a coupon
INSERT_LEN = 5.7
STANDOFF_D_HW = 7.6   # 1.8 mm of wall around the insert
M3_CLEAR = 3.5        # 3.4 clearance + 0.1 because holes print small
SCREW_HEAD = (5.7, 1.7)  # M3 button head: diameter, height

EXIT_W = 14.0         # cable exit: an open-topped slot, so a finished harness drops in from above
EXIT_DROP = 1.5       # slot bottom below the board top
EXIT_DOVE = 0.6       # slot is this much wider per side on the inside (keeps the grommet from pulling out)
BUNDLE = (9.6, 5.8)   # harness bundle model, width x height (estimate: Cat5e DLC1 lead + power pair)
SMA_D = 6.5           # SMA bulkhead thread is 1/4-36 (6.35 mm); hole comp is added on top
SMA_HEX = 8.0         # hex on the inside of a bulkhead pigtail, across flats (estimate: check your pigtail)
SMA_RAILS = True      # two ribs beside the hex so it cannot spin when the antenna is screwed on
SMA_BODY = (5.0, 8.5)  # crimp body behind the hex: diameter, length (estimate)
SIM_SLOT_W, SIM_SLOT_H = 14.0, 2.8

EAR_L, EAR_W, EAR_T = 12.0, 22.0, 3.0
EAR_SLOT = (3.2, 6.0)        # X x Y, zip tie up to 5 mm wide
EAR_HOLE = 4.3               # M4 / #8 screw; hole comp is added on top

# ---- labels (all on the lid's top face = the face on the plate, so only 2 layers change colour) ----
LABEL_DEPTH = 2 * LAYER      # 0.4 mm
CAP_BIG, STROKE_BIG = 9.0, 1.3    # product name
CAP_MID, STROKE_MID = 5.0, 0.9    # "OCEAN LIVE"
CAP_SMALL, STROKE_SMALL = 4.2, 0.85  # port names. Rule: letters 4 mm or taller, strokes 0.8 or wider

# ---- TPU parts (95A). Printed on their own cool plate for ASA boxes; see the README ----
GROM_FLANGE = (1.2, 1.5)     # outside flange: thickness, overlap onto the wall
GROM_BORE = (10.0, 6.2)      # cable opening, width x height (estimate; a little under the bundle is better)
GROM_SLIT = 0.6              # slit from the opening to the top, so it goes on after the plug is fitted
GROM_FIT = 0.1               # gap per side in the slot (TPU prints a little fat)
FOOT_D, FOOT_T = 8.0, 1.0                     # feet: disc diameter and thickness (the box stands this much higher)
FOOT_STEM, FOOT_HEAD = 3.0, 4.2               # stem through a plain hole in the floor, mushroom head inside

# ---- dev box only: debug probe, Waveshare RP2040-Zero (debugprobe firmware) ----
PICO_L, PICO_W, PICO_T = 23.5, 18.0, 1.2   # long side (USB-C at one end), short side, PCB thickness
PICO_PARTS_H = 1.6                          # chips on top (the USB-C receptacle is separate below)
USB_W, USB_H, USB_L = 9.0, 3.3, 7.4         # USB-C receptacle on the board edge
PLUG_W, PLUG_H, PLUG_L, PLUG_R = 12.5, 7.0, 25.0, 1.5  # a big USB-C cable overmold; corner radius is an estimate
PLUG_CLEAR = 0.4                            # opening is this much bigger than the overmold per side
PICO_CLEAR = 0.4                            # around the probe in its pocket
PICO_GAP_X = 4.0                            # board edge to probe bay (u.FL pigtail and wires pass here)
POCKET_WALL_H = 1.5                         # low walls around the probe
PROBE_PAD_GAP = 0.2                         # lid pads above the probe


def configure(**kw):
    """Change numbers from another script (enclosure_dev.py), then work out everything that follows."""
    for k, v in kw.items():
        assert k in globals(), "unknown setting " + k
        globals()[k] = v
    derive()


def derive():
    global ZONE_R, LIP_H, IN_L, IN_W, OUT_L, OUT_W, BOARD_X0, BOARD_Y0, Z_BOARD_BOT, Z_BOARD_TOP
    global Z_CEIL, Z_TOP, EXIT_Z0, EXIT_YC, PICO_X0, PICO_Y0, PICO_Z0, USB_ZC, USB_XC
    if PROBE_BAY:
        ZONE_R = PICO_GAP_X + PICO_W + 2 * PICO_CLEAR + 10.0  # probe bay, then the corner posts
    LIP_H = 2.0 if HARDWARE else 4.0
    IN_L = ZONE_L + BOARD_L + ZONE_R
    IN_W = BOARD_H + 2 * RAIL + 2 * GAP_Y
    OUT_L, OUT_W = IN_L + 2 * WALL, IN_W + 2 * WALL
    BOARD_X0 = WALL + ZONE_L            # board's KiCad x = 0
    BOARD_Y0 = WALL + GAP_Y + RAIL      # board's KiCad y = BOARD_H
    Z_BOARD_BOT = FLOOR + STANDOFF_H
    Z_BOARD_TOP = Z_BOARD_BOT + BOARD_T
    Z_CEIL = Z_BOARD_TOP + CEIL_CLEAR   # top of base walls = lid underside
    Z_TOP = Z_CEIL + LID_T
    EXIT_Z0 = Z_BOARD_TOP - EXIT_DROP   # bottom of the cable slot
    EXIT_YC = ky(sum(J5_Y) / 2)
    # probe bay: long side along Y, USB-C facing the Y = 0 wall (the SIM side, near J4)
    PICO_X0 = kx(BOARD_L) + PICO_GAP_X + PICO_CLEAR   # probe board, min X
    PICO_Y0 = WALL + 1.2 + PICO_CLEAR                 # probe board, min Y (its USB end)
    PICO_Z0 = FLOOR + 3.0                             # probe board underside (platform top)
    USB_ZC = PICO_Z0 + PICO_T + USB_H / 2             # USB-C centre height
    USB_XC = PICO_X0 + PICO_W / 2


def kx(x):
    return BOARD_X0 + x


def ky(y):
    return BOARD_Y0 + (BOARD_H - y)


derive()


# ====================== helpers ======================
def box(x0, y0, z0, x1, y1, z1):
    return Manifold.cube((x1 - x0, y1 - y0, z1 - z0)).translate((x0, y0, z0))


def cyl_z(x, y, z0, z1, d, seg=None):
    return Manifold.cylinder(z1 - z0, d / 2, d / 2, seg or SEG).translate((x, y, z0))


def cone_z(x, y, z0, z1, d0, d1, seg=None):
    return Manifold.cylinder(z1 - z0, d0 / 2, d1 / 2, seg or SEG).translate((x, y, z0))


def cyl_x(x0, x1, y, z, d, seg=None):
    return Manifold.cylinder(x1 - x0, d / 2, d / 2, seg or SEG).rotate((0, 90, 0)).translate((x0, y, z))


def round_hole(d, seg=None):
    """A polygon 'circle' is slightly smaller than the real one. This gives the diameter to ask for
    so the flats of the polygon touch the real circle (the hole is never undersize)."""
    return d / math.cos(math.pi / (seg or SEG))


def hole_z(x, y, z0, z1, d, seg=None):
    """Vertical hole of finished size d: printer compensation + polygon correction."""
    return cyl_z(x, y, z0, z1, round_hole(d + (HOLE_COMP_V if d <= 6 else HOLE_COMP_V_BIG), seg), seg)


def rsq(x0, y0, x1, y1, r):
    """Rounded rectangle as a 2D shape."""
    r = max(min(r, (x1 - x0) / 2 - 0.01, (y1 - y0) / 2 - 0.01), 0.01)
    return CrossSection.square((x1 - x0 - 2 * r, y1 - y0 - 2 * r)).translate((x0 + r, y0 + r)).offset(r, JoinType.Round, 2.0, SEG)


def rbox(x0, y0, x1, y1, z0, z1, r):
    return Manifold.extrude(rsq(x0, y0, x1, y1, r), z1 - z0).translate((0, 0, z0))


def rbox_chamfer(x0, y0, x1, y1, z0, z1, r, c, at_top=False):
    """Rounded box with a 45-degree chamfer c on its bottom edge (or top edge)."""
    if at_top:
        return Manifold.hull(rbox(x0, y0, x1, y1, z0, z1 - c, r) + rbox(x0 + c, y0 + c, x1 - c, y1 - c, z1 - 0.01, z1, r - c))
    return Manifold.hull(rbox(x0 + c, y0 + c, x1 - c, y1 - c, z0, z0 + 0.01, r - c) + rbox(x0, y0, x1, y1, z0 + c, z1, r))


def poly(pts):
    """2D polygon from points in any winding order."""
    a = sum(p[0] * q[1] - q[0] * p[1] for p, q in zip(pts, pts[1:] + pts[:1]))
    return CrossSection([pts if a > 0 else pts[::-1]])


def prism_x(cs, x0, x1):
    """Extrude a 2D shape drawn in (y, z) along X."""
    return Manifold.extrude(cs, x1 - x0).transform(np.array([[0, 0, 1, x0], [1, 0, 0, 0], [0, 1, 0, 0]], dtype=float))


def prism_y(cs, y0, y1):
    """Extrude a 2D shape drawn in (x, z) along Y."""
    return Manifold.extrude(cs, y1 - y0).transform(np.array([[1, 0, 0, 0], [0, 0, -1, y1], [0, 1, 0, 0]], dtype=float))


def stadium(w, h, cx=0.0, cy=0.0):
    return rsq(cx - w / 2, cy - h / 2, cx + w / 2, cy + h / 2, h / 2)


def union(items):
    items = list(items)
    return Manifold.batch_boolean(items, OpType.Add) if items else Manifold()


def flip(man):
    """Turn a part over for printing (and back: doing it twice gives the original).
    This is a half turn about X, NOT a mirror. A mirror would swap left and right."""
    return man.rotate((180, 0, 0)).translate((0, OUT_W, Z_TOP))


# ====================== stroke font (drawn here, no font files) ======================
# Each letter is a few pen strokes on a grid 4 wide and 6 tall. Corners are cut at 45 degrees.
FONT = {
    "A": (4, [[(0, 0), (0, 4), (2, 6), (4, 4), (4, 0)], [(0, 2.4), (4, 2.4)]]),
    "B": (4, [[(0, 0), (0, 6), (3, 6), (4, 5), (4, 4), (3, 3), (0, 3)], [(3, 3), (4, 2), (4, 1), (3, 0), (0, 0)]]),
    "C": (4, [[(4, 5), (3, 6), (1, 6), (0, 5), (0, 1), (1, 0), (3, 0), (4, 1)]]),
    "D": (4, [[(0, 0), (0, 6), (2.5, 6), (4, 4.5), (4, 1.5), (2.5, 0), (0, 0)]]),
    "E": (3.6, [[(3.6, 6), (0, 6), (0, 0), (3.6, 0)], [(0, 3), (2.8, 3)]]),
    "F": (3.6, [[(3.6, 6), (0, 6), (0, 0)], [(0, 3), (2.8, 3)]]),
    "G": (4, [[(4, 5), (3, 6), (1, 6), (0, 5), (0, 1), (1, 0), (3, 0), (4, 1), (4, 2.8), (2.2, 2.8)]]),
    "H": (4, [[(0, 0), (0, 6)], [(4, 0), (4, 6)], [(0, 3), (4, 3)]]),
    "I": (0, [[(0, 0), (0, 6)]]),
    "J": (3.4, [[(3.4, 6), (3.4, 1), (2.4, 0), (1, 0), (0, 1)]]),
    "K": (4, [[(0, 0), (0, 6)], [(4, 6), (0, 2.4)], [(1.6, 3.8), (4, 0)]]),
    "L": (3.4, [[(0, 6), (0, 0), (3.4, 0)]]),
    "M": (5, [[(0, 0), (0, 6), (2.5, 2.6), (5, 6), (5, 0)]]),
    "N": (4, [[(0, 0), (0, 6), (4, 0), (4, 6)]]),
    "O": (4, [[(1, 0), (0, 1), (0, 5), (1, 6), (3, 6), (4, 5), (4, 1), (3, 0), (1, 0)]]),
    "P": (4, [[(0, 0), (0, 6), (3, 6), (4, 5), (4, 4), (3, 3), (0, 3)]]),
    "Q": (4, [[(1, 0), (0, 1), (0, 5), (1, 6), (3, 6), (4, 5), (4, 1), (3, 0), (1, 0)], [(2.6, 1.4), (4.2, -0.2)]]),
    "R": (4, [[(0, 0), (0, 6), (3, 6), (4, 5), (4, 4), (3, 3), (0, 3)], [(2, 3), (4, 0)]]),
    "S": (4, [[(4, 5), (3, 6), (1, 6), (0, 5), (0, 4), (1, 3), (3, 3), (4, 2), (4, 1), (3, 0), (1, 0), (0, 1)]]),
    "T": (4, [[(0, 6), (4, 6)], [(2, 6), (2, 0)]]),
    "U": (4, [[(0, 6), (0, 1), (1, 0), (3, 0), (4, 1), (4, 6)]]),
    "V": (4, [[(0, 6), (2, 0), (4, 6)]]),
    "W": (5, [[(0, 6), (1.2, 0), (2.5, 3.8), (3.8, 0), (5, 6)]]),
    "X": (4, [[(0, 0), (4, 6)], [(0, 6), (4, 0)]]),
    "Y": (4, [[(0, 6), (2, 3), (4, 6)], [(2, 3), (2, 0)]]),
    "Z": (4, [[(0, 6), (4, 6), (0, 0), (4, 0)]]),
    "/": (2.6, [[(0, 0), (2.6, 6)]]),
    "-": (2.6, [[(0, 3), (2.6, 3)]]),
    " ": (1.6, []),
}
FONT_GAP = 1.7  # grid units between letters


def text_2d(s, cap, stroke, cx=0.0, cy=0.0, rot=0.0):
    """Text as a 2D shape, centred on (cx, cy), cap = full letter height, stroke = line width."""
    u = (cap - stroke) / 6.0   # grid unit: the pen centre runs from 0 to 6, the pen adds stroke/2 each side
    dot = CrossSection.circle(stroke / 2, 16)
    pen, shapes = 0.0, []
    for ch in s.upper():
        w, strokes = FONT[ch]
        for st in strokes:
            for (ax, ay), (bx, by) in zip(st, st[1:]):
                a = dot.translate(((pen + ax) * u, ay * u))
                b = dot.translate(((pen + bx) * u, by * u))
                shapes.append(CrossSection.batch_hull([a, b]))
        pen += w + FONT_GAP
    width = (pen - FONT_GAP) * u
    cs = CrossSection.batch_boolean(shapes, OpType.Add).translate((-width / 2, -(cap - stroke) / 2))
    return cs.rotate(rot).translate((cx, cy)), width + stroke


# ====================== shared positions ======================
def boss_xy():
    o = BOSS_D / 2 + 0.4
    return [(WALL + o, WALL + o), (WALL + o, OUT_W - WALL - o),
            (OUT_L - WALL - o, WALL + o), (OUT_L - WALL - o, OUT_W - WALL - o)]


def sim_slot_x():
    return (kx(SIM_X) - SIM_SLOT_W / 2, kx(SIM_X) + SIM_SLOT_W / 2)


def usb_open():
    """USB-C opening in the Y = 0 wall (dev box): x0, x1, z0, z1."""
    w, h = PLUG_W + 2 * PLUG_CLEAR, PLUG_H + 2 * PLUG_CLEAR
    return (USB_XC - w / 2, USB_XC + w / 2, USB_ZC - h / 2, USB_ZC + h / 2)


def front_openings():
    """X spans of the openings in the Y = 0 long wall."""
    o = [sim_slot_x()]
    if PROBE_BAY:
        o.append(usb_open()[:2])
    return o


def snap_spots():
    """(x centre, wall) for every snap. wall 0 = the Y = 0 long wall (SIM side), 1 = the other one.
    On the SIM side the two snaps sit between the corner boss and the SIM slot, so no groove thins
    the wall above an opening."""
    back = [(OUT_L * 0.3, 1), (OUT_L * 0.7, 1)]
    half = SNAP_LEN / 2 + 1.0                      # half a groove
    lo = WALL + 0.4 + BOSS_D + 2.0 + half
    hi = sim_slot_x()[0] - SNAP_KEEP_OFF - half
    front = [(lo + (hi - lo) * 0.15, 0), (lo + (hi - lo) * 0.85, 0)]
    return front + back


def snap_profile(wall, grow=0.0):
    """Ridge cross-section in (y, z). grow > 0 gives the groove (the same shape, bigger all round)."""
    yf = WALL + LIP_GAP if wall == 0 else OUT_W - WALL - LIP_GAP   # lip's outer face
    d = -1.0 if wall == 0 else 1.0                                 # ridge points away from the box centre
    p = SNAP_IN + grow
    zu = Z_CEIL - SNAP_DOWN + grow * (1 + math.tan(math.radians(90 - SNAP_HOLD_DEG)))  # top of the holding flank
    z_hold = zu - p / math.tan(math.radians(SNAP_HOLD_DEG))
    z_crest = Z_CEIL - SNAP_DOWN - SNAP_IN / math.tan(math.radians(SNAP_HOLD_DEG)) - SNAP_CREST - grow
    zl = z_crest - p / math.tan(math.radians(SNAP_LEAD_DEG))
    e = 0.05  # sunk into the lip so the union is clean
    return poly([(yf - d * e, zu), (yf, zu), (yf + d * p, z_hold), (yf + d * p, z_crest), (yf, zl), (yf - d * e, zl)])


def sma_yz():
    return ky(J1_Y), Z_BOARD_TOP + 1.0


def sma_rail_span():
    """Half-width in Y taken by the SMA hex and its two ribs."""
    return SMA_HEX / 2 + 0.2 + walls(4)


def foot_xy():
    """TPU feet: under the board, clear of the standoffs."""
    return [(kx(x), OUT_W / 2 + dy) for x in (16.0, BOARD_L - 16.0) for dy in (-13.0, 13.0)]


def exit_slot_2d(grow=0.0, x0=-1.0, x1=None):
    """Plan view of the cable slot through the X = 0 end wall: wider on the inside (dovetail)."""
    x1 = WALL + 1.0 if x1 is None else x1
    def half(x):
        return EXIT_W / 2 + EXIT_DOVE * x / WALL + grow
    return poly([(x0, EXIT_YC - half(x0)), (x1, EXIT_YC - half(x1)), (x1, EXIT_YC + half(x1)), (x0, EXIT_YC + half(x0))])


# ====================== base ======================
def make_base():
    c = FOOT_CHAMFER
    outer = rbox_chamfer(0, 0, OUT_L, OUT_W, 0, Z_CEIL, R_OUT, c)
    cavity = rbox(WALL, WALL, OUT_L - WALL, OUT_W - WALL, FLOOR, Z_CEIL + 1, max(R_OUT - WALL, 0.6))
    base = outer - cavity

    # mounting ears with zip-tie slot and screw hole. Each ear runs into the end wall, and the
    # joint has rounded inside corners so it does not crack there.
    y0, y1 = (OUT_W - EAR_W) / 2, (OUT_W + EAR_W) / 2
    for side in (0, 1):
        ex0, ex1 = (-EAR_L, WALL - 0.2) if side == 0 else (OUT_L - WALL + 0.2, OUT_L + EAR_L)
        ear = rbox_chamfer(ex0, y0, ex1, y1, 0, EAR_T, 2.0, c)
        xw = 0.0 if side == 0 else OUT_L          # end wall face
        sx = -1.0 if side == 0 else 1.0
        for (yy, sy) in ((y0, -1.0), (y1, 1.0)):  # corner fillets, radius 2
            xa, xb = sorted((xw - sx * 0.02, xw + sx * 2.0))      # 0.02 into the wall and into the ear
            ya, yb = sorted((yy - sy * 0.02, yy + sy * 2.0))
            sq = poly([(xa, ya), (xb, ya), (xb, yb), (xa, yb)]) - CrossSection.circle(2.0, SEG).translate((xw + sx * 2.0, yy + sy * 2.0))
            ear = ear + Manifold.extrude(sq, EAR_T)
        cx = ex0 + EAR_L * 0.5 if side == 0 else ex1 - EAR_L * 0.5
        ear = ear - box(cx - EAR_SLOT[0] / 2, OUT_W / 2 + 2.5, -1, cx + EAR_SLOT[0] / 2, OUT_W / 2 + 2.5 + EAR_SLOT[1], EAR_T + 1)
        ear = ear - hole_z(cx, OUT_W / 2 - 4.5, -1, EAR_T + 1, EAR_HOLE)
        ear = ear - cone_z(cx, OUT_W / 2 - 4.5, -0.01, c, EAR_HOLE + HOLE_COMP_V + 2 * c, EAR_HOLE + HOLE_COMP_V)
        base = base + ear

    # board standoffs
    sd = STANDOFF_D_HW if HARDWARE else STANDOFF_D
    for (hx, hy) in HOLES:
        x, y = kx(hx), ky(hy)
        base = base + cyl_z(x, y, FLOOR - 0.01, Z_BOARD_BOT, sd)
    for (hx, hy) in HOLES:
        x, y = kx(hx), ky(hy)
        if HARDWARE:
            # insert hole: as deep as the insert + 0.5, and it always leaves 1.2 mm of floor
            depth = min(INSERT_LEN + 1.0, STANDOFF_H + FLOOR - 1.2)
            base = base - cyl_z(x, y, Z_BOARD_BOT - depth, Z_BOARD_BOT + 1, round_hole(INSERT_D))
            base = base - cone_z(x, y, Z_BOARD_BOT - 0.5, Z_BOARD_BOT + 0.01, INSERT_D, INSERT_D + 1.0)
        else:
            # locating peg through the board hole, chamfered tip. (No fillet at the root: the
            # 3.2 mm board hole leaves no room for one.)
            zt = Z_BOARD_TOP + PEG_UP
            base = base + cyl_z(x, y, Z_BOARD_BOT - 0.01, zt - 0.4, PEG_D) + cone_z(x, y, zt - 0.41, zt, PEG_D, PEG_D - 0.8)

    # corner bosses in the four inside corners (end zones): stiffen the corners, take the lid screws
    for (bx, by) in boss_xy():
        base = base + cyl_z(bx, by, FLOOR - 0.01, Z_CEIL, BOSS_D)
    if HARDWARE:
        for (bx, by) in boss_xy():
            base = base - cyl_z(bx, by, Z_CEIL - (INSERT_LEN + 1.0), Z_CEIL + 1, round_hole(INSERT_D))
            base = base - cone_z(bx, by, Z_CEIL - 0.5, Z_CEIL + 0.01, INSERT_D, INSERT_D + 1.0)
    else:
        # snap grooves in both long walls, and a thumbnail notch to lift the lid
        for (x, wall) in snap_spots():
            base = base - prism_x(snap_profile(wall, SNAP_CLEAR), x - SNAP_LEN / 2 - 1, x + SNAP_LEN / 2 + 1)
        base = base - box(OUT_L / 2 - 7, OUT_W - 1.2, Z_CEIL - 1.5, OUT_L / 2 + 7, OUT_W + 1, Z_CEIL + 1)

    # zip-tie anchor for the harness, harness end, on the floor.
    # A block the cables lie on (top at board level), with a tunnel underneath
    # running across (Y) so a tie up to 3.6 mm wide wraps the cables against it.
    ax0, ax1 = WALL + 0.5, WALL + 7.5
    yc = EXIT_YC
    bridge = box(ax0, yc - 6, FLOOR - 0.01, ax1, yc + 6, Z_BOARD_TOP) - box(ax0 + 1.5, yc - 7, FLOOR - 0.5, ax1 - 1.5, yc + 7, FLOOR + 2.0)
    base = base + bridge

    # harness exit: a slot open to the top of the end wall. A finished harness (plug on) drops in
    # from above; the lid closes it. The TPU grommet fills it.
    base = base - Manifold.extrude(exit_slot_2d(), Z_CEIL + 1 - EXIT_Z0).translate((0, 0, EXIT_Z0))

    # SMA bulkhead hole in the antenna end wall, and two ribs that stop the hex turning
    sy, sz = sma_yz()
    # (a hole through a wall prints with a sagging top, so the top is a small 45-degree roof with a flat)
    rr = round_hole(SMA_D + HOLE_COMP_H) / 2
    roof = CrossSection.batch_hull([CrossSection.circle(rr, SEG).translate((sy, sz)),
                                    poly([(sy - rr * 0.41 + 0.5, sz), (sy + rr * 0.41 - 0.5, sz), (sy + rr * 0.41 - 0.5, sz + rr + 0.5), (sy - rr * 0.41 + 0.5, sz + rr + 0.5)])])
    base = base - prism_x(roof, OUT_L - WALL - 1, OUT_L + 1)
    if SMA_RAILS:
        for sgn in (-1, 1):
            ya, yb = sy + sgn * (SMA_HEX / 2 + 0.2), sy + sgn * sma_rail_span()
            base = base + box(OUT_L - WALL - 2.5, min(ya, yb), FLOOR - 0.01, OUT_L - WALL + 0.01, max(ya, yb), sz + SMA_HEX / 2)

    if PROBE_BAY:
        base = probe_bay(base)

    # SIM slot in the long wall at Y = 0 (card ejects through the J3 edge). The top corners are
    # cut at 45 degrees so the flat span the printer has to bridge is about 11 mm, not 14.
    z0 = Z_BOARD_TOP - 0.4
    xa, xb = sim_slot_x()
    k = min(1.6, SIM_SLOT_H - 0.8)
    slot = poly([(xa, z0), (xb, z0), (xb, z0 + SIM_SLOT_H - k), (xb - k, z0 + SIM_SLOT_H), (xa + k, z0 + SIM_SLOT_H), (xa, z0 + SIM_SLOT_H - k)])
    base = base - prism_y(slot, -1, WALL + GAP_Y + RAIL + 1)

    if TPU_PARTS:   # plain through-holes for the push-in feet (no pocket: nothing to bridge on the first layers)
        for (fx, fy) in foot_xy():
            base = base - hole_z(fx, fy, -1, FLOOR + 1, FOOT_STEM)
    return base


def probe_bay(base):
    px0, py0 = PICO_X0 - PICO_CLEAR, PICO_Y0 - PICO_CLEAR
    px1, py1 = PICO_X0 + PICO_W + PICO_CLEAR, PICO_Y0 + PICO_L + PICO_CLEAR
    base = base + box(px0 - 1.2, WALL - 0.01, FLOOR - 0.01, px1 + 1.2, py1 + 1.2, PICO_Z0)          # platform
    rim = box(px0 - 1.2, WALL - 0.01, PICO_Z0 - 0.01, px1 + 1.2, py1 + 1.2, PICO_Z0 + POCKET_WALL_H)
    rim = rim - box(px0, WALL - 1, PICO_Z0 - 1, px1, py1, PICO_Z0 + POCKET_WALL_H + 1)
    rim = rim - box(px0 + 3, py1 - 1, PICO_Z0 - 1, px1 - 3, py1 + 3, PICO_Z0 + POCKET_WALL_H + 1)  # wires out at the back
    base = base + rim
    # USB-C opening in the Y = 0 wall: a rounded rectangle (radius 2, so the flat top is under
    # 10 mm), cut deep enough for the cable's overmold in its plugged-in position
    ux0, ux1, uz0, uz1 = usb_open()
    base = base - prism_y(rsq(ux0, uz0, ux1, uz1, 2.0), -1, usb_plug_front() + PLUG_CLEAR)
    # zip-tie anchor for the three probe wires, behind the probe: a bar with a tunnel under it
    wy0 = py1 + 1.2 + 1.0
    tie = box(px0 + 2, wy0, FLOOR - 0.01, px1 - 2, wy0 + 7.0, PICO_Z0 + 1.5)
    tie = tie - box(px0 + 1, wy0 + 2.0, FLOOR - 0.5, px1 - 1, wy0 + 5.0, FLOOR + 2.2)
    return base + tie


def usb_plug_front():
    """Y of the front of the cable overmold when plugged in: it stops at the receptacle's mouth."""
    return PICO_Y0 - 0.3 - 0.1


# ====================== lid ======================
def make_lid():
    """Returns (lid body, label body). The label body fills the engraved text exactly."""
    plate = rbox_chamfer(0, 0, OUT_L, OUT_W, Z_CEIL, Z_TOP, R_OUT, FOOT_CHAMFER, at_top=True)
    g = WALL + LIP_GAP
    zb = Z_CEIL - LIP_H
    r = max(R_OUT - g, 0.6)
    lip_out = Manifold.hull(rbox(g + LIP_CHAMFER, g + LIP_CHAMFER, OUT_L - g - LIP_CHAMFER, OUT_W - g - LIP_CHAMFER, zb, zb + 0.01, r)
                            + rbox(g, g, OUT_L - g, OUT_W - g, zb + LIP_CHAMFER, Z_CEIL + 0.01, r))
    lip_in = rbox(g + LIP_T, g + LIP_T, OUT_L - g - LIP_T, OUT_W - g - LIP_T, zb - 1, Z_CEIL + 1, 0.6)
    lip = lip_out - lip_in
    top = Z_CEIL + 0.005
    for (bx, by) in boss_xy():   # clear the corner bosses
        lip = lip - cyl_z(bx, by, zb - 1, Z_CEIL + 1, BOSS_D + 2 * LIP_GAP + 0.4)
    # clear the cable exit (and the grommet in it) and the SMA hex with its ribs
    hw = EXIT_W / 2 + EXIT_DOVE * 2 + 1.0
    lip = lip - box(-1, EXIT_YC - hw, zb - 1, g + LIP_T + 1, EXIT_YC + hw, top)
    sy, _sz = sma_yz()
    hw = sma_rail_span() + 0.5
    lip = lip - box(OUT_L - g - LIP_T - 4, sy - hw, zb - 1, OUT_L + 1, sy + hw, top)
    if PROBE_BAY:   # clear the lip at the USB-C opening
        ux0, ux1, _z0, _z1 = usb_open()
        lip = lip - box(ux0 - 1.6, -1, zb - 1, ux1 + 1.6, g + LIP_T + 1, top)
    lid = plate + lip
    if PROBE_BAY:
        # two pads that hold the probe down at its far end (clear of the USB-C receptacle and the chips)
        for dx in (2.5, PICO_W - 2.5):
            lid = lid + box(PICO_X0 + dx - 2.0, PICO_Y0 + PICO_L - 4.5, PICO_Z0 + PICO_T + PROBE_PAD_GAP, PICO_X0 + dx + 2.0,
                            PICO_Y0 + PICO_L - 0.5, Z_CEIL + 0.01)
    if HARDWARE:
        for (bx, by) in boss_xy():
            lid = lid - cyl_z(bx, by, Z_CEIL - 1, Z_TOP + 1, round_hole(M3_CLEAR))
    else:
        # snap ridges on the lip's outside face (long sides)
        for (x, wall) in snap_spots():
            lid = lid + prism_x(snap_profile(wall), x - SNAP_LEN / 2, x + SNAP_LEN / 2)
        # pillars that keep the board on its pegs (with room for the peg tip)
        for (hx, hy) in HOLES:
            p = cyl_z(kx(hx), ky(hy), Z_BOARD_TOP + PILLAR_GAP, Z_CEIL + 0.01, PILLAR_D)
            p = p - cyl_z(kx(hx), ky(hy), Z_BOARD_TOP - 1, Z_BOARD_TOP + PEG_UP + 0.6, PEG_D + 0.5)
            lid = lid + p
    labels = Manifold.extrude(label_art(), LABEL_DEPTH).translate((0, 0, Z_TOP - LABEL_DEPTH))
    return lid - labels, labels


def label_art():
    """All lid text as one 2D shape, seen from above (X right, Y up, the SIM edge nearest you).
    The lid prints top face down; flip() turns the real geometry over, so the text comes out
    the right way round."""
    art = []
    # logo plate in the middle: a thin frame, product name, maker
    fx0, fx1 = 13.5, OUT_L - 13.5
    name, w = text_2d(PRODUCT, CAP_BIG, STROKE_BIG)
    cap = CAP_BIG
    if w > fx1 - fx0 - 8:            # long name: shrink to fit the frame
        cap = CAP_BIG * (fx1 - fx0 - 8) / w
        name, w = text_2d(PRODUCT, cap, STROKE_BIG)
    assert cap >= 5.0, "product name too long for the lid"
    fh = 4.0 + cap + 3.2 + CAP_MID + 4.0
    fy0 = (OUT_W - fh) / 2 + 1.5      # a little off-centre: the SIM label needs the strip below
    frame = rsq(fx0, fy0, fx1, fy0 + fh, 3.0)
    art.append(frame - frame.offset(-STROKE_MID, JoinType.Round, 2.0, SEG))
    art.append(name.translate((OUT_L / 2, fy0 + 4.0 + CAP_MID + 3.2 + cap / 2)))
    art.append(text_2d("OCEAN LIVE", CAP_MID, STROKE_MID, OUT_L / 2, fy0 + 4.0 + CAP_MID / 2)[0])
    # port names along the edges they belong to
    art.append(text_2d("CAR / HARNESS", CAP_SMALL, STROKE_SMALL, 6.5, EXIT_YC, 90)[0])
    art.append(text_2d("ANTENNA", CAP_SMALL, STROKE_SMALL, OUT_L - 6.5, min(max(sma_yz()[0], 16.0), OUT_W - 16.0), 90)[0])
    ty = 2.6 + CAP_SMALL / 2
    marks = [("SIM", kx(SIM_X))] + ([("USB", USB_XC)] if PROBE_BAY else [])
    for (word, xc) in marks:
        t, w = text_2d(word, CAP_SMALL, STROKE_SMALL)
        art.append(t.translate((xc - 2.2, ty)))
        ax = xc - 2.2 + w / 2 + 2.6
        art.append(poly([(ax - 1.6, ty + 1.4), (ax + 1.6, ty + 1.4), (ax, ty - 1.6)]))   # arrow to the edge
    return CrossSection.batch_boolean(art, OpType.Add)


# ====================== TPU parts ======================
def make_grommet():
    """Cable grommet: slides down into the exit slot. Dovetail body in the wall, flange outside,
    one opening for the cables with a slit to the top."""
    ft, fo = GROM_FLANGE
    z0, z1 = EXIT_Z0 + GROM_FIT, Z_CEIL - GROM_FIT
    body = Manifold.extrude(exit_slot_2d(-GROM_FIT, 0.0, WALL), z1 - z0).translate((0, 0, z0))
    flange = box(-ft, EXIT_YC - EXIT_W / 2 - fo, z0 - fo, 0.0, EXIT_YC + EXIT_W / 2 + fo, z1)
    g = body + flange
    zc = Z_BOARD_TOP + 0.1 + BUNDLE[1] / 2 + (GROM_BORE[1] - BUNDLE[1]) / 2   # cables rest at block height
    g = g - prism_x(stadium(GROM_BORE[0], GROM_BORE[1], EXIT_YC, zc), -ft - 1, WALL + 1)
    g = g - box(-ft - 1, EXIT_YC - GROM_SLIT / 2, zc, WALL + 1, EXIT_YC + GROM_SLIT / 2, z1 + 1)
    return g, zc


def make_foot(x, y):
    """Push-in foot: a disc under the box, a stem through the floor and a mushroom head inside.
    Keeps the box from buzzing against trim."""
    f = cyl_z(x, y, -FOOT_T, 0.0, FOOT_D)
    f = f + cyl_z(x, y, -0.01, FLOOR + 0.2, FOOT_STEM)
    zh = FLOOR + 0.2
    f = f + cone_z(x, y, zh - 0.01, zh + (FOOT_HEAD - FOOT_STEM) / 2, FOOT_STEM, FOOT_HEAD)          # 45 degrees: prints upside down
    f = f + cone_z(x, y, zh + (FOOT_HEAD - FOOT_STEM) / 2 - 0.01, zh + 2.4, FOOT_HEAD, FOOT_STEM - 0.8)  # taper to push through
    return f


# ====================== board model for the fit check ======================
class Part:
    """One thing that must fit. touch = shells it is meant to rest against; inside = must be within the cavity."""
    def __init__(self, man, touch=(), inside=True, color="#555555"):
        self.man, self.touch, self.inside, self.color = man, set(touch), inside, color


def make_board_model():
    parts = {}
    b = rbox(kx(0), ky(BOARD_H) - RAIL, kx(BOARD_L), ky(0) + RAIL, Z_BOARD_BOT, Z_BOARD_TOP, 1.0)
    for (hx, hy) in HOLES:
        b = b - cyl_z(kx(hx), ky(hy), Z_BOARD_BOT - 1, Z_BOARD_TOP + 1, 3.2)
    parts["PCB"] = Part(b, touch=["base"], color="#2e7d32")   # sits on the standoffs
    for (name, x0, y0, x1, y1, h) in PARTS:
        parts[name] = Part(box(kx(x0), ky(y1), Z_BOARD_TOP, kx(x1), ky(y0), Z_BOARD_TOP + h))
    red = "#c62828"
    parts["GH plug (mated)"] = Part(box(kx(-PLUG_OUT), ky(J5_Y[1]), Z_BOARD_TOP, kx(0), ky(J5_Y[0]), Z_BOARD_TOP + 4.5), color=red)
    # harness wires: from the plug, over the tie block, out through the slot (estimate)
    _g, zc = make_grommet()
    parts["harness wires (est.)"] = Part(prism_x(stadium(BUNDLE[0], BUNDLE[1], EXIT_YC, zc), -12.0, kx(-PLUG_OUT) - 0.2),
                                         touch=["base", "grommet"], inside=False, color=red)
    # SIM card fully ejected (sticks out 4.2 mm past the board edge)
    parts["SIM card ejected"] = Part(box(kx(SIM_X) - 6.15, ky(BOARD_H) - 4.2 - RAIL, Z_BOARD_TOP + 0.3, kx(SIM_X) + 6.15, ky(BOARD_H) + 8.0, Z_BOARD_TOP + 1.0),
                                     inside=False, color=red)
    # SMA bulkhead pigtail: 8 mm hex against the inside of the wall (flats upright, between the ribs),
    # a crimp body behind it, and the thin coax to the u.FL plug. Sizes are estimates.
    sy, sz = sma_yz()
    xw = OUT_L - WALL
    hexagon = poly([(sy + (SMA_HEX / 2 / math.cos(math.pi / 6)) * math.sin(math.radians(a)), sz + (SMA_HEX / 2 / math.cos(math.pi / 6)) * math.cos(math.radians(a))) for a in range(0, 360, 60)])
    parts["SMA hex (est.)"] = Part(prism_x(hexagon, xw - 2.5, xw), touch=["base"], color=red)
    xe = xw - 2.5 - SMA_BODY[1]
    tail = cyl_x(xe, xw - 2.49, sy, sz, SMA_BODY[0])
    j1x = kx(84.39)
    tail = tail + Manifold.hull(cyl_x(j1x - 0.5, j1x, sy, Z_BOARD_TOP + 1.4, 1.4, 16) + cyl_x(xe, xe + 0.5, sy, sz, 1.4, 16))
    parts["SMA pigtail (est.)"] = Part(tail, color=red)
    if PROBE_BAY:
        probe = box(PICO_X0, PICO_Y0, PICO_Z0, PICO_X0 + PICO_W, PICO_Y0 + PICO_L, PICO_Z0 + PICO_T)
        probe = probe + box(PICO_X0 + 3, PICO_Y0 + USB_L + 1, PICO_Z0 + PICO_T, PICO_X0 + PICO_W - 3, PICO_Y0 + PICO_L - 5, PICO_Z0 + PICO_T + PICO_PARTS_H)
        probe = probe + box(USB_XC - USB_W / 2, PICO_Y0 - 0.3, PICO_Z0 + PICO_T, USB_XC + USB_W / 2, PICO_Y0 + USB_L, PICO_Z0 + PICO_T + USB_H)
        parts["RP2040-Zero"] = Part(probe, touch=["base"], color="#1565c0")   # lies on its platform
        # the USB-C cable PLUGGED IN: the overmold reaches through the wall to the receptacle's mouth
        over = rsq(USB_XC - PLUG_W / 2, USB_ZC - PLUG_H / 2, USB_XC + PLUG_W / 2, USB_ZC + PLUG_H / 2, PLUG_R)
        parts["USB-C plug (in)"] = Part(prism_y(over, usb_plug_front() - PLUG_L, usb_plug_front()), inside=False, color=red)
    if HARDWARE:
        heads = [cyl_z(kx(hx), ky(hy), Z_BOARD_TOP, Z_BOARD_TOP + 3.0, 5.6) for (hx, hy) in HOLES]
        parts["M3 board screws"] = Part(union(heads), touch=["base"], color=red)
        heads = [cyl_z(bx, by, Z_TOP, Z_TOP + SCREW_HEAD[1], SCREW_HEAD[0]) + cyl_z(bx, by, Z_CEIL - 6.0, Z_TOP + 0.01, 3.0) for (bx, by) in boss_xy()]
        parts["M3 lid screws"] = Part(union(heads), touch=["base", "lid"], inside=False, color=red)
    return parts


# ====================== output ======================
def write_stl(man, path):
    mesh = man.to_mesh()
    v = np.asarray(mesh.vert_properties)[:, :3].astype(np.float32)
    t = np.asarray(mesh.tri_verts)
    tri = v[t]
    n = np.cross(tri[:, 1] - tri[:, 0], tri[:, 2] - tri[:, 0])
    n /= np.maximum(np.linalg.norm(n, axis=1, keepdims=True), 1e-12)
    rec = np.zeros(len(t), dtype=[("n", "<f4", 3), ("v", "<f4", (3, 3)), ("a", "<u2")])
    rec["n"], rec["v"] = n, tri
    with open(path, "wb") as f:
        f.write(b"Ocean Live Nova Light enclosure".ljust(80, b" "))
        f.write(np.uint32(len(t)).tobytes())
        f.write(rec.tobytes())


def read_stl(path):
    """Read one of our STL files back as a solid (corners that share a position are joined again)."""
    from manifold3d import Mesh
    with open(path, "rb") as f:
        f.read(80)
        n = int(np.frombuffer(f.read(4), dtype="<u4")[0])
        rec = np.frombuffer(f.read(), dtype=[("n", "<f4", 3), ("v", "<f4", (3, 3)), ("a", "<u2")], count=n)
    verts, idx = np.unique(rec["v"].reshape(-1, 3), axis=0, return_inverse=True)
    return Manifold(Mesh(vert_properties=verts.astype(np.float32), tri_verts=idx.reshape(-1, 3).astype(np.uint32)))


# Materials named in the 3MF (plain 3MF "base materials": a name and a display colour).
MATERIALS = [("body", "Body (toolhead 1)", "#2B2B2BFF"), ("label", "Labels, second colour (toolhead 2)", "#F2F2F2FF"),
             ("tpu", "TPU 95A (toolhead 3)", "#E8771AFF"), ("test", "Test parts (any)", "#2E7D32FF")]


def write_3mf(objs, path):
    """Plain 3MF (core specification only: no slicer-specific files inside).
    objs: list of (name, [(body name, Manifold, material key), ...]), already placed on the plate.
    A part with one body becomes one object. A part with several bodies (lid + labels) becomes
    one object made of named components, so the slicer keeps them together and each body can
    be given its own toolhead."""
    mat_index = {m[0]: i for i, m in enumerate(MATERIALS)}
    res = ['<basematerials id="1">%s</basematerials>' % "".join(
        '<base name=%s displaycolor="%s"/>' % (quoteattr(m[1]), m[2]) for m in MATERIALS)]
    items, oid = [], 1

    def mesh_object(name, man, mat):
        nonlocal oid
        oid += 1
        mesh = man.to_mesh()
        v = np.asarray(mesh.vert_properties)[:, :3]
        t = np.asarray(mesh.tri_verts)
        vs = "".join('<vertex x="%.4f" y="%.4f" z="%.4f"/>' % tuple(p) for p in v)
        ts = "".join('<triangle v1="%d" v2="%d" v3="%d"/>' % tuple(q) for q in t)
        res.append('<object id="%d" name=%s type="model" pid="1" pindex="%d"><mesh><vertices>%s</vertices><triangles>%s</triangles></mesh></object>'
                   % (oid, quoteattr(name), mat_index[mat], vs, ts))
        return oid

    for (name, bodies) in objs:
        if len(bodies) == 1:
            top = mesh_object(name, bodies[0][1], bodies[0][2])
        else:
            ids = [mesh_object(bn, man, mat) for (bn, man, mat) in bodies]
            oid += 1
            top = oid
            res.append('<object id="%d" name=%s type="model"><components>%s</components></object>'
                       % (top, quoteattr(name), "".join('<component objectid="%d"/>' % i for i in ids)))
        items.append('<item objectid="%d"/>' % top)
    model = ('<?xml version="1.0" encoding="UTF-8"?>'
             '<model unit="millimeter" xml:lang="en-US" xmlns="http://schemas.microsoft.com/3dmanufacturing/core/2015/02">'
             '<metadata name="Title">%s</metadata><metadata name="Application">Ocean Live enclosure.py</metadata>'
             '<resources>%s</resources><build>%s</build></model>') % (os.path.basename(path), "".join(res), "".join(items))
    ct = ('<?xml version="1.0" encoding="UTF-8"?><Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">'
          '<Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>'
          '<Default Extension="model" ContentType="application/vnd.ms-package.3dmanufacturing-3dmodel+xml"/></Types>')
    rels = ('<?xml version="1.0" encoding="UTF-8"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">'
            '<Relationship Target="/3D/3dmodel.model" Id="rel0" Type="http://schemas.microsoft.com/3dmanufacturing/2013/01/3dmodel"/></Relationships>')
    with zipfile.ZipFile(path, "w", zipfile.ZIP_DEFLATED) as z:
        for fn, data in (("[Content_Types].xml", ct), ("_rels/.rels", rels), ("3D/3dmodel.model", model)):
            z.writestr(zipfile.ZipInfo(fn, (2026, 1, 1, 0, 0, 0)), data, zipfile.ZIP_DEFLATED)   # fixed date: same input, same file


def place(bodies, x, y, turn=False):
    """Move a part (a list of (name, Manifold, material)) so its corner is at (x, y) on the plate, Z = 0.
    turn = True lays it a quarter turn round."""
    if turn:
        bodies = [(n, m.rotate((0, 0, 90)), k) for (n, m, k) in bodies]
    bb = np.array([m.bounding_box() for (_n, m, _k) in bodies])
    x0, y0, z0 = bb[:, 0].min(), bb[:, 1].min(), bb[:, 2].min()
    return [(n, m.translate((x - x0, y - y0, -z0)), k) for (n, m, k) in bodies]


def size_xy(bodies):
    bb = np.array([m.bounding_box() for (_n, m, _k) in bodies])
    return bb[:, 3].max() - bb[:, 0].min(), bb[:, 4].max() - bb[:, 1].min()


def check_plate(plate, what):
    """Every part inside the plate (with the margin), under the height limit, and not on top of another."""
    ok, boxes = True, []
    for (name, bodies) in plate:
        bb = np.array([m.bounding_box() for (_n, m, _k) in bodies])
        b = (bb[:, 0].min(), bb[:, 1].min(), bb[:, 3].max(), bb[:, 4].max(), bb[:, 5].max())
        e = 1e-6
        if b[0] < PLATE_MARGIN - e or b[1] < PLATE_MARGIN - e or b[2] > PLATE_X - PLATE_MARGIN + e or b[3] > PLATE_Y - PLATE_MARGIN + e or b[4] > PLATE_Z:
            print("  PLATE: %s is off the plate" % name); ok = False
        for (n2, b2) in boxes:
            if b[0] < b2[2] and b2[0] < b[2] and b[1] < b2[3] and b2[1] < b[3]:
                print("  PLATE: %s overlaps %s" % (name, n2)); ok = False
        boxes.append((name, b))
    xmax, ymax, zmax = max(b[2] for _n, b in boxes), max(b[3] for _n, b in boxes), max(b[4] for _n, b in boxes)
    print("  %s: %d parts, used %.1f x %.1f of %d x %d mm, tallest %.1f mm  %s" % (what, len(plate), xmax, ymax, PLATE_X, PLATE_Y, zmax, "OK" if ok else "FAIL"))
    return ok


def batch_layout(base_b, lid_b):
    """As many complete boxes as fit on one plate. Bases lie in rows on the left; lids fill the
    rows that are left over and stand a quarter turn round in a column on the right."""
    m, g = PLATE_MARGIN, PART_GAP
    bw, bh = size_xy(base_b)
    lw, lh = size_xy(lid_b)
    rows = int((PLATE_Y - 2 * m + g) // (max(bh, lh) + g))
    col_x = m + bw + g
    cols = int(max(0, (PLATE_X - m - col_x + g) // (lh + g)))
    per_col = int((PLATE_Y - 2 * m + g) // (lw + g))
    n = max(k for k in range(0, rows + 1) if (rows - k) + cols * per_col >= k)
    plate = []
    for i in range(n):
        plate.append(("base %d" % (i + 1), place(base_b, m, m + i * (max(bh, lh) + g))))
    spots = [(m, m + i * (max(bh, lh) + g), False) for i in range(n, rows)]
    spots += [(col_x + c * (lh + g), m + j * (lw + g), True) for c in range(cols) for j in range(per_col)]
    for i in range(n):
        x, y, turn = spots[i]
        plate.append(("lid %d" % (i + 1), place(lid_b, x, y, turn)))
    used = col_x + (lh + g) * max(1, math.ceil(max(0, n - (rows - n)) / max(per_col, 1))) - g if n > rows - n else m + bw
    free_x = PLATE_X - m - used - g
    return n, plate, free_x


def render(parts, path, elev, azim, title, W=1400, H=900):
    """Small z-buffer renderer (numpy + matplotlib for the PNG). parts: list of (Manifold, colour[, unused])."""
    import matplotlib
    matplotlib.use("Agg")
    import matplotlib.pyplot as plt
    e, a = math.radians(elev), math.radians(azim)
    # view direction (from the camera toward the scene) and camera axes
    fwd = -np.array([math.cos(e) * math.cos(a), math.cos(e) * math.sin(a), math.sin(e)])
    right = np.cross(fwd, [0, 0, 1.0]); right /= np.linalg.norm(right)
    up = np.cross(right, fwd)
    light = -fwd + np.array([0.3, 0.2, 0.6]); light /= np.linalg.norm(light)
    tris, cols = [], []
    for item in parts:
        man, color = item[0], item[1]
        mesh = man.to_mesh()
        v = np.asarray(mesh.vert_properties)[:, :3]
        tri = v[np.asarray(mesh.tri_verts)]
        n = np.cross(tri[:, 1] - tri[:, 0], tri[:, 2] - tri[:, 0])
        n /= np.maximum(np.linalg.norm(n, axis=1, keepdims=True), 1e-12)
        keep = (n @ fwd) < 1e-9          # faces turned away from the camera are never seen
        tri, n = tri[keep], n[keep]
        shade = 0.35 + 0.65 * np.abs(n @ light)
        rgb = np.array(matplotlib.colors.to_rgb(color))
        tris.append(tri); cols.append(np.clip(rgb[None, :] * shade[:, None], 0, 1))
    tri = np.concatenate(tris); col = np.concatenate(cols)
    P = np.stack([tri @ right, tri @ up, tri @ fwd], axis=-1)  # x, y, depth
    lo = P[..., :2].reshape(-1, 2).min(0); hi = P[..., :2].reshape(-1, 2).max(0)
    s = min((W - 40) / (hi[0] - lo[0]), (H - 40) / (hi[1] - lo[1]))
    px = (P[..., 0] - lo[0]) * s + 20 + (W - 40 - (hi[0] - lo[0]) * s) / 2
    py = (hi[1] - P[..., 1]) * s + 20 + (H - 40 - (hi[1] - lo[1]) * s) / 2
    pz = P[..., 2]
    zbuf = np.full((H, W), np.inf); img = np.ones((H, W, 3))
    for i in range(len(tri)):
        x, y, z = px[i], py[i], pz[i]
        x0, x1 = int(max(math.floor(x.min()), 0)), int(min(math.ceil(x.max()), W - 1))
        y0, y1 = int(max(math.floor(y.min()), 0)), int(min(math.ceil(y.max()), H - 1))
        if x1 < x0 or y1 < y0:
            continue
        den = (y[1] - y[2]) * (x[0] - x[2]) + (x[2] - x[1]) * (y[0] - y[2])
        if abs(den) < 1e-9:
            continue
        gx, gy = np.meshgrid(np.arange(x0, x1 + 1) + 0.5, np.arange(y0, y1 + 1) + 0.5)
        w0 = ((y[1] - y[2]) * (gx - x[2]) + (x[2] - x[1]) * (gy - y[2])) / den
        w1 = ((y[2] - y[0]) * (gx - x[2]) + (x[0] - x[2]) * (gy - y[2])) / den
        w2 = 1 - w0 - w1
        m = (w0 >= -1e-6) & (w1 >= -1e-6) & (w2 >= -1e-6)
        if not m.any():
            continue
        zz = w0 * z[0] + w1 * z[1] + w2 * z[2]
        sub = zbuf[y0:y1 + 1, x0:x1 + 1]
        m &= zz < sub
        sub[m] = zz[m]
        img[y0:y1 + 1, x0:x1 + 1][m] = col[i]
    fig = plt.figure(figsize=(W / 100, H / 100 + 0.4), dpi=100)
    ax = fig.add_axes([0, 0, 1, H / (H + 40)]); ax.imshow(img); ax.set_axis_off()
    fig.text(0.5, 0.985, title, ha="center", va="top", fontsize=13)
    fig.savefig(path); plt.close(fig)


C_BASE, C_LID, C_LABEL, C_TPU, C_PLATE = "#4a4d52", "#3a3c40", "#f2f2f2", "#e8771a", "#e9e6df"


def render_plate(plate, path, title):
    bed = box(0, 0, -1.0, PLATE_X, PLATE_Y, -0.2)
    col = {"body": C_BASE, "label": C_LABEL, "tpu": C_TPU, "test": "#2e7d32"}
    render([(bed, C_PLATE)] + [(m, col[k]) for (_n, bodies) in plate for (_bn, m, k) in bodies], path, 89, -90, title)


def fit_check(base, lid, board, tpu):
    """Every model part against every shell. Fails on any overlap, on anything closer than MIN_GAP
    that is not meant to touch, and on any inside part that is not inside the cavity."""
    ok = True
    shells = [("base", base), ("lid", lid)] + tpu
    print("\nFit check (overlap must be 0; gap = closest distance; under %.2f mm fails unless the two are meant to touch):" % MIN_GAP)
    def one(name, man, touch, sname, shell, quiet=False):
        nonlocal ok
        ov = (man ^ shell).volume()
        gap = man.min_gap(shell, 3.0)
        flag = "OK"
        if ov > 0.01:
            flag = "CLASH"; ok = False
        elif gap < MIN_GAP - 1e-6:
            if sname in touch:
                flag = "OK (meant to touch)"
            else:
                flag = "TOO CLOSE"; ok = False
        if not quiet or flag not in ("OK",) or gap < 3.0:
            print("  %-22s vs %-8s overlap %7.3f mm3  gap %s  %s" % (name, sname, ov, ("%.2f" % gap) if gap < 3.0 else ">3", flag))
    for name, p in board.items():
        for sname, shell in shells:
            one(name, p.man, p.touch, sname, shell, quiet=sname not in ("base", "lid"))
        if p.inside:
            b = p.man.bounding_box()
            e = 1e-6
            if not (b[0] >= WALL - e and b[1] >= WALL - e and b[2] >= FLOOR - e and b[3] <= OUT_L - WALL + e and b[4] <= OUT_W - WALL + e and b[5] <= Z_CEIL + e):
                print("  %-22s is NOT inside the cavity" % name); ok = False
    one("base", base, {"lid"}, "lid", lid)       # the lid rests on the wall tops
    for sname, shell in tpu:                     # TPU parts are pressed into the base; the lid closes on the grommet
        one(sname, shell, {"base"}, "base", base)
        one(sname, shell, {"lid"} if sname == "grommet" else set(), "lid", lid)
    if not HARDWARE:
        # snap grooves must stay clear of the openings in the same wall
        for (x, wall) in snap_spots():
            if wall == 0:
                for (a, b) in front_openings():
                    d = max(a - (x + SNAP_LEN / 2 + 1), (x - SNAP_LEN / 2 - 1) - b)
                    good = d >= SNAP_KEEP_OFF - 1e-6
                    ok = ok and good
                    print("  snap groove at x %.1f to opening x %.1f-%.1f: %.1f mm  %s" % (x, a, b, d, "OK" if good else "TOO CLOSE"))
    return ok


def main():
    base = make_base()
    lid, labels = make_lid()
    board = make_board_model()
    grommet, _zc = make_grommet()
    feet = [make_foot(x, y) for (x, y) in foot_xy()]

    print("%s%s" % (PRODUCT, " (HARDWARE = True)" if HARDWARE else ""))
    print("Outside: %.1f x %.1f x %.1f mm (%.1f mm long with the ears%s)" % (
        OUT_L, OUT_W, Z_TOP, OUT_L + 2 * EAR_L, "; the feet add %.1f mm underneath" % FOOT_T if TPU_PARTS else ""))
    print("Walls %.2f mm (5 lines), floor %.1f, lid %.1f, lip %.2f (3 lines)" % (WALL, FLOOR, LID_T, LIP_T))
    print("Board top Z %.1f, lid underside Z %.1f, clearance over board %.1f mm" % (Z_BOARD_TOP, Z_CEIL, CEIL_CLEAR))
    print("Base %.1f cm3, lid %.1f cm3 (labels %.2f cm3 of that), about %.0f g in ASA" % (
        base.volume() / 1000, (lid.volume() + labels.volume()) / 1000, labels.volume() / 1000,
        (base.volume() + lid.volume() + labels.volume()) / 1000 * 1.07))
    if not HARDWARE:
        print("Snap: ridge sticks out %.2f, lip gap %.2f, so it catches %.2f mm per side; groove leaves %.2f mm of wall" % (
            SNAP_IN, LIP_GAP, SNAP_IN - LIP_GAP, WALL - (SNAP_IN + SNAP_CLEAR - LIP_GAP)))

    # ---- write the STL files, then READ THEM BACK: the fit check runs on the files, not on the design ----
    lid_print, labels_print = flip(lid), flip(labels)
    write_stl(base, os.path.join(HERE, NAME + "-base.stl"))
    write_stl(lid_print, os.path.join(HERE, NAME + "-lid.stl"))
    if LABELS:
        write_stl(labels_print, os.path.join(HERE, NAME + "-lid-labels.stl"))
    base_file = read_stl(os.path.join(HERE, NAME + "-base.stl"))
    lid_file = read_stl(os.path.join(HERE, NAME + "-lid.stl"))
    lid_back = flip(lid_file)                     # the printed lid, turned over onto the base
    files_ok = True
    print("\nFiles read back (a mirrored or damaged file shows up here):")
    for name, got, want in (("base", base_file, base), ("lid, turned back over", lid_back, lid)):
        good = got.status().name == "NoError" and len(got.decompose()) == 1
        drift = ((got - want).volume() + (want - got).volume()) if good else float("nan")
        good = good and drift < 1.0               # STL numbers are rounded, so a little dust is normal
        files_ok = files_ok and good
        print("  %-22s one solid piece, differs from the design by %.3f mm3  %s" % (name, drift, "OK" if good else "WRONG"))
    if not files_ok:
        print("FIT: FAIL")
        return False
    lid_back = lid_back + labels                  # labels fill the engraving in both print modes or stay empty
    turn_ok = True
    for name, m in [("labels", labels), ("grommet", grommet), ("foot", feet[0])]:
        if m.volume() <= 0 or m.status().name != "NoError":
            print("  bad solid:", name); turn_ok = False

    tpu = ([("grommet", grommet), ("feet", union(feet))] if TPU_PARTS else [])
    ok = fit_check(base_file, lid_back, board, tpu) and turn_ok

    # ---- print layout ----
    base_b = [("base", base, "body")]
    lid_b = [("lid body", lid_print, "body")] + ([("lid labels", labels_print, "label")] if LABELS else [])
    dummy = board["PCB"].man
    for (name, *_rest) in PARTS:
        dummy = dummy + board[name].man
    # card pocket in the SIM holder block: open at the board edge, at the real card height,
    # so the test SIM slides in through the wall slot (no push-push spring, just friction)
    dummy = dummy - box(kx(SIM_X) - 6.4, ky(BOARD_H) - 1 - RAIL, Z_BOARD_TOP + 0.25,
                        kx(SIM_X) + 6.4, ky(BOARD_H) + 9.1, Z_BOARD_TOP + 1.1)
    dummy = dummy.translate((-kx(0), -(ky(BOARD_H) - RAIL), -Z_BOARD_BOT))  # board underside on the bed
    # test nano-SIM (ETSI 4FF): 12.3 x 8.8 x 0.67 mm, 1.65 mm corner chamfer
    sim = Manifold.extrude(CrossSection([[(0, 0), (12.3, 0), (12.3, 8.8 - 1.65), (12.3 - 1.65, 8.8), (0, 8.8)]]), 0.67)
    # TPU as printed: grommet top face down (the cable opening then has a solid roof), feet disc down
    grommet_print = grommet.rotate((180, 0, 0))
    foot_print = make_foot(0, 0)

    m, g = PLATE_MARGIN, PART_GAP
    _bw, bh = size_xy(base_b)
    y2 = m + bh + g
    y3 = y2 + OUT_W + g
    plate = [("base", place(base_b, m, m)), ("lid", place(lid_b, m, y2)),
             ("test-fit-board", place([("test-fit-board", dummy, "test")], m, y3)),
             ("test-sim", place([("test-sim", sim, "test")], m + BOARD_L + 12, y3))]
    tpu_plate = []
    if TPU_PARTS:
        x = m + BOARD_L + 12 + 12.3 + 12
        tpu_objs = [("TPU cable grommet", [("TPU cable grommet", grommet_print, "tpu")])]
        tpu_objs += [("TPU foot %d" % (i + 1), [("TPU foot %d" % (i + 1), foot_print, "tpu")]) for i in range(4)]
        for (n, b) in tpu_objs:
            plate.append((n, place(b, x, y3)))
            tpu_plate.append((n, place(b, x - (m + BOARD_L + 12 + 12.3 + 12) + m, m)))
            x += size_xy(b)[0] + g
    print("\nPlates (%d x %d mm, %.0f mm kept free at the edges):" % (PLATE_X, PLATE_Y, PLATE_MARGIN))
    ok = check_plate(plate, NAME + "-all.3mf") and ok
    write_3mf(plate, os.path.join(HERE, NAME + "-all.3mf"))
    if TPU_PARTS:
        ok = check_plate(tpu_plate, NAME + "-tpu.3mf") and ok
        write_3mf(tpu_plate, os.path.join(HERE, NAME + "-tpu.3mf"))
    batch = None
    if BATCH_PLATE:
        n, batch, free_x = batch_layout(base_b, lid_b)
        ok = check_plate(batch, NAME + "-batch.3mf (%d complete boxes)" % n) and ok
        tower_ok = free_x >= TOWER or not LABELS
        print("  free strip at the right edge for the prime tower: %.1f mm wide (needs %.0f)  %s" % (free_x, TOWER, "OK" if tower_ok else "TOO NARROW"))
        ok = ok and tower_ok and n >= 1
        write_3mf(batch, os.path.join(HERE, NAME + "-batch.3mf"))
    print("FIT:", "PASS" if ok else "FAIL")

    # ---- the other STL files (lid and lid-labels share one origin, so they line up when loaded together) ----
    write_stl(dummy, os.path.join(HERE, PRE + "test-fit-board.stl"))
    write_stl(sim, os.path.join(HERE, PRE + "test-sim.stl"))
    if TPU_PARTS:
        write_stl(place([("g", grommet_print, "tpu")], 0, 0)[0][1], os.path.join(HERE, NAME + "-tpu-grommet.stl"))
        write_stl(place([("f", foot_print, "tpu")], 0, 0)[0][1], os.path.join(HERE, NAME + "-tpu-foot.stl"))

    # ---- pictures ----
    P = lambda n: os.path.join(HERE, PRE + n)
    bparts = [(p.man, p.color) for p in board.values()]
    tparts = [(grommet, C_TPU), (union(feet), C_TPU)] if TPU_PARTS else []
    lab = [(labels, C_LABEL if LABELS else "#1a1a1a")]
    render([(base, C_PLATE)] + bparts + tparts, P("preview-base-with-board.png"), 50, -70,
           "Base with board, harness plug and wires, SIM, SMA pigtail (red = mating parts, orange = TPU)")
    render([(base, C_BASE), (lid.translate((0, 0, 14)), C_LID), (labels.translate((0, 0, 14)), lab[0][1])] + [(t.translate((0, 0, 5 if i == 0 else -5)), c) for i, (t, c) in enumerate(tparts)],
           P("preview-exploded.png"), 28, -115, "Base, lid with inlaid labels, TPU grommet and feet (exploded)")
    render([(base, C_PLATE)] + tparts[:1], P("preview-harness-end.png"), 30, 160, "Harness end from outside: open-topped cable slot with its TPU grommet, ear")
    render([(base ^ box(-20, -1, -1, WALL + ZONE_L + 14, OUT_W + 1, Z_TOP), C_PLATE)] + tparts[:1] + [(board[k].man, board[k].color) for k in ("GH plug (mated)", "harness wires (est.)")],
           P("preview-harness-inside.png"), 40, 35, "Harness end from inside: wires lie on the zip-tie block (tunnel under it), then leave through the grommet")
    render([(lid, C_LID)] + lab, P("preview-lid-top.png"), 62, -90, "Lid from above: labels are 0.4 mm inlays in a second colour")
    render([(lid_print, C_PLATE)], P("preview-lid-print.png"), 40, -60, "Lid as printed (top face down): lip, snap ridges, pillars")
    render([(lid_print, C_PLATE)], P("preview-lid-inside.png"), 75, -90, "Lid inside, as printed. The flat middle is where a stick-on LTE antenna goes")
    render_plate(plate, P("preview-plate.png"), "%s-all.3mf on the 256 x 256 plate, from above (lid face down with its labels underneath; orange = TPU, green = test parts)" % NAME)
    if batch:
        render_plate(batch, P("preview-batch-plate.png"), "%s-batch.3mf: %d complete boxes on one plate; the prime tower goes in the free strip" % (NAME, n))
    if TPU_PARTS:
        render([(place([("g", grommet_print, "tpu")], 0, 0)[0][1], C_TPU), (foot_print.translate((28, 5, FOOT_T)), C_TPU)], P("preview-tpu.png"), 35, -60,
               "TPU parts as printed: cable grommet (top face down) and one push-in foot")
    if PROBE_BAY:
        render([(base, C_PLATE), (board["RP2040-Zero"].man, "#1565c0"), (board["USB-C plug (in)"].man, "#c62828"), (board["PCB"].man, "#2e7d32")],
               P("preview-probe-bay.png"), 40, -40, "Probe bay: RP2040-Zero (blue), USB-C cable plugged in (red), wire tie bar behind it")
    render([(dummy, "#2e7d32"), (sim.translate((SIM_X - 6.15, -14, 0)), "#c62828")],
           P("preview-test-fit-board.png"), 45, -70, "Test-fit board and test SIM (red)")
    return ok


if __name__ == "__main__":
    raise SystemExit(0 if main() else 1)
