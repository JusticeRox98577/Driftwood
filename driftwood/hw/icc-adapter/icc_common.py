"""ICC Y-split adapter: the one place for the pin map, the connector geometry and the parts.

Used by icc_design.py (schematic, libraries, parts.json), icc_layout.py (board) and icc_fab.py (order files).

Header geometry is from Molex sales drawing SD-160013-0001 rev A16 (sheet 2: two-bay infotainment header, sheet 3:
single bay with the circuit numbers). The drawing's plan view is a BOTTOM view (third-angle projection: it sits
below the front view, the locating pegs and tail ends are drawn solid, and its bay A is on the left like the
front view's). The footprint here is the TOP (component side) view, so x is mirrored against the drawing:
looking into the mating face, bay A is on the left, which is +x on the board when the mating face points to -y.
"""

# --------------------------------------------------------------------------- header (Molex 160013-0641) geometry
# Footprint origin: midway between the two locating pegs (drawing datum C, y = 0). +y runs toward the rear of the
# header (away from the mating face).
PEG_X = 14.93                  # 2X, 29.85 apart
PEG_HOLE = 3.75                # drawing "PCB layout for reference": 2X (3.75); peg is 3.05 +-0.05
SMALL_DRILL, SMALL_PAD = 1.10, 1.50        # 42X 1.10 holes for the 0.50 mm blades (tails 0.40 sq)
LARGE_DRILL, LARGE_PAD = 1.30, 2.30        # 16X 1.30 holes for the 1.20 mm blades (tails 0.60 sq)
ROW_Y = {'L1': 25.30, 'L5': 22.30, 'S9': 19.30, 'S16': 16.30, 'S23': 13.30}
HOUSING_FRONT = 27.62 - 38.22             # -10.60: front of the shroud
HOUSING_REAR = 27.62
HOUSING_W_FRONT, HOUSING_W_REAR = 40.39, 37.99
EDGE_Y = -8.85                 # board edge in front of the pegs (Molex PCB layout for reference: 2X (8.85))
BLANK = 7                      # per bay, the plastic blank (no blade) is circuit 7 on the drawing

# drawing bottom-view column positions, bay B side (the right-hand side of the bottom view), circuits 9..15
_SMALL_B = [3.74, 5.73, 7.74, 9.73, 11.74, 13.73, 15.74]
_SMALL_A = [15.74, 13.74, 11.74, 9.74, 7.74, 5.74, 3.74]     # bottom view x = -value, circuits 9..15
_LARGE = [3.74, 7.74, 11.74, 15.74]


def header_xy(bay, n):
    """Pad position (footprint frame, top view, mm) of circuit n (1..29) of bay 'A' or 'B'."""
    if n <= 8:
        y = ROW_Y['L1'] if n <= 4 else ROW_Y['L5']
        k = (n - 1) % 4
        # bottom view: bay A at -x with circuit 1 at -15.74, bay B at +x with circuit 1 at +3.74. Mirror x.
        xb = -[15.74, 11.74, 7.74, 3.74][k] if bay == 'A' else _LARGE[k]
    else:
        row = (n - 9) // 7
        k = (n - 9) % 7
        y = [ROW_Y['S9'], ROW_Y['S16'], ROW_Y['S23']][row]
        xb = -_SMALL_A[k] if bay == 'A' else _SMALL_B[k]
    return (-xb, y)


def is_large(n):
    return n <= 8


# --------------------------------------------------------------------------- pigtail (ICC side) solder holes
# Rows behind the header. Large holes take 1.0 mm2 FLRY-B (the KL30 wire is 1.0 mm2 in the car), small holes
# 0.35 mm2 FLRY-B (the TAK50 L-grip terminal's wire).
PIG_LARGE_DRILL, PIG_LARGE_PAD = 1.60, 2.60
PIG_SMALL_DRILL, PIG_SMALL_PAD = 1.00, 1.60
PIG_ROWS = {'PL1': 31.0, 'PL2': 35.0, 'S1': 39.5, 'S2': 42.5, 'S3': 45.5}
PIG_PITCH = 2.54


# Holes placed outside the block, beside the circuit's header pin (header frame): GND A5 right of its pin so the 20 A
# bar is 5 mm long and crosses nothing; I-CAN1 A9/A16 right of the header so the tap stub to J3 stays short.
PIG_SPECIAL = {('A', 5): (21.4, 22.3), ('A', 9): (24.0, 19.3), ('A', 16): (24.0, 16.6)}


def pigtail_xy(bay, n):
    """Pigtail hole of circuit n in the header frame (mm)."""
    if (bay, n) in PIG_SPECIAL:
        return PIG_SPECIAL[(bay, n)]
    # Both bays number the same way (circuit 1 at the bay's right end looking into the header, which is +x here),
    # so the holes keep each bay's column order: no crossings between the header and the pigtail.
    hx = header_xy(bay, n)[0]
    if n <= 4:
        return (hx, PIG_ROWS['PL1'])                        # straight behind the blade
    if n <= 8:
        return (hx + 2.0, PIG_ROWS['PL2'])                  # offset 2 mm into the gap of the first row
    row = (n - 9) // 7
    k = (n - 9) % 7
    x = 18.24 - PIG_PITCH * k if bay == 'A' else -(3.0 + PIG_PITCH * k)
    return (x, PIG_ROWS[['S1', 'S2', 'S3'][row]])


# --------------------------------------------------------------------------- circuits
# The circuits the adapter taps (signal name and connector cavity only). Every other position passes straight
# through from J1 to J2 as a net named after the position (net_of), so the adapter does not need to know it.
FUNCTION = {
    ('A', 1): ('KL30', 'Constant 12 V (battery feed to the ICC)'),
    ('A', 5): ('GND', 'ICC ground'),
    ('A', 9): ('A09_ICAN1_H', 'I-CAN1 high, 500 kbit/s'),
    ('A', 10): ('A10_KL15', 'Ignition KL15'),
    ('A', 16): ('A16_ICAN1_L', 'I-CAN1 low'),
    ('A', 27): ('A27_IDS_WAKE', 'Cluster (driver display) wake'),
    ('A', 28): ('A28_CID_WAKE', 'Centre display and touch bar wake'),
}
PAIRS = [('A09_ICAN1_H', 'A16_ICAN1_L')]


def circuits():
    """[(bay, n)] of every pass-through position (the blank 7 has no blade and no net)."""
    return [(b, n) for b in 'AB' for n in range(1, 30) if n != BLANK]


def net_of(bay, n):
    if n == BLANK:
        return None
    f = FUNCTION.get((bay, n))
    return f[0] if f else f'{bay}{n:02d}'


def pad_name(bay, n):
    return f'{bay}{n}'


# --------------------------------------------------------------------------- tap outputs
# J3 Micro-Fit 3.0 2x3 (43045-0610) and J6 JST GH 11 (SM11B-GHS-TB): the Nova Core leads. Each has the same pin-out as
# the Nova Core connector it plugs into (J3 = Nova J1 power, J6 = Nova J2 harness), so both leads are straight 1:1
# cables with the same plug on each end. Molex numbering on J3: pins 1-3 one row, 4-6 the other.
# J4, J5 JST GH 4 (SM04B-GHS-TB): straight 1:1 GH 4 leads to the two video cards' J4 (1 wake, 2/3 spare, 4 ground).
LEAD = [
    # connector, pin, net on the adapter (None: not connected), destination, destination pin, what
    ('J3', 1, 'KL30_F', 'Nova Core J1', 1, 'SW12: main 12 V (ICC A1 KL30, constant, fused 5 A here)'),
    ('J3', 2, 'KL30_F', 'Nova Core J1', 2, 'KL30: always-on 12 V (the same fused KL30)'),
    ('J3', 3, 'KL30_F', 'Nova Core J1', 3, 'SW12 (second pin, shares the current)'),
    ('J3', 4, 'GND', 'Nova Core J1', 4, 'Ground (ICC A5)'),
    ('J3', 5, 'IGN_SENSE', 'Nova Core J1', 5, 'WAKE: ignition KL15 (ICC A10) through 10k'),
    ('J3', 6, 'GND', 'Nova Core J1', 6, 'Ground (ICC A5)'),
    ('J6', 1, None, 'Nova Core J2', 1, 'HARN_12V: not connected (Nova takes no power from this lead)'),
    ('J6', 2, 'GND', 'Nova Core J2', 2, 'Ground reference for CAN'),
    ('J6', 3, 'GND', 'Nova Core J2', 3, 'Ground'),
    ('J6', 4, 'A09_ICAN1_H', 'Nova Core J2', 4, 'CAN1_H = I-CAN1 high (ICC A9), nothing in series'),
    ('J6', 5, 'A16_ICAN1_L', 'Nova Core J2', 5, 'CAN1_L = I-CAN1 low (ICC A16), nothing in series'),
] + [('J6', n, None, 'Nova Core J2', n, 'CAN2-4: not connected') for n in range(6, 12)] + [
    ('J4', 1, 'WAKE28_TAP', 'Video card 1 J4', 1, 'Cable #28 (ICC A28, CID wake) through a 0.5 A PTC'),
    ('J4', 2, None, 'Video card 1 J4', 2, 'Spare: not connected on the adapter'),
    ('J4', 3, None, 'Video card 1 J4', 3, 'Spare: not connected on the adapter'),
    ('J4', 4, 'GND', 'Video card 1 J4', 4, "ICC ground (A5): the wake wire's return"),
    ('J5', 1, 'WAKE27_TAP', 'Video card 2 J4', 1, 'Cluster wake (ICC A27, IDS wake) through a 0.5 A PTC'),
    ('J5', 2, None, 'Video card 2 J4', 2, 'Spare: not connected on the adapter'),
    ('J5', 3, None, 'Video card 2 J4', 3, 'Spare: not connected on the adapter'),
    ('J5', 4, 'GND', 'Video card 2 J4', 4, "ICC ground (A5): the wake wire's return"),
]


def lead_pins(conn):
    return {str(p): net for c, p, net, *_ in LEAD if c == conn and net}

# ref, symbol, value, footprint, pins, lcsc, mpn, mfr, note
FP_HEADER = 'icc:Molex_stAK50h_160013-0641_2x28_Hybrid_Horizontal'
FP_PIGTAIL = 'icc:ICC_Pigtail_2x28_SolderHoles'
FP_TIES = 'icc:Cable_Tie_Slots_4x_1.6x4mm'
TIE_SLOTS_X = (-19.0, -1.3, 1.3, 19.0)       # header frame, at y = TIE_SLOTS_Y
TIE_SLOTS_Y = 49.0
TIE_SLOT_W, TIE_SLOT_L = 1.6, 4.0
FP_FUSE ='icc:Fuseholder_Blade_Mini_Littelfuse_01530008Z'
