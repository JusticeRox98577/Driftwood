"""Route the critical nets of ocean-live-device.kicad_pcb by script and LOCK them, so a later
autorouter pass (Freerouting via Specctra DSN) keeps them as fixed wiring.

Run AFTER tools/gen_pcb.py, with KiCad's own Python (has pcbnew):
    "C:\\Program Files\\KiCad\\10.0\\bin\\python.exe" tools\\route_critical.py
then tools/check_pcb.py for DRC and the SVG exports.

Re-running deletes every LOCKED track and via on the board (this script's output) and lays them
again; unlocked tracks/vias (e.g. an autorouter's) are left alone. Zones are refilled at the end.

What is routed (coordinates are board-local mm, origin at the board's top-left corner; most end
points are looked up from pads, so small placement edits in gen_pcb.py carry through):
  1. 12 V: J5.1 -> R8 -> F1 -> D1 (TVS) / Q1 (reverse FET) -> C32/FB2/C1 pi filter -> C2/U1 VIN,
     wide (0.5-0.8 mm); Q1 gate network; VBAT_P feed to the divider switch Q2 (B.Cu) and the
     switched divider DIV_TOP -> R1 (B.Cu) -> VBAT_SENSE -> R2/C9/TP6/D5 -> U3 AIN0 (pin 73).
  2. Buck U1: C2 across VIN/PGND (hot loop on F.Cu), VCC and BOOT caps, SW node U1.5 -> C4 -> L1
     (short, 0.6 mm), output L1 -> C5/C6/C7 -> TP4 (0.8 mm) with two vias into the In2 5V0 plane,
     FB/VOUT pin sensing that plane through its own via, GND vias at every cap pad.
  3. nRF9151: VDD_SIP pin 14 -> C12 direct, C13/C12/C34/FB1 tied by vias to the In2 VDD_SIP
     island, 5V0 feed into FB1/C10 from the In2 5V0 plane, DEC0 -> C15, VDD_GPIO pin 65 -> C16
     (100 nF at the pin) with 3V3 brought from U2/C8/C17 on B.Cu, U2 5V0 input via; GND vias at
     the module corners and cap pads; six perimeter GND pins tied to the centre GND pads.
  4. RF: U3 ANT (pin 35) -> C19 (DNP shunt) -> R11 -> C20 (DNP shunt) -> J1 u.FL as 0.32 mm
     CPWG (0.20 mm gap = RF class clearance to the F.Cu GND pour), fenced with GND vias.
  5. CAN x4: J5 -> PESD1CAN (pass-through, GND via at pin 3) -> test pads -> 0R bypass / DNP CMC ->
     H/L swap (one via pair, L on B.Cu for ~2.6 mm) -> transceiver pins 7/6, 0.2 mm tracks.
  6. SPI clock: U3 SCK -> R23 -> flash and the four MCP2518FD SCK pins (F.Cu to CH1 and the
     flash, a B.Cu trunk under the controller column to CH2-CH4).
  7. GND: a via next to each GND pad of the parts above and of every other fitted part, edge and
     grid stitching in open areas (the CAN block, nRF escape area and SIM area are left free for
     the autorouter), then all zones are refilled.
"""
import math
import sys
from pathlib import Path

import pcbnew

HW = Path(__file__).resolve().parents[1]
PCB = HW / "ocean-live-device.kicad_pcb"
OX, OY = 100.0, 60.0            # must match gen_pcb.py
BW, BH = 86.0, 48.0
ROW_Y = {1: 18.5, 2: 27.0, 3: 35.5, 4: 44.0}
ESD_Y = {1: 20.55, 2: 24.1, 3: 27.65, 4: 31.2}

MM = pcbnew.FromMM
F, B = pcbnew.F_Cu, pcbnew.B_Cu

board = pcbnew.LoadBoard(str(PCB))
_netcache = {}
added = {"tracks": 0, "vias": 0}


def net(name):
    if name not in _netcache:
        n = board.FindNet(name)
        if n is None:
            raise SystemExit(f"net not found: {name}")
        _netcache[name] = n
    return _netcache[name]


def V2(x, y):
    return pcbnew.VECTOR2I(MM(OX + x), MM(OY + y))


def loc(v):
    return (pcbnew.ToMM(v.x) - OX, pcbnew.ToMM(v.y) - OY)


def pad(ref, num):
    fp = board.FindFootprintByReference(ref)
    if fp is None:
        raise SystemExit(f"no footprint {ref}")
    for p in fp.Pads():
        if p.GetNumber() == num:
            return p
    raise SystemExit(f"no pad {ref}.{num}")


def pt(spec):
    """(x, y) tuple or 'REF.PAD' -> board-local (x, y)."""
    if isinstance(spec, str):
        ref, num = spec.rsplit(".", 1)
        return loc(pad(ref, num).GetPosition())
    return spec


def T(netname, pts, w, layer=F):
    """Polyline of locked tracks through pts (tuples or 'REF.PAD')."""
    xy = [pt(p) for p in pts]
    for (x0, y0), (x1, y1) in zip(xy, xy[1:]):
        if abs(x0 - x1) < 1e-6 and abs(y0 - y1) < 1e-6:
            continue
        t = pcbnew.PCB_TRACK(board)
        t.SetStart(V2(x0, y0))
        t.SetEnd(V2(x1, y1))
        t.SetWidth(MM(w))
        t.SetLayer(layer)
        t.SetNet(net(netname))
        t.SetLocked(True)
        board.Add(t)
        added["tracks"] += 1


def VIA(netname, x, y, d=0.6, drill=0.3):
    v = pcbnew.PCB_VIA(board)
    v.SetViaType(pcbnew.VIATYPE_THROUGH)
    v.SetLayerPair(F, B)
    v.SetPosition(V2(x, y))
    v.SetWidth(MM(d))
    v.SetDrill(MM(drill))
    v.SetNet(net(netname))
    v.SetLocked(True)
    board.Add(v)
    added["vias"] += 1
    return v


# ----------------------------------------------------------------------------- clean slate
def remove_locked():
    gone = [t for t in board.GetTracks() if t.IsLocked()]
    for t in gone:
        board.Delete(t)                  # Delete (not Remove): frees the item, no dangling SWIG proxies
    return len(gone)


# ----------------------------------------------------------------------------- 1. 12 V path
def route_12v():
    P, PW = 0.5, 0.8
    T("/OBD16", ["J5.1", (7.55, 17.75), "R8.1"], P)
    T("/OBD16", ["R8.1", (8.875, 17.6), "TP1.1"], 0.4)
    T("/OBD16_B", ["R8.2", (8.3, 13.6), (10.1, 11.8), "F1.1"], P)
    T("/OBD16_B", ["R8.2", "TP2.1"], 0.4)
    # F1 -> Q1 (VIN_F side) and the TVS
    T("/VIN_F", ["F1.2", (14.6, 11.2), (15.0, 10.8), "Q1.3"], PW)
    T("/VIN_F", [(14.6, 11.2), (14.6, 6.4), (16.0, 5.0), "D1.1"], PW)
    # Q1 -> D2 (gate-source zener) -> C32; gate to D2 and R3
    T("/VBAT_RP", ["Q1.2", (18.9, 9.85), (19.6, 9.15), "D2.1"], 0.6)
    T("/VBAT_RP", ["D2.1", (20.3, 6.6), (21.0, 5.9), "C32.1"], 0.6)
    T("/Q1_G", ["Q1.1", (18.64, 12.45), "D2.2"], 0.25)
    T("/Q1_G", ["Q1.1", (17.6, 12.25), (16.89, 12.96), "R3.1"], 0.25)
    # pi filter in one line: C32 -> FB2 -> C1
    T("/VBAT_RP", ["C32.1", "FB2.1"], PW)
    T("/VBAT_P", ["FB2.2", "C1.1"], PW)
    T("/VBAT_P", ["C1.1", (28.3, 4.5), (29.4, 4.45), "C31.1"], PW)        # C31 = DNP damping cap
    T("/VBAT_P", ["C1.1", (27.45, 6.4), (27.45, 9.0), (27.45, 11.775), "C2.1"], 0.6)
    T("/VBAT_P", [(27.45, 9.0), "TP3.1"], 0.4)
    T("/VBAT_P", ["C2.1", (29.4, 11.91), "U1.4"], 0.6)
    T("/VBAT_P", ["U1.3", "U1.4"], 0.25)                                    # EN tied to VIN
    # VBAT_P to the divider switch Q2 / R4: B.Cu along y 7.6 (above the B.Cu SW-node keepout)
    T("/VBAT_P", [(29.4, 4.45), (29.4, 6.2)], 0.4)
    VIA("/VBAT_P", 29.4, 6.2)
    T("/VBAT_P", [(29.4, 6.2), (29.4, 7.6), (59.6, 7.6), (59.6, 3.55)], 0.3, B)
    VIA("/VBAT_P", 59.6, 3.55)
    T("/VBAT_P", [(59.6, 3.55), "Q2.2", (64.2, 3.55), "R4.1"], 0.3)
    # switched divider: Q2 drain (DIV_TOP) -> B.Cu -> R1 top pad
    T("/DIV_TOP", ["Q2.3", (62.938, 1.2)], 0.3)
    VIA("/DIV_TOP", 62.938, 1.2)
    T("/DIV_TOP", [(62.938, 1.2), (62.0, 2.14), (62.0, 17.9), (61.3, 18.6), (60.2, 18.6)], 0.3, B)
    VIA("/DIV_TOP", 60.2, 18.6)
    T("/DIV_TOP", [(60.2, 18.6), "R1.1"], 0.3)
    # VBAT_SENSE node: R1.2 -> R2 -> C9 -> TP6 -> D5 (DNP) and one trace to AIN0 (U3 pin 73)
    T("/VBAT_SENSE", ["R1.2", "R2.1", (60.5, 23.45), "C9.1", "TP6.1", "D5.2"], 0.25)
    T("/VBAT_SENSE", [(60.5, 23.45), (64.9, 23.45), (65.1, 23.25), "U3.73"], 0.15)
    T("/GND", ["R2.2", (61.6, 21.95)], 0.3)
    VIA("/GND", 61.6, 21.95)
    T("/GND", ["C9.2", (61.45, 25.0)], 0.3)
    VIA("/GND", 61.45, 25.0)
    # GND: J5 pins 2/3 (harness return), TVS D1 (surge path), pi-filter caps
    T("/GND", ["J5.2", "J5.3"], 0.4)
    T("/GND", ["J5.2", (6.55, 19.0)], 0.4)
    VIA("/GND", 6.55, 19.0)
    for y in (2.9, 4.0, 5.1):
        T("/GND", [(8.45, y), (9.3, y)], 0.5)
        VIA("/GND", 8.45, y)
    for x in (9.7, 10.9):
        T("/GND", [(x, 6.25), (x, 5.3)], 0.5)
        VIA("/GND", x, 6.25)
    for ref, xs in (("C32", (19.75, 22.4)), ("C1", (26.0, 28.8))):
        for x in xs:
            T("/GND", [f"{ref}.2", (x, 2.525)], 0.4)
            VIA("/GND", x, 2.525)


# ----------------------------------------------------------------------------- 2. buck
def route_buck():
    # hot loop: C2 (100 nF) straight across U1 VIN (pin 4) / PGND (pin 1), GND vias at both ends
    T("/GND", ["C2.2", (29.5, 10.09), "U1.1"], 0.4)
    T("/GND", ["U1.1", (31.0, 10.09)], 0.3)                  # pin 1 -> exposed GND pin 9
    T("/GND", ["C2.2", (28.6, 9.35)], 0.4)
    VIA("/GND", 28.6, 9.35)
    T("/GND", ["U1.1", (30.65, 9.3)], 0.3)
    VIA("/GND", 30.65, 9.3)
    # FB/VOUT (fixed 5 V part): senses the In2 5V0 plane through its own via next to the pin
    T("/5V0", ["U1.8", (32.0, 9.15)], 0.25)
    VIA("/5V0", 32.0, 9.15)
    # VCC and BOOT caps
    T("/BUCK_VCC", ["U1.7", (32.55, 10.76), "C3.1"], 0.2)
    T("/GND", ["C3.2", (33.1, 8.65)], 0.3)
    VIA("/GND", 33.1, 8.65)
    T("/BUCK_BOOT", ["U1.6", (32.55, 11.26), "C4.1"], 0.2)
    # SW node: pin 5 -> C4 -> L1, kept short; DNP snubber R22/C33 hangs off it
    T("/BUCK_SW", ["U1.5", (31.89, 12.88), "C4.2", (34.45, 12.88), "L1.1"], 0.6)
    T("/BUCK_SW", [(31.89, 12.88), "R22.1"], 0.4)
    T("/SNUB", ["R22.2", (27.3, 13.5), "C33.1"], 0.25)
    # output: L1 -> C5 -> C6 -> TP4 (0.8 mm), C7, two vias into the In2 5V0 plane
    T("/5V0", ["L1.2", (38.0, 12.15), (40.12, 12.15), "C5.1", "C6.1", (44.3, 12.15), "TP4.1"], 0.8)
    T("/5V0", [(40.12, 12.15), "C7.1"], 0.4)
    T("/5V0", ["C6.1", (42.8, 13.45)], 0.6)
    VIA("/5V0", 42.8, 13.45, 0.8, 0.4)
    T("/5V0", [(44.3, 12.15), (44.3, 13.2)], 0.6)
    VIA("/5V0", 44.3, 13.2, 0.8, 0.4)
    for ref in ("C5", "C6"):
        x, _ = pt(f"{ref}.2")
        T("/GND", [f"{ref}.2", (x, 9.3)], 0.5)
        VIA("/GND", x, 9.3)


# ----------------------------------------------------------------------------- 3. nRF supply
def route_nrf_supply():
    # 5V0 from the In2 plane strip (x 59.3-61.3) into FB1 and its input cap C10
    VIA("/5V0", 60.25, 30.85, 0.8, 0.4)
    T("/5V0", [(60.25, 30.85), (61.12, 30.85), (63.238, 30.85), "FB1.1"], 0.5)
    T("/5V0", [(61.12, 30.85), "C10.1"], 0.4)
    # VDD_SIP: pin 14 straight down to C12 (0.3 mm between the GND pins 13/15, then 0.6 mm)
    T("/VDD_SIP", ["U3.14", (72.75, 28.3)], 0.3)
    T("/VDD_SIP", [(72.75, 28.3), (72.55, 28.8), "C12.1"], 0.6)
    # FB1 out and the other bulk caps tie in through the In2 VDD_SIP island
    for spec, (x, y) in (("FB1.2", (66.4, 29.85)), ("C13.1", (69.425, 31.35)),
                         ("C12.1", (72.55, 31.5)), ("C34.1", (76.15, 31.5))):
        T("/VDD_SIP", [spec, (x, y)], 0.5)
        VIA("/VDD_SIP", x, y, 0.8, 0.4)
    for spec, (x, y) in (("C13.2", (71.2, 31.35)), ("C12.2", (74.45, 31.45)),
                         ("C34.2", (78.05, 31.45)), ("C15.2", (78.9, 26.8))):
        T("/GND", [spec, (x, y)], 0.4)
        VIA("/GND", x, y)
    # DEC0
    T("/DEC0", ["U3.24", "C15.1"], 0.25)
    # VDD_GPIO (pin 65): C16 100 nF at the pin, GND side on pin 66; 3V3 arrives on B.Cu from U2
    T("/3V3", ["U3.65", (64.9, 19.25), "C16.1"], 0.2)
    T("/GND", ["U3.66", (64.9, 19.75), "C16.2"], 0.2)
    T("/3V3", ["C16.1", (63.7, 18.85)], 0.3)
    VIA("/3V3", 63.7, 18.85)
    T("/3V3", [(63.7, 18.85), (68.2, 14.35)], 0.3, B)
    VIA("/3V3", 68.2, 14.35)
    T("/3V3", [(68.2, 14.35), (69.57, 12.98), "C17.1", "C8.1", (73.38, 12.98), "U2.2"], 0.4)
    # U2 (3V3 LDO) input from the In2 5V0 strip, C11 at its input
    T("/5V0", ["U2.3", (76.6, 12.98), (76.9, 12.98), "C11.1"], 0.5)
    T("/5V0", [(76.9, 12.98), (76.9, 13.75)], 0.5)
    VIA("/5V0", 76.9, 13.75, 0.8, 0.4)
    # module GND: vias just outside the four corner GND pads
    for p, (x, y) in (("U3.60", (65.2, 15.7)), ("U3.41", (76.8, 15.7)),
                      ("U3.20", (76.8, 28.3)), ("U3.1", (65.2, 28.3))):
        T("/GND", [p, (x, y)], 0.3)
        VIA("/GND", x, y)
    # perimeter GND pins -> centre GND pads (the centre pads have no vias: no via-in-pad)
    for p, end in (("U3.66", (67.5, 19.75)), ("U3.71", (66.6, 22.25)), ("U3.76", (67.5, 24.75)),
                   ("U3.25", (74.5, 24.75)), ("U3.30", (75.4, 22.25)), ("U3.36", (74.5, 19.25))):
        T("/GND", [p, end], 0.2)
    T("/GND", ["U3.30", (77.15, 22.25)], 0.25)
    VIA("/GND", 77.15, 22.25)
    T("/GND", ["U3.112", (67.6, 20.5), "U3.111"], 0.4)
    # GND pins the pour cannot reach: 7 into the centre-pad gap, 13/15 to the C13/C12 ground pads
    # (pin 15 next to VDD_SIP pin 14 is C12's return), 34 (below ANT) to a via, 38 to pin 39
    T("/GND", ["U3.7", (69.25, 25.0)], 0.2)
    T("/GND", ["U3.13", (72.25, 27.95), (71.5, 28.7), "C13.2"], 0.15)
    T("/GND", ["U3.15", (73.35, 27.9), (73.35, 29.2), "C12.2"], 0.15)
    T("/GND", ["U3.34", (76.6, 20.25), (76.95, 20.75)], 0.2)
    VIA("/GND", 76.95, 20.75)
    T("/GND", ["U3.38", "U3.39"], 0.2)


# ----------------------------------------------------------------------------- 4. RF
def route_rf():
    T("/ANT_RF", ["U3.35", (76.65, 19.75)], 0.25)            # neck between GND pins 34/36
    T("/ANT_RF", [(76.65, 19.75), (77.4, 19.75), "R11.1"], 0.32)
    T("/ANT_RF", [(77.4, 19.75), "C19.1"], 0.32)
    T("/ANT_UFL", ["R11.2", (79.0, 19.75), "J1.1"], 0.32)
    T("/ANT_UFL", [(79.0, 19.75), "C20.1"], 0.32)
    for ref in ("C19", "C20"):
        x, y = pt(f"{ref}.2")
        T("/GND", [f"{ref}.2", (x, y - 0.75)], 0.3)
        VIA("/GND", x, y - 0.75)
    # u.FL ground pads: two vias each, outboard of the signal pad
    for (px, py), vs in (((82.5, 18.275), ((82.5, 17.2), (84.1, 18.275))),
                         ((82.5, 21.225), ((82.5, 22.3), (84.1, 21.225)))):
        for x, y in vs:
            T("/GND", [(px, py), (x, y)], 0.4)
            VIA("/GND", x, y)


# ----------------------------------------------------------------------------- 5. CAN
def route_can():
    W = 0.2
    # J5 -> ESD pads
    T("/CAN1_HC", ["J5.4", (5.8, 21.5), (7.7, 19.6), "D101.1"], W)
    T("/CAN1_LC", ["J5.5", (6.45, 22.75), (7.7, 21.5), "D101.2"], W)
    T("/CAN2_HC", ["J5.6", (6.85, 24.0), (7.7, 23.15), "D201.1"], W)
    T("/CAN2_LC", ["J5.7", (7.5, 25.25), (7.7, 25.05), "D201.2"], W)
    T("/CAN3_HC", ["J5.8", (7.5, 26.5), (7.7, 26.7), "D301.1"], W)
    T("/CAN3_LC", ["J5.9", (6.85, 27.75), (7.7, 28.6), "D301.2"], W)
    T("/CAN4_HC", ["J5.10", (6.45, 29.0), (7.7, 30.25), "D401.1"], W)
    T("/CAN4_LC", ["J5.11", (5.8, 30.25), (7.7, 32.15), "D401.2"], W)
    # ESD pin 3 -> GND via between H and L, just east of the package
    for n, yc in ESD_Y.items():
        T("/GND", [f"D{n}01.3", (11.9, yc)], 0.3)
        VIA("/GND", 11.9, yc)
    # ESD -> test pads -> 0R bypass pad 1 (+ CMC pin 1/2 branch). Nested L-shapes keep it planar.
    hc = {
        1: ["D101.1", (12.5, 19.6), (16.2, 15.9), "TP101.1"],
        2: ["D201.1", (12.5, 23.15), (13.75, 24.4), "TP201.1"],
        3: ["D301.1", (12.5, 26.7), (13.1, 27.3), (15.85, 27.3), (15.85, 32.9), "TP301.1"],
        4: ["D401.1", (12.5, 30.25), (13.75, 31.5), (14.45, 31.5), (14.45, 41.4), "TP401.1"],
    }
    lc = {
        1: ["D101.2", (16.2, 21.5), (16.6, 21.1), "TP102.1"],
        2: ["D201.2", (16.6, 25.05), (16.6, 28.5), "TP202.1"],
        3: ["D301.2", (12.5, 28.6), (13.15, 27.95), (15.2, 27.95), (15.2, 38.1), "TP302.1"],
        4: ["D401.2", (13.8, 32.15), (13.8, 46.6), "TP402.1"],
    }
    for n, y in ROW_Y.items():
        cmc_x = pt(f"L{n}01.1")[0]
        T(f"/CAN{n}_HC", hc[n] + [(cmc_x, y - 2.6), f"R{n}01.1"], W)
        T(f"/CAN{n}_HC", [(cmc_x, y - 2.6), f"L{n}01.1"], W)
        T(f"/CAN{n}_LC", lc[n] + [(cmc_x, y + 2.6), f"R{n}02.1"], W)
        T(f"/CAN{n}_LC", [(cmc_x, y + 2.6), f"L{n}01.2"], W)
        # bus side: R(n)01.2 / CMC.4 = H (top), R(n)02.2 / CMC.3 = L (bottom); transceiver has L
        # above H, so H stays on F.Cu and L crosses under it on B.Cu (one via pair)
        hx = pt(f"L{n}01.4")[0]
        T(f"/CAN{n}_H", [f"R{n}01.2", (hx, y - 2.6), f"L{n}01.4", (25.4, y - 1.25),
                         (27.285, y + 0.635), f"U{n}02.7"], W)
        T(f"/CAN{n}_L", [f"R{n}02.2", (hx, y + 2.6), f"L{n}01.3", (25.6, y + 1.25)], W)
        VIA(f"/CAN{n}_L", 25.6, y + 1.25)
        T(f"/CAN{n}_L", [(25.6, y + 1.25), (27.4, y - 0.635)], W, B)
        VIA(f"/CAN{n}_L", 27.4, y - 0.635)
        T(f"/CAN{n}_L", [(27.4, y - 0.635), f"U{n}02.6"], W)


# ----------------------------------------------------------------------------- 6. SPI clock
def route_sck():
    T("/CAN_SCK", ["U3.61", (65.3, 17.25), (63.65, 15.6), "R23.1"], 0.2)
    # R23 -> flash SCK (under the SOIC body)
    T("/CAN_SCK_C", ["R23.2", (62.39, 14.9), (63.2, 14.09), (63.2, 13.2), (63.765, 12.635), "U15.6"], 0.2)
    # R23 -> west along y 14.65 above CAN row 1 -> CH1 SCK; B.Cu trunk down the pin-10 column
    T("/CAN_SCK_C", ["R23.2", (61.44, 14.65), (43.67, 14.65), "U101.10"], 0.2)
    VIA("/CAN_SCK_C", 43.67, 14.65)
    ys = [ROW_Y[n] - 4.3 for n in (2, 3, 4)]
    T("/CAN_SCK_C", [(43.67, 14.65)] + [(43.67, y) for y in ys], 0.2, B)
    for n, y in zip((2, 3, 4), ys):
        VIA("/CAN_SCK_C", 43.67, y)
        T("/CAN_SCK_C", [(43.67, y), f"U{n}01.10"], 0.2)


# ----------------------------------------------------------------------------- 7. GND vias
POWER = {"/OBD16", "/OBD16_B", "/VIN_F", "/VBAT_RP", "/VBAT_P", "/5V0", "/5V_CAN", "/3V3_CAN",
         "/3V3", "/VDD_SIP"}


def clr_for(netname):
    """Net-class clearance (Power / CAN / RF = 0.2 mm, else 0.15 mm), see gen_pcb.NETCLASSES."""
    if netname in POWER or netname.startswith(("/ANT", "/CAN1_", "/CAN2_", "/CAN3_", "/CAN4_")):
        return 0.2
    return 0.15


def build_obstacles():
    pads = [p for fp in board.GetFootprints() for p in fp.Pads()]
    tracks = [t for t in board.GetTracks() if t.Type() == pcbnew.PCB_TRACE_T or t.Type() == pcbnew.PCB_ARC_T]
    vias = [t for t in board.GetTracks() if t.Type() == pcbnew.PCB_VIA_T]
    keep = [z for z in board.Zones() if z.GetIsRuleArea() and z.GetDoNotAllowVias()]
    return pads, tracks, vias, keep


NO_VIA_FP = ("U3", "J3")         # LGA module and the SIM holder's marked area: no vias inside


def courtyard_boxes(refs=None, grow=0.0):
    out = []
    for fp in board.GetFootprints():
        if refs is not None and fp.GetReference() not in refs:
            continue
        cy = fp.GetCourtyard(pcbnew.F_CrtYd)
        if cy.OutlineCount() == 0:
            continue
        bb = cy.BBox()
        x0, y0 = loc(pcbnew.VECTOR2I(bb.GetLeft(), bb.GetTop()))
        x1, y1 = loc(pcbnew.VECTOR2I(bb.GetRight(), bb.GetBottom()))
        out.append((fp.GetReference(), x0 - grow, y0 - grow, x1 + grow, y1 + grow))
    return out


NO_VIA_BOXES = courtyard_boxes(NO_VIA_FP)


def via_ok(x, y, r=0.3, extra=0.0, obst=None, own_pad=None, min_via_gap=0.25):
    """True when a GND via of radius r at (x, y) keeps clearance from everything else."""
    if not (0.3 + r + 0.2 <= x <= BW - 0.3 - r - 0.2 and 0.3 + r + 0.2 <= y <= BH - 0.3 - r - 0.2):
        return False
    for _, x0, y0, x1, y1 in NO_VIA_BOXES:
        if x0 - r <= x <= x1 + r and y0 - r <= y <= y1 + r:
            return False
    pads, tracks, vias, keep = obst
    P = V2(x, y)
    for p in pads:
        nn = p.GetNetname()
        if p.GetAttribute() in (pcbnew.PAD_ATTRIB_NPTH,):
            if p.HitTest(P, MM(r + 0.3)):
                return False
            continue
        if nn == "/GND":
            if p.HitTest(P, MM(r + 0.05)):          # never in a pad
                return False
        elif p.HitTest(P, MM(r + max(0.2, clr_for(nn)) + extra)):
            return False
    for t in tracks:
        if t.GetNetname() == "/GND":
            continue
        if t.HitTest(P, MM(r + max(0.2, clr_for(t.GetNetname())) + extra)):
            return False
    for v in vias:
        if v.HitTest(P, MM(r + min_via_gap)):
            return False
    for z in keep:                     # rule areas here are all rectangles: test the inflated box
        bb = z.GetBoundingBox()
        x0, y0 = loc(pcbnew.VECTOR2I(bb.GetLeft(), bb.GetTop()))
        x1, y1 = loc(pcbnew.VECTOR2I(bb.GetRight(), bb.GetBottom()))
        if x0 - r - 0.05 <= x <= x1 + r + 0.05 and y0 - r - 0.05 <= y <= y1 + r + 0.05:
            return False
    return True


def seg_ok(a, b, w, obst, src_pad):
    """F.Cu stub track a->b (GND) keeps clearance from other-net pads/tracks/vias (sampled)."""
    pads, tracks, vias, _ = obst
    n = max(2, int(math.dist(a, b) / 0.08))
    for i in range(n + 1):
        x = a[0] + (b[0] - a[0]) * i / n
        y = a[1] + (b[1] - a[1]) * i / n
        P = V2(x, y)
        for p in pads:
            if p.GetNetname() == "/GND":
                continue
            if p.HitTest(P, MM(w / 2 + max(0.2, clr_for(p.GetNetname())))):
                return False
        for t in tracks:                 # the stub is on F.Cu: only F.Cu tracks matter
            if (t.GetLayer() == F and t.GetNetname() != "/GND"
                    and t.HitTest(P, MM(w / 2 + max(0.2, clr_for(t.GetNetname()))))):
                return False
        for v in vias:
            if v.GetNetname() != "/GND" and v.HitTest(P, MM(w / 2 + 0.2)):
                return False
    return True


def has_gnd_via_near(x, y, dist, obst):
    for v in obst[2]:
        if v.GetNetname() == "/GND" and math.dist(loc(v.GetPosition()), (x, y)) <= dist:
            return True
    return False


AUTO_SKIP = {"U3", "J3", "J1", "J5", "U1", "D1", "C2", "C3", "C5", "C6", "C1", "C32", "C13", "C12",
             "C34", "C15", "C19", "C20", "C16", "R2", "C9", "D101", "D201", "D301", "D401"}


def gnd_pad_vias():
    """A GND via next to every GND SMD pad of the fitted parts not handled above."""
    obst = build_obstacles()
    placed, failed = 0, []
    for fp in sorted(board.GetFootprints(), key=lambda f: f.GetReference()):
        ref = fp.GetReference()
        if ref in AUTO_SKIP or fp.IsDNP() or ref.startswith(("H", "FID")):
            continue
        fx, fy = loc(fp.GetPosition())
        for p in fp.Pads():
            if p.GetNetname() != "/GND" or p.GetAttribute() != pcbnew.PAD_ATTRIB_SMD:
                continue
            px, py = loc(p.GetPosition())
            if has_gnd_via_near(px, py, 1.3, obst):
                continue
            bb = p.GetBoundingBox()
            hw, hh = pcbnew.ToMM(bb.GetWidth()) / 2, pcbnew.ToMM(bb.GetHeight()) / 2
            out = (px - fx, py - fy)
            dirs = [(1, 0), (-1, 0), (0, 1), (0, -1), (0.7071, 0.7071), (-0.7071, 0.7071),
                    (0.7071, -0.7071), (-0.7071, -0.7071)]
            if math.hypot(*out) > 0.1:
                dirs.sort(key=lambda d: -(d[0] * out[0] + d[1] * out[1]) / math.hypot(*out))
            done = False
            for extra in (0.0, 0.3, 0.6, 1.0):
                for dx, dy in dirs:
                    reach = (abs(dx) * hw + abs(dy) * hh) + 0.3 + 0.15 + extra
                    x, y = px + dx * reach, py + dy * reach
                    if via_ok(x, y, obst=obst) and seg_ok((px, py), (x, y), 0.3, obst, p):
                        T("/GND", [(px, py), (x, y)], 0.3)
                        obst[2].append(VIA("/GND", x, y))
                        placed += 1
                        done = True
                        break
                if done:
                    break
            if not done:
                failed.append(f"{ref}.{p.GetNumber()}")
    return placed, failed


# no grid stitching here: left free for the autorouter (CAN block, nRF escapes, SIM area)
RESERVE = [(26.5, 13.4, 59.3, 47.8), (58.5, 13.8, 65.3, 28.6), (61.0, 28.3, 79.6, 32.6),
           (59.0, 32.0, 79.6, 48.0)]


def stitching():
    obst = build_obstacles()
    boxes = courtyard_boxes(grow=0.15)
    n_rf = n_edge = n_grid = 0
    # RF fence: both sides of the 50 ohm line, as close as the RF clearance allows
    for yy in (19.75 - 0.85, 19.75 + 0.85, 19.75 - 1.1, 19.75 + 1.1):
        x = 76.7
        while x <= 80.6:
            if via_ok(x, yy, obst=obst, min_via_gap=0.3) and not has_gnd_via_near(x, yy, 0.85, obst):
                obst[2].append(VIA("/GND", x, yy))
                n_rf += 1
            x += 0.15
    # board-edge row, 0.9 mm in, ~2 mm pitch
    def in_box(x, y, grow=0.0):
        return any(x0 - grow <= x <= x1 + grow and y0 - grow <= y <= y1 + grow for _, x0, y0, x1, y1 in boxes)
    edge_pts = []
    for i in range(int((BW - 2) / 2.0) + 1):
        edge_pts += [(1.0 + i * 2.0, 0.9), (1.0 + i * 2.0, BH - 0.9)]
    for i in range(int((BH - 2) / 2.0) + 1):
        edge_pts += [(0.9, 1.0 + i * 2.0), (BW - 0.9, 1.0 + i * 2.0)]
    for x, y in edge_pts:
        if in_box(x, y) or has_gnd_via_near(x, y, 1.5, obst):
            continue
        if via_ok(x, y, extra=0.1, obst=obst):
            obst[2].append(VIA("/GND", x, y))
            n_edge += 1
    # open-area grid, 2.5 mm pitch, away from parts and the autorouter's reserve
    y = 1.5
    while y < BH - 1.0:
        x = 1.5
        while x < BW - 1.0:
            if not (in_box(x, y) or any(x0 <= x <= x1 and y0 <= y <= y1 for x0, y0, x1, y1 in RESERVE)
                    or has_gnd_via_near(x, y, 1.6, obst)) and via_ok(x, y, extra=0.15, obst=obst):
                obst[2].append(VIA("/GND", x, y))
                n_grid += 1
            x += 2.5
        y += 2.5
    return n_rf, n_edge, n_grid


# ----------------------------------------------------------------------------- main
def main():
    removed = remove_locked()
    route_12v()
    route_buck()
    route_nrf_supply()
    route_rf()
    route_can()
    route_sck()
    manual = dict(added)
    placed, failed = gnd_pad_vias()
    n_rf, n_edge, n_grid = stitching()
    print(f"removed {removed} old locked items")
    print(f"critical routing: {manual['tracks']} track segments, {manual['vias']} vias")
    print(f"GND pad vias: {placed} placed, no room for: {', '.join(failed) or 'none'}")
    print(f"stitching vias: RF fence {n_rf}, board edge {n_edge}, open-area grid {n_grid}")
    print("filling zones ...")
    pcbnew.ZONE_FILLER(board).Fill(board.Zones())
    pcbnew.SaveBoard(str(PCB), board)
    print(f"saved {PCB.name}: {added['tracks']} tracks, {added['vias']} vias (all locked)")


if __name__ == "__main__":
    main()
