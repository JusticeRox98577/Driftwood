"""SuperNova board stack: a simple 3D model of everything that goes inside the case,
plus a fit check that any enclosure script can reuse.

What is modelled (as plain boxes and cylinders, with MAXIMUM heights, not nominal):
  - Nova Core board (204 x 156 x 1.6, 126 wide before the second video card) with the USB-C notch, the six M3 holes and the
    expansion tongue (gold fingers, 1.5 mm proud of the top edge, a notch each side, key slot)
  - every Nova Core part taller than about 1.6 mm, and one 1.6 mm "blanket" for the rest
  - the SMARC compute module, its 82 x 42 x 3 spreader plate and the finned heatsink
    (plate and heatsink are BOUGHT parts, never printed). Or, with cooling="direct40" (PLA test prints):
    no plate, a 40 x 40 x 20 heatsink stuck on the RK3568 with tape, centred on SINK40_CENTRE (NOT measured)
  - the M.2 modem card
  - the video card at its exact position, with its parts on both sides, and the same card again at its second
    position J13 (78 to the right, 70 toward the rear: CARD2_OFFSET), for the driver display
  - the mated plugs with room for their cables: Micro-Fit (12 V), JST GH (car harness),
    USB-C (service), two HSD plugs per card, a tap lead plug per card, the fan lead plug, and the U.FL antenna plugs
  - only when asked for (expansion=True): the socket of an add-on board mated on the
    expansion tongue, and the first part of that add-on board

It is used by supernova_plastic.py (printed case) and by the aluminium case script.
Run "python3 supernova_board.py" to print the part list and the known board problems.
Needs manifold3d and numpy; matplotlib only for text and previews.

COORDINATES. Read this first.
  Report frame (all numbers in the tables below, same as the KiCad files and the reports):
      x = distance from the Nova Core LEFT edge            (0 .. 204)
      y = distance from the Nova Core TOP edge, growing toward the connector edge (0 .. 156)
      z = height above the Nova Core TOP surface (board underside is z = -1.6)
      The connector edge (12 V, USB-C, car harness) is y = 156. Card 2's HSD plugs leave at x > 204; card 1's
      HSD plugs are now over the board (x 125 .. 158) and their cables run to the right wall.
  Model frame (the solids this file returns, and what goes into STL files):
      X = x,   Y = 156 - y,   Z = z
      The y axis is flipped on purpose. KiCad's y points down the page, and a solid built
      straight from (x, y, z) would be a MIRROR IMAGE of the real board. With Y = 156 - y the
      model is right-handed and looks like the KiCad top view when seen from above.
  The helpers B(), C(), RB(), CX(), CY() take report-frame numbers and do the flip for you.
  If you place something by hand in the model frame, use yr(y).

Where the numbers come from: nova-core.kicad_pcb and video-card.kicad_pcb (positions,
measured), datasheets (heights), and some estimates. Each table says which. The research
notes behind them were written on 2026-11-29. "est." means nobody has measured it yet.
All sizes in mm.
"""
import math
import zipfile
from xml.sax.saxutils import quoteattr

import numpy as np
from manifold3d import CrossSection, FillRule, JoinType, Manifold, OpType

SEG = 48  # circle segments. Circles are inscribed polygons: a hole comes out up to 0.2 % small.

# =====================================================================================
# 1. Numbers (report frame)
# =====================================================================================

# ---- Nova Core board (measured from nova-core.kicad_pcb, Edge.Cuts) ----
BOARD_W, BOARD_H, BOARD_T = 204.0, 156.0, 1.6     # 126 wide until the second video card J13 (2026-12-02)
BOARD_R = 3.0                                   # corner radius
USB_NOTCH = (34.25, 154.0, 47.75, 156.0)        # x0, y0, x1, y1: cut into the connector edge
CAR_NOTCH = (126.25, 154.0, 139.75, 156.0)      # the same cut for J1301, the car USB-C device port (2026-12-02)
M3_HOLES = {"MH1": (4.0, 4.0), "MH4": (60.5, 4.0), "MH3": (4.0, 152.0), "MH2": (122.0, 152.0),
            "MH5": (200.0, 26.0), "MH6": (200.0, 152.0)}   # MH5/MH6 hold the part added for card 2 (tools/layout.py HOLES)
M3_HOLE_D = 3.2                                 # drill; 6.4 pad. There is NO hole top-right.

# ---- expansion connector: gold fingers on a tongue of the top edge (measured from Edge.Cuts, 2026-11-30) ----
# PCI Express x4 SHAPE (2 x 32 contacts, 1.0 pitch). THE PINOUT IS NOT PCI EXPRESS. See hw/README.md.
EXP_TONGUE = (15.85, 50.15)                     # tongue sides (34.3 wide)
EXP_TIP_Y = -1.5                                # tongue tip: 1.5 past the top edge. The 0.5 tip chamfers are not modelled
EXP_NOTCHES = ((12.35, 15.85), (50.15, 53.65))  # a notch each side of the tongue, for the socket's end walls
EXP_NOTCH_Y = 7.4                               # notches reach this far in (0.5 corner radii not modelled)
EXP_KEY = (37.05, 38.95, 6.9)                   # key slot x0, x1 and how far in it reaches (round end)
EXP_FREE_Y = 7.8                                # no part on the board between the notches before this line
# Mated socket of an add-on board: Samtec PCIE-064-02-F-D-EMS2 (edge mount). Housing 39.00 long, 7.30 thick,
# 11.05 deep: Samtec catalog page F-226, read 2026-11-30. NOT confirmed: that the tongue goes in 8.4 (so the
# socket mouth is at y 6.9), and that the housing is centred on the board's mid-plane.
EXP_SOCKET = (13.5, 6.9 - 11.05, 52.5, 6.9, -BOARD_T / 2 - 3.65, -BOARD_T / 2 + 3.65)   # x0, y0, x1, y1, z0, z1
EXP_TAILS = (13.5, -7.2, 52.5, EXP_SOCKET[1], -BOARD_T - 1.2, 1.2)   # its solder tails on both faces of the add-on (est.)
# Add-on board, as far as a case must know it. The board lies in the plane of the Nova Core (top at z 0, 1.6 thick).
ADDON_NECK = (13.5, 52.5)                       # the add-on is only this wide where it carries the socket ...
ADDON_BODY_Y = -6.0                             # ... and may be full width (0 .. 204) from here on, away from the Nova Core
ADDON_W = BOARD_W

# Parts on the Nova Core taller than 1.6 mm: (name, x0, y0, x1, y1, max height).
# Positions are the body outlines from the PCB (measured). Heights: datasheet or library
# model, max values. "est." marks a height that comes from memory.
CORE_PARTS = [
    ("J1 Micro-Fit 12V header", 12.675, 147.475, 25.325, 157.385, 10.29),  # mated height (Molex). Overhangs the edge by 1.385
    ("C104 220uF can",          13.35, 127.85, 21.65, 136.15, 10.5),       # 8 x 10 can; 10.5 max is est.
    ("J1101 fan header",        93.65,  51.625, 98.65,  59.575, 6.6),       # JST B2B-PH-SM4-TB, 6.6 per the LCSC listing (JST drawing not read)
    ("L101 5V inductor",        15.70,  75.984, 28.30,  88.484, 6.5),      # Bourns SRP1265A 6.2 +/-0.3
    ("J2 car harness GH header", 61.25, 149.40, 78.25, 153.45, 4.35),      # JST GH, mated height
    ("J4 SMARC connector",       2.55,  57.25, 91.45,  66.50, 4.3),        # 88.9 over ears, SMARC 2.1.1
    ("L104 inductor",           38.50, 122.82, 43.50, 127.82, 4.0),
    ("J5 USB-C receptacle",     36.53, 146.95, 45.47, 154.25, 3.31),       # est. (HRO drawing from memory)
    ("J1302 USB-A CarPlay port", 141.20, 141.25, 155.80, 155.55, 7.0),     # XKB U231-091N-4BLRA00-S; 7.0 is est. (no drawing read)
    ("U1305 DWM3001C UWB module", 166.88, 128.35, 186.12, 155.55, 3.4),   # module outline from the footprint; 3.4 is est.
    ("J1301 USB-C car port",   128.48, 146.90, 137.52, 154.30, 3.31),      # same HRO part as J5
    ("J6 M.2 socket",           94.20,   3.50, 116.80, 13.60, 3.2),        # LOTES 3.0 +/-0.2
    ("D101 TVS",                 2.90,  84.716,  9.10, 91.816, 2.62),
    ("D103 diode",              30.40,  93.333, 36.60, 100.433, 2.62),
    ("D104 TVS",                30.45, 134.40, 37.55, 140.60, 2.62),
    ("D105 diode",              27.70, 130.00, 32.30, 133.00, 2.5),
    ("D106 diode",              95.45,  61.25, 100.05, 64.25, 2.5),
    ("Q1 DPAK",                  3.25, 119.486,  9.75, 129.406, 2.4),
    ("C701 tantalum",           88.75,   4.60, 92.25,   7.40, 2.1),
    ("L102 inductor",           38.00,  98.33, 42.00, 102.33, 2.0),
    ("L103 inductor",           99.50,  68.17, 103.50, 72.17, 2.0),
    ("F1101 fan PTC 1206",     104.60,  60.70, 106.40, 64.30, 1.9),        # LUTE 1206L020/60NR; LCSC lists 1.5 and 1.9, the larger taken
    ("C101 1206",               16.40, 137.70, 19.60, 139.30, 1.8),
    ("C102 1206",               22.15, 137.70, 25.35, 139.30, 1.8),
    ("C108 1206",               21.40, 107.45, 24.60, 109.05, 1.8),
    ("C109 1206",               19.15,  93.45, 22.35,  95.05, 1.8),
    ("C128 1206",               89.90,  76.20, 93.10,  77.80, 1.8),
    ("U301 SOIC-14",            64.175, 99.24, 72.825, 103.14, 1.75),
    ("U303 SOIC-14",            73.675, 99.24, 82.325, 103.14, 1.75),
    ("U305 SOIC-14",            83.175, 99.24, 91.825, 103.14, 1.75),
    ("U307 SOIC-14",            92.675, 99.24, 101.325, 103.14, 1.75),
    ("U302 SOIC-8",             66.05, 119.92, 70.95, 123.82, 1.75),
    ("U304 SOIC-8",             75.55, 119.92, 80.45, 123.82, 1.75),
    ("U306 SOIC-8",             85.05, 119.92, 89.95, 123.82, 1.75),
    ("U308 SOIC-8",             94.55, 119.92, 99.45, 123.82, 1.75),
    ("U1307 SOIC-8",           169.00, 116.45, 173.00, 121.55, 1.75),
    ("U101 5V regulator",       20.05,  98.74, 23.95, 103.64, 1.7),
    ("U104 regulator",          32.05, 122.87, 35.95, 127.77, 1.7),
]
BLANKET_H = 1.6      # every other Nova Core part is 1.6 mm or lower (SIM holders, buttons, chips, passives)
J3_NOT_FITTED = (85.25, 149.40, 102.25, 153.45)   # second GH header: not fitted on SuperNova, no opening needed

# Through-hole pins and solder UNDER the Nova Core: (name, x0, y0, x1, y1, depth below the board).
# ASSUMED, nobody has measured them. All other parts are surface-mount (nothing under the board).
UNDER_PARTS = [
    ("J1 Micro-Fit pegs and pins (under)", 10.4, 141.2, 27.6, 153.7, 2.5),
    ("J5 USB-C shell legs (under)",        36.1, 145.8, 45.9, 152.5, 1.5),
    ("J1301 USB-C shell legs (under)",    128.1, 146.9, 137.9, 152.3, 1.5),
    ("J1302 USB-A shell legs (under)",    141.4, 142.4, 155.6, 143.9, 1.5),
]

# ---- SMARC module (Geniatech SOM-3568-SMARC, 82 x 50) ----
MODULE = (6.0, 11.87, 88.0, 61.87)        # outline on the Nova Core (measured from the J4 footprint)
MODULE_Z0, MODULE_T = 1.5, 1.2            # underside 1.5 above the board (nut height); PCB 1.2 (SMARC typ., not confirmed by Geniatech)
MODULE_PARTS_MAX = 3.0                    # tallest allowed part on a SMARC module top (SMARC 2.1.1 s.5.5): top at z 5.7
MODULE_HOLES = [(10.0, 15.87), (84.0, 15.87), (10.0, 49.87), (84.0, 49.87)]   # M2.5, 74 x 34 pattern
MODULE_UFL = [(15.3, 13.9), (19.9, 13.9)]  # Wi-Fi / Bluetooth antenna sockets, read off a photo, +/-1 mm
SOC_CENTRE = (57.7, 31.5)                  # RK3568, read off a photo, +/-1 mm

# ---- cooling parts: BOUGHT, not printed ----
PLATE = (6.0, 11.87, 88.0, 53.87)         # SMARC-standard heat spreader 82 x 42 x 3, aligned to the module's antenna edge
PLATE_Z0, PLATE_T = 5.7, 3.0              # underside 3.0 above the module PCB top (2.7 + 3.0), top at 8.7
HEATSINK_L, HEATSINK_W, HEATSINK_H = 62.0, 40.0, 20.0   # finned sink, centred on the plate (63.2 x 42 is the largest that clears the corner screws)
PLATE_SCREW_HEAD = (5.0, 2.2)             # M2.5 pan head on the plate corners: diameter, height (max)

# ---- cooling for the PLA test prints ("direct40", 2026-12-01): NO plate. One 40 x 40 x 20 finned heatsink stuck
# straight on the RK3568 with thermal adhesive tape, and a 40 x 40 x 10 fan over its fins (the fan is held by the case,
# not by the heatsink: see supernova_plastic.py). Owner's part: Jienk 4-pack, Amazon B09M65L7Y3 (sizes as stated by the
# owner; fin count and base thickness not measured).
SOC_SIDE = 19.0                           # RK3568 package, 19 x 19 (from memory); turned 45 degrees on the module (photo). Same as supernova_aluminium.py
SOC_TOP_NOM, SOC_TOP_TOL = 4.1, 0.3       # chip top above the Nova Core top: 1.5 nut + 1.2 module PCB + 1.4 package (est.). Same as supernova_aluminium.py
# >>> MEASURE THIS ON THE REAL MODULE. <<< Where the centre of the 40 mm heatsink goes (report frame). Today it is the SoC
# centre read off a Geniatech photo (+/-1 mm), i.e. 51.7 from the module's left edge and 19.6 from its antenna edge.
# The PLA case's lid window, fan holder and fan are all drawn around this point: change it and re-run
# "python3 supernova_plastic.py --pla". The window leaves room for a 2 mm error either way (see SOC_POS_TOL there).
SINK40_CENTRE = SOC_CENTRE
SINK40_L, SINK40_W, SINK40_H = 40.0, 40.0, 20.0
SINK40_BASE = 3.5                         # base under the fins: 3 to 4 (est.; the fit check uses the plain block, so only pictures use it)
SINK40_FINS = 10                          # fin count (est., pictures only)
SINK40_FIN_AXIS = "y"                     # fins, and the air channels between them, run front to rear (toward the rear exhaust slots)
SINK40_TAPE = 0.25                        # thermal adhesive tape between chip and heatsink
UNDER_SINK_H = 1.2                        # ASSUMED: no module part under the 40 x 40 footprint stands more than 1.2 above the module PCB
                                          # (the chip is 1.4). Not known: check with a straight edge on the real module.
MODULE_SCREW_HEAD = (5.0, 2.2)            # without the plate the module is held by four M2.5 x 4 pan heads straight on its corner holes
# fan lead in this variant: from the fan down the lid window gap at the heatsink's front-right corner (nearest J1101),
# then low over the module to the plug. Only the run under the lid is here; the drop is added by the case script,
# because its top depends on where the case holds the fan.
FAN40_LEAD_OFF = (0.5, 2.5)               # the drop runs this far outside the heatsink's right and front faces
FAN40_LEAD_Z = (6.0, 9.5)                 # the run under the lid: over the module parts (top at 5.7), to the plug

# ---- M.2 modem (Quectel EM05-G, 30 x 42 card) ----
M2_CARD = (90.5, 8.25, 120.5, 50.25)
M2_Z0, M2_Z1 = 1.25, 4.0                  # underside per the LOTES drawing; top 3.85 est., rounded up
M2_SCREW = (105.5, 50.25, 5.0)            # x, y, top of the screw head (est.)
M2_PLUG_ZONE = (90.5, 36.0, 120.5, 50.25, 5.6)   # where the modem's two small antenna plugs sit (position and height est.)

# ---- antenna sockets on the Nova Core ----
UFL_CORE = {"LTE-M (J8)": (123.0, 87.404), "GNSS (J9)": (123.0, 114.979)}
UFL_PLUG_D, UFL_PLUG_H = 3.4, 2.5         # mated U.FL plug: 2.5 max high (Hirose)
N_COAX = 6                                # antenna leads in a SuperNova: LTE-M, GNSS, modem main, modem diversity, 2 x Wi-Fi/BT

# ---- video card (measured from video-card.kicad_pcb; it is drawn in Nova Core coordinates) ----
CARD = (46.0, 70.0, 118.0, 126.0)         # outline on the Nova Core, 72 x 56, corner radius 3
CARD_Z0, CARD_T = 3.0, 1.6                # 3.0 stack of the Hirose DF40 pair (datasheet); card top at 4.6
CARD_TOP = CARD_Z0 + CARD_T
CARD_HOLES = {"MH1": (49.5, 73.5), "MH2": (49.5, 122.5), "MH3": (114.0, 96.0)}   # M2.5, 2.7 drill, 5.4 pad
CARD_HOLE_D = 2.7
# Parts on the card top over 1.6 mm: (name, x0, y0, x1, y1, max height above the card top)
CARD_PARTS = [
    ("K301 relay",        98.75,  71.5, 105.25,  81.5, 5.58),   # Omron G6K 5.2; library model 5.58 (worst case used)
    ("K303 relay",        98.75,  82.0, 105.25,  92.0, 5.58),
    ("K302 relay",        98.75, 100.5, 105.25, 110.5, 5.58),
    ("K304 relay",        98.75, 111.0, 105.25, 121.0, 5.58),
    ("card J4 tap GH header", 46.55, 85.875, 50.60, 94.125, 4.35),
    ("SW1 DIP switch",    63.30, 116.66, 68.70, 123.34, 2.45),
    ("card L101 inductor", 50.5, 109.5, 54.5, 113.5, 2.0),
    ("card L102 inductor", 68.0, 110.5, 72.0, 114.5, 2.0),
    ("card L103 inductor", 66.5,  93.5, 70.5,  97.5, 2.0),
    ("card U402 SOIC-8",  63.05,  79.8, 66.95,  84.7, 1.75),
]
CARD_BLANKET_H = 1.6
# Second position of the SAME card (J13, driver display, SuperNova only): everything of card 1 moved by this much
# (tools/layout.py CARD2_OFFSET; matecheck.py checks the connector at this offset)
CARD2_OFFSET = (78.0, -70.0)
CARD2_SUFFIX = " (card 2)"
# Nova Core parts under card 1's HSD housings and cable plugs (which now hang over the wider board, 1.35 above it):
# U1203 TSSOP-24 (1.2 max), U1204 SOT-753 (1.1), 0402s, U801 nRF9151 (about 1.0), U802, C805 0603. Measured from
# nova-core.kicad_pcb; the U.FL sockets J8/J9 are their own parts and are reported as known board problems.
LOW_ZONE_H = 1.2
DF40 = (66.7, 76.2, 85.3, 79.7)           # board-to-board connector pair under the card (18.6 x 3.4), fills the 3.0 gap
# HSD connectors (Rosenberger D4S20L-40MA5-Z, datasheet). Axis along x, plug comes in from x > 126.
HSD_AXIS_Y = {"J2 ICC": 80.0, "J3 DISPLAY": 112.0}
HSD_AXIS_Z = CARD_TOP + 2.45              # 7.05
HSD_HALF_W = 6.0                          # housing is 12 wide
HSD_BODY_X = (107.3, 121.05)              # metal body + shroud over the card
HSD_BODY_TOP = 11.95                      # scaled off the drawing, +/-0.3
HSD_HOUSING_X = (121.05, 134.6)           # plastic housing: hangs 8.6 past the Nova Core edge
HSD_HOUSING_Z = (1.40, 15.55)             # 5.65 below and 8.5 above the axis (datasheet)
HSD_TAILS = (107.9, 117.0, 2.55)          # x0, x1, lowest point of the solder tails under the card
# Cable-side HSD plug. Only the two-way plug's datasheet was found; one-way size is est. (60 %).
HSD_PLUG_X = (125.2, 157.6)               # enters the housing by about 9.4; sticks out 20.5 +/-2.5 (est.)
HSD_PLUG_HALF_W = 6.2
HSD_PLUG_Z = (1.35, 16.2)                 # latch on top
HSD_CABLE_D, HSD_CABLE_X1 = 6.0, 185.0    # 4.6 cable plus margin; keep straight this far before bending
HSD_CABLE1_X1 = BOARD_W + 25.0            # card 1: its cables run straight on to the right wall and 20 past it

# ---- mated plugs on the Nova Core connector edge (y = 156) ----
MICROFIT_PLUG = (12.675, 157.385, 25.325, 167.0, 0.0, 10.29)   # x0, y0, x1, y1, z0, z1. Width taken as the header width (plug itself 9.85); length est.
MICROFIT_WIRES = (14.0, 167.0, 24.0, 181.0, 1.0, 9.0)          # about 25 mm past the board edge (est., low confidence)
USBC_PLUG = (34.825, 154.6, 47.175, 190.0, -1.65, 4.85)        # USB-IF largest overmold 12.35 x 6.5, centre 1.6 above the board (est.)
CAR_USBC_PLUG = (126.825, 154.6, 139.175, 190.0, -1.65, 4.85)   # the same plug in J1301 (car cable)
USBA_PLUG = (140.0, 156.0, 157.0, 195.0, -0.5, 7.5)             # USB-A plug overmold 17 x 8 (est.; no standard limit)
GH11_PLUG = (62.25, 153.45, 77.25, 156.55, 0.0, 4.35)          # JST GHR-11V-S, 15.0 wide; rear 0.55 past the board edge
GH11_WIRES = (62.25, 156.55, 77.25, 168.0, 0.3, 4.0)           # about 12 mm for the wires (est.)
# tap lead plug on the card (JST GHR-04V-S into card J4, from the card's left edge)
TAP_PLUG = (43.45, 86.875, 46.55, 93.125, CARD_TOP, CARD_TOP + 4.35)
TAP_WIRES = (31.0, 87.5, 43.45, 92.5, CARD_TOP + 0.3, CARD_TOP + 4.0)   # 12 mm for the wires to bend (est.)
# card 2's tap lead: out of its plug toward x < 121.45, up over the modem card and to the rear wall (est.). Kept 1.0
# clear of the modem's thermal pedestal in the aluminium case (x 115.5) and under its low rear ceiling (12.7).
TAP2_WIRES = [(116.5, 17.5, 121.45, 22.5, CARD_TOP + 0.3, 12.0),     # the bend out of the plug
              (116.5, 0.2, 121.0, 22.5, 9.5, 12.0)]                   # the run to the rear wall (x 116.5 .. 121)
TAP2_EXIT_X = 118.75                      # where it leaves through the rear wall
# fan lead plug (JST PHR-2 into J1101, from above) and its two wires. The lead comes from the fan on the lid bridge down
# through the 1.5 mm gap between heatsink and lid window at the heatsink's front-right corner (x 78, y 52), over the
# plate edge to the plug. Mated height and wire room are estimates.
FAN_PLUG = (93.65, 51.625, 98.65, 59.575, 0.0, 10.0)
FAN_WIRES = (78.0, 52.0, 98.65, 59.0, PLATE_Z0 + PLATE_T, 13.0)

# ---- things that need to be reached or seen (positions measured) ----
ACCESS = {
    "DIP switch SW1 (4 sliders, top at z 7.05)": (66.0, 120.0, 7.05),
    "card LED D401": (49.0, 96.5, 5.7),
    "card 2 LED D401": (49.0 + 78.0, 96.5 - 70.0, 5.7),
    "status LED D201": (51.25, 137.75, 0.8),
    "modem LED D702": (122.75, 15.0, 0.8),
    "RECOVERY button SW501": (7.5, 77.0, 1.6),
    "SIM holder J7 (modem)": (115.5, 62.0, 1.5),
    "SIM holder J10 (LTE-M)": (114.0, 137.383, 1.5),
}
DIP_SLIDERS_Y = (118.095, 119.365, 120.635, 121.905)   # sliders 1..4 at x = 66.0, they move along x
ACCESS["DIP switch SW1 card 2 (top at z 7.05)"] = (66.0 + 78.0, 120.0 - 70.0, 7.05)


def card2(p):
    """A report-frame (x, y) of card 1 moved to card 2."""
    return (p[0] + CARD2_OFFSET[0], p[1] + CARD2_OFFSET[1])


def card2_box(b):
    """A report-frame (x0, y0, x1, y1, ...) of card 1 moved to card 2 (the rest of the tuple is kept)."""
    dx, dy = CARD2_OFFSET
    return (b[0] + dx, b[1] + dy, b[2] + dx, b[3] + dy) + tuple(b[4:])


CARD2 = card2_box(CARD)
CARD2_HOLES = {n: card2(p) for n, p in CARD_HOLES.items()}
HSD2_AXIS_Y = {n: y + CARD2_OFFSET[1] for n, y in HSD_AXIS_Y.items()}    # 10 and 42: through the right wall


# =====================================================================================
# 2. Geometry helpers
# =====================================================================================
def yr(y):
    """Report-frame y -> model-frame Y."""
    return BOARD_H - y


def box(x0, y0, z0, x1, y1, z1):
    """Model-frame box."""
    return Manifold.cube((x1 - x0, y1 - y0, z1 - z0)).translate((x0, y0, z0))


def cyl_z(x, y, z0, z1, d, seg=None):
    return Manifold.cylinder(z1 - z0, d / 2, d / 2, seg or SEG).translate((x, y, z0))


def cone_z(x, y, z0, z1, d0, d1, seg=None):
    """Cylinder along Z with diameter d0 at z0 and d1 at z1."""
    return Manifold.cylinder(z1 - z0, d0 / 2, d1 / 2, seg or SEG).translate((x, y, z0))


def cyl_x(x0, x1, y, z, d):
    return Manifold.cylinder(x1 - x0, d / 2, d / 2, SEG).rotate((0, 90, 0)).translate((x0, y, z))


def cyl_y(x, y0, y1, z, d):
    return Manifold.cylinder(y1 - y0, d / 2, d / 2, SEG).rotate((-90, 0, 0)).translate((x, y0, z))


def rbox(x0, y0, x1, y1, z0, z1, r):
    """Model-frame box with rounded vertical edges. Note the argument order (x0, y0, x1, y1, z0, z1, r)."""
    r = min(r, (x1 - x0) / 2 - 0.01, (y1 - y0) / 2 - 0.01)
    cs = CrossSection.square((x1 - x0 - 2 * r, y1 - y0 - 2 * r)).translate((r, r)).offset(r, JoinType.Round, 2.0, SEG)
    return Manifold.extrude(cs, z1 - z0).translate((x0, y0, z0))


def _ccw(points):
    p = list(points)
    return sum(x0 * y1 - x1 * y0 for (x0, y0), (x1, y1) in zip(p, p[1:] + p[:1])) > 0


def polygon_cs(points):
    """2D polygon (list of (u, v)) as a CrossSection, whichever way round the points are listed."""
    p = list(points)
    return CrossSection([p if _ccw(p) else p[::-1]], FillRule.Positive)


def prism_z(points, z0, z1):
    """Model-frame polygon (X, Y) extruded along Z."""
    return Manifold.extrude(polygon_cs(points), z1 - z0).translate((0, 0, z0))


def prism_y(points_xz, y0, y1):
    """Polygon given as (X, Z) points, extruded along model Y from y0 to y1."""
    return Manifold.extrude(polygon_cs(points_xz), y1 - y0).transform([[1, 0, 0, 0], [0, 0, -1, y1], [0, 1, 0, 0]])


def prism_x(points_yz, x0, x1):
    """Polygon given as (Y, Z) points in the model frame, extruded along X from x0 to x1."""
    return Manifold.extrude(polygon_cs(points_yz), x1 - x0).transform([[0, 0, 1, x0], [1, 0, 0, 0], [0, 1, 0, 0]])


def union(solids):
    solids = [s for s in solids if s is not None]
    if not solids:
        return Manifold()
    return Manifold.batch_boolean(solids, OpType.Add) if len(solids) > 1 else solids[0]


def bed_chamfer(solid, z_bed, up, c, step=0.2):
    """Chamfer every edge of the face that lies on the print bed, as layer-high steps (which is
    how the printer builds a 45 degree chamfer anyway). z_bed is the height of that face,
    up=True if the part grows upward from it. c is the chamfer size. Cancels "elephant foot"."""
    n = max(1, int(round(c / step)))
    sgn = 1.0 if up else -1.0
    lo, hi = (z_bed, z_bed + n * step) if up else (z_bed - n * step, z_bed)
    b = solid.bounding_box()
    out = solid - box(b[0] - 1, b[1] - 1, lo, b[3] + 1, b[4] + 1, hi)
    layers, eps = [], 0.004
    for i in range(n):
        za = z_bed + sgn * i * step
        zb = z_bed + sgn * (i + 1) * step
        sec = solid.slice((za + zb) / 2).offset(-(c - i * step), JoinType.Round, 2.0, SEG)
        # each layer reaches eps into the next one, so the result is one solid, not a stack of touching slabs
        layers.append(Manifold.extrude(sec, step + eps).translate((0, 0, min(za, zb) - (0 if up else eps))))
    return union([out] + layers)


# ---- the same, but taking REPORT-frame numbers (x, y from the top edge) ----
def B(x0, y0, x1, y1, z0, z1):
    """Box from report-frame numbers."""
    return box(x0, yr(y1), z0, x1, yr(y0), z1)


def C(x, y, z0, z1, d, seg=None):
    """Vertical cylinder from report-frame numbers."""
    return cyl_z(x, yr(y), z0, z1, d, seg)


def RB(x0, y0, x1, y1, z0, z1, r):
    """Rounded box from report-frame numbers."""
    return rbox(x0, yr(y1), x1, yr(y0), z0, z1, r)


def CX(x0, x1, y, z, d):
    """Cylinder along x at report-frame y."""
    return cyl_x(x0, x1, yr(y), z, d)


def CY(x, y0, y1, z, d):
    """Cylinder along y between report-frame y0 < y1."""
    return cyl_y(x, yr(y1), yr(y0), z, d)


# =====================================================================================
# 3. The board model
# =====================================================================================
class Part:
    """One solid of the board model.
    kind: "pcb"    a bare board
          "part"   a soldered part (maximum height)
          "under"  pins and solder under the Nova Core (assumed)
          "bought" a bought mechanical part: plate, heatsink, screws, spacers
          "plug"   the body of a mated plug
          "cable"  room that the wires behind a plug need
    """
    def __init__(self, name, solid, kind, note=""):
        self.name, self.solid, self.kind, self.note = name, solid, kind, note

    @property
    def ztop(self):
        return self.solid.bounding_box()[5]

    @property
    def zbot(self):
        return self.solid.bounding_box()[2]


def heatsink_box():
    """Report-frame (x0, y0, x1, y1) of the heatsink, centred on the plate."""
    cx, cy = (PLATE[0] + PLATE[2]) / 2, (PLATE[1] + PLATE[3]) / 2
    return (cx - HEATSINK_L / 2, cy - HEATSINK_W / 2, cx + HEATSINK_L / 2, cy + HEATSINK_W / 2)


def heatsink_z():
    return (PLATE_Z0 + PLATE_T, PLATE_Z0 + PLATE_T + HEATSINK_H)


def heatsink_visual():
    """Heatsink with fins, for pictures only. The fit check uses the plain block."""
    x0, y0, x1, y1 = heatsink_box()
    z0, z1 = heatsink_z()
    s = B(x0, y0, x1, y1, z0, z1)
    n = 13
    pitch = (y1 - y0) / n
    for i in range(n - 1):
        yc = y0 + pitch * (i + 1)
        s = s - B(x0 - 1, yc - pitch * 0.3, x1 + 1, yc + pitch * 0.3, z0 + 3.0, z1 + 1)
    return s


def sink40_box(centre=None):
    """Report-frame (x0, y0, x1, y1) of the 40 mm heatsink of the PLA variant, centred on SINK40_CENTRE (or `centre`)."""
    cx, cy = centre or SINK40_CENTRE
    return (cx - SINK40_L / 2, cy - SINK40_W / 2, cx + SINK40_L / 2, cy + SINK40_W / 2)


def sink40_z(soc_top=None):
    """(underside, fin tips) of the 40 mm heatsink: on the chip top plus the tape."""
    z0 = (SOC_TOP_NOM if soc_top is None else soc_top) + SINK40_TAPE
    return (z0, z0 + SINK40_H)


def soc_solid(z0, z1, side=SOC_SIDE):
    """The RK3568 as a square turned 45 degrees, centred on SOC_CENTRE (model frame solid)."""
    cs = CrossSection.square((side, side)).translate((-side / 2, -side / 2)).rotate(45)
    return Manifold.extrude(cs, z1 - z0).translate((SOC_CENTRE[0], yr(SOC_CENTRE[1]), z0))


def sink40_visual():
    """40 mm heatsink with its fins, for pictures only. The fit check uses the plain block."""
    x0, y0, x1, y1 = sink40_box()
    z0, z1 = sink40_z()
    s = B(x0, y0, x1, y1, z0, z1)
    pitch = (x1 - x0) / SINK40_FINS if SINK40_FIN_AXIS == "y" else (y1 - y0) / SINK40_FINS
    for i in range(SINK40_FINS - 1):
        if SINK40_FIN_AXIS == "y":       # channels along y: cut slots that are narrow in x
            xc = x0 + pitch * (i + 1)
            s = s - B(xc - pitch * 0.32, y0 - 1, xc + pitch * 0.32, y1 + 1, z0 + SINK40_BASE, z1 + 1)
        else:
            yc = y0 + pitch * (i + 1)
            s = s - B(x0 - 1, yc - pitch * 0.32, x1 + 1, yc + pitch * 0.32, z0 + SINK40_BASE, z1 + 1)
    return s


def nova_core_pcb():
    """The bare Nova Core board: outline with the USB-C notch, the expansion tongue, its two
    notches and the key slot, and the four M3 holes."""
    pcb = RB(0, 0, BOARD_W, BOARD_H, -BOARD_T, 0, BOARD_R)
    for n in (USB_NOTCH, CAR_NOTCH):
        pcb = pcb - B(n[0], n[1], n[2], n[3] + 1, -BOARD_T - 1, 1)
    pcb = pcb + B(EXP_TONGUE[0], EXP_TIP_Y, EXP_TONGUE[1], 1.0, -BOARD_T, 0)
    for (a, b) in EXP_NOTCHES:
        pcb = pcb - B(a, EXP_TIP_Y - 1, b, EXP_NOTCH_Y, -BOARD_T - 1, 1)
    ka, kb, ky = EXP_KEY
    r = (kb - ka) / 2
    pcb = pcb - B(ka, EXP_TIP_Y - 1, kb, ky - r, -BOARD_T - 1, 1) - C((ka + kb) / 2, ky - r, -BOARD_T - 1, 1, 2 * r)
    for (hx, hy) in M3_HOLES.values():
        pcb = pcb - C(hx, hy, -BOARD_T - 1, 1, M3_HOLE_D)
    return pcb


def addon_parts(body_len=10.0):
    """What an add-on board brings to the expansion tongue: its mated socket, the socket's solder
    tails, and the board itself (the narrow neck that carries the socket, plus body_len of the
    full-width board behind it). Returns a list of (name, solid, kind, note)."""
    s, t = EXP_SOCKET, EXP_TAILS
    neck = B(ADDON_NECK[0], ADDON_BODY_Y - 0.01, ADDON_NECK[1], s[1] + 1.0, -BOARD_T, 0)
    body = B(0, ADDON_BODY_Y - body_len, ADDON_W, ADDON_BODY_Y, -BOARD_T, 0)
    return [
        ("expansion socket (mated, on the add-on)", B(s[0], s[1], s[2], s[3], s[4], s[5]), "plug",
         "39.0 x 7.3 x 11.05 from the Samtec catalog; position along y est."),
        ("expansion socket solder tails", B(t[0], t[1], t[2], t[3], t[4], t[5]), "plug", "est."),
        ("add-on board (neck + %.0f mm)" % body_len, neck + body, "pcb", "proposed outline, no add-on exists yet"),
    ]


def low_zone():
    """Where the Nova Core must stay at LOW_ZONE_H or lower: under card 1's HSD housings and cable plugs, which hang
    1.35 above the board top since the board grew past x 126. 0.3 margin all round."""
    out = []
    for ay in HSD_AXIS_Y.values():
        out.append(B(HSD_HOUSING_X[0] - 0.3, ay - HSD_PLUG_HALF_W - 0.3, HSD_PLUG_X[1] + 0.3, ay + HSD_PLUG_HALF_W + 0.3,
                     -1, BLANKET_H + 1))
    return union(out)


def card_parts(dx=0.0, dy=0.0):
    """Every solid of one video card, moved by (dx, dy) from card 1's place. List of (name, solid, kind, note)."""
    out = []
    x0, y0, x1, y1 = CARD
    x0, y0, x1, y1 = x0 + dx, y0 + dy, x1 + dx, y1 + dy
    holes = [(hx + dx, hy + dy) for (hx, hy) in CARD_HOLES.values()]
    c = RB(x0, y0, x1, y1, CARD_Z0, CARD_TOP, 3.0)
    for (hx, hy) in holes:
        c = c - C(hx, hy, CARD_Z0 - 1, CARD_TOP + 1, CARD_HOLE_D)
    out.append(("video card PCB", c, "pcb", ""))
    for (name, px0, py0, px1, py1, h) in CARD_PARTS:
        out.append((name, B(px0 + dx, py0 + dy, px1 + dx, py1 + dy, CARD_TOP, CARD_TOP + h), "part", ""))
    cb = RB(x0 + 0.5, y0 + 0.5, x1 - 0.5, y1 - 0.5, CARD_TOP, CARD_TOP + CARD_BLANKET_H, 2.5)
    for (hx, hy) in holes:
        cb = cb - C(hx, hy, CARD_TOP - 1, CARD_TOP + CARD_BLANKET_H + 1, 6.0)   # 5.9 keep-out around each hole
    out.append(("all other card parts (1.6 blanket)", cb, "part", ""))
    d = DF40
    out.append(("DF40 board-to-board pair", B(d[0] + dx, d[1] + dy, d[2] + dx, d[3] + dy, 0, CARD_Z0), "part", ""))
    for hname, ay in HSD_AXIS_Y.items():
        ay += dy
        out.append(("HSD %s body on card" % hname,
                    B(HSD_BODY_X[0] + dx, ay - HSD_HALF_W, HSD_BODY_X[1] + dx, ay + HSD_HALF_W, CARD_TOP, HSD_BODY_TOP), "part", ""))
        out.append(("HSD %s housing" % hname,
                    B(HSD_HOUSING_X[0] + dx, ay - HSD_HALF_W, HSD_HOUSING_X[1] + dx, ay + HSD_HALF_W, HSD_HOUSING_Z[0], HSD_HOUSING_Z[1]),
                    "part", "hangs 8.6 past the card edge and 3.2 below the card top"))
        out.append(("HSD %s solder tails" % hname,
                    B(HSD_TAILS[0] + dx, ay - 4.5, HSD_TAILS[1] + dx, ay + 4.5, HSD_TAILS[2], CARD_Z0), "part", ""))
    return out


def make_board_model(plugs=True, cooling=True, modem=True, card=True, expansion=False, addon_len=10.0, fan=None):
    """Return an ordered dict name -> Part, in the model frame.

    plugs=False leaves out the mated plugs and cable room; cooling=False leaves out the
    spreader plate and heatsink; modem / card likewise. expansion=True adds the mated socket of
    an add-on board on the expansion tongue and the first addon_len mm of that board.
    cooling="direct40" is the PLA test-print cooling instead: no plate, the RK3568 chip, the tape, the
    40 x 40 x 20 heatsink on the chip, four M2.5 screw heads on the module corners, and the module
    parts split into a low zone under the heatsink (UNDER_SINK_H, assumed) and the 3.0 limit elsewhere.
    cooling=True is the same as "plate" (production).
    fan: add the fan lead plug in J1101 and its wires (default: with the heatsink, i.e. cooling=True; the fan
    sits on the heatsink, so the aluminium case, which has none, gets the bare header only).
    """
    m = {}
    mode = "plate" if cooling is True else (None if not cooling else cooling)
    assert mode in (None, "plate", "direct40"), cooling
    fan = (mode is not None) if fan is None else fan

    def add(name, solid, kind, note=""):
        assert name not in m, name
        m[name] = Part(name, solid, kind, note)

    # ---- Nova Core ----
    n = USB_NOTCH
    add("Nova Core PCB", nova_core_pcb(), "pcb")
    for (name, x0, y0, x1, y1, h) in CORE_PARTS:
        add(name, B(x0, y0, x1, y1, 0, h), "part")
    blanket = RB(0.5, 0.5, BOARD_W - 0.5, BOARD_H - 0.5, 0, BLANKET_H, BOARD_R - 0.5)
    for n in (USB_NOTCH, CAR_NOTCH):
        blanket = blanket - B(n[0] - 0.5, n[1] - 0.5, n[2] + 0.5, n[3] + 1, -1, BLANKET_H + 1)
    for (hx, hy) in M3_HOLES.values():
        blanket = blanket - C(hx, hy, -1, BLANKET_H + 1, 7.0)    # the M3 pads are free of parts
    # the expansion tongue and its notches: gold fingers only, the first parts behind them start at EXP_FREE_Y
    blanket = blanket - B(EXP_NOTCHES[0][0] - 0.5, -1, EXP_NOTCHES[1][1] + 0.5, EXP_FREE_Y, -1, BLANKET_H + 1)
    low = low_zone()
    blanket = blanket - low
    add("all other Nova Core parts (1.6 blanket)", blanket, "part", "everything not listed is 1.6 or lower")
    add("Nova Core parts under card 1's HSD connectors (%.1f max)" % LOW_ZONE_H,
        low ^ B(0, 0, BOARD_W - 0.5, BOARD_H, 0, LOW_ZONE_H), "part", "measured from the PCB: U1203, U1204, U801, 0402/0603")
    for (name, x0, y0, x1, y1, d) in UNDER_PARTS:
        add(name, B(x0, y0, x1, y1, -BOARD_T - d, -BOARD_T), "under", "assumed depth")

    # ---- SMARC module ----
    x0, y0, x1, y1 = MODULE
    zt = MODULE_Z0 + MODULE_T
    add("SMARC module PCB", B(x0, y0, x1, y1, MODULE_Z0, zt), "pcb")
    mod_blanket = B(x0 + 0.5, y0 + 0.5, x1 - 0.5, 56.6, zt, zt + MODULE_PARTS_MAX)
    if mode == "direct40":
        sx0, sy0, sx1, sy1 = sink40_box()
        foot = B(sx0 - 1.0, sy0 - 1.0, sx1 + 1.0, sy1 + 1.0, zt - 1, zt + MODULE_PARTS_MAX + 1)
        add("SMARC module parts (3.0 max, beside the heatsink)", mod_blanket - foot, "part",
            "largest part height the SMARC standard allows; the real module is not measured")
        low = (mod_blanket ^ foot ^ B(0, 0, BOARD_W, BOARD_H, zt, zt + UNDER_SINK_H)) - soc_solid(zt - 1, zt + 5, SOC_SIDE + 1.0)
        add("SMARC module parts under the heatsink (%.1f max, assumed)" % UNDER_SINK_H, low, "part",
            "ASSUMED: nothing under the heatsink is taller than the chip. Check on the real module")
        add("RK3568 SoC (top %.1f +/-%.1f, est.)" % (SOC_TOP_NOM, SOC_TOP_TOL), soc_solid(zt, SOC_TOP_NOM), "part",
            "size, height and position est.")
        hz0, hz1 = sink40_z()
        add("thermal tape %.2f (bought)" % SINK40_TAPE, soc_solid(SOC_TOP_NOM, hz0), "bought")
        hx0, hy0, hx1, hy1 = sink40_box()
        add("heatsink 40x40x20 (bought)", B(hx0, hy0, hx1, hy1, hz0, hz1), "bought", "stuck on the chip; position must be measured")
        heads = union([C(hx, hy, zt, zt + MODULE_SCREW_HEAD[1], MODULE_SCREW_HEAD[0]) for (hx, hy) in MODULE_HOLES])
        add("module screw heads M2.5 (4)", heads, "bought")
    else:
        add("SMARC module parts (3.0 max)", mod_blanket, "part",
            "largest part height the SMARC standard allows; the real module is not measured")
    if mode == "plate":
        px0, py0, px1, py1 = PLATE
        add("spreader plate 82x42x3 (bought)", B(px0, py0, px1, py1, PLATE_Z0, PLATE_Z0 + PLATE_T), "bought")
        hx0, hy0, hx1, hy1 = heatsink_box()
        hz0, hz1 = heatsink_z()
        add("heatsink 62x40x20 (bought)", B(hx0, hy0, hx1, hy1, hz0, hz1), "bought")
        heads = union([C(hx, hy, PLATE_Z0 + PLATE_T, PLATE_Z0 + PLATE_T + PLATE_SCREW_HEAD[1], PLATE_SCREW_HEAD[0])
                       for (hx, hy) in MODULE_HOLES])
        add("plate screw heads M2.5 (4)", heads, "bought")

    # ---- M.2 modem ----
    if modem:
        x0, y0, x1, y1 = M2_CARD
        add("M.2 modem card", B(x0, y0, x1, y1, M2_Z0, M2_Z1), "part", "top height est.")
        add("M.2 screw head", C(M2_SCREW[0], M2_SCREW[1], M2_Z1, M2_SCREW[2], 5.0), "bought", "est.")
        z = M2_PLUG_ZONE
        add("modem antenna plugs (zone)", B(z[0], z[1], z[2], z[3], M2_Z1, z[4]), "plug", "position and height est.")

    # ---- video cards: card 1 on J11 and the same card on J13 (CARD2_OFFSET) ----
    if card:
        for sfx, (dx, dy) in (("", (0.0, 0.0)), (CARD2_SUFFIX, CARD2_OFFSET)):
            for name, solid, kind, note in card_parts(dx, dy):
                add(name + sfx, solid, kind, note)

    # ---- mated plugs and cable room ----
    if plugs:
        add("12V Micro-Fit plug", B(*MICROFIT_PLUG[:4], *MICROFIT_PLUG[4:]), "plug", "length est.")
        add("12V wires", B(*MICROFIT_WIRES[:4], *MICROFIT_WIRES[4:]), "cable", "est.")
        add("USB-C plug (largest allowed)", B(*USBC_PLUG[:4], *USBC_PLUG[4:]), "plug")
        add("car USB-C plug (largest allowed)", B(*CAR_USBC_PLUG[:4], *CAR_USBC_PLUG[4:]), "plug")
        add("CarPlay USB-A plug", B(*USBA_PLUG[:4], *USBA_PLUG[4:]), "plug", "overmold size est.")
        add("car harness GH plug", B(*GH11_PLUG[:4], *GH11_PLUG[4:]), "plug")
        add("car harness wires", B(*GH11_WIRES[:4], *GH11_WIRES[4:]), "cable", "est.")
        for uname, (ux, uy) in UFL_CORE.items():
            add("U.FL plug %s" % uname, C(ux, uy, 0, UFL_PLUG_H, UFL_PLUG_D), "plug")
        zt = MODULE_Z0 + MODULE_T
        add("U.FL plugs Wi-Fi (2, on the module)",
            union([C(ux, uy, zt, zt + UFL_PLUG_H, UFL_PLUG_D) for (ux, uy) in MODULE_UFL]), "plug", "position +/-1")
        if fan:
            add("fan lead PH plug", B(*FAN_PLUG[:4], *FAN_PLUG[4:]), "plug", "mated height est.")
            if mode == "direct40":
                _hx0, _hy0, hx1, hy1 = sink40_box()
                add("fan lead wires", B(hx1 + FAN40_LEAD_OFF[0], hy1 + FAN40_LEAD_OFF[0], FAN_PLUG[2], FAN_WIRES[3], *FAN40_LEAD_Z),
                    "cable", "est.; the drop from the fan is added by the case script")
            else:
                add("fan lead wires", B(*FAN_WIRES[:4], *FAN_WIRES[4:]), "cable", "est.")
        if card:
            add("tap lead GH plug", B(*TAP_PLUG[:4], *TAP_PLUG[4:]), "plug")
            add("tap lead wires", B(*TAP_WIRES[:4], *TAP_WIRES[4:]), "cable", "est.")
            add("tap lead GH plug" + CARD2_SUFFIX, B(*card2_box(TAP_PLUG[:4]), *TAP_PLUG[4:]), "plug")
            add("tap lead wires" + CARD2_SUFFIX, union([B(*w) for w in TAP2_WIRES]), "cable", "est.; to the rear wall")
            for sfx, (dx, dy), x1 in (("", (0.0, 0.0), HSD_CABLE1_X1), (CARD2_SUFFIX, CARD2_OFFSET, HSD_CABLE_X1 + CARD2_OFFSET[0])):
                for hname, ay in HSD_AXIS_Y.items():
                    ay += dy
                    add("HSD %s cable plug%s" % (hname, sfx),
                        B(HSD_PLUG_X[0] + dx, ay - HSD_PLUG_HALF_W, HSD_PLUG_X[1] + dx, ay + HSD_PLUG_HALF_W, HSD_PLUG_Z[0], HSD_PLUG_Z[1]),
                        "plug", "size est. from the two-way plug's datasheet")
                    add("HSD %s cable%s" % (hname, sfx), CX(HSD_PLUG_X[1] + dx, x1, ay, HSD_AXIS_Z, HSD_CABLE_D), "cable")

    # ---- add-on board on the expansion tongue ----
    if expansion:
        for (name, solid, kind, note) in addon_parts(addon_len):
            add(name, solid, kind, note)
    return m


def m3_screw_heads(z0=0.0, d=6.0, h=2.5):
    """Heads of the four board screws (M3 pan head, max 5.6 x 2.4) sitting on the Nova Core."""
    return union([C(hx, hy, z0, z0 + h, d) for (hx, hy) in M3_HOLES.values()])


def known_board_conflicts(model):
    """Part-against-part problems of the boards themselves. They are not the case's fault and
    do not fail a case's fit check, but every case has to live with them. Returns rows
    (text, overlap mm3, gap mm)."""
    rows = []

    def pair(a, b, text):
        if a in model and b in model:
            sa, sb = model[a].solid, model[b].solid
            rows.append((text, (sa ^ sb).volume(), sa.min_gap(sb, 5.0)))

    pair("HSD J3 DISPLAY housing", "U.FL plug GNSS (J9)",
         "GNSS antenna plug (J9) sits under the DISPLAY HSD housing")
    pair("HSD J2 ICC housing", "U.FL plug LTE-M (J8)",
         "LTE-M antenna plug (J8) at the edge of the ICC HSD housing")
    pair("HSD J3 DISPLAY cable plug", "U.FL plug GNSS (J9)",
         "GNSS antenna plug (J9) against the mated DISPLAY cable plug")
    pair("video card PCB", "L103 inductor", "tallest Nova Core part under the video card (L103)")
    lz = [n for n in model if n.startswith("Nova Core parts under card 1's HSD")]
    for n in lz:
        for h in ("HSD J2 ICC housing", "HSD J3 DISPLAY housing", "HSD J2 ICC cable plug", "HSD J3 DISPLAY cable plug"):
            pair(h, n, "%s over the low Nova Core parts (%.1f max)" % (h[4:], LOW_ZONE_H))
    pair("video card PCB" + CARD2_SUFFIX, "all other Nova Core parts (1.6 blanket)", "card 2 over the Nova Core parts under it (1.6 blanket)")
    pair("HSD J2 ICC housing" + CARD2_SUFFIX, "board screw heads M3 (6)", "card 2 ICC HSD housing to the MH5 screw head")
    # PLA variant only: the 40 mm heatsink stuck on the chip, against the module parts round it (model assumptions)
    hs = "heatsink 40x40x20 (bought)"
    if hs in model:
        for n in model:
            if n.startswith("SMARC module parts under"):
                pair(hs, n, "40 mm heatsink over the module parts under it (assumed %.1f max)" % UNDER_SINK_H)
            elif n.startswith("SMARC module parts (3.0"):
                pair(hs, n, "40 mm heatsink beside the module parts outside it (3.0 max)")
        pair(hs, "U.FL plugs Wi-Fi (2, on the module)", "40 mm heatsink to the Wi-Fi antenna plugs on the module")
        pair(hs, "module screw heads M2.5 (4)", "40 mm heatsink to the module's four screw heads")
        pair(hs, "J4 SMARC connector", "40 mm heatsink to the SMARC connector")
        pair(hs, "fan lead wires", "40 mm heatsink to the fan lead under the lid")
    # the expansion socket against what is already on the board (only when the model has an add-on)
    sock = "expansion socket (mated, on the add-on)"
    if sock in model:
        ss = model[sock].solid
        worst = min(((p.solid.min_gap(ss, 8.0), n) for n, p in model.items()
                     if n != "Nova Core PCB" and not n.startswith("expansion socket") and not n.startswith("add-on")),
                    key=lambda q: q[0])
        clash = sum((p.solid ^ ss).volume() for n, p in model.items()
                    if n != "Nova Core PCB" and not n.startswith("expansion socket") and not n.startswith("add-on"))
        rows.append(("expansion socket (mated) to the nearest part: " + worst[1][:16], clash, worst[0]))
        # the socket's end walls must sit in the two notches: no board there except the tongue itself
        in_board = (model["Nova Core PCB"].solid ^ ss) - B(EXP_TONGUE[0], -5, EXP_TONGUE[1], 20, -5, 5)
        rows.append(("expansion socket end walls in the board notches", in_board.volume(),
                     min(EXP_SOCKET[0] - EXP_NOTCHES[0][0], EXP_NOTCHES[1][1] - EXP_SOCKET[2], EXP_NOTCH_Y - EXP_SOCKET[3])))
    return rows


# =====================================================================================
# 4. Fit check
# =====================================================================================
def fit_check(model, shells, min_gap, allow=None, search=6.0, clash_vol=0.01, out=print, quiet_ok=False):
    """Check every model part against every printed (or machined) shell.

    model    dict name -> Part (from make_board_model, plus anything you add)
    shells   dict name -> Manifold, e.g. {"base": base, "lid": lid}
    min_gap  dict of required clearances in mm. Looked up as (kind, shell), then kind,
             then "default". Example: {("part", "lid"): 1.0, "plug": 0.3, "default": 0.3}
    allow    dict (part name, shell name) -> (required gap, max overlap mm3, reason) for
             intended contacts, e.g. the board sitting on its standoffs: (0.0, 0.01, "sits on")
    A pair fails when the solids overlap by more than the allowed volume or when they are
    closer than required. Gaps larger than `search` are printed as ">search".
    Returns (ok, rows); rows are dicts with part, kind, shell, overlap, gap, need, ok.
    """
    allow = allow or {}
    rows, ok = [], True
    for name, part in model.items():
        for sname, shell in shells.items():
            ov = (part.solid ^ shell).volume()
            gap = part.solid.min_gap(shell, search)
            if (name, sname) in allow:
                need, max_ov, why = allow[(name, sname)]
            else:
                need = min_gap.get((part.kind, sname), min_gap.get(part.kind, min_gap.get("default", 0.0)))
                max_ov, why = clash_vol, ""
            good = ov <= max_ov and gap >= need - 1e-6
            ok = ok and good
            rows.append(dict(part=name, kind=part.kind, shell=sname, overlap=ov, gap=gap, need=need, ok=good, why=why))
            if out and not (quiet_ok and good and gap >= search):
                out("  %-40s vs %-5s overlap %8.3f mm3  gap %5s (need %4.2f)  %s%s" % (
                    name[:40], sname, ov, ("%.2f" % gap) if gap < search else ">%g" % search, need,
                    "OK" if good else "CLASH", ("  [" + why + "]") if why else ""))
    return ok, rows


def smallest_gaps(rows, n=12):
    """The n tightest pairs of a fit check, tightest first."""
    return sorted(rows, key=lambda r: r["gap"])[:n]


def fits_build_volume(solid, size=(256.0, 256.0, 256.0), margin=3.0):
    """True if the solid, as it is oriented now, fits the printer with a margin on every side in X and Y."""
    b = solid.bounding_box()
    return (b[3] - b[0] <= size[0] - 2 * margin and b[4] - b[1] <= size[1] - 2 * margin and b[5] - b[2] <= size[2]), \
           (b[3] - b[0], b[4] - b[1], b[5] - b[2])


# =====================================================================================
# 5. Text, files, previews (shared so every case looks and exports the same)
# =====================================================================================
def text_cs(s, cap_h, bold=True):
    """Text as a 2D CrossSection, DejaVu Sans (ships with matplotlib). Lower-left corner of the
    text box at (0, 0), capital letters cap_h high. The stroke is about 0.26 x cap_h in bold."""
    from matplotlib.font_manager import FontProperties
    from matplotlib.textpath import TextPath
    size = cap_h / 0.729          # DejaVu Sans: capitals are 0.729 of the font size
    tp = TextPath((0, 0), s, size=size, prop=FontProperties(family="DejaVu Sans", weight="bold" if bold else "normal"))
    polys = [p[:-1].tolist() for p in tp.to_polygons() if len(p) > 3]
    cs = CrossSection(polys, FillRule.EvenOdd)
    bx0, by0, _bx1, _by1 = cs.bounds()
    return cs.translate((-bx0, 0.0))


def write_stl(man, path, header=b"Ocean Live SuperNova"):
    mesh = man.to_mesh()
    v = np.asarray(mesh.vert_properties)[:, :3].astype(np.float32)
    t = np.asarray(mesh.tri_verts)
    tri = v[t]
    nrm = np.cross(tri[:, 1] - tri[:, 0], tri[:, 2] - tri[:, 0])
    nrm /= np.maximum(np.linalg.norm(nrm, axis=1, keepdims=True), 1e-12)
    rec = np.zeros(len(t), dtype=[("n", "<f4", 3), ("v", "<f4", (3, 3)), ("a", "<u2")])
    rec["n"], rec["v"] = nrm, tri
    with open(path, "wb") as f:
        f.write(header.ljust(80, b" "))
        f.write(np.uint32(len(t)).tobytes())
        f.write(rec.tobytes())


def write_3mf(objs, path):
    """objs: list of (name, Manifold), already placed where they should sit on the plate.
    Plain 3MF: named objects, no slicer-specific settings. Opens in Orca-Flashforge / OrcaSlicer."""
    res, items = [], []
    for i, (name, man) in enumerate(objs, start=1):
        mesh = man.to_mesh()
        v = np.asarray(mesh.vert_properties)[:, :3]
        t = np.asarray(mesh.tri_verts)
        vs = "".join('<vertex x="%.4f" y="%.4f" z="%.4f"/>' % tuple(p) for p in v)
        ts = "".join('<triangle v1="%d" v2="%d" v3="%d"/>' % tuple(q) for q in t)
        res.append('<object id="%d" name=%s type="model"><mesh><vertices>%s</vertices><triangles>%s</triangles></mesh></object>'
                   % (i, quoteattr(name), vs, ts))
        items.append('<item objectid="%d"/>' % i)
    model = ('<?xml version="1.0" encoding="UTF-8"?>'
             '<model unit="millimeter" xml:lang="en-US" xmlns="http://schemas.microsoft.com/3dmanufacturing/core/2015/02">'
             '<resources>%s</resources><build>%s</build></model>') % ("".join(res), "".join(items))
    ct = ('<?xml version="1.0" encoding="UTF-8"?><Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">'
          '<Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>'
          '<Default Extension="model" ContentType="application/vnd.ms-package.3dmanufacturing-3dmodel+xml"/></Types>')
    rels = ('<?xml version="1.0" encoding="UTF-8"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">'
            '<Relationship Target="/3D/3dmodel.model" Id="rel0" Type="http://schemas.microsoft.com/3dmanufacturing/2013/01/3dmodel"/></Relationships>')
    with zipfile.ZipFile(path, "w", zipfile.ZIP_DEFLATED) as z:
        for fname, data in (("[Content_Types].xml", ct), ("_rels/.rels", rels), ("3D/3dmodel.model", model)):
            info = zipfile.ZipInfo(fname, date_time=(2026, 1, 1, 0, 0, 0))   # fixed date: same input, same file
            info.compress_type = zipfile.ZIP_DEFLATED
            z.writestr(info, data)


def place(man, x, y):
    """Move a solid so its lowest corner is at (x, y) on the plate and it sits on z = 0."""
    (x0, y0, z0, _x1, _y1, _z1) = man.bounding_box()
    return man.translate((x - x0, y - y0, -z0))


def render(parts, path, elev, azim, title, W=1500, H=1000):
    """Small z-buffer renderer. parts: list of (Manifold, colour). Orthographic view from
    elevation / azimuth in degrees (azimuth -90 looks from the connector edge)."""
    from matplotlib.colors import to_rgb
    e, a = math.radians(elev), math.radians(azim)
    fwd = -np.array([math.cos(e) * math.cos(a), math.cos(e) * math.sin(a), math.sin(e)])
    right = np.cross(fwd, [0, 0, 1.0]); right /= np.linalg.norm(right)
    up = np.cross(right, fwd)
    light = -fwd + np.array([0.3, 0.2, 0.6]); light /= np.linalg.norm(light)
    tris, cols = [], []
    for man, color in parts:
        mesh = man.to_mesh()
        v = np.asarray(mesh.vert_properties)[:, :3]
        tri = v[np.asarray(mesh.tri_verts)]
        if len(tri) == 0:
            continue
        nrm = np.cross(tri[:, 1] - tri[:, 0], tri[:, 2] - tri[:, 0])
        nrm /= np.maximum(np.linalg.norm(nrm, axis=1, keepdims=True), 1e-12)
        front = (nrm @ fwd) < 0            # closed solids: faces pointing away are never seen
        tri, nrm = tri[front], nrm[front]
        shade = 0.35 + 0.65 * np.abs(nrm @ light)
        rgb = np.array(to_rgb(color))
        tris.append(tri); cols.append(np.clip(rgb[None, :] * shade[:, None], 0, 1))
    tri = np.concatenate(tris); col = np.concatenate(cols)
    P = np.stack([tri @ right, tri @ up, tri @ fwd], axis=-1)
    lo = P[..., :2].reshape(-1, 2).min(0); hi = P[..., :2].reshape(-1, 2).max(0)
    s = min((W - 40) / (hi[0] - lo[0]), (H - 40) / (hi[1] - lo[1]))
    px = (P[..., 0] - lo[0]) * s + 20
    py = (hi[1] - P[..., 1]) * s + 20
    pz = P[..., 2]
    # split big triangles (in screen space) until every one fits in a 20 px box: keeps the raster step fast
    cid = np.arange(len(px))
    for _ in range(60):
        span = np.maximum(px.max(1) - px.min(1), py.max(1) - py.min(1))
        big = np.where(span > 20)[0]
        if len(big) == 0:
            break
        X, Y, Z = px[big], py[big], pz[big]
        e = np.stack([(X[:, 0] - X[:, 1]) ** 2 + (Y[:, 0] - Y[:, 1]) ** 2,
                      (X[:, 1] - X[:, 2]) ** 2 + (Y[:, 1] - Y[:, 2]) ** 2,
                      (X[:, 2] - X[:, 0]) ** 2 + (Y[:, 2] - Y[:, 0]) ** 2], 1).argmax(1)
        r = np.arange(len(big))
        i, j, o = e, (e + 1) % 3, (e + 2) % 3
        mx, my, mz = (X[r, i] + X[r, j]) / 2, (Y[r, i] + Y[r, j]) / 2, (Z[r, i] + Z[r, j]) / 2
        t1 = [np.stack([A[r, i], M, A[r, o]], 1) for A, M in ((X, mx), (Y, my), (Z, mz))]
        t2 = [np.stack([M, A[r, j], A[r, o]], 1) for A, M in ((X, mx), (Y, my), (Z, mz))]
        keep = np.ones(len(px), bool); keep[big] = False
        px = np.concatenate([px[keep], t1[0], t2[0]]); py = np.concatenate([py[keep], t1[1], t2[1]])
        pz = np.concatenate([pz[keep], t1[2], t2[2]]); cid = np.concatenate([cid[keep], cid[big], cid[big]])
    col = col[cid]
    zbuf = np.full(H * W, np.inf); img = np.ones((H * W, 3))
    bx0 = np.floor(px.min(1)).astype(int); by0 = np.floor(py.min(1)).astype(int)
    bw = np.ceil(px.max(1)).astype(int) - bx0 + 1
    bh = np.ceil(py.max(1)).astype(int) - by0 + 1
    den = (py[:, 1] - py[:, 2]) * (px[:, 0] - px[:, 2]) + (px[:, 2] - px[:, 1]) * (py[:, 0] - py[:, 2])
    ok = np.where(np.abs(den) > 1e-9)[0]
    key = bw[ok] * 1000 + bh[ok]
    order = np.argsort(key, kind="stable")
    ok, key = ok[order], key[order]
    starts = np.concatenate(([0], np.where(key[1:] != key[:-1])[0] + 1, [len(key)]))
    for s0, s1 in zip(starts[:-1], starts[1:]):          # all triangles whose pixel box is the same size, at once
        w, h = int(bw[ok[s0]]), int(bh[ok[s0]])
        chunk = max(1, int(2e6 // (w * h)))
        for c0 in range(s0, s1, chunk):
            ii = ok[c0:min(c0 + chunk, s1)]
            ix = bx0[ii, None, None] + np.arange(w)[None, None, :]              # (M, 1, w)
            iy = by0[ii, None, None] + np.arange(h)[None, :, None]              # (M, h, 1)
            gx, gy = ix + 0.5, iy + 0.5
            x, y, z, d = px[ii], py[ii], pz[ii], den[ii]
            w0 = ((y[:, 1] - y[:, 2])[:, None, None] * (gx - x[:, 2, None, None]) +
                  (x[:, 2] - x[:, 1])[:, None, None] * (gy - y[:, 2, None, None])) / d[:, None, None]
            w1 = ((y[:, 2] - y[:, 0])[:, None, None] * (gx - x[:, 2, None, None]) +
                  (x[:, 0] - x[:, 2])[:, None, None] * (gy - y[:, 2, None, None])) / d[:, None, None]
            w2 = 1 - w0 - w1
            msk = (w0 >= -1e-6) & (w1 >= -1e-6) & (w2 >= -1e-6) & (ix >= 0) & (ix < W) & (iy >= 0) & (iy < H)
            if not msk.any():
                continue
            m_i, r_i, c_i = np.nonzero(msk)
            zz = w0[msk] * z[m_i, 0] + w1[msk] * z[m_i, 1] + w2[msk] * z[m_i, 2]
            pix = (by0[ii][m_i] + r_i) * W + bx0[ii][m_i] + c_i
            tid = ii[m_i]
            o2 = np.lexsort((zz, pix))
            pix, zz, tid = pix[o2], zz[o2], tid[o2]
            first = np.concatenate(([True], pix[1:] != pix[:-1]))
            pix, zz, tid = pix[first], zz[first], tid[first]
            better = zz < zbuf[pix]
            zbuf[pix[better]] = zz[better]
            img[pix[better]] = col[tid[better]]
    # title strip + PNG through Pillow (always installed with matplotlib; much faster than a matplotlib figure)
    from PIL import Image, ImageDraw, ImageFont
    from matplotlib import font_manager
    full = np.ones((H + 40, W, 3))
    full[40:] = img.reshape(H, W, 3)
    im = Image.fromarray((full * 255).astype(np.uint8))
    font = ImageFont.truetype(font_manager.findfont("DejaVu Sans"), 20)
    ImageDraw.Draw(im).text((W // 2, 20), title, fill=(20, 20, 20), font=font, anchor="mm")
    im.save(path)


PART_COLOURS = {"pcb": "#2e7d32", "part": "#555555", "under": "#777777", "bought": "#b0b7bd",
                "plug": "#c62828", "cable": "#ef9a9a"}


def model_render_list(model, skip_kinds=()):
    """(solid, colour) pairs of a board model for render(). The heatsink is drawn with fins."""
    out = []
    for name, p in model.items():
        if p.kind in skip_kinds:
            continue
        solid = heatsink_visual() if name.startswith("heatsink 62") else sink40_visual() if name.startswith("heatsink 40") else p.solid
        colour = "#1b5e20" if name.startswith("video card PCB") else PART_COLOURS[p.kind]
        out.append((solid, colour))
    return out


def main():
    model = make_board_model(expansion=True)
    print("SuperNova board model, with an add-on board plugged on the expansion tongue: %d solids. Report frame: x from the left edge, y from the top edge, z above the board top." % len(model))
    print("  %-42s %-7s %7s %7s  x range        y range (report)" % ("name", "kind", "z low", "z top"))
    for name, p in model.items():
        b = p.solid.bounding_box()
        print("  %-42s %-7s %7.2f %7.2f  %6.1f..%6.1f  %6.1f..%6.1f%s" % (
            name[:42], p.kind, b[2], b[5], b[0], b[3], BOARD_H - b[4], BOARD_H - b[1], ("   (" + p.note + ")") if p.note else ""))
    tall = max((p for p in model.values() if p.kind in ("part", "plug")), key=lambda p: p.ztop)
    print("Tallest soldered part or plug: %s, top at z %.2f" % (tall.name, tall.ztop))
    print("Heatsink fin tips at z %.1f. Card top at z %.1f." % (heatsink_z()[1], CARD_TOP))
    print("\nKnown board problems (part against part, not caused by any case):")
    for text, ov, gap in known_board_conflicts(model):
        print("  %-62s overlap %6.2f mm3, gap %.2f mm  %s" % (text, ov, gap, "CONFLICT" if ov > 0.01 else "ok"))
    return True


if __name__ == "__main__":
    raise SystemExit(0 if main() else 1)
