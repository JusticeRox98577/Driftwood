"""SuperNova printed plastic enclosure: base + lid, for the Flashforge Creator 5 Pro.
Also: the expansion port in the rear wall with its blanking cover, and the EXTENSION SECTION
(a second, shorter base + lid that bolts onto the rear wall and holds one add-on board).

Run:  python3 supernova_plastic.py     (needs manifold3d, numpy, matplotlib)
Writes STL files, one 3MF with every part laid out on 256 x 256 plates, PNG previews,
and runs a FIT CHECK against the board model in supernova_board.py. The script exits
with an error if anything overlaps or is closer than the stated clearance.

Variants (see MATERIAL and COOLING below):
  python3 supernova_plastic.py          production: PA6-GF, SMARC plate + 62 x 40 heatsink ("plate").
                                        Files supernova-plastic-*.stl / -all.3mf, preview-*.png.
  python3 supernova_plastic.py --pla    PLA test print: 40 x 40 x 20 heatsink stuck straight on the RK3568, fan on a
                                        printed holder over it ("direct40"). Files supernova-pla-*.stl / -all.3mf,
                                        preview-pla-*.png. The production files are not touched.
  --material=... and --cooling=... set the two switches one by one (other combinations get their own file names).

Coordinates are the ones of supernova_board.py (read its docstring first):
  x from the Nova Core left edge, y from its TOP edge toward the connector edge, z up from
  the board top. Solids are built with Y = 156 - y so that nothing comes out mirrored.
  "Front" below means the connector edge (y = 156), "rear" the module end (y = 0),
  "right" the HSD side (x = 204; 126 before the second video card).
Second video card (J13, driver display, 2026-12-02): the board is 204 wide. Card 2 sits at the rear right; its two
HSD housings pass through the right wall like card 1's did. Card 1's HSD plugs are now inside the case and its two
cables leave through round-bottomed slots in the right wall. Card 2's tap lead leaves through a slot in the rear wall.
All sizes in mm. Every number that is not a free design choice says where it comes from.
"""
import os
import sys


def _opt(name, default):
    for a in sys.argv[1:]:
        if a.startswith("--%s=" % name):
            return a.split("=", 1)[1]
    return default

from manifold3d import Manifold

import supernova_board as sb
from supernova_board import B, C, CX, CY, RB, box, cyl_z, cone_z, prism_y, union, yr

HERE = os.path.dirname(os.path.abspath(__file__))

# =====================================================================================
# Switches
# =====================================================================================
PLA_TEST = "--pla" in sys.argv
MATERIAL = _opt("material", "PLA" if PLA_TEST else "PA6-GF")   # "PA6-GF" (production), "PLA" (bench test prints), "PC-FR", "ASA" or "GF" (other glass-filled).
                                                                  # Changes the insert hole size, and PLA puts a warning label on the lid.
COOLING = _opt("cooling", "direct40" if PLA_TEST else "plate")   # "plate": SMARC plate 82 x 42 x 3 + 62 x 40 x 20 heatsink, optional fan bridge (production).
                                                                  # "direct40": 40 x 40 x 20 heatsink stuck on the RK3568, 40 mm fan on a printed holder (PLA tests).
assert MATERIAL in ("PA6-GF", "PLA", "PC-FR", "ASA", "GF") and COOLING in ("plate", "direct40"), (MATERIAL, COOLING)
DIRECT = COOLING == "direct40"
# file names: production keeps its old names; the PLA test variant gets "pla"; anything else is named after both switches
TAG = {("PA6-GF", "plate"): "plastic", ("PLA", "direct40"): "pla"}.get((MATERIAL, COOLING), ("%s-%s" % (MATERIAL, COOLING)).lower())
PROD = TAG == "plastic"
INLAY_LABELS = True       # labels as separate bodies for a second toolhead. False = same text, engraved 0.4 deep
FAN_BRIDGE = True         # four M3 insert bosses in the lid + the printed bridge that carries the fallback 40 mm fan
                          # (with COOLING "direct40" this is the fan holder, and it is always on)
LED_HOLES = True          # 3 mm sight holes over the three status LEDs
SMA_KNOCKOUTS = True      # six SMA holes closed by a thin skin (cut the skin out to use one)
SMA_DFLAT = False         # True = D-shaped SMA holes (flat on top) so the connector cannot turn
TPU_GROMMETS = True       # soft grommets for the tap and GNSS cable slots (separate TPU print)
TPU_FEET = False          # four press-in TPU feet; adds four 4 mm holes in the floor
TPU_DIP_PLUG = True       # soft dust plug for the DIP switch window (separate TPU print)
FAN_BRIDGE = FAN_BRIDGE or DIRECT

# =====================================================================================
# Printer and material rules (Flashforge Creator 5 Pro, 0.4 nozzle, 0.2 layers)
# =====================================================================================
PLATE = (256.0, 256.0, 256.0)    # build volume (Flashforge spec table)
PLATE_MARGIN = 3.0
WALL = 2.22                      # 5 lines: 0.42 outer + 4 x 0.45 (shipped Orca profile line widths)
FLOOR = 2.0                      # 10 layers
LID_T = 2.4                      # 12 layers
# M3 heat-set insert, 5.7 long, 4.6 outside (medium confidence: print a test coupon). PLA 4.0: the hole the usual
# makers of this insert size (CNC Kitchen, Ruthex M3 x 5.7) recommend for PLA, from memory, not re-checked.
INSERT_D = {"PA6-GF": 4.2, "PC-FR": 4.1, "ASA": 4.0, "GF": 4.2, "PLA": 4.0}[MATERIAL]
INSERT_LEN = 5.7
INSERT_DEPTH = INSERT_LEN + 1.0  # hole depth rule: insert length + 1
BOSS_MIN_D = 8.0                 # smallest boss around an insert
M3_CLEAR = 3.5                   # M3 clearance hole as modelled (prints about 0.1 small)
M25_CLEAR = 3.0                  # M2.5 clearance hole as modelled
LIP_GAP = 0.2                    # lid lip to wall, per side
BRIDGE_MAX = 10.0                # longest flat bridge we allow without support (estimate, not tested in PA6-GF)
VENT_W = 2.5                     # vent slot width (cooling note asks for 2 to 2.5)
VENT_AREA_MIN = 600.0            # mm2 of open area for intake and for exhaust (cooling note: 6 cm2 or more each)
INLAY_DEPTH = 0.4                # two layers
LABEL_CAP = 4.0                  # capital height of port labels (stroke about 1.0 mm)

# =====================================================================================
# Layout (report frame). Gaps between the board edge and the inside of each wall.
# =====================================================================================
GAP_FRONT = 0.4    # connector edge: the wall must be close so plugs reach. The 12 V header pokes 1.0 into its opening.
GAP_RIGHT = 0.4    # HSD side: the HSD housings pass through the wall
GAP_LEFT = 3.0     # room for antenna leads
SET_BACK = 1.5     # the board is set down this far toward the rear and then slid forward (README step 4)
GAP_REAR = 3.0     # room to set the board down 1.5 back and slide it forward (see README), and for Wi-Fi leads
R_OUT = 5.0        # outside corner radius

XL_IN, XR_IN = -GAP_LEFT, sb.BOARD_W + GAP_RIGHT
YR_IN, YF_IN = -GAP_REAR, sb.BOARD_H + GAP_FRONT          # rear / front inside faces (report y)
XL_OUT, XR_OUT = XL_IN - WALL, XR_IN + WALL
YR_OUT, YF_OUT = YR_IN - WALL, YF_IN + WALL

# ---- heights (z above the Nova Core top) ----
STANDOFF_H = 6.0   # under the board. ASSUMED worst pin length under the board is 2.5 (12 V header); leaves 3.5 and lets air pass
Z_BOARD_BOT = -sb.BOARD_T
Z_FLOOR = Z_BOARD_BOT - STANDOFF_H           # floor top, -7.6
Z_BOT = Z_FLOOR - FLOOR                      # underside of the base, -9.6
LID_CLEAR = 1.0    # smallest allowed gap between the lid and any soldered part or mated plug
Z_CEIL = sb.HSD_PLUG_Z[1] + LID_CLEAR        # wall top = lid underside, 17.2. Set by the mated HSD plugs (16.2, estimate)
Z_TOP = Z_CEIL + LID_T                       # 19.6
LIP_H, LIP_T = 3.0, 1.6

# ---- lid screws: six M3 countersunk into inserts in bosses on the OUTSIDE of the side walls ----
PIL_D = 9.0
PIL_OFF = 3.6                                # boss centre to the inside wall face
PIL_LEFT_Y = (8.0, 78.0, 148.0)
PIL_RIGHT_Y = (26.0, 96.0, 148.0)          # 26: between card 2's two HSD slots (20 before card 2)
CSK_D = 6.4                                  # countersink for an M3 flat head (5.5 head)

# ---- video card: held from the lid through three brass standoffs ----
CARD_STANDOFF_LEN = 10.0                     # M2.5 female-female hex standoff, 5 mm across flats (bought)
CARD_STANDOFF_D = 5.8                        # across corners
CARD_BOSS_D = 8.5
CARD_BOSS_Z = sb.CARD_TOP + CARD_STANDOFF_LEN    # 14.6: boss face meets the standoff top
CARD_HEAD = (5.0, 1.0)                       # wafer-head M2.5 screw under the card: diameter, head height (must be 1.0 or less)
ALL_CARD_HOLES = list(sb.CARD_HOLES.values()) + list(sb.CARD2_HOLES.values())     # both video cards
CARD_CBORE = (6.0, 2.2)                      # recess in the lid top for the M2.5 pan head (5.0 x 2.0)

# ---- cooling (from the cooling note in the research) ----
SINK_GAP = 1.5                               # air gap between the heatsink and the lid, all round
FAN_PITCH = 32.0                             # 40 mm fan hole pattern
FAN = (40.0, 10.0)                           # fallback fan 40 x 40 x 10
BRIDGE_FOOT_OFF = 5.5                        # bridge feet: this far outside the window's long edges
BRIDGE_T = 6.0
BRIDGE_GAP = 1.5                             # bridge underside above the fin tips
# ---- COOLING "direct40" (PLA test prints): 40 x 40 x 20 heatsink on the chip, fan on a printed holder over it ----
# The heatsink sits where sb.SINK40_CENTRE says (today: the SoC centre read off a photo, NOT measured). The lid window
# is the heatsink plus SINK40_GAP all round, so the heatsink may land SOC_POS_TOL off in x and y and still keep
# SINK40_GAP_MIN of air to the lid; the fit check tries all eight such offsets. If the measured centre is further off,
# change sb.SINK40_CENTRE and re-run: window, holder and fan follow it.
SOC_POS_TOL = 2.0
SINK40_GAP_MIN = 1.0
SINK40_GAP = SINK40_GAP_MIN + SOC_POS_TOL     # 3.0 at the nominal position: window 46 x 46
HOLDER_FOOT_OFF = 5.0                        # holder feet: this far outside the window's left and right edges
HOLDER_FOOT_DY = 13.0                        # ... and this far in front of and behind the heatsink centre

# ---- openings (each from the mated plug size in supernova_board.py plus a stated clearance) ----
MF_SIDE, MF_TOP = 0.775, 2.5                 # 12 V: header is 12.65 wide -> opening 14.2; 2.5 above the latch for a fingertip
USBA_TOP = 4.7                               # USB-A: 18.2 wide, so the 45 degree corners need 4.7 above the 8.0 plug to clear it by 0.3
USB_CLEAR, USB_TOP = 0.6, 2.15               # USB-C: largest plug 12.35 x 6.5 -> opening 13.55 wide; extra height because the top corners are cut at 45 degrees
GH_SIDE, GH_TOP = 1.6, 3.65                  # car harness: plug 15.0 wide -> 18.2; room above for the latch
HSD_SIDE, HSD_BELOW = 0.6, 0.55              # HSD: 0.6 beside the 12 wide housing on the front side (0.4 beside the 12.4 cable plug)
HSD_REAR = SET_BACK + 0.4                    # 1.9 on the rear side: the housings must follow the set-down move when the card is on -> slot 14.5
EXIT_W, EXIT_Z = 7.0, 9.0                    # cable slots (tap lead, GNSS lead): width, bottom height. A 4-pin GH plug (6.25) passes
HSD_EXIT_W = sb.HSD_CABLE_D + 1.0            # card 1's HSD cables: 6.0 cable room + 0.5 each side; round bottom on the cable axis
TAP2_EXIT_X = sb.TAP2_EXIT_X                 # rear wall, behind card 2's tap connector (over the modem)
TAP_EXIT_Y = 90.0                          # left wall, straight across from the card's tap connector
GNSS_EXIT_Y = 136.0                          # right wall, 21 mm toward the front from the GNSS socket J9
SMA_D, SMA_Z, SMA_SKIN = 6.6, 8.5, 0.5       # SMA bulkhead hole (1/4-36 thread), height, knock-out skin
SMA_REAR_X = (90.0, 104.0)                   # the third rear one (x 118) moved to the left wall: card 2's tap lead leaves there
SMA_LEFT_Y = (62.0, 104.0, 118.0, 132.0)     # 62: behind the SMARC connector, clear of the module parts
assert len(SMA_REAR_X) + len(SMA_LEFT_Y) == sb.N_COAX
DIP_WIN = (60.0, 115.5, 72.0, 124.5)         # 12 x 9 window over the DIP switch (x0, y0, x1, y1)
DIP_WIN2 = sb.card2_box(DIP_WIN)              # the same over card 2's switch
DIP_WINS = (DIP_WIN, DIP_WIN2)

# ---- expansion port: a slot in the rear wall for the gold-finger tongue and the socket of an add-on board ----
PORT_SIDE, PORT_BELOW = 1.0, 0.85            # slot = socket housing (39.0 x 7.3, Samtec catalog) + this much
PORT_X = (sb.EXP_SOCKET[0] - PORT_SIDE, sb.EXP_SOCKET[2] + PORT_SIDE)    # 12.5 .. 53.5 (41 wide), open to the wall top
PORT_Z0 = sb.EXP_SOCKET[4] - PORT_BELOW      # -5.3
COVER_FLANGE = 2.0                           # the blanking cover laps this far over the wall round the slot
COVER_T = 1.35                               # flange thickness: 3 lines
COVER_GAP = 0.2                              # cover to slot, per side; 0.15 between each flange and its wall face
COVER_BAR_Z = 4.0                            # the cover's inside flange is a bar above this height (the tongue is below it) plus two legs
# ---- joint between the case and an extension section (and between two sections) ----
JOIN_W, JOIN_L = 9.0, 10.0                   # block on each rear corner: how far it stands out of the side wall, its length
JOIN_L_R = 7.3                               # the case's rear-right block is shorter: card 2's ICC housing must clear it when the board
                                             # is set down 1.5 toward the rear (0.6 of plastic is left behind its insert hole)
JOIN_LUG_L = 6.5                             # screw lug on each front corner of an extension section
JOIN_Z = (Z_BOT + 6.0, Z_BOT + 20.0)         # two M3 screws per side, at these heights (-3.6 and 10.4)
JOIN_SCREW_LEN = 12.0                        # M3 x 12, pan or socket head, from the extension side
JOIN_KEY_ROOM = 20.0                         # free length behind each screw head for the short arm of a 2.5 mm hex key
# ---- extension section: bolts onto the rear wall in place of the blanking cover; holds one add-on board ----
EXT_LEN = 106.0                              # section length = distance from one port to the next
EXT_PIL_DY = (34.0, EXT_LEN - 14.0)          # its four lid-screw bosses: distance behind the section's front face
EXT_EAR_DY = 63.0                            # one mounting ear each side
EXT_RIB_T = 1.6                              # one stiffening rib under its lid, as deep as the lip
# Add-on board. PROPOSED, no add-on exists yet. Same plane and thickness as the Nova Core.
ADDON_LEN = EXT_LEN + sb.ADDON_BODY_Y        # 100: full-width part, from y -6 to y -106 (its rear edge may carry its own tongue)
ADDON_HOLE_X = (4.0, 122.0)                  # four M3 holes: 4 in from the sides,
ADDON_HOLE_DY = (8.0, 4.0)                   # 8 behind its front edge and 4 before its rear edge
ADDON_PART_H = 13.0                          # tallest part on its top (lid lip and rib are at 14.2)
ADDON_UNDER_H = 3.5                          # deepest part or pin under it (standoffs are 6.0)
ADDON_SMA_ZONE = (84.0, 124.5, 16.0, 4.0)    # x0, x1, depth from its rear edge, height limit there if the section's SMA holes are used
DIP_CHIMNEY_Z = 9.5                          # the window's guide walls end 2.45 above the switch
LED_D = 3.0
RECOVERY_D = 2.5                             # pin hole over the RECOVERY button (paper clip)

# ---- mounting ----
EAR_L, EAR_W, EAR_T = 12.0, 22.0, 3.0
EAR_SLOT = (3.2, 6.5)                        # zip tie up to 5 mm wide
EAR_HOLE = 4.4                               # M4 / #8 screw
EAR_LEFT_Y = (41.0, 119.0)
EAR_RIGHT_Y = (64.0, 131.0)                  # 64: not under card 2's DISPLAY cable plug (47 before card 2)
CLEAT_L, CLEAT_OUT, CLEAT_BAR = 12.0, 5.5, 2.5   # tie bar next to a cable exit: length, how far it sticks out, bar thickness
FOAM_PADS = [(13.0, 30.0, 191.0, 50.0), (13.0, 106.0, 191.0, 126.0)]   # outlines for adhesive foam strips on the underside
FEET_XY = [(18.0, 18.0), (186.0, 18.0), (18.0, 138.0), (186.0, 138.0)]

# ---- antenna pads: 0.4 deep flat recesses in the lid ceiling for stick-on flex antennas ----
ANT_PADS = [   # name, x0, y0, x1, y1
    ("LTE-M",         12.0,  62.0,  32.0, 152.0),
    ("Wi-Fi 1",       -0.8,  84.0,   9.2, 130.0),
    ("LTE main",      56.0, 129.0, 124.0, 152.0),
    ("LTE diversity", 90.0,   4.0, 118.5,  54.0),
    ("Wi-Fi 2",       84.0,  57.0, 124.0,  68.0),
]
ANT_PAD_DEPTH = 0.4

FEATURES = {}     # named pieces of the printed parts, kept for the detailed checks
LABEL_BOXES = []  # (text, x0, y0, x1, y1) of every label on the lid top, report frame


def sink_box():
    """Report-frame footprint of the heatsink this variant uses."""
    return sb.sink40_box() if DIRECT else sb.heatsink_box()


def sink_z():
    """(underside, fin tips) of the heatsink this variant uses."""
    return sb.sink40_z() if DIRECT else sb.heatsink_z()


HS_NAME = "heatsink 40x40x20 (bought)" if DIRECT else "heatsink 62x40x20 (bought)"
WIN_GAP = SINK40_GAP if DIRECT else SINK_GAP     # heatsink to lid window, nominal


def window_box():
    """Lid window around the heatsink: heatsink footprint plus the air gap (report frame)."""
    x0, y0, x1, y1 = sink_box()
    return (x0 - WIN_GAP, y0 - WIN_GAP, x1 + WIN_GAP, y1 + WIN_GAP)


def fan_centre():
    x0, y0, x1, y1 = sink_box()
    return ((x0 + x1) / 2, (y0 + y1) / 2)


def fan_holes():
    cx, cy = fan_centre()
    h = FAN_PITCH / 2
    return [(cx - h, cy - h), (cx + h, cy - h), (cx - h, cy + h), (cx + h, cy + h)]


def bridge_feet():
    wx0, wy0, wx1, wy1 = window_box()
    cx, cy = fan_centre()
    h = FAN_PITCH / 2
    if DIRECT:   # beside the window's left and right edges: in front and behind it are the port cover and the fan lead
        return [(wx0 - HOLDER_FOOT_OFF, cy - HOLDER_FOOT_DY), (wx0 - HOLDER_FOOT_OFF, cy + HOLDER_FOOT_DY),
                (wx1 + HOLDER_FOOT_OFF, cy - HOLDER_FOOT_DY), (wx1 + HOLDER_FOOT_OFF, cy + HOLDER_FOOT_DY)]
    return [(cx - h, wy0 - BRIDGE_FOOT_OFF), (cx + h, wy0 - BRIDGE_FOOT_OFF),
            (cx - h, wy1 + BRIDGE_FOOT_OFF), (cx + h, wy1 + BRIDGE_FOOT_OFF)]


def pilasters():
    """(side, x centre, y) of the six lid-screw bosses."""
    return [("L", XL_IN - PIL_OFF, y) for y in PIL_LEFT_Y] + [("R", XR_IN + PIL_OFF, y) for y in PIL_RIGHT_Y]


def pilaster_solid(side, xc, y, z0, z1):
    """Half-round boss on the outside of a side wall, blended into the wall."""
    if side == "L":
        root = B(XL_OUT - 0.01, y - PIL_D / 2, XL_OUT + 1.0, y + PIL_D / 2, z0, z1)
    else:
        root = B(XR_OUT - 1.0, y - PIL_D / 2, XR_OUT + 0.01, y + PIL_D / 2, z0, z1)
    return Manifold.hull(C(xc, y, z0, z1, PIL_D) + root)


def join_block(side, y0, y1, z0, z1, round_at):
    """Block on the outside of a side wall between report y0 < y1, standing JOIN_W out, reaching
    R_OUT into the body so that it also fills a rounded corner. round_at "y0" or "y1": the outer
    corner at that end is rounded, the other end is the flat face of a joint."""
    r = 1.5
    if side == "L":
        xa, xb = XL_OUT - JOIN_W, XL_OUT + R_OUT
        ca, cb, cx = xa - 0.01, xa + r, xa + r
    else:
        xa, xb = XR_OUT - R_OUT, XR_OUT + JOIN_W
        ca, cb, cx = xb - r, xb + 0.01, xb - r
    s = B(xa, y0, xb, y1, z0, z1)
    if round_at == "y1":
        return s - B(ca, y1 - r, cb, y1 + 0.01, z0 - 1, z1 + 1) + C(cx, y1 - r, z0, z1, 2 * r)
    return s - B(ca, y0 - 0.01, cb, y0 + r, z0 - 1, z1 + 1) + C(cx, y0 + r, z0, z1, 2 * r)


def join_xc(side):
    """x of the joint screws on one side."""
    return XL_OUT - JOIN_W / 2 if side == "L" else XR_OUT + JOIN_W / 2


def outline(z0, z1):
    """Outside shape shared by base and lid: rounded box plus the six bosses, plus a square
    block on each rear corner. The blocks carry the inserts for an extension section and make
    the rear face flat from side to side, so a section butts against it without a gap."""
    s = RB(XL_OUT, YR_OUT, XR_OUT, YF_OUT, z0, z1, R_OUT)
    blocks = [join_block(side, YR_OUT, YR_OUT + (JOIN_L if side == "L" else JOIN_L_R), z0, z1, "y1") for side in "LR"]
    return union([s] + blocks + [pilaster_solid(side, xc, y, z0, z1) for (side, xc, y) in pilasters()])


def ext_pilasters():
    """(side, x centre, y) of the four lid-screw bosses of an extension section."""
    return [(s, xc, YR_OUT - d) for (s, xc) in (("L", XL_IN - PIL_OFF), ("R", XR_IN + PIL_OFF)) for d in EXT_PIL_DY]


def ext_outline(z0, z1):
    """Outside shape of an extension section (base and lid). It starts at the rear face of the
    case (or of the section before it) and is EXT_LEN long. Front: open, with a screw lug on
    each corner. Rear: the same wall, port and corner blocks as the case, so sections chain."""
    yf, yo = YR_OUT, YR_OUT - EXT_LEN
    parts = [B(XL_OUT, yo, XR_OUT, yf, z0, z1)]
    for side in "LR":
        parts.append(join_block(side, yo, yo + JOIN_L, z0, z1, "y1"))
        parts.append(join_block(side, yf - JOIN_LUG_L, yf, z0, z1, "y0"))
    parts += [pilaster_solid(side, xc, y, z0, z1) for (side, xc, y) in ext_pilasters()]
    return union(parts)


def addon_holes():
    """Report (x, y) of the four M3 holes of an add-on board in the first extension section."""
    yf, yb = sb.ADDON_BODY_Y - ADDON_HOLE_DY[0], sb.ADDON_BODY_Y - ADDON_LEN + ADDON_HOLE_DY[1]
    return [(x, y) for y in (yf, yb) for x in ADDON_HOLE_X]


def slot_positions(lo, hi, pitch, keepouts, rib=1.5):
    """Centres of vent slots between lo and hi. keepouts are (a, b) intervals that must stay
    solid, with at least `rib` of wall next to them. Each free stretch gets as many slots as
    fit, centred in it."""
    cuts = sorted((max(lo, a - rib), min(hi, b + rib)) for (a, b) in keepouts if b + rib > lo and a - rib < hi)
    free, p = [], lo
    for a, b in cuts:
        if a > p:
            free.append((p, a))
        p = max(p, b)
    if p < hi:
        free.append((p, hi))
    out = []
    for a, b in free:
        n = int((b - a - VENT_W) // pitch) + 1 if b - a >= VENT_W else 0
        start = (a + b) / 2 - (n - 1) * pitch / 2
        out += [round(start + i * pitch, 3) for i in range(n)]
    return out


VENT_Z = (Z_FLOOR + 1.0, Z_CEIL - LIP_H - 0.5)     # slots run from 1.0 above the floor to 0.5 below the lid lip
VENT_PITCH = 4.5


def mf_open():
    p = sb.MICROFIT_PLUG
    return (p[0] - MF_SIDE, p[2] + MF_SIDE, -0.6, p[5] + MF_TOP)          # x0, x1, z0, z1


def usb_open():
    p = sb.USBC_PLUG
    return (p[0] - USB_CLEAR, p[2] + USB_CLEAR, p[4] - USB_CLEAR, p[5] + USB_TOP)


def car_usb_open():
    p = sb.CAR_USBC_PLUG                      # J1301, car USB-C device port: same plug, same opening as USB-C service
    return (p[0] - USB_CLEAR, p[2] + USB_CLEAR, p[4] - USB_CLEAR, p[5] + USB_TOP)


def usba_open():
    p = sb.USBA_PLUG                          # J1302, CarPlay USB-A: plug overmold 17 x 8 (est.)
    return (p[0] - USB_CLEAR, p[2] + USB_CLEAR, p[4] - USB_CLEAR, p[5] + USBA_TOP)


def gh_open():
    p = sb.GH11_PLUG
    return (p[0] - GH_SIDE, p[2] + GH_SIDE, -0.6, p[5] + GH_TOP)


def front_vents():
    keep = [mf_open()[:2], usb_open()[:2], gh_open()[:2], car_usb_open()[:2], usba_open()[:2]]
    return slot_positions(9.5, 116.5, VENT_PITCH, keep)     # 9.5 .. 116.5: clear of the two front standoffs


def side_front_vents():
    """One slot in each side wall near the front, as (side, y)."""
    return [("L", 140.3), ("R", 124.3)]


def rear_vents():
    keep = [(x - 5.0, x + 5.0) for x in SMA_REAR_X] + [(PORT_X[0] - COVER_FLANGE, PORT_X[1] + COVER_FLANGE)]
    # behind the heatsink and module, beside the expansion port; and behind card 2 (past its tap lead slot)
    return slot_positions(0.0, 84.0, VENT_PITCH, keep) + slot_positions(TAP2_EXIT_X + EXIT_W / 2 + 4.0, 196.0, VENT_PITCH, [])


def side_rear_vents():
    """Slots in the side walls near the rear, as (side, y). They make up for the rear slots
    that the expansion port took away."""
    return [("L", 17.0), ("L", 21.5), ("L", 26.0)]          # the right wall near the rear now holds card 2's HSD slots


def ext_side_vents():
    """The same for an extension section: four slots each side near its rear wall."""
    return [(s, -EXT_LEN + d) for s in "LR" for d in (17.0, 21.5, 26.0, 30.5)]


def vent_area(n):
    return n * VENT_W * (VENT_Z[1] - VENT_Z[0])


def chamfered_window(x0, x1, z0, z1, y0, y1):
    """Opening through the front or rear wall (report y0 < y1) whose top corners are cut at
    45 degrees so that the flat top the printer has to bridge is no wider than BRIDGE_MAX - 1."""
    c = max(0.0, ((x1 - x0) - (BRIDGE_MAX - 1.0)) / 2)
    pts = [(x0, z0), (x1, z0), (x1, z1 - c), (x1 - c, z1), (x0 + c, z1), (x0, z1 - c)]
    return prism_y(pts, yr(y1), yr(y0))


def cleat(wall, pos, z_top):
    """Tie bar on the outside of a wall, next to a cable exit. The cable lies over the bar and
    a zip tie goes round bar and cable. 45 degree underside, so it prints without support.
    wall: "front", "left" or "right"; pos: x (front) or y (side walls) of its centre."""
    L, out, bar = CLEAT_L, CLEAT_OUT, CLEAT_BAR
    prof_cheek = [(-0.3, z_top), (out - 0.8, z_top), (out, z_top - 0.8), (out, z_top - 3.0), (-0.3, z_top - 3.0 - out - 0.3)]
    prof_bar = [(out - bar, z_top), (out - 0.8, z_top), (out, z_top - 0.8), (out, z_top - 3.0), (out - bar, z_top - 3.0)]
    # local frame: X = along the wall, Y = outward
    parts = []
    for u0 in (-L / 2, L / 2 - 2.0):
        parts.append(Manifold.extrude(sb.polygon_cs(prof_cheek), 2.0).transform([[0, 0, 1, u0], [1, 0, 0, 0], [0, 1, 0, 0]]))
    parts.append(Manifold.extrude(sb.polygon_cs(prof_bar), L).transform([[0, 0, 1, -L / 2], [1, 0, 0, 0], [0, 1, 0, 0]]))
    s = union(parts)
    if wall == "front":
        s = s.rotate((0, 0, 180)).translate((pos, yr(YF_OUT), 0))
    elif wall == "left":
        s = s.rotate((0, 0, 90)).translate((XL_OUT, yr(pos), 0))
    else:
        s = s.rotate((0, 0, -90)).translate((XR_OUT, yr(pos), 0))
    b = s.bounding_box()
    return s ^ box(b[0] - 1, b[1] - 1, Z_BOT, b[3] + 1, b[4] + 1, b[5] + 1)     # never below the underside


def exit_slot(wall, y):
    """U-shaped cable slot from the wall top down to EXIT_Z, round bottom."""
    r = EXIT_W / 2
    if wall == "left":
        x0, x1 = XL_OUT - 1, XL_IN + 1
    else:
        x0, x1 = XR_IN - 1, XR_OUT + 1
    return CX(x0, x1, y, EXIT_Z + r, EXIT_W) + B(x0, y - r, x1, y + r, EXIT_Z + r, Z_CEIL + 1)


def rear_exit_slot(x, off=0.0):
    """U-shaped cable slot in a rear wall (off = -EXT_LEN: the rear wall of an extension section)."""
    r = EXIT_W / 2
    y0, y1 = YR_OUT + off - 1, YR_IN + off + 1
    return CY(x, y0, y1, EXIT_Z + r, EXIT_W) + B(x - r, y0, x + r, y1, EXIT_Z + r, Z_CEIL + 1)


def hsd_exit_slot(y):
    """Slot in the right wall for one of card 1's HSD cables: open to the wall top, round bottom on the cable axis."""
    r = HSD_EXIT_W / 2
    x0, x1 = XR_IN - 1, XR_OUT + 1
    return CX(x0, x1, y, sb.HSD_AXIS_Z, HSD_EXIT_W) + B(x0, y - r, x1, y + r, sb.HSD_AXIS_Z, Z_CEIL + 1)


def sma_cut(wall, pos, off=0.0):
    """SMA hole from the inside, leaving a skin on the outside when SMA_KNOCKOUTS is on.
    off moves a rear-wall hole to the rear wall of an extension section (off = -EXT_LEN)."""
    skin = SMA_SKIN if SMA_KNOCKOUTS else -1.0
    if wall == "rear":
        hole = CY(pos, YR_OUT + off + skin, YR_IN + off + 1, SMA_Z, SMA_D)
        flat = B(pos - 5, YR_OUT + off - 1, pos + 5, YR_IN + off + 2, SMA_Z + 2.6, SMA_Z + 5)
    else:
        hole = CX(XL_OUT + skin, XL_IN + 1, pos, SMA_Z, SMA_D)
        flat = B(XL_OUT - 1, pos - 5, XL_IN + 2, pos + 5, SMA_Z + 2.6, SMA_Z + 5)
    return hole - flat if SMA_DFLAT else hole       # D hole: 5.9 across the flat


def sma_bodies(off=0.0):
    """What an SMA bulkhead connector takes up INSIDE the case: nut (9.3 across corners, 2.5)
    and the body with its lead (6.5 dia, 12 long). Estimate. Returns dict name -> solid.
    With off = -EXT_LEN: only the three in the rear wall of an extension section."""
    out = {}
    for i, x in enumerate(SMA_REAR_X, start=1):
        yi = YR_IN + off
        out["SMA rear %d (x %.0f)" % (i, x)] = CY(x, yi + 0.05, yi + 2.5, SMA_Z, 9.3) + CY(x, yi + 0.05, yi + 12.0, SMA_Z, 6.5)
    if off:
        return out
    for i, y in enumerate(SMA_LEFT_Y, start=1):
        out["SMA left %d (y %.0f)" % (i, y)] = CX(XL_IN + 0.05, XL_IN + 2.5, y, SMA_Z, 9.3) + CX(XL_IN + 0.05, XL_IN + 12.0, y, SMA_Z, 6.5)
    return out


def rear_end_cuts(off, side_vents):
    """Everything that is cut into a rear wall and the rear corner blocks, as one solid: the
    expansion port, three SMA holes, the vent slots (rear wall and the side walls near it) and
    the four insert holes of the joint. off = 0 for the case, -EXT_LEN for an extension section:
    both rear ends are the same, which is what lets sections chain."""
    yi, yo = YR_IN + off, YR_OUT + off
    cuts = [B(PORT_X[0], yo - 1, PORT_X[1], yi + 1, PORT_Z0, Z_CEIL + 1)]
    cuts += [sma_cut("rear", x, off) for x in SMA_REAR_X]
    cuts.append(rear_exit_slot(TAP2_EXIT_X, off))            # card 2's tap lead (an extension section passes it on)
    cuts += [B(x - VENT_W / 2, yo - 1, x + VENT_W / 2, yi + 1, VENT_Z[0], VENT_Z[1]) for x in rear_vents()]
    for (side, y) in side_vents:
        xa, xb = (XL_OUT - 1, XL_IN + 1) if side == "L" else (XR_IN - 1, XR_OUT + 1)
        cuts.append(B(xa, y - VENT_W / 2, xb, y + VENT_W / 2, VENT_Z[0], VENT_Z[1]))
    for side in "LR":
        for z in JOIN_Z:      # inserts go in sideways, from the rear face
            cuts.append(CY(join_xc(side), yo - 1, yo + INSERT_DEPTH, z, INSERT_D))
            cuts.append(CY(join_xc(side), yo - 1, yo + 0.3, z, INSERT_D + 0.8))     # small lead-in step
    return union(cuts)


def ear_solid(side, y):
    """Mounting ear at floor level with a zip-tie slot and a screw hole. It reaches 2.5 into the
    wall; the caller cuts the inside of the case out of it."""
    if side == "L":
        ear = RB(XL_OUT - EAR_L, y - EAR_W / 2, XL_OUT + 2.5, y + EAR_W / 2, Z_BOT, Z_BOT + EAR_T, 2.5)
        cx = XL_OUT - EAR_L / 2 - 0.5
    else:
        ear = RB(XR_OUT - 2.5, y - EAR_W / 2, XR_OUT + EAR_L, y + EAR_W / 2, Z_BOT, Z_BOT + EAR_T, 2.5)
        cx = XR_OUT + EAR_L / 2 + 0.5
    ear = ear - RB(cx - EAR_SLOT[0] / 2, y + 1.5, cx + EAR_SLOT[0] / 2, y + 1.5 + EAR_SLOT[1], Z_BOT - 1, Z_BOT + EAR_T + 1, 1.0)
    return ear - C(cx, y - 5.0, Z_BOT - 1, Z_BOT + EAR_T + 1, EAR_HOLE)


# =====================================================================================
# Base
# =====================================================================================
def make_base():
    r_in = R_OUT - WALL
    cavity = RB(XL_IN, YR_IN, XR_IN, YF_IN, Z_FLOOR, Z_CEIL + 1, r_in)
    shell = outline(Z_BOT, Z_CEIL) - cavity

    # mounting ears at floor level: zip-tie slot + screw hole each
    for side, ys in (("L", EAR_LEFT_Y), ("R", EAR_RIGHT_Y)):
        for y in ys:
            shell = shell + (ear_solid(side, y) - cavity)

    # tie bars: car harness (front), tap lead (left), GNSS lead (right)
    gh = gh_open()
    shell = shell + cleat("front", (gh[0] + gh[1]) / 2, gh[2] - 1.0)
    shell = shell + cleat("left", TAP_EXIT_Y, EXIT_Z - 2.0)
    shell = shell + cleat("right", GNSS_EXIT_Y, EXIT_Z - 2.0)
    FEATURES["base walls and floor"] = shell

    base = shell
    # board standoffs with M3 inserts; the two front ones are tied into the walls (no thin gaps)
    stand = []
    for name, (hx, hy) in sb.M3_HOLES.items():
        s = C(hx, hy, Z_FLOOR - 0.01, Z_BOARD_BOT, BOSS_MIN_D)
        if hy > 100:
            # MH2's tie stops 1.0 short of the car USB-C plug (J1301) on its right
            tx1 = hx + BOSS_MIN_D / 2
            if hx < sb.CAR_USBC_PLUG[0]:
                tx1 = min(tx1, sb.CAR_USBC_PLUG[0] - 1.05)
            s = s + B(hx - BOSS_MIN_D / 2, hy, tx1, YF_IN + 0.01, Z_FLOOR - 0.01, Z_BOARD_BOT)
        if hx > sb.BOARD_W - 10:      # tied into the right wall (MH5, MH6)
            s = s + B(hx, hy - BOSS_MIN_D / 2, XR_IN + 0.01, hy + BOSS_MIN_D / 2, Z_FLOOR - 0.01, Z_BOARD_BOT)
        stand.append(s)
    stand = union(stand)
    FEATURES["board standoffs (6)"] = stand
    base = base + stand
    for (hx, hy) in sb.M3_HOLES.values():
        base = base - C(hx, hy, Z_BOARD_BOT - INSERT_DEPTH, Z_BOARD_BOT + 1, INSERT_D)
        base = base - cone_z(hx, yr(hy), Z_BOARD_BOT - 0.5, Z_BOARD_BOT + 0.01, INSERT_D, INSERT_D + 1.0)   # lead-in

    # lid-screw inserts in the six outside bosses
    for (_side, xc, y) in pilasters():
        base = base - C(xc, y, Z_CEIL - 9.0, Z_CEIL + 1, INSERT_D)
        base = base - cone_z(xc, yr(y), Z_CEIL - 0.5, Z_CEIL + 0.01, INSERT_D, INSERT_D + 1.0)

    # ---- front wall: 12 V, USB-C, car harness, car USB-C (J1301), CarPlay USB-A (J1302) ----
    y0, y1 = YF_IN - 1, YF_OUT + 1
    for o in (car_usb_open(), usba_open()):
        base = base - chamfered_window(o[0], o[1], o[2], o[3], y0, y1)
    m = mf_open()
    base = base - chamfered_window(m[0], m[1], m[2], m[3], y0, y1)
    u = usb_open()
    base = base - chamfered_window(u[0], u[1], u[2], u[3], y0, y1)
    g = gh_open()
    base = base - chamfered_window(g[0], g[1], g[2], g[3], y0, y1)
    # the car harness plug sits inside the wall: bevel the outside of its opening so fingers or tweezers reach it
    base = base - Manifold.hull(chamfered_window(g[0] - 1.3, g[1] + 1.3, g[2] - 1.0, g[3] + 1.3, YF_OUT, YF_OUT + 0.1)
                                + chamfered_window(g[0], g[1], g[2], g[3], YF_OUT - 1.4, YF_OUT - 1.3))

    # ---- right wall: card 2's two HSD slots open to the top (the card comes down from above), card 1's two HSD
    #      cable slots, GNSS lead slot ----
    for ay in sb.HSD2_AXIS_Y.values():
        base = base - B(XR_IN - 1, ay - sb.HSD_HALF_W - HSD_REAR, XR_OUT + 1, ay + sb.HSD_HALF_W + HSD_SIDE,
                        sb.HSD_HOUSING_Z[0] - HSD_BELOW, Z_CEIL + 1)
    for ay in sb.HSD_AXIS_Y.values():
        base = base - hsd_exit_slot(ay)
    base = base - exit_slot("right", GNSS_EXIT_Y)
    # ---- left wall: tap lead slot ----
    base = base - exit_slot("left", TAP_EXIT_Y)

    # ---- rear end: expansion port, SMA holes, exhaust vents, inserts for an extension section ----
    base = base - rear_end_cuts(0.0, side_rear_vents())
    for y in SMA_LEFT_Y:
        base = base - sma_cut("left", y)

    # ---- vents: intake in the front wall (and one slot each side near the front) ----
    for x in front_vents():
        base = base - B(x - VENT_W / 2, YF_IN - 1, x + VENT_W / 2, YF_OUT + 1, VENT_Z[0], VENT_Z[1])
    for (side, y) in side_front_vents():
        xa, xb = (XL_OUT - 1, XL_IN + 1) if side == "L" else (XR_IN - 1, XR_OUT + 1)
        base = base - B(xa, y - VENT_W / 2, xb, y + VENT_W / 2, VENT_Z[0], VENT_Z[1])

    # ---- underside: outlines for foam strips (0.6 wide, 0.4 deep grooves), optional feet holes ----
    for (fx0, fy0, fx1, fy1) in FOAM_PADS:
        ring = RB(fx0, fy0, fx1, fy1, Z_BOT - 1, Z_BOT + 0.4, 3.0) - RB(fx0 + 0.6, fy0 + 0.6, fx1 - 0.6, fy1 - 0.6, Z_BOT - 2, Z_BOT + 1, 2.4)
        base = base - ring
    if TPU_FEET:
        for (fx, fy) in FEET_XY:
            base = base - C(fx, fy, Z_BOT - 1, Z_FLOOR + 1, 4.0)

    return sb.bed_chamfer(base, Z_BOT, True, 0.6)


# =====================================================================================
# Lid
# =====================================================================================
def label(text, cap, x, y, anchor="c", turn=0):
    """Text on the lid top, as an inlay solid (INLAY_DEPTH thick, flush with the lid top).
    (x, y) report frame. turn=0: reads with the connector edge toward you; y is the middle of
    the capitals, x the left edge / centre / right edge for anchor "l" / "c" / "r".
    turn=90: reads from the right (HSD) side; turn=-90: reads from the left side; then (x, y)
    is the centre of the text."""
    cs = sb.text_cs(text, cap)
    bx0, by0, bx1, by1 = cs.bounds()
    w = bx1 - bx0
    if turn == 0:
        X0 = {"l": x, "c": x - w / 2, "r": x - w}[anchor]
        cs = cs.translate((X0, yr(y) - cap / 2))
    else:
        cs = cs.translate((-w / 2, -cap / 2)).rotate(turn).translate((x, yr(y)))
    b = cs.bounds()
    LABEL_BOXES.append((text, b[0], yr(b[3]), b[2], yr(b[1])))
    return Manifold.extrude(cs, INLAY_DEPTH).translate((0, 0, Z_TOP - INLAY_DEPTH))


def make_labels():
    """All inlaid text and the logo frame, as one solid."""
    del LABEL_BOXES[:]
    parts = []
    mf, us, gh = mf_open(), usb_open(), gh_open()
    yf = YF_OUT - 3.6 - LABEL_CAP / 2              # label row along the front edge
    parts.append(label("POWER 12V", LABEL_CAP, (mf[0] + mf[1]) / 2, yf))
    parts.append(label("SERVICE", LABEL_CAP, (us[0] + us[1]) / 2, yf - LABEL_CAP - 2.5))     # second row: no room side by side
    parts.append(label("CAR", LABEL_CAP, (gh[0] + gh[1]) / 2, yf))
    cu, ua = car_usb_open(), usba_open()
    parts.append(label("CARPLAY", LABEL_CAP, (ua[0] + ua[1]) / 2, yf))
    parts.append(label("CAR USB", LABEL_CAP, (cu[0] + cu[1]) / 2, yf - LABEL_CAP - 2.5))   # second row, like SERVICE
    # side labels are turned so they read from the side their port is on
    xr = XR_OUT - 3.7 - LABEL_CAP / 2
    parts.append(label("ICC", LABEL_CAP, xr, sb.HSD_AXIS_Y["J2 ICC"], turn=90))
    parts.append(label("DISPLAY", LABEL_CAP, xr, sb.HSD_AXIS_Y["J3 DISPLAY"], turn=90))
    parts.append(label("ICC 2", LABEL_CAP, xr, sb.HSD2_AXIS_Y["J2 ICC"], turn=90))
    parts.append(label("DISPLAY 2", LABEL_CAP, xr, sb.HSD2_AXIS_Y["J3 DISPLAY"], turn=90))
    parts.append(label("TAP 2", LABEL_CAP, TAP2_EXIT_X + EXIT_W / 2, YR_OUT + 3.6 + LABEL_CAP / 2, "r"))
    parts.append(label("GNSS", LABEL_CAP, xr, GNSS_EXIT_Y, turn=90))
    parts.append(label("TAP", LABEL_CAP, XL_OUT + 4.7 + LABEL_CAP / 2, TAP_EXIT_Y, turn=-90))
    parts.append(label("EXPANSION", LABEL_CAP, (PORT_X[0] + PORT_X[1]) / 2, YR_OUT + 3.6 + LABEL_CAP / 2))   # over the port, rear edge
    # DIP legend, above the DIP window (toward the rear). 3.5 capitals: 0.9 stroke.
    lx = 53.0
    parts.append(label("DIP SWITCH", 3.5, lx, 89.6, "l"))
    for i, t in enumerate(("1 COAX", "2 20M", "3 SINGLE", "4 TAKEOVER OFF")):
        parts.append(label(t, 3.5, lx, 95.0 + 5.2 * i, "l"))
    parts.append(label("DIP SWITCH 2", 3.5, DIP_WIN2[0], DIP_WIN2[1] - 3.5, "l"))     # card 2: same switch, same legend
    # logo block near the front edge, in a thin frame
    cx = 88.0
    parts.append(label("SUPERNOVA", 6.0, cx, 138.0))
    parts.append(label("OCEAN LIVE", 3.4, cx, 145.3))
    fx0, fy0, fx1, fy1 = cx - 31.0, 131.5, cx + 31.0, 149.6
    frame = RB(fx0, fy0, fx1, fy1, Z_TOP - INLAY_DEPTH, Z_TOP, 3.0) - RB(fx0 + 0.9, fy0 + 0.9, fx1 - 0.9, fy1 - 0.9, Z_TOP - 1, Z_TOP + 1, 2.1)
    LABEL_BOXES.append(("logo frame", fx0, fy0, fx1, fy1))
    parts.append(frame)
    if MATERIAL == "PLA":     # so nobody mistakes a test print for the real case
        parts.append(label("PLA TEST PRINT", LABEL_CAP, 57.7, 61.0))
        parts.append(label("KEEP BELOW 50 C", 3.4, 57.7, 66.2))
    return union(parts)


def lid_top_holes():
    """(name, x0, y0, x1, y1) of every hole in the lid top, to check labels against."""
    out = [("heatsink window",) + window_box(), ("DIP window",) + DIP_WIN, ("DIP window 2",) + DIP_WIN2]
    for i, (hx, hy) in enumerate(ALL_CARD_HOLES):
        r = CARD_CBORE[0] / 2
        out.append(("card screw %d" % (i + 1), hx - r, hy - r, hx + r, hy + r))
    for (_s, xc, y) in pilasters():
        out.append(("lid screw", xc - CSK_D / 2, y - CSK_D / 2, xc + CSK_D / 2, y + CSK_D / 2))
    if FAN_BRIDGE:
        for (fx, fy) in bridge_feet():
            out.append(("fan bridge insert", fx - 2.5, fy - 2.5, fx + 2.5, fy + 2.5))
    if LED_HOLES:
        for n in ("card LED D401", "card 2 LED D401", "status LED D201", "modem LED D702"):
            ax, ay, _z = sb.ACCESS[n]
            out.append((n, ax - LED_D / 2, ay - LED_D / 2, ax + LED_D / 2, ay + LED_D / 2))
    ax, ay, _z = sb.ACCESS["RECOVERY button SW501"]
    out.append(("recovery pin hole", ax - 1.3, ay - 1.3, ax + 1.3, ay + 1.3))
    return out


def lip_ring(z0, z1, inset):
    g = LIP_GAP + inset
    r_in = R_OUT - WALL
    outer = RB(XL_IN + g, YR_IN + g, XR_IN - g, YF_IN - g, z0, z1, max(r_in - g, 0.5))
    t = LIP_GAP + LIP_T
    inner = RB(XL_IN + t, YR_IN + t, XR_IN - t, YF_IN - t, z0 - 1, z1 + 1, max(r_in - t, 0.5))
    return outer - inner


def make_lid():
    """Returns (lid, inlay). The inlay is the second-colour text; the lid has matching pockets."""
    zl = Z_CEIL - LIP_H
    plate = outline(Z_CEIL, Z_TOP)

    # lip inside the walls, with a 0.3 lead-in at its lower edge; cut away where things cross the wall top
    lip = lip_ring(zl + 0.4, Z_CEIL + 0.01, 0.0) + lip_ring(zl, zl + 0.41, 0.3)
    for ay in sb.HSD2_AXIS_Y.values():
        lip = lip - B(XR_IN - 6, ay - sb.HSD_PLUG_HALF_W - 1.3, XR_IN + 1, ay + sb.HSD_PLUG_HALF_W + 1.3, zl - 1, Z_CEIL + 0.005)
    for ay in sb.HSD_AXIS_Y.values():
        lip = lip - B(XR_IN - 6, ay - HSD_EXIT_W / 2 - 1.0, XR_IN + 1, ay + HSD_EXIT_W / 2 + 1.0, zl - 1, Z_CEIL + 0.005)
    lip = lip - B(TAP2_EXIT_X - EXIT_W / 2 - 1.0, YR_IN - 1, TAP2_EXIT_X + EXIT_W / 2 + 1.0, YR_IN + 6, zl - 1, Z_CEIL + 0.005)
    lip = lip - B(XR_IN - 6, GNSS_EXIT_Y - EXIT_W / 2 - 1.0, XR_IN + 1, GNSS_EXIT_Y + EXIT_W / 2 + 1.0, zl - 1, Z_CEIL + 0.005)
    lip = lip - B(XL_IN - 1, TAP_EXIT_Y - EXIT_W / 2 - 1.0, XL_IN + 6, TAP_EXIT_Y + EXIT_W / 2 + 1.0, zl - 1, Z_CEIL + 0.005)
    # the expansion port's cover comes up to the lid here
    lip = lip - B(PORT_X[0] - COVER_FLANGE - 1.0, YR_IN - 1, PORT_X[1] + COVER_FLANGE + 1.0, YR_IN + 6, zl - 1, Z_CEIL + 0.005)
    FEATURES["lid lip"] = lip
    lid = plate + lip

    # heatsink window with a stiffening rim below it
    wx0, wy0, wx1, wy1 = window_box()
    rim = RB(wx0 - LIP_T, wy0 - LIP_T, wx1 + LIP_T, wy1 + LIP_T, zl, Z_CEIL + 0.01, 1.0 + LIP_T)
    FEATURES["window rim"] = rim - RB(wx0, wy0, wx1, wy1, zl - 1, Z_TOP + 1, 1.0)
    lid = lid + rim

    # bosses that meet the three brass standoffs of the video card
    cb = union([C(hx, hy, CARD_BOSS_Z, Z_CEIL + 0.01, CARD_BOSS_D) for (hx, hy) in ALL_CARD_HOLES])
    FEATURES["card bosses (6)"] = cb
    lid = lid + cb

    # insert bosses for the fan bridge feet
    if FAN_BRIDGE:
        fb = union([C(fx, fy, Z_TOP - INSERT_DEPTH, Z_CEIL + 0.01, CARD_BOSS_D) for (fx, fy) in bridge_feet()])
        FEATURES["fan bridge insert bosses (4)"] = fb
        lid = lid + fb

    # DIP window guide walls ("chimney"): only the switch can be reached
    chim = union([RB(dx0 - 1.2, dy0 - 1.2, dx1 + 1.2, dy1 + 1.2, DIP_CHIMNEY_Z, Z_CEIL + 0.01, 2.2) for (dx0, dy0, dx1, dy1) in DIP_WINS])
    FEATURES["DIP window walls"] = chim - union([RB(dx0, dy0, dx1, dy1, DIP_CHIMNEY_Z - 1, Z_TOP + 1, 1.0) for (dx0, dy0, dx1, dy1) in DIP_WINS])
    lid = lid + chim

    # sight tubes over the LEDs
    led_cuts = []
    if LED_HOLES:
        tubes = []
        # the modem LED's tube starts over card 2's tap lead (it was 6.5 before card 2)
        for n, zb in (("card LED D401", 10.5), ("card 2 LED D401", 10.5), ("status LED D201", 4.0), ("modem LED D702", 13.0)):
            ax, ay, _z = sb.ACCESS[n]
            tubes.append(C(ax, ay, zb, Z_CEIL + 0.01, LED_D + 2.4))
            led_cuts.append(C(ax, ay, zb - 1, Z_TOP + 1, LED_D))
        FEATURES["LED sight tubes (4)"] = union(tubes) - union(led_cuts)
        lid = lid + union(tubes)

    # ---- cuts ----
    lid = lid - RB(wx0, wy0, wx1, wy1, zl - 1, Z_TOP + 1, 1.0)
    for (dx0, dy0, dx1, dy1) in DIP_WINS:
        lid = lid - RB(dx0, dy0, dx1, dy1, DIP_CHIMNEY_Z - 1, Z_TOP + 1, 1.0)
    for c in led_cuts:
        lid = lid - c
    ax, ay, _z = sb.ACCESS["RECOVERY button SW501"]
    lid = lid - C(ax, ay, Z_CEIL - 1, Z_TOP + 1, RECOVERY_D)
    # lid screws: countersunk M3 (the cone opens toward the bed, so it prints clean)
    for (_side, xc, y) in pilasters():
        lid = lid - C(xc, y, Z_CEIL - 1, Z_TOP + 1, M3_CLEAR)
        lid = lid - cone_z(xc, yr(y), Z_TOP - (CSK_D - M3_CLEAR) / 2, Z_TOP + 0.01, M3_CLEAR, CSK_D)
    # card screws: recess for the head, then one 0.2 layer left in ("sacrificial" bridge), then the screw hole.
    # Push the screw through the thin layer the first time.
    for (hx, hy) in ALL_CARD_HOLES:
        lid = lid - C(hx, hy, Z_TOP - CARD_CBORE[1], Z_TOP + 1, CARD_CBORE[0])
        lid = lid - C(hx, hy, CARD_BOSS_Z - 1, Z_TOP - CARD_CBORE[1] - 0.2, M25_CLEAR)
    if FAN_BRIDGE:
        for (fx, fy) in bridge_feet():
            lid = lid - C(fx, fy, Z_TOP - INSERT_DEPTH - 1, Z_TOP + 1, INSERT_D)
    # antenna pads: shallow flat recesses in the ceiling
    for (_n, px0, py0, px1, py1) in ANT_PADS:
        lid = lid - RB(px0, py0, px1, py1, Z_CEIL - 1, Z_CEIL + ANT_PAD_DEPTH, 1.5)

    lid = sb.bed_chamfer(lid, Z_TOP, False, 0.8)
    inlay = make_labels() ^ lid
    return lid - inlay, inlay


# =====================================================================================
# Expansion port cover and extension section
# =====================================================================================
def make_port_cover(off=0.0):
    """Blanking cover for the expansion port. It drops into the slot from above and the lid holds
    it down. Outside: a flange all round the slot. In the slot: a web. Inside: a flange that is
    only a bar above the tongue plus a leg each side, so the cover goes in and out with the
    board in place. Print it top edge down: every face then grows straight up from the bed.
    off = -EXT_LEN puts it in the rear wall of an extension section (it is the same part)."""
    yi, yo = YR_IN + off, YR_OUT + off
    x0, x1, f, g = PORT_X[0], PORT_X[1], COVER_FLANGE, COVER_GAP
    top = Z_CEIL - 0.1
    web = B(x0 + g, yo - 0.2, x1 - g, yi + 0.2, PORT_Z0 + g, top)
    outer = B(x0 - f, yo - 0.15 - COVER_T, x1 + f, yo - 0.15, PORT_Z0 - f, top)
    bar = B(x0 - f, yi + 0.15, x1 + f, yi + 0.15 + COVER_T, COVER_BAR_Z, top)
    legs = [B(xa, yi + 0.15, xb, yi + 0.15 + COVER_T, PORT_Z0 + g, top) for (xa, xb) in ((x0 - f, x0 + g + 0.5), (x1 - g - 0.5, x1 + f))]
    return union([web, outer, bar] + legs)


def make_ext_base():
    """Base of an extension section: floor, two side walls, a rear wall like the case's, open
    front. Four standoffs with M3 inserts for the add-on board, four lid-screw bosses, two ears."""
    off = -EXT_LEN
    yf, yi = YR_OUT, YR_IN + off
    cavity = RB(XL_IN, yi, XR_IN, yf + 20.0, Z_FLOOR, Z_CEIL + 1, R_OUT - WALL)
    shell = ext_outline(Z_BOT, Z_CEIL) - cavity
    for side in "LR":
        shell = shell + (ear_solid(side, YR_OUT - EXT_EAR_DY) - cavity)
    FEATURES["extension walls and floor"] = shell
    stand = union([C(hx, hy, Z_FLOOR - 0.01, Z_BOARD_BOT, BOSS_MIN_D) for (hx, hy) in addon_holes()])
    FEATURES["add-on standoffs (4)"] = stand
    eb = shell + stand
    for (hx, hy) in addon_holes():
        eb = eb - C(hx, hy, Z_BOARD_BOT - INSERT_DEPTH, Z_BOARD_BOT + 1, INSERT_D)
        eb = eb - cone_z(hx, yr(hy), Z_BOARD_BOT - 0.5, Z_BOARD_BOT + 0.01, INSERT_D, INSERT_D + 1.0)
    for (_side, xc, y) in ext_pilasters():
        eb = eb - C(xc, y, Z_CEIL - 9.0, Z_CEIL + 1, INSERT_D)
        eb = eb - cone_z(xc, yr(y), Z_CEIL - 0.5, Z_CEIL + 0.01, INSERT_D, INSERT_D + 1.0)
    eb = eb - rear_end_cuts(off, ext_side_vents())
    for side in "LR":          # joint screws: clearance holes through the two front lugs
        for z in JOIN_Z:
            eb = eb - CY(join_xc(side), yf - JOIN_LUG_L - 1, yf + 1, z, M3_CLEAR)
    return sb.bed_chamfer(eb, Z_BOT, True, 0.6)


def make_ext_lid():
    """Lid of an extension section: flat plate, a lip inside the two side walls and the rear
    wall, one rib across the middle, four countersunk screw holes."""
    off = -EXT_LEN
    yf, yi = YR_OUT, YR_IN + off
    zl = Z_CEIL - LIP_H
    r_in = R_OUT - WALL

    def ring(z0, z1, inset):
        g, t = LIP_GAP + inset, LIP_GAP + LIP_T
        outer = RB(XL_IN + g, yi + g, XR_IN - g, yf + 20.0, z0, z1, max(r_in - g, 0.5)) ^ B(XL_IN - 1, yi - 1, XR_IN + 1, yf - 0.3, z0 - 1, z1 + 1)
        return outer - RB(XL_IN + t, yi + t, XR_IN - t, yf + 30.0, z0 - 1, z1 + 1, max(r_in - t, 0.5))

    lip = ring(zl + 0.4, Z_CEIL + 0.01, 0.0) + ring(zl, zl + 0.41, 0.3)
    lip = lip - B(PORT_X[0] - COVER_FLANGE - 1.0, yi - 1, PORT_X[1] + COVER_FLANGE + 1.0, yi + 6, zl - 1, Z_CEIL + 0.005)
    ym = YR_OUT - EXT_LEN / 2
    rib = B(XL_IN + LIP_GAP + 0.5, ym - EXT_RIB_T / 2, XR_IN - LIP_GAP - 0.5, ym + EXT_RIB_T / 2, zl, Z_CEIL + 0.01)
    FEATURES["extension lid lip and rib"] = lip + rib
    lid = ext_outline(Z_CEIL, Z_TOP) + lip + rib
    for (_side, xc, y) in ext_pilasters():
        lid = lid - C(xc, y, Z_CEIL - 1, Z_TOP + 1, M3_CLEAR)
        lid = lid - cone_z(xc, yr(y), Z_TOP - (CSK_D - M3_CLEAR) / 2, Z_TOP + 0.01, M3_CLEAR, CSK_D)
    return sb.bed_chamfer(lid, Z_TOP, False, 0.8)


def addon_model():
    """Board model with an add-on board of the largest proposed size in the first extension
    section: the Nova Core stack, the mated socket, the add-on board with a tongue of its own at
    the rear, and boxes for the tallest parts allowed on and under it."""
    m = sb.make_board_model(expansion=True, addon_len=ADDON_LEN, cooling=COOLING)
    y_front, y_rear = sb.ADDON_BODY_Y, sb.ADDON_BODY_Y - ADDON_LEN
    m["add-on tongue for the next section"] = sb.Part(
        "add-on tongue", B(sb.EXP_TONGUE[0], y_rear + sb.EXP_TIP_Y, sb.EXP_TONGUE[1], y_rear + 0.5, -sb.BOARD_T, 0), "pcb", "optional")
    top = B(2.5, y_rear + 2.5, sb.ADDON_W - 2.5, y_front - 2.5, 0, ADDON_PART_H)
    sx0, sx1, sd, sh = ADDON_SMA_ZONE
    top = top - B(sx0, y_rear - 1, sx1 + 5, y_rear + sd, sh, ADDON_PART_H + 1)
    under = B(2.5, y_rear + 2.5, sb.ADDON_W - 2.5, y_front - 2.5, Z_BOARD_BOT - ADDON_UNDER_H, Z_BOARD_BOT)
    for (hx, hy) in addon_holes():
        top = top - C(hx, hy, -1, ADDON_PART_H + 1, 7.0)
        under = under - C(hx, hy, Z_BOARD_BOT - ADDON_UNDER_H - 1, 1, BOSS_MIN_D + 3.0)
    m["add-on parts, top (%.0f max)" % ADDON_PART_H] = sb.Part("add-on parts top", top, "part", "proposed limit")
    m["add-on parts, underside (%.1f max)" % ADDON_UNDER_H] = sb.Part("add-on parts under", under, "under", "proposed limit")
    m["add-on screw heads M3 (4)"] = sb.Part(
        "add-on screw heads", union([C(hx, hy, 0.0, 2.5, 6.0) for (hx, hy) in addon_holes()]), "bought", "M3 x 6 pan head")
    return m


def flat_overhang(solid_print, bridge=None):
    """(all, bad) area in mm2 of faces of a part, as it lies on the bed, that face straight down
    and are not on the bed. "bad" is what is left after shrinking by half the longest bridge we
    allow: a flat overhang too wide to bridge. Third value: the centres of the worst spots."""
    import numpy as np
    from manifold3d import CrossSection, FillRule, JoinType
    bridge = BRIDGE_MAX if bridge is None else bridge
    mesh = solid_print.to_mesh()
    v = np.asarray(mesh.vert_properties)[:, :3]
    tri = v[np.asarray(mesh.tri_verts)]
    n = np.cross(tri[:, 1] - tri[:, 0], tri[:, 2] - tri[:, 0])
    ln = np.linalg.norm(n, axis=1)
    keep = ln > 1e-9
    tri, n = tri[keep], n[keep] / ln[keep, None]
    down = (n[:, 2] < -0.72) & (tri[:, :, 2].min(axis=1) > v[:, 2].min() + 0.05)     # flatter than 45 degrees
    polys = [t[::-1, :2].tolist() for t in tri[down]]
    if not polys:
        return 0.0, 0.0, []
    cs = CrossSection(polys, FillRule.NonZero)
    left = cs.offset(-(bridge / 2 + 0.02), JoinType.Miter, 4.0)
    spots = sorted(((c.area(), (c.bounds()[0] + c.bounds()[2]) / 2, (c.bounds()[1] + c.bounds()[3]) / 2) for c in left.decompose()), reverse=True)
    return cs.area(), left.area(), spots[:5]


# =====================================================================================
# Optional parts
# =====================================================================================
def bridge_z():
    z0 = sink_z()[1] + BRIDGE_GAP
    return z0, z0 + BRIDGE_T


def make_fan_bridge():
    """Printed frame that stands on the lid over the heatsink and carries a 40 mm fan on four
    M3 inserts (32 x 32). Only needed for the fallback fan."""
    z0, z1 = bridge_z()
    feet = bridge_feet()
    xs = [f[0] for f in feet]; ys = [f[1] for f in feet]
    cx, cy = fan_centre()
    if DIRECT:   # fan holder: 2 mm deeper than the fan each side (3.9 of plastic outside each fan insert), with a notch at
        # the front-right corner where the fan lead drops past it into the window gap
        plate = RB(min(xs) - 5.5, cy - FAN[0] / 2 - 2.0, max(xs) + 5.5, cy + FAN[0] / 2 + 2.0, z0, z1, 5.5)
        _hx0, _hy0, hx1, hy1 = sb.sink40_box()
        plate = plate - B(hx1, hy1, hx1 + sb.FAN40_LEAD_OFF[1] + 0.7, hy1 + 10.0, z0 - 1, z1 + 1)
    else:
        plate = RB(min(xs) - 5.5, min(ys) - 5.5, max(xs) + 5.5, max(ys) + 5.5, z0, z1, 5.5)
    s = plate
    for (fx, fy) in feet:
        s = s + C(fx, fy, Z_TOP, z0 + 0.01, 9.5)
    s = s - C(cx, cy, z0 - 1, z1 + 1, 38.0)
    for (fx, fy) in feet:      # M3 x 20 countersunk from the top into the lid inserts
        s = s - C(fx, fy, Z_TOP - 1, z1 + 1, M3_CLEAR)
        s = s - cone_z(fx, yr(fy), z1 - (CSK_D - M3_CLEAR) / 2, z1 + 0.01, M3_CLEAR, CSK_D)
    for (hx, hy) in fan_holes():   # the four fan bosses: M3 inserts, 32 x 32
        s = s - C(hx, hy, z0 - 1, z1 + 1, INSERT_D)
    return s


def fan_solid():
    cx, cy = fan_centre()
    z1 = bridge_z()[1]
    return B(cx - FAN[0] / 2, cy - FAN[0] / 2, cx + FAN[0] / 2, cy + FAN[0] / 2, z1, z1 + FAN[1])


def fan_lead_drop():
    """PLA variant: the fan lead from the fan's front-right corner straight down the lid window gap at the
    heatsink's front-right corner (the corner nearest J1101) to the run under the lid (in the board model)."""
    _x0, _y0, x1, y1 = sb.sink40_box()
    a, b = sb.FAN40_LEAD_OFF
    return B(x1 + a, y1 + a, x1 + b, y1 + b, sb.FAN40_LEAD_Z[0], bridge_z()[1] + FAN[1] - 2.0)


def fan_lead_length():
    """Rough length of the fan lead from the fan corner to J1101, with 15 mm of slack."""
    _x0, _y0, x1, y1 = sb.sink40_box()
    p = sb.FAN_PLUG
    drop = (bridge_z()[1] + FAN[1] / 2) - sum(sb.FAN40_LEAD_Z) / 2
    run = abs((p[0] + p[2]) / 2 - (x1 + 1.5)) + abs((p[1] + p[3]) / 2 - (y1 + 1.5))
    return drop + run + 15.0


def make_grommet(wall, y, hole_d):
    """Soft grommet for a cable slot: fills the slot, with a flange on the outside and a slit
    so the cable can be laid in from the top. Stands 0.3 proud so the lid squeezes it."""
    r = EXIT_W / 2 + 0.1                    # 0.1 per side squeeze
    zc = EXIT_Z + EXIT_W / 2
    ztop = Z_CEIL + 0.3
    if wall == "left":
        xa, xb, xf = XL_OUT, XL_IN, XL_OUT - 1.2
        neck = CX(xa, xb, y, zc, 2 * r) + B(xa, y - r, xb, y + r, zc, ztop)
        fl = CX(xf, xa, y, zc, 2 * r + 3.0) + B(xf, y - r - 1.5, xa, y + r + 1.5, zc, ztop)
        x0, x1 = xf - 1, xb + 1
    else:
        xa, xb, xf = XR_IN, XR_OUT, XR_OUT + 1.2
        neck = CX(xa, xb, y, zc, 2 * r) + B(xa, y - r, xb, y + r, zc, ztop)
        fl = CX(xb, xf, y, zc, 2 * r + 3.0) + B(xb, y - r - 1.5, xf, y + r + 1.5, zc, ztop)
        x0, x1 = xa - 1, xf + 1
    g = neck + fl
    g = g - CX(x0, x1, y, zc, hole_d) - B(x0, y - 0.3, x1, y + 0.3, zc, ztop + 1)
    return g


def make_foot():
    """Press-in foot: 10 mm pad, 4.2 stem with a 5 mm barb, for a 4.0 hole in the 2.0 floor."""
    return cyl_z(0, 0, 0, 1.6, 10.0) + cyl_z(0, 0, 1.59, 1.6 + FLOOR + 0.3, 4.2) + cone_z(0, 0, 1.6 + FLOOR + 0.3, 1.6 + FLOOR + 1.5, 5.0, 3.4)


def make_dip_plug():
    """Soft dust plug for the DIP window: a cap with a hollow skirt that pushes into the window."""
    dx0, dy0, dx1, dy1 = DIP_WIN
    w, h = dx1 - dx0, dy1 - dy0
    cap = sb.rbox(-w / 2 - 1.5, -h / 2 - 1.5, w / 2 + 1.5, h / 2 + 1.5, 0, 1.0, 2.5)
    skirt = sb.rbox(-w / 2 + 0.05, -h / 2 + 0.05, w / 2 - 0.05, h / 2 - 0.05, 0.99, 4.0, 1.0) \
        - sb.rbox(-w / 2 + 1.05, -h / 2 + 1.05, w / 2 - 1.05, h / 2 - 1.05, 1.0, 5.0, 0.5)
    tab = sb.rbox(w / 2, -2.5, w / 2 + 5.0, 2.5, 0, 1.0, 2.0)        # pull tab
    return cap + skirt + tab


def make_dummies():
    """Test-fit dummies to print before the real boards arrive (PLA is fine).
    core: flat plate with the Nova Core outline, the four holes, and blocks for the tall parts,
          plus thin-walled outlines of the spreader plate and the heatsink.
    card: the video card with its three holes and blocks for the HSD connectors, relays,
          tap connector and DIP switch. The HSD blocks are cut flat at the card underside
          (the real housings hang 1.6 lower) so it prints without support."""
    m = sb.make_board_model(plugs=False, cooling=COOLING)
    core = m["Nova Core PCB"].solid
    for (name, _x0, _y0, _x1, _y1, h) in sb.CORE_PARTS:
        if h >= 2.0:
            core = core + m[name].solid
    if not DIRECT:
        px0, py0, px1, py1 = sb.PLATE
        pz1 = sb.PLATE_Z0 + sb.PLATE_T
        core = core + (B(px0, py0, px1, py1, -0.01, pz1) - B(px0 + 1.3, py0 + 1.3, px1 - 1.3, py1 - 1.3, -1, pz1 + 1))
    hx0, hy0, hx1, hy1 = sink_box()
    hz1 = sink_z()[1]
    core = core + (B(hx0, hy0, hx1, hy1, -0.01, hz1) - B(hx0 + 1.3, hy0 + 1.3, hx1 - 1.3, hy1 - 1.3, -1, hz1 + 1))
    core = core + m["M.2 modem card"].solid + B(sb.M2_CARD[0], sb.M2_CARD[1], sb.M2_CARD[2], sb.M2_CARD[3], -0.01, sb.M2_Z0 + 0.01)
    for (hx, hy) in sb.M3_HOLES.values():
        core = core - C(hx, hy, -5, 5, sb.M3_HOLE_D)

    card = m["video card PCB"].solid
    for (name, *_r) in sb.CARD_PARTS:
        if "inductor" not in name and "SOIC" not in name:
            card = card + m[name].solid
    for hname in sb.HSD_AXIS_Y:
        card = card + m["HSD %s body on card" % hname].solid
        hb = m["HSD %s housing" % hname].solid
        b = hb.bounding_box()
        card = card + (hb ^ box(b[0] - 1, b[1] - 1, sb.CARD_Z0, b[3] + 1, b[4] + 1, b[5] + 1)) \
            + box(b[0] - 3.2, b[1], sb.CARD_Z0, b[0] + 0.1, b[4], sb.CARD_TOP)
    return core, card


def previews_variant(base, lid, inlay, bridge, cover, model, png):
    """Pictures for a variant other than production (today: the PLA test print with the 40 mm heatsink)."""
    BASE_C, LID_C, INLAY_C, COVER_C, FAN_C, HOLD_C = "#c9c2b0", "#dcd6c6", "#00b4c8", "#c9b458", "#222222", "#8a929c"
    lead_c = "#e91e63"
    seen = {k: v for k, v in model.items() if "max" not in k and "zone" not in k and not k.startswith("fan 40")}
    inside = sb.model_render_list({k: v for k, v in seen.items() if v.kind not in ("cable", "plug")})
    hs = sb.model_render_list({k: v for k, v in model.items() if k.startswith("heatsink")})
    lead = [(model[k].solid, lead_c) for k in model if k.startswith("fan lead")]
    fan = fan_solid() - C(*fan_centre(), bridge_z()[1] - 1, bridge_z()[1] + FAN[1] + 1, 37.0) \
        + C(*fan_centre(), bridge_z()[1], bridge_z()[1] + FAN[1], 14.0)          # frame + hub, so the fins show through
    lift = 45.0          # seen from the rear-left: the heatsink sits near the rear wall, so the lifted lid does not hide it
    sb.render([(base, BASE_C)] + inside + [(lid.translate((0, 0, lift)), LID_C), (inlay.translate((0, 0, lift)), INLAY_C),
                                           (bridge.translate((0, 0, lift + 16)), HOLD_C), (fan.translate((0, 0, lift + 34)), FAN_C)],
              png("exploded"), 28, 125, "PLA test print, exploded: 40 mm heatsink on the RK3568, lid, fan holder, fan")
    closed = [(base, BASE_C), (lid, LID_C), (inlay, INLAY_C), (cover, COVER_C), (bridge, HOLD_C), (fan, FAN_C)] + hs + lead
    sb.render(closed, png("closed"), 30, -50, "PLA test print, closed: fan on its holder over the heatsink (pink = fan lead)")
    sb.render([(base, BASE_C), (lid, LID_C), (inlay, INLAY_C), (cover, COVER_C)] + hs + lead,
              png("top-no-fan"), 62, -70, "Closed, fan and holder left off: 40 mm heatsink in its 46 mm window, PLA warning label")
    sb.render([(base, BASE_C)] + inside + lead + [(model["fan lead PH plug"].solid, "#c62828")], png("base-with-board"), 48, -62,
              "Base with the board stack: heatsink stuck on the chip, fan lead (pink) to J1101 (red plug)")
    # section through the heatsink centre, seen from the front: keep everything behind the cut
    cy = sb.SINK40_CENTRE[1]
    hx0, hy0, hx1, hy1 = sb.sink40_box()
    cut = box(hx0 - 30, yr(cy), -60, hx1 + 30, 400, 120)          # keep the rear half, 30 mm either side of the heatsink
    tape = [k for k in model if k.startswith("thermal tape")][0]
    soc = [k for k in model if k.startswith("RK3568")][0]
    parts = [(base, BASE_C), (lid, LID_C), (inlay, INLAY_C), (bridge, HOLD_C), (fan_solid(), FAN_C)] + \
        [(s, c) for s, c in sb.model_render_list({k: v for k, v in model.items() if v.kind != "cable" and k not in (tape, soc)
                                                     and (v.kind != "plug" or "Wi-Fi" in k)})]
    parts += [(model[soc].solid, "#111111"), (model[tape].solid, "#ff4081")]
    sb.render([(s ^ cut, c) for s, c in parts], png("section"), 4, -90,
              "Section through the heatsink centre (y %.1f): chip (black), tape (pink), heatsink, lid window gap, holder, fan" % cy)
    # close-up of the fan lead route at the heatsink's front-right corner
    # cut just in front of the lead, so the lid in front of it does not hide the drop
    crop = B(hx1 - 22, hy1 - 30, 108, hy1 + sb.FAN40_LEAD_OFF[1] + 0.1, Z_BOT - 1, 80)
    near = [(base, BASE_C), (lid, LID_C), (inlay, INLAY_C), (bridge, HOLD_C), (fan_solid(), FAN_C)] + hs + lead + \
        [(model["fan lead PH plug"].solid, "#c62828")] + \
        [(model[k].solid, sb.PART_COLOURS["pcb"]) for k in ("Nova Core PCB", "SMARC module PCB")] + \
        [(model[k].solid, "#555555") for k in model if k.startswith("SMARC module parts") or k.startswith("J6") or k.startswith("M.2 modem card")]
    sb.render([(s ^ crop, c) for s, c in near], png("fan-lead"), 14, -62,
              "Fan lead (pink): down the window gap at the heatsink's front-right corner, under the lid to J1101")
    sb.render([(lid.rotate((180, 0, 0)), "#d9d4c7")], png("lid-inside"), 52, -115,
              "PLA lid as printed, inside up: 46 x 46 window with its rim, four fan-holder insert bosses beside it")
    sb.render([(bridge.rotate((180, 0, 0)), HOLD_C)], png("fan-holder"), 40, -60,
              "Fan holder as printed, top face down: four legs to the lid, 38 mm duct, four fan inserts on 32 x 32")


# =====================================================================================
# Main: build, check, write
# =====================================================================================
def main():
    out = print
    base = make_base()
    lid, inlay = make_lid()
    lid_full = lid + inlay
    bridge = make_fan_bridge() if FAN_BRIDGE else None
    cover = make_port_cover()
    ext_base, ext_lid = make_ext_base(), make_ext_lid()

    model = sb.make_board_model(cooling=COOLING)
    # hardware this case adds
    if DIRECT:
        model["fan 40x40x10 (bought)"] = sb.Part("fan 40x40x10 (bought)", fan_solid(), "bought", "on the printed holder")
        model["fan lead, drop from the fan"] = sb.Part("fan lead, drop from the fan", fan_lead_drop(), "cable",
                                                       "down the window gap at the heatsink's front-right corner")
    model["board screw heads M3 (6)"] = sb.Part("board screw heads M3 (6)", sb.m3_screw_heads(), "bought", "M3 x 6 pan head")
    model["card standoffs M2.5 x 10 (6)"] = sb.Part(
        "card standoffs M2.5 x 10 (6)",
        union([C(hx, hy, sb.CARD_TOP, CARD_BOSS_Z, CARD_STANDOFF_D) for (hx, hy) in ALL_CARD_HOLES]), "bought")
    model["card screw heads under the cards (6)"] = sb.Part(
        "card screw heads under the cards (6)",
        union([C(hx, hy, sb.CARD_Z0 - CARD_HEAD[1], sb.CARD_Z0, CARD_HEAD[0]) for (hx, hy) in ALL_CARD_HOLES]),
        "bought", "wafer head, 1.0 high or less")

    ears_x = (XL_OUT - EAR_L, XR_OUT + EAR_L)
    bb, lb = base.bounding_box(), lid_full.bounding_box()
    out("SuperNova printed case (%s, cooling \"%s\"; files supernova-%s-*)" % (MATERIAL, COOLING, TAG))
    if MATERIAL == "PLA":
        out("PLA SOFTENS AT ABOUT 55 TO 60 C: bench and short car tests only. Never leave it in a parked car.")
    out("Outside, body only:        %.1f x %.1f x %.1f mm" % (XR_OUT - XL_OUT, YF_OUT - YR_OUT, Z_TOP - Z_BOT))
    out("Outside, with screw bosses: %.1f wide; with ears: %.1f wide; with the front tie bar: %.1f long"
        % (lb[3] - lb[0], ears_x[1] - ears_x[0], bb[4] - bb[1]))
    out("Heatsink fins stand %.1f above the lid: overall height %.1f mm" % (sink_z()[1] - Z_TOP, sink_z()[1] - Z_BOT))
    if DIRECT:
        hx0, hy0, hx1, hy1 = sink_box()
        out("40 mm heatsink centred at x %.1f, y %.1f (sb.SINK40_CENTRE, NOT MEASURED), on the chip top %.1f + tape %.2f: z %.2f to %.2f"
            % (sb.SINK40_CENTRE + (sb.SOC_TOP_NOM, sb.SINK40_TAPE) + sink_z()))
        out("Fan holder %.2f to %.2f, fan on it to %.2f: overall height with the fan %.1f mm (production with its fallback fan: %.1f)"
            % (bridge_z() + (bridge_z()[1] + FAN[1], bridge_z()[1] + FAN[1] - Z_BOT,
                             sb.heatsink_z()[1] + BRIDGE_GAP + BRIDGE_T + FAN[1] - Z_BOT)))
    out("Board top is %.1f above the underside. Lid underside is %.1f above the board top." % (-Z_BOT, Z_CEIL))
    out("Volumes: base %.1f cm3, lid %.1f cm3 (of which inlay %.2f cm3)%s, port cover %.1f cm3" % (
        base.volume() / 1000, lid_full.volume() / 1000, inlay.volume() / 1000,
        (", %s %.1f cm3" % ("fan holder" if DIRECT else "fan bridge", bridge.volume() / 1000)) if bridge else "", cover.volume() / 1000))
    out("Extension section: %.1f long, base %.1f cm3, lid %.1f cm3. Bay inside: %.1f wide x %.1f long x %.1f high (floor to lid);"
        % (EXT_LEN, ext_base.volume() / 1000, ext_lid.volume() / 1000, XR_IN - XL_IN, EXT_LEN - WALL, Z_CEIL - Z_FLOOR))
    out("  add-on board up to %.0f x %.0f, top %.1f above the floor, parts up to %.0f above and %.1f below it. Case + one section: %.1f long."
        % (sb.ADDON_W, ADDON_LEN, STANDOFF_H + sb.BOARD_T, ADDON_PART_H, ADDON_UNDER_H, YF_OUT - YR_OUT + EXT_LEN))

    ok = True

    def verdict(cond, text):
        nonlocal ok
        ok = ok and bool(cond)
        out("  %-5s %s" % ("OK" if cond else "FAIL", text))

    # ---- 1. every part of the board stack against base and lid ----
    out("\nFIT CHECK 1: every board part, plug and cable against base, lid and the port cover (no add-on board)")
    out("  (lines with a gap over 6 mm are not printed; needs: parts to lid %.1f, parts to base 0.3, plugs 0.3, cables 0.2, heatsink %.2f)"
        % (LID_CLEAR, WIN_GAP - 0.05))
    min_gap = {("part", "lid"): LID_CLEAR, ("plug", "lid"): LID_CLEAR, ("pcb", "lid"): LID_CLEAR, ("bought", "lid"): LID_CLEAR,
               ("under", "base"): 1.0, "part": 0.3, "pcb": 0.3, "plug": 0.3, "cable": 0.2, "bought": 0.3, "default": 0.3}
    allow = {
        ("Nova Core PCB", "base"): (0.0, 0.01, "sits on the four standoffs"),
        (HS_NAME, "lid"): (WIN_GAP - 0.05, 0.01, "window air gap"),
        ("card standoffs M2.5 x 10 (6)", "lid"): (0.0, 0.01, "lid bosses rest on the standoffs"),
    }
    shells1 = {"base": base, "lid": lid_full, "cover": cover}
    if DIRECT:          # the fan holder is part of this variant: check everything against it too
        shells1["holder"] = bridge
        allow[("fan 40x40x10 (bought)", "holder")] = (0.0, 0.01, "screwed onto the holder")
        allow[(HS_NAME, "holder")] = (BRIDGE_GAP - 0.05, 0.01, "holder above the fin tips")
    ok1, rows = sb.fit_check(model, shells1, min_gap, allow, out=out, quiet_ok=True)
    ok = ok and ok1
    out("  %d pairs checked, %d failed" % (len(rows), sum(not r["ok"] for r in rows)))

    # ---- 2. named features ----
    out("\nFIT CHECK 2: named features")
    walls = FEATURES["base walls and floor"]
    g = model["Nova Core PCB"].solid.min_gap(walls, 6.0)
    verdict(g >= 0.3, "Nova Core edge to the walls: %.2f (need 0.30)" % g)
    feats = [("card bosses (6)", 0.5, ("card standoffs M2.5 x 10 (6)",)),
             ("DIP window walls", 0.5, ()), ("window rim", 1.0, ()), ("lid lip", 0.5, ()),
             ("board standoffs (6)", 1.0, ("Nova Core PCB",))]
    if FAN_BRIDGE:
        feats.append(("fan bridge insert bosses (4)", 1.0, ()))
    if LED_HOLES:
        feats.append(("LED sight tubes (4)", 0.5, ()))
    if DIRECT:   # the fan lead passes the window rim on purpose, in the window gap; fit check 1 holds it to 0.2 from the lid
        feats = [(f, n, t + ("fan lead, drop from the fan",)) if f == "window rim" else (f, n, t) for (f, n, t) in feats]
    for fname, need, touching in feats:
        f = FEATURES[fname]
        worst, worst_name, clash = 99.0, "-", 0.0
        for pname, p in model.items():
            if pname in touching:
                continue
            gp = p.solid.min_gap(f, 6.0)
            clash += (p.solid ^ f).volume()
            if gp < worst:
                worst, worst_name = gp, pname
        if fname == "window rim":
            need_txt = "need %.2f to the heatsink, %.1f to the rest" % (WIN_GAP - 0.05, need)
            good = clash < 0.01 and (worst >= WIN_GAP - 0.05 if worst_name.startswith("heatsink") else worst >= need)
        else:
            need_txt = "need %.1f" % need
            good = clash < 0.01 and worst >= need
        verdict(good, "%-30s closest part: %s at %s (%s)" % (fname, worst_name, ("%.2f" % worst) if worst < 6 else ">6", need_txt))
    hs = model[HS_NAME].solid
    g = hs.min_gap(lid_full, 6.0)
    verdict(g >= WIN_GAP - 0.05, "heatsink to the lid window: %.2f all round (need %.2f)" % (g, WIN_GAP))
    if DIRECT:
        # The heatsink's real place is not known (SINK40_CENTRE is read off a photo). Move it SOC_POS_TOL in x, in y and
        # both at once, and the chip top +/- SOC_TOP_TOL: it must still clear the lid by SINK40_GAP_MIN and the holder by 1.0.
        worst_l, worst_h, clash = 99.0, 99.0, 0.0
        for dx in (-SOC_POS_TOL, 0.0, SOC_POS_TOL):
            for dy in (-SOC_POS_TOL, 0.0, SOC_POS_TOL):
                for dz in (-sb.SOC_TOP_TOL, sb.SOC_TOP_TOL):
                    h2 = hs.translate((dx, -dy, dz))
                    worst_l = min(worst_l, h2.min_gap(lid_full, 6.0))
                    worst_h = min(worst_h, h2.min_gap(bridge, 6.0))
                    clash += (h2 ^ lid_full).volume() + (h2 ^ bridge).volume()
        verdict(clash < 0.01 and worst_l >= SINK40_GAP_MIN - 0.05 and worst_h >= 1.0,
                "heatsink moved up to %.1f in x and y and %.1f in height: lid %.2f (need %.1f), fan holder %.2f (need 1.0)"
                % (SOC_POS_TOL, sb.SOC_TOP_TOL, worst_l, SINK40_GAP_MIN, worst_h))
    cs_gap = model["card standoffs M2.5 x 10 (6)"].solid.min_gap(FEATURES["card bosses (6)"], 3.0)
    verdict(cs_gap < 0.01, "lid bosses meet the card standoffs: gap %.2f (nominal 0)" % cs_gap)

    # ---- 3. tallest parts against the lid ----
    out("\nFIT CHECK 3: lid against the tallest things under it (lid underside at z %.1f, need %.1f)" % (Z_CEIL, LID_CLEAR))
    under_lid = sorted([r for r in rows if r["shell"] == "lid" and r["kind"] in ("part", "plug") and r["gap"] < 6.0],
                       key=lambda r: r["gap"])
    for r in under_lid[:6]:
        out("  %-40s top z %5.2f, gap to lid %.2f" % (r["part"], model[r["part"]].ztop, r["gap"]))
    verdict(all(r["gap"] >= LID_CLEAR - 1e-6 for r in under_lid), "smallest gap under the lid is %.2f" % under_lid[0]["gap"])

    # ---- 4. base against lid, and the lid as exported ----
    out("\nFIT CHECK 4: base against lid, export orientation")
    ov = (base ^ lid_full).volume()
    verdict(ov < 0.01, "base and lid overlap %.3f mm3" % ov)
    pieces = [(n, len(p.decompose())) for n, p in (("base", base), ("lid", lid), ("lid with inlay", lid_full))]
    verdict(all(c == 1 for _n, c in pieces), "each printed part is one piece: " + ", ".join("%s %d" % p for p in pieces))
    lid_print = lid.rotate((180, 0, 0))            # a real turn-over, not a mirror
    inlay_print = inlay.rotate((180, 0, 0))
    back = lid_print.rotate((180, 0, 0))
    diff = (back - lid).volume() + (lid - back).volume()
    verdict(diff < 0.01, "exported lid, turned back over, is the designed lid (difference %.3f mm3)" % diff)

    # ---- 5. SMA connectors, if someone fits them ----
    out("\nFIT CHECK 5: SMA bulkhead connectors in the six knock-out holes (connector size is an estimate)")
    for sname, s in sma_bodies().items():
        worst, worst_name, clash = 99.0, "-", 0.0
        for pname, p in model.items():
            gp = p.solid.min_gap(s, 6.0); clash += (p.solid ^ s).volume()
            if gp < worst:
                worst, worst_name = gp, pname
        gl = s.min_gap(lid_full, 6.0)
        clash += (s ^ lid_full).volume()
        verdict(clash < 0.01 and worst >= 0.5 and gl >= 0.3,
                "%-18s closest part %s at %.2f, lid at %.2f" % (sname, worst_name, worst, gl))

    # ---- 6. cooling ----
    out("\nFIT CHECK 6: cooling")
    nf, ns, nr, nsr = len(front_vents()), len(side_front_vents()), len(rear_vents()), len(side_rear_vents())
    a_in, a_out = vent_area(nf + ns), vent_area(nr + nsr)
    verdict(a_in >= VENT_AREA_MIN, "intake: %d slots in the front wall + %d near the front, %.1f x %.1f each = %.0f mm2 (need %.0f)"
            % (nf, ns, VENT_W, VENT_Z[1] - VENT_Z[0], a_in, VENT_AREA_MIN))
    verdict(a_out >= VENT_AREA_MIN, "exhaust: %d slots in the rear wall + %d in the side walls near the rear = %.0f mm2 (need %.0f)"
            % (nr, nsr, a_out, VENT_AREA_MIN))
    wx0, wy0, wx1, wy1 = window_box()
    hx0, hy0, hx1, hy1 = sink_box()
    out("        window %.1f x %.1f around the %.0f x %.0f heatsink adds %.0f mm2 of gap" % (
        wx1 - wx0, wy1 - wy0, hx1 - hx0, hy1 - hy0, (wx1 - wx0) * (wy1 - wy0) - (hx1 - hx0) * (hy1 - hy0)))
    if DIRECT:
        out("        fan blows DOWN onto the fins and takes fresh air from above the lid. The channels run front to rear: part of")
        out("        the air leaves them above the lid, the rest goes into the case and out of every slot (%d slots, %.0f mm2 in all)"
            % (nf + ns + nr + nsr, a_in + a_out))
        out("        fan lead: about %.0f mm from the fan corner to J1101 with slack; buy a fan with at least 80 mm" % fan_lead_length())
    if FAN_BRIDGE:
        g1 = hs.min_gap(bridge, 6.0)
        bn = "fan holder" if DIRECT else "fan bridge"
        verdict(g1 >= BRIDGE_GAP - 0.05 and (hs ^ bridge).volume() < 0.01, "%s to the heatsink: %.2f (need %.1f)" % (bn, g1, BRIDGE_GAP))
        ovb = (bridge ^ lid_full).volume()
        verdict(ovb < 0.01, "%s and lid overlap %.3f mm3 (the feet stand on the lid)" % (bn, ovb))
        if DIRECT:   # screws from the holder top into the lid inserts: 4.0 of thread or more, and not through the hole floor
            reach = bridge_z()[1] - Z_TOP
            L = min((l for l in (12, 14, 16, 18, 20, 25) if l - reach >= 4.0), default=None)
            verdict(L is not None and L - reach <= INSERT_DEPTH - 0.5,
                    "%s to lid: M3 x %s countersunk, %.1f of it in the insert (insert %.1f, hole %.1f deep)"
                    % (bn, L, (L or 0) - reach, INSERT_LEN, INSERT_DEPTH))
        fh = fan_holes()
        verdict(abs(fh[1][0] - fh[0][0] - 32) < 1e-6 and abs(fh[2][1] - fh[0][1] - 32) < 1e-6,
                "fan bosses on a 32 x 32 pattern centred over the heatsink at x %.1f, y %.2f" % fan_centre())

    # ---- 7. labels ----
    out("\nFIT CHECK 7: labels on the lid")
    bad = []
    holes = lid_top_holes()
    for i, a in enumerate(LABEL_BOXES):
        if a[0] == "logo frame":
            continue
        for b in LABEL_BOXES[i + 1:] + holes:
            if b[0] == "logo frame" and a[0] in ("SUPERNOVA", "OCEAN LIVE"):
                continue
            if a[1] < b[3] + 0.8 and b[1] < a[3] + 0.8 and a[2] < b[4] + 0.8 and b[2] < a[4] + 0.8:
                bad.append((a[0], b[0]))
        if a[1] < XL_OUT + 1.5 or a[3] > XR_OUT - 1.5 or a[2] < YR_OUT + 1.5 or a[4] > YF_OUT - 1.5:
            bad.append((a[0], "lid edge"))
    for b in holes:
        f = [q for q in LABEL_BOXES if q[0] == "logo frame"][0]
        if f[1] < b[3] and b[1] < f[3] and f[2] < b[4] and b[2] < f[4]:
            bad.append(("logo frame", b[0]))
    verdict(not bad, "%d labels, none overlaps another label, a hole or the lid edge%s" % (len(LABEL_BOXES) - 1, (": " + str(bad)) if bad else ""))
    stroke = sb.text_cs("I", 3.4).bounds()
    verdict(stroke[2] - stroke[0] >= 0.8, "thinnest text stroke %.2f mm (smallest capitals 3.4; need 0.8)" % (stroke[2] - stroke[0]))
    iv = inlay.volume()
    verdict(iv > 10 and (inlay - lid_full).volume() < 0.01, "inlay is %.0f mm3, %.1f deep, all of it inside the lid top" % (iv, INLAY_DEPTH))

    # ---- printability: flat bridges ----
    out("\nFIT CHECK 8a: flat bridges the printer has to span without support (limit %.0f, an estimate, not tested in PA6-GF)" % BRIDGE_MAX)
    def flat(o):
        return (o[1] - o[0]) - 2 * max(0.0, ((o[1] - o[0]) - (BRIDGE_MAX - 1.0)) / 2)
    bridges = [("12 V opening top", flat(mf_open())), ("USB-C opening top", flat(usb_open())), ("car harness opening top", flat(gh_open())),
               ("car USB-C opening top", flat(car_usb_open())), ("CarPlay USB-A opening top", flat(usba_open())),
               ("tie bar underside", CLEAT_L - 4.0), ("card screw recess floor (one sacrificial layer)", CARD_CBORE[0]),
               ("vent slot top", VENT_W), ("SMA hole top (round%s)" % (", flat if D" if SMA_DFLAT else ""), 4.0 if SMA_DFLAT else 0.0),
               ("expansion port (open to the wall top)", 0.0), ("joint insert and screw holes (round, lying sideways)", 0.0)]
    verdict(all(w <= BRIDGE_MAX for _n, w in bridges), "; ".join("%s %.1f" % b for b in bridges))
    if TPU_GROMMETS:
        for gname, g in (("tap", make_grommet("left", TAP_EXIT_Y, 3.0)), ("GNSS", make_grommet("right", GNSS_EXIT_Y, 2.5))):
            out("        TPU grommet %s: squeezed by %.1f mm3 in the base slot and %.1f mm3 under the lid (meant: 0.1 per side, 0.3 on top)"
                % (gname, (g ^ base).volume(), (g ^ lid_full).volume()))

    # ---- 9. expansion port, cover, extension section ----
    out("\nFIT CHECK 9: expansion port, its cover, and the extension section")
    pcb = model["Nova Core PCB"].solid
    g = pcb.min_gap(cover, 6.0)
    ovc = (cover ^ base).volume() + (cover ^ lid_full).volume()
    gb, gl = cover.min_gap(base, 3.0), cover.min_gap(lid_full, 3.0)
    verdict(ovc < 0.01 and 0.1 <= gb <= 0.25 and gl <= 0.15 and g >= 1.0,
            "port cover: overlap with base and lid %.3f mm3; play to the base %.2f; %.2f under the lid; gold fingers to the cover %.2f (need 1.0)"
            % (ovc, gb, gl, g))
    # The assembly move (README step 4): the board comes down flat, SET_BACK toward the rear, then slides forward.
    # Checked with everything that is on the board at that moment, not just the bare PCB: once as in step 4
    # (module, cooling, modem; no video card yet) and once with the video card already on (taking the board out
    # and putting it back later, without unplugging the board-to-board connector). No cable plugs, cover out.
    lifts = (0.0, 1.0, 2.0, 3.0, 4.0, 6.0, 8.0, 10.0, 13.0, 16.0, 20.0, 26.0)
    for sname, with_card in (("board with module, cooling and modem (step 4)", False), ("the same with the video card already on", True)):
        stack = sb.union([p.solid for p in sb.make_board_model(plugs=False, card=with_card, cooling=COOLING).values()])
        def path_overlap(dy):
            # down flat at dy toward the rear (model +Y is report -y), then forward in 0.25 steps to the seat
            v = sum((stack.translate((0, dy, dz)) ^ base).volume() for dz in lifts)
            return v + sum((stack.translate((0, dy * k / 6.0, 0)) ^ base).volume() for k in range(6))
        free = [d / 10.0 for d in range(0, 31) if path_overlap(d / 10.0) < 0.01]
        v = path_overlap(SET_BACK)
        lo, hi = (min(free), max(free)) if free else (float("nan"), float("nan"))
        verdict(v < 0.01 and free and lo <= SET_BACK - 0.3 and hi >= SET_BACK + 0.3,
                "%s, set down %.1f toward the rear, then slid forward: overlap with the base on the way %.3f mm3; "
                "the move works from %.1f to %.1f back (need %.1f with 0.3 either way)" % (sname, SET_BACK, v, lo, hi, SET_BACK))
    cv_print = cover.rotate((180, 0, 0))
    a_down, a_bad, _spots = flat_overhang(cv_print)
    verdict(a_bad < 0.5, "port cover printed top edge down: %.1f mm2 of flat overhang off the bed" % a_bad)

    xm = addon_model()
    xm["board screw heads M3 (6)"] = model["board screw heads M3 (6)"]
    cover_x = make_port_cover(-EXT_LEN)
    out("  With an add-on board of the largest proposed size (%.0f x %.0f) on the tongue, in one extension section:" % (sb.ADDON_W, ADDON_LEN))
    addon_name = [n for n in xm if n.startswith("add-on board")][0]
    allow_x = dict(allow)
    allow_x[(addon_name, "ext base")] = (0.0, 0.01, "sits on the four add-on standoffs")
    new = {k: v for k, v in xm.items() if k not in model or k == "Nova Core PCB"}
    okx, rows_x = sb.fit_check(new, {"base": base, "lid": lid_full, "ext base": ext_base, "ext lid": ext_lid, "cover": cover_x},
                               {**min_gap, ("part", "ext lid"): LID_CLEAR, ("pcb", "ext lid"): LID_CLEAR, ("bought", "ext lid"): LID_CLEAR,
                                ("under", "ext base"): 1.0},
                               allow_x, out=lambda t: out("  " + t), quiet_ok=True)
    ok = ok and okx
    out("    %d pairs checked, %d failed" % (len(rows_x), sum(not r["ok"] for r in rows_x)))
    gs = xm[addon_name].solid.min_gap(FEATURES["add-on standoffs (4)"], 3.0)
    verdict(gs < 0.01, "add-on board rests on its four standoffs: gap %.2f (nominal 0)" % gs)
    fl = FEATURES["extension lid lip and rib"]
    gf = min(p.solid.min_gap(fl, 6.0) for n, p in xm.items() if n.startswith("add-on") or n.startswith("expansion"))
    verdict(gf >= LID_CLEAR, "extension lid lip and rib to the add-on board and its tallest parts: %.2f (need %.1f)" % (gf, LID_CLEAR))
    for sname, sbody in sma_bodies(-EXT_LEN).items():
        worst = min(((p.solid.min_gap(sbody, 6.0), n) for n, p in xm.items()), key=lambda q: q[0])
        clash = sum((p.solid ^ sbody).volume() for p in xm.values())
        verdict(clash < 0.01 and worst[0] >= 0.5, "extension %-17s closest: %s at %.2f (need 0.5)" % (sname, worst[1], worst[0]))
    # the two shells against the case and against each other
    pairs = [("extension base", ext_base, "base", base), ("extension lid", ext_lid, "lid", lid_full),
             ("extension base", ext_base, "lid", lid_full), ("extension lid", ext_lid, "base", base),
             ("extension base", ext_base, "extension lid", ext_lid)]
    ovs = [(a ^ b).volume() for (_n, a, _m, b) in pairs]
    verdict(max(ovs) < 0.01, "extension section against the case and its own lid: largest overlap %.3f mm3" % max(ovs))
    g1, g2 = ext_base.min_gap(base, 3.0), ext_lid.min_gap(lid_full, 3.0)
    verdict(g1 < 0.01 and g2 < 0.01, "extension base butts against the case's rear wall (gap %.2f) and its lid against the case lid (gap %.2f)" % (g1, g2))
    nxt = ext_base.translate((0, EXT_LEN, 0))          # a second section behind the first
    ov2, g3 = (nxt ^ ext_base).volume(), nxt.min_gap(ext_base, 3.0)
    ov3 = (ext_lid.translate((0, EXT_LEN, 0)) ^ ext_lid).volume() + (ext_lid.translate((0, EXT_LEN, 0)) ^ ext_base).volume()
    verdict(ov2 < 0.01 and ov3 < 0.01 and g3 < 0.01, "a second section bolts onto the first the same way: overlap %.3f mm3, gap %.2f" % (ov2 + ov3, g3))
    ovc2 = (cover_x ^ ext_base).volume() + (cover_x ^ ext_lid).volume()
    gb2 = cover_x.min_gap(ext_base, 3.0)
    verdict(ovc2 < 0.01 and 0.1 <= gb2 <= 0.25, "the same port cover closes the section's rear wall: overlap %.3f mm3, play %.2f" % (ovc2, gb2))
    # joint screws: a 3.0 rod along each screw axis must pass the lug and end inside the insert hole; room for the hex key behind the head
    engage = JOIN_SCREW_LEN - JOIN_LUG_L
    bad_rod, bad_key = 0.0, 0.0
    for k, front in enumerate((base, ext_base)):       # joint 1: case + section; joint 2: section + next section
        dy = -k * EXT_LEN
        rear = ext_base.translate((0, k * EXT_LEN, 0))
        for side in "LR":
            for z in JOIN_Z:
                rod = CY(join_xc(side), YR_OUT + dy - JOIN_LUG_L, YR_OUT + dy + engage, z, 3.0)
                head = CY(join_xc(side), YR_OUT + dy - JOIN_LUG_L - JOIN_KEY_ROOM, YR_OUT + dy - JOIN_LUG_L - 0.01, z, 5.6)
                bad_rod += (rod ^ front).volume() + (rod ^ rear).volume()
                bad_key += (head ^ rear).volume() + (head ^ front).volume()
    verdict(bad_rod < 0.01 and 4.5 <= engage <= INSERT_LEN, "joint: 4 x M3 x %.0f through %.1f lugs into the inserts, %.1f of thread (insert %.1f long); screw paths clear (%.3f mm3)"
            % (JOIN_SCREW_LEN, JOIN_LUG_L, engage, INSERT_LEN, bad_rod))
    verdict(bad_key < 0.01, "joint: %.0f mm free behind each screw head for a hex key (%.3f mm3 in the way)" % (JOIN_KEY_ROOM, bad_key))
    cnt = [(n, len(q.decompose())) for n, q in (("port cover", cover), ("extension base", ext_base), ("extension lid", ext_lid))]
    verdict(all(c == 1 for _n, c in cnt), "each new printed part is one piece: " + ", ".join("%s %d" % q for q in cnt))
    el_print = ext_lid.rotate((180, 0, 0))
    bad_oh = [(n, flat_overhang(q)[1]) for n, q in (("extension base", ext_base), ("extension lid", el_print))]
    verdict(all(a < 0.5 for _n, a in bad_oh), "flat overhangs wider than a %.0f mm bridge, as printed: %s"
            % (BRIDGE_MAX, ", ".join("%s %.1f mm2" % q for q in bad_oh)))
    n_ext = len(rear_vents()) + len(ext_side_vents())
    verdict(vent_area(n_ext) >= VENT_AREA_MIN, "extension exhaust: %d slots in its rear wall + %d in its side walls = %.0f mm2 (need %.0f)"
            % (len(rear_vents()), len(ext_side_vents()), vent_area(n_ext), VENT_AREA_MIN))
    out("        the case's own rear slots and the open port then blow into the bay; the bay's slots are the way out")

    # ---- 8. build volume ----
    out("\nFIT CHECK 10: build volume %.0f x %.0f x %.0f, %.0f margin, each part in its print orientation" % (PLATE + (PLATE_MARGIN,)))
    printed = [("base (open side up)", base), ("lid (top face down)", lid_print)]
    if FAN_BRIDGE:
        bridge_print = bridge.rotate((180, 0, 0))
        printed.append(("%s (top face down)" % ("fan holder" if DIRECT else "fan bridge"), bridge_print))
    printed += [("port cover (top edge down)", cv_print), ("extension base (open side up)", ext_base),
                ("extension lid (top face down)", el_print)]
    for pname, p in printed:
        fits, size = sb.fits_build_volume(p, PLATE, PLATE_MARGIN)
        verdict(fits, "%-28s %.1f x %.1f x %.1f" % ((pname,) + size))
    two = (bb[3] - bb[0]) + (lb[3] - lb[0]) + 5 + 2 * PLATE_MARGIN
    out("        base and lid side by side would need %.0f mm: they go on two plates" % two)

    # ---- board problems that no case can fix ----
    out("\nKnown board problems (reported, not counted in the result):")
    for text, ovp, gap in sb.known_board_conflicts(model):
        out("  %-62s overlap %6.2f mm3, gap %.2f  %s" % (text, ovp, gap, "CONFLICT" if ovp > 0.01 else "ok"))
    heads = model["card screw heads under the cards (6)"].solid
    gmin = min(p.solid.min_gap(heads, 5.0) for n, p in model.items() if p.kind == "part" and p.ztop <= sb.CARD_Z0 and n != "DF40 board-to-board pair")
    out("  %-62s gap %.2f (to the 1.6 blanket; real parts there are 1.2 to 1.3)" % ("card screw heads to the Nova Core parts below them", gmin))

    out("\nSmallest clearances found (printed parts to board stack):")
    for r in sb.smallest_gaps([r for r in rows if not r["why"]], 10):
        out("  %.2f  %s  to  %s" % (r["gap"], r["part"], r["shell"]))
    out("Smallest clearances with an add-on board in an extension section:")
    for r in sb.smallest_gaps([r for r in rows_x if not r["why"]], 6):
        out("  %.2f  %s  to  %s" % (r["gap"], r["part"], r["shell"]))

    out("\nFIT: %s" % ("PASS" if ok else "FAIL"))

    # ================= files =================
    def path(name):
        return os.path.join(HERE, name)

    def stl(name):
        return path("supernova-%s-%s.stl" % (TAG, name))

    def png(name):
        return path(("preview-%s.png" % name) if PROD else ("preview-%s-%s.png" % (TAG, name)))

    sb.write_stl(base, stl("base"))
    lp = sb.place(lid_print, 0, 0)
    (lx0, ly0, lz0, _a, _b, _c) = lid_print.bounding_box()
    ip = inlay_print.translate((-lx0, -ly0, -lz0))       # same move as the lid: they share one origin
    sb.write_stl(lp, stl("lid"))
    if INLAY_LABELS:
        sb.write_stl(ip, stl("lid-inlay"))
    core_d, card_d = make_dummies()
    core_d = sb.place(core_d, 0, 0)
    card_d = sb.place(card_d, 0, 0)
    sb.write_stl(core_d, path("supernova-test-fit-core.stl") if PROD else stl("test-fit-core"))
    if PROD:                    # the card dummy does not depend on material or cooling: one file is enough
        sb.write_stl(card_d, path("supernova-test-fit-card.stl"))

    sb.write_stl(sb.place(cv_print, 0, 0), stl("port-cover"))
    sb.write_stl(sb.place(ext_base, 0, 0), stl("ext-base"))
    sb.write_stl(sb.place(el_print, 0, 0), stl("ext-lid"))

    small = [("port-cover", cv_print)]      # (name, solid in print orientation)
    if FAN_BRIDGE:
        bname = "fan-holder" if DIRECT else "fan-bridge"
        small.append((bname, bridge_print))
        sb.write_stl(sb.place(bridge_print, 0, 0), stl(bname))
    tpu = []
    if TPU_GROMMETS:
        gt = make_grommet("left", TAP_EXIT_Y, 3.0).rotate((0, -90, 0))     # flange on the bed, neck up
        gg = make_grommet("right", GNSS_EXIT_Y, 2.5).rotate((0, 90, 0))
        tpu += [("tpu-grommet-tap", gt), ("tpu-grommet-gnss", gg)]
    if TPU_DIP_PLUG:
        tpu.append(("tpu-dip-plug", make_dip_plug()))
    if TPU_FEET:
        tpu += [("tpu-foot-%d" % i, make_foot()) for i in range(1, 5)]
    for n, s in tpu:            # TPU parts do not depend on the case material or the cooling: written by the production run only
        if PROD:
            sb.write_stl(sb.place(s, 0, 0), stl(n))

    # ---- one 3MF, five 256 x 256 plates side by side (plate n starts at x = (n - 1) * 280) ----
    # plate 1: base. plate 2: lid + inlay. plate 3: test dummies (PLA). plate 4: extension base + extension lid.
    # plate 5: port cover + fan bridge (final material) and the TPU parts (cool chamber). The 204 mm board (second
    # video card) left no room beside the base for the small parts.
    P = 280.0
    objs = [("base", sb.place(base, 5, 5))]
    y = 10
    for n, s in small:
        s = sb.place(s, 4 * P + 10, y)
        objs.append((n, s))
        y = s.bounding_box()[4] + 8
    objs.append(("lid", sb.place(lid_print, P + 5, 5)))
    if INLAY_LABELS:
        objs.append(("lid-inlay (second colour)", inlay_print.translate((P + 5 - lx0, 5 - ly0, -lz0))))
    objs.append(("test-fit-core", sb.place(core_d, 2 * P + 10, 10)))
    objs.append(("test-fit-card", sb.place(card_d, 2 * P + 10, 185)))
    x = 4 * P + 130
    y = 10
    for n, s in tpu:
        s = sb.place(s, x, y)
        objs.append((n, s))
        y = s.bounding_box()[4] + 6
    eb_p = sb.place(ext_base, 3 * P + 5, 5)
    objs.append(("ext-base", eb_p))
    objs.append(("ext-lid", sb.place(el_print, 3 * P + 5, eb_p.bounding_box()[4] + 4)))
    plate_ok = True
    for n, s in objs:
        b = s.bounding_box()
        k = int(b[0] // P)
        inside = (b[0] - k * P >= PLATE_MARGIN - 1e-6 and b[3] - k * P <= PLATE[0] - PLATE_MARGIN and
                  b[1] >= PLATE_MARGIN - 1e-6 and b[4] <= PLATE[1] - PLATE_MARGIN and b[5] <= PLATE[2] and b[2] > -1e-6)
        if not inside:
            out("  OFF THE PLATE: %s  %s" % (n, str(tuple(round(v, 1) for v in b))))
        plate_ok = plate_ok and inside
    for i, (n, s) in enumerate(objs):
        for n2, s2 in objs[i + 1:]:
            if "inlay" in n + n2:
                continue
            a, b = s.bounding_box(), s2.bounding_box()
            if a[0] < b[3] + 3 and b[0] < a[3] + 3 and a[1] < b[4] + 3 and b[1] < a[4] + 3:
                out("  TOO CLOSE ON THE PLATE: %s and %s" % (n, n2))
                plate_ok = False
    out("3MF plates: %d objects on 5 plates of 256 x 256: %s" % (len(objs), "OK" if plate_ok else "FAIL"))
    ok = ok and plate_ok
    sb.write_3mf(objs, path("supernova-%s-all.3mf" % TAG))

    # ================= previews =================
    if "--no-previews" not in sys.argv and not PROD:
        previews_variant(base, lid, inlay, bridge, cover, model, png)
    elif "--no-previews" not in sys.argv:
        BASE_C, LID_C, INLAY_C, TPU_C, COVER_C, EXT_C = "#7d848d", "#959ca5", "#00b4c8", "#e8a33d", "#c9b458", "#6b7a8f"
        seen = {k: v for k, v in model.items() if "blanket" not in k and "3.0 max" not in k and "zone" not in k}
        board = sb.model_render_list(seen, skip_kinds=("cable",))
        board_in = sb.model_render_list({k: v for k, v in seen.items() if v.kind not in ("cable", "plug")})
        lift = 38.0
        sb.render([(base, BASE_C)] + board_in + [(lid.translate((0, 0, lift)), LID_C), (inlay.translate((0, 0, lift)), INLAY_C)]
                  + ([(bridge.translate((0, 0, lift + 14)), LID_C)] if bridge else []),
                  path("preview-exploded.png"), 24, -58, "SuperNova printed case, exploded (blue-green = inlaid labels)")
        sb.render([(base, "#d9d4c7")] + board, path("preview-base-with-board.png"), 48, -62,
                  "Base with the board stack (red = mated plugs, grey-blue = bought metal parts)")
        sb.render([(lid_print, "#d9d4c7")], path("preview-lid-inside.png"), 52, -115,
                  "Lid as printed, inside up: lip, window rim, card bosses, DIP guide, antenna pads")
        sb.render([(base, BASE_C), (lid, LID_C), (inlay, INLAY_C)] + sb.model_render_list(
            {k: v for k, v in model.items() if v.kind == "plug" or k.startswith("heatsink")}),
                  path("preview-connector-end.png"), 14, -74, "Connector end: 12 V, USB-C service, car harness, car USB-C, CarPlay USB-A (red = plugs)")
        extra = []
        if TPU_GROMMETS:
            extra = [(make_grommet("left", TAP_EXIT_Y, 3.0), TPU_C), (make_grommet("right", GNSS_EXIT_Y, 2.5), TPU_C)]
        extra.append((cover, COVER_C))
        sb.render([(base, BASE_C), (lid, LID_C), (inlay, INLAY_C)] + extra + sb.model_render_list(
            {k: v for k, v in model.items() if k.startswith("heatsink") or k.startswith("HSD") and "cable" not in k}),
                  path("preview-top-with-heatsink.png"), 62, -70, "Closed case from above: heatsink in its window, labels, HSD connectors on the right")
        sb.render([(base, BASE_C), (lid, LID_C), (inlay, INLAY_C)] + sb.model_render_list(
            {k: v for k, v in model.items() if k.startswith("HSD") or k.startswith("heatsink")}),
                  path("preview-hsd-side.png"), 16, 12, "HSD side: both connectors pass through slots in the wall (red = cable plugs)")
        if bridge:
            sb.render([(base, BASE_C), (lid, LID_C), (inlay, INLAY_C), (bridge, "#8a929c"), (fan_solid(), "#222222")]
                      + sb.model_render_list({k: v for k, v in model.items() if k.startswith("heatsink")}),
                      path("preview-fan-bridge.png"), 26, -40, "Fallback: fan bridge and 40 mm fan over the heatsink")
        sb.render([(core_d, "#2e7d32"), (card_d.translate((150, 0, 0)), "#1b5e20")], path("preview-test-fit-boards.png"), 45, -65,
                  "Test-fit dummies: Nova Core with part blocks and heatsink outline, video card")
        sb.render([(base.rotate((180, 0, 0)), BASE_C)], path("preview-underside.png"), 50, -60, "Underside: foam strip outlines, ears, tie bars")
        # expansion port and extension section
        tongue = [(pcb, sb.PART_COLOURS["pcb"])]
        sb.render([(base, BASE_C), (lid, LID_C), (inlay, INLAY_C), (cover.translate((0, 14, 16)), COVER_C)] + tongue,
                  path("preview-expansion-port.png"), 22, 62,
                  "Rear wall: expansion port with the gold-finger tongue; the blanking cover (yellow) drops in before the lid")
        sb.render([(cv_print, COVER_C)], path("preview-port-cover.png"), 35, -60, "Port cover as printed, top edge down: outer flange, web, inner bar and legs")
        addon = sb.model_render_list({k: v for k, v in xm.items() if (k.startswith("add-on") or k.startswith("expansion")) and "parts" not in k})
        sb.render([(base, BASE_C), (ext_base, EXT_C)] + board_in + addon + [(cover_x, COVER_C)],
                  path("preview-extension-open.png"), 46, 118,
                  "Extension section bolted to the rear wall, lids off: add-on board (proposed 126 x 100) on the tongue, cover at the new end")
        sb.render([(base, BASE_C), (lid, LID_C), (inlay, INLAY_C), (ext_base, EXT_C), (ext_lid, "#8492a6"), (cover_x, COVER_C)]
                  + sb.model_render_list({k: v for k, v in model.items() if k.startswith("heatsink")}),
                  path("preview-extension-closed.png"), 34, 128, "Case with one extension section, closed. A second section bolts onto the same rear face")
        sb.render([(ext_base, EXT_C), (el_print.translate((0, -(EXT_LEN + 12), 0)), "#8492a6")],
                  path("preview-extension-parts.png"), 50, 120, "Extension section as printed: base (open side up) and lid (top face down)")
    return ok


if __name__ == "__main__":
    raise SystemExit(0 if main() else 1)
