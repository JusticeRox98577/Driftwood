"""Finish the routing that tools/autoroute.py leaves open (the nRF9151 escape and a few power ties).

Run AFTER tools/autoroute.py, with KiCad's own Python (has pcbnew):
    "C:\\Program Files\\KiCad\\10.0\\bin\\python.exe" tools\\finish_route.py [--rounds N] [--import-only]
then tools/check_pcb.py (DRC with schematic parity + SVG exports).

It works on the routed board in place (it does not rip up the whole board):
  1. Every via becomes a plain THROUGH via (F.Cu-B.Cu). KiCad 10's Specctra import marks the
     vias it creates as "buried" F.Cu-B.Cu, which JLC's standard 4-layer process does not make
     and which KiCad then does not tie to the inner-layer zones.
  2. Placement nudges (NUDGE): a few small parts round the nRF9151 move a little to open its
     escape. Unlocked copper on their nets is ripped up (none of them carries locked routing).
  3. Rip-up (RIP_NETS + every net with an open connection): their unlocked copper is deleted.
  4. Freerouting on those nets only, at most --rounds single passes (the 2.5.0 native CLI dies at
     the start of a second pass, see autoroute.py). Everything else is locked for the export so it
     goes to Freerouting as fixed wiring, and unlocked again afterwards. Besides F.Cu and B.Cu the
     DSN offers In2.Cu, but only in a window round the nRF9151 / SIM / SWD area (x > 61.6 mm) and
     never on the In2 power areas (5V0 band, VDD_SIP island) or under the RF line (RF_KEEPOUT):
     everything else on In2 is a keepout. The In2 GND fill flows round those short In2 hops; In1
     stays a solid GND plane. The keepouts go to Freerouting as netless pins of a dummy part,
     the plane nets as renamed copper (both as in autoroute.py, whose helpers are reused).
  5. HAND: a short table of hand-scripted tracks/vias for whatever is still open.
  6. Clean-up: through vias again, zero-length segments and vias that join fewer than two copper
     layers removed, audit (Power widths, RF area, CAN bus copper), zones refilled, saved, stats.

--import-only re-imports autoroute/finish_r<N>.ses instead of running Freerouting, so the board
can be rebuilt exactly from gen_pcb.py -> route_critical.py -> autoroute.py --import-only -> this.
"""
import argparse
import math
import re
import sys
from pathlib import Path

import pcbnew

sys.path.insert(0, str(Path(__file__).resolve().parent))
import autoroute as AR  # noqa: E402  (helpers: DSN keepout pins, plane-net renaming, cleanup)

HW = AR.HW
PCB = AR.PCB
WORK = AR.WORK
MM = pcbnew.FromMM
F, B, IN1, IN2 = pcbnew.F_Cu, pcbnew.B_Cu, pcbnew.In1_Cu, pcbnew.In2_Cu
BW, BH = AR.BW, AR.BH
CLI = Path(r"C:\Program Files\KiCad\10.0\bin\kicad-cli.exe")

# ----------------------------------------------------------------------------- settings
# small placement moves (board-local mm, rotation deg). Unlocked copper on the moved parts' nets
# is listed in RIP; locked GND stubs left on the old GND pad positions are removed (their
# stitching vias stay).
NUDGE = {
    # CAN power block: U7's input/output caps right at U7 (they were 4-6 mm away and could not be
    # joined to it), the 5V_CAN bulk cap beside the input cap, the 5V_CAN test pad on the new feed
    "C36": (57.6, 1.9, 0),          # U7 input, pad 1 (5V_CAN) above U7's tab
    "C22": (55.4, 1.9, 180),        # 5V_CAN 1 uF, pad 1 toward C36
    "C25": (55.8, 8.4, 0),          # U7 output, pad 1 (3V3_CAN) under U7 pin 3
    "TP8": (45.6, 8.2, 0),          # 5V_CAN test pad, on the B.Cu feed to the transceivers
    # nRF9151 left side: C16 (VDD_GPIO 100 nF) 0.25 mm lower, so CAN1_CS (pin 64) can leave above it
    "C16": (64.6, 19.75, -90),
    # C14 (NRF_EN 100 nF) turned 180 deg: its GND via goes below it, out of the CAN4_CS escape
    "C14": (63.8, 27.4, -90),
    # SWD Tag-Connect from the bottom-right corner to beside the SWD pins' side of the board (left
    # of the SIM holder), turned so SWDIO/SWDCLK face the incoming bundle; NRESET pull-up R19 next
    # to it; NRF_EN pull-up R10 into R19's old place, beside C14
    "J4": (58.2, 43.3, 270),
    "R19": (57.4, 38.5, 180),
    "R10": (62.4, 27.4, 90),
}

# LOCKED copper removed so it can be laid again (net, box): C16's old stubs, its 3V3 via and B.Cu
# feed, the pin-76 GND fan-out via (pin 76 also ties to the centre GND pad) and the pin-20 corner
# GND via (pin 20 reaches the F.Cu GND pour from its right side); both vias sat in escape paths
DELETE_LOCKED = [
    ("/GND", (64.2, 19.6, 65.0, 21.1)),
    ("/3V3", (63.3, 18.5, 65.0, 19.4)),
    ("/GND", (64.4, 24.5, 65.0, 25.0)),
    ("/GND", (76.3, 27.8, 77.2, 28.7)),
    ("/GND", (63.5, 26.0, 64.1, 26.5)),
]

# (net, (x0, y0, x1, y1) | None): delete the UNLOCKED tracks/vias of `net` with an end (or the via)
# inside the box (None = the whole net)
RIP = [
    ("/5V_CAN", (47.0, 8.5, 57.0, 13.5)),     # old TP8/C22/C36 cluster (could not reach the rail)
    ("/3V3_CAN", (55.3, 11.0, 57.0, 12.7)),   # old diagonal into C25
] + [(n, None) for n in (
    # everything round the nRF9151 escape is laid again: escapes by hand (HAND), rest by Freerouting
    "/CAN_MISO", "/CAN1_CS", "/CAN1_INT", "/SIM_DET", "/I2C_SDA", "/I2C_SCL", "/CAN2_CS",
    "/CAN3_CS", "/CAN3_INT", "/CAN4_CS", "/CAN4_INT", "/FLASH_CS", "/NRF_EN", "/NRESET", "/3V3",
    "/VBAT_SENSE", "/LED_N", "/CAN2_SCTL", "/CAN3_SCTL", "/MEAS_EN", "/CAN_PWR_EN", "/SWDIO",
    "/SWDCLK", "/SIM_RST", "/SIM_IO", "/SIM_CLK", "/SIM_VCC", "/VDD_SIP")]

# In2 routing window for the optional Freerouting pass: In2 only for x >= IN2_X0, minus these boxes
IN2_X0 = 61.6
IN2_BLOCK = [
    (IN2_X0 - 0.01, 9.2, 79.3, 14.0),     # In2 5V0 band to U2
    (65.5, 28.9, 77.3, 32.5),             # In2 VDD_SIP island
    (75.4, 16.2, BW, 23.5),               # RF_KEEPOUT (no tracks on In2/B.Cu under the 50 ohm line)
]

# hand-scripted copper: ("T", net, layer, width, [(x, y), ...]) | ("V", net, x, y, d, drill)
HAND = [
    # --- 5V_CAN: Q4 drain via -> B.Cu above VBAT_P, round the VBAT_P via, down the left of the buck
    # keepout -> the transceivers' In2 5V_CAN area through C104's locked plane via (32.24, 15.05)
    ("T", "/5V_CAN", "B", 0.4, [(48.593, 4.0), (46.8, 5.8), (30.2, 5.8), (29.4, 5.0), (27.8, 6.6),
                                 (27.8, 14.3), (31.49, 14.3), (32.24, 15.05)]),
    ("T", "/5V_CAN", "B", 0.4, [(45.6, 5.8), (45.6, 6.9)]),           # TP8 tap
    ("V", "/5V_CAN", 45.6, 6.9, 0.6, 0.3),
    ("T", "/5V_CAN", "F", 0.4, [(45.6, 6.9), (45.6, 8.2)]),
    ("T", "/5V_CAN", "F", 0.4, [(55.88, 1.9), (57.12, 1.9), (57.12, 4.3)]),   # C22 - C36 - U7 tab
    # --- 3V3_CAN: C25 at U7 pin 3; TP9's track down to C25; U7/flash side -> controller plane
    ("T", "/3V3_CAN", "F", 0.5, [(55.025, 8.4), (55.55, 7.6), (55.55, 6.5)]),
    ("T", "/3V3_CAN", "F", 0.5, [(55.222, 12.8), (54.95, 12.528), (54.95, 8.4)]),
    ("T", "/3V3_CAN", "B", 0.5, [(61.129, 8.67), (61.129, 16.0)]),
    ("V", "/3V3_CAN", 61.129, 16.0, 0.6, 0.3),
    ("T", "/3V3_CAN", "F", 0.5, [(61.129, 16.0), (59.62, 16.82)]),
    # --- 3V3_CAN VIO spine for CH1/CH2 transceivers (their VIO pins sit on the In2 5V_CAN area):
    # B.Cu under the transceiver pins, joining CH1 and CH2 to CH3's group (which reaches the plane)
    ("V", "/3V3_CAN", 28.92, 15.7, 0.8, 0.4),
    ("V", "/3V3_CAN", 28.92, 22.75, 0.8, 0.4),
    ("V", "/3V3_CAN", 28.92, 31.25, 0.8, 0.4),
    ("T", "/3V3_CAN", "B", 0.5, [(28.92, 15.7), (28.92, 31.25)]),
    # --- nRF9151 escapes. Pads are 0.5 mm pitch, so every escape via sits where no neighbouring
    # track passes within 0.15 mm; F.Cu stubs 0.15 mm (0.2 for VDD_GPIO), vias 0.6/0.3.
    # VDD_GPIO: pin 65 -> C16.1, pin 66 GND -> C16.2; 3V3 from U2's via (68.2, 14.35) on B.Cu
    ("T", "/3V3", "F", 0.2, [(65.875, 19.25), (64.6, 19.27)]),
    ("T", "/GND", "F", 0.2, [(65.875, 19.75), (65.25, 19.75), (64.9, 20.1)]),
    ("T", "/3V3", "F", 0.3, [(64.6, 19.27), (63.6, 19.75)]),
    ("V", "/3V3", 63.6, 19.75, 0.6, 0.3),
    ("T", "/3V3", "B", 0.3, [(68.2, 14.35), (64.75, 17.8), (64.75, 19.2), (63.6, 19.75)]),
    # left side, above the VBAT_SENSE line: MISO/CS1 over C16, pins 67-70 jog down one pitch under
    # C16 (pin 71 is GND), vias in two staggered columns (x 64.4 and 63.65)
    ("T", "/CAN_MISO", "F", 0.15, [(65.875, 18.25), (63.4, 18.25), (63.1, 17.95)]),
    ("V", "/CAN_MISO", 63.1, 17.95, 0.6, 0.3),
    ("T", "/CAN1_CS", "F", 0.15, [(65.875, 18.75), (65.55, 18.7), (63.35, 18.7)]),
    ("V", "/CAN1_CS", 63.35, 18.82, 0.6, 0.3),
    ("T", "/CAN1_INT", "F", 0.15, [(65.875, 20.25), (65.65, 20.25), (65.15, 20.75), (63.65, 20.75)]),
    ("V", "/CAN1_INT", 63.65, 20.75, 0.6, 0.3),
    ("T", "/SIM_DET", "F", 0.15, [(65.875, 20.75), (65.65, 20.75), (65.15, 21.25), (64.4, 21.3)]),
    ("V", "/SIM_DET", 64.4, 21.3, 0.6, 0.3),
    ("T", "/I2C_SDA", "F", 0.15, [(65.875, 21.25), (65.65, 21.25), (65.15, 21.75), (65.05, 21.85), (63.65, 21.85)]),
    ("V", "/I2C_SDA", 63.65, 21.85, 0.6, 0.3),
    ("T", "/I2C_SCL", "F", 0.15, [(65.875, 21.75), (65.65, 21.75), (65.15, 22.25), (65.0, 22.4), (64.4, 22.4)]),
    ("V", "/I2C_SCL", 64.4, 22.4, 0.6, 0.3),
    ("T", "/CAN2_CS", "F", 0.15, [(65.875, 22.75), (64.95, 22.75), (64.75, 22.95), (63.65, 22.95)]),
    ("V", "/CAN2_CS", 63.65, 22.92, 0.6, 0.3),
    # left side, below the VBAT_SENSE line (pin 74 CAN2_INT keeps its route)
    ("T", "/CAN3_CS", "F", 0.15, [(65.875, 24.25), (64.6, 24.25), (64.3, 24.55)]),
    ("V", "/CAN3_CS", 64.3, 24.55, 0.6, 0.3),
    ("T", "/CAN3_INT", "F", 0.15, [(65.875, 25.25), (63.3, 25.25), (63.3, 25.4)]),
    ("V", "/CAN3_INT", 63.3, 25.4, 0.6, 0.3),
    ("T", "/CAN4_CS", "F", 0.15, [(65.875, 25.75), (64.4, 25.75), (64.25, 25.9)]),
    ("V", "/CAN4_CS", 64.25, 25.9, 0.6, 0.3),
    ("T", "/CAN4_INT", "F", 0.15, [(65.875, 26.25), (65.816, 26.309), (65.011, 26.309)]),
    ("V", "/CAN4_INT", 65.011, 26.309, 0.6, 0.3),
    ("T", "/FLASH_CS", "F", 0.15, [(65.875, 26.75), (65.559, 26.75), (65.194, 27.116)]),
    ("T", "/GND", "F", 0.3, [(63.8, 27.88), (63.8, 28.65)]),                  # C14.2 (now below)
    ("V", "/GND", 63.8, 28.65, 0.6, 0.3),
    ("V", "/FLASH_CS", 65.194, 27.116, 0.6, 0.3),
    # top-left: LED_N and CAN_PWR_EN up-left of the 3V3 B.Cu feed, MEAS_EN to its right
    ("T", "/LED_N", "F", 0.15, [(67.25, 16.375), (67.25, 15.9), (66.0, 15.45)]),
    ("V", "/LED_N", 66.0, 15.45, 0.6, 0.3),
    ("T", "/CAN_PWR_EN", "F", 0.15, [(67.75, 16.375), (67.75, 15.6), (67.1, 14.95), (66.6, 14.95)]),
    ("V", "/CAN_PWR_EN", 66.6, 14.95, 0.6, 0.3),
    ("T", "/MEAS_EN", "F", 0.15, [(68.25, 16.375), (68.5, 15.4)]),
    ("V", "/MEAS_EN", 68.5, 15.4, 0.6, 0.3),
    # bottom: SWD, NRESET/NRF_EN (unchanged positions), SIM: RST into the pocket left of C12.2,
    # IO/CLK/VCC out to the right under the pin-20 corner pad, vias right of it
    ("T", "/SWDCLK", "F", 0.15, [(67.25, 27.625), (67.1, 28.55)]),
    ("V", "/SWDCLK", 67.1, 28.55, 0.6, 0.3),
    ("T", "/SWDIO", "F", 0.15, [(67.75, 27.625), (67.75, 28.0), (67.95, 29.3)]),
    ("V", "/SWDIO", 67.95, 29.3, 0.6, 0.3),
    ("T", "/NRESET", "F", 0.15, [(70.25, 27.625), (70.167, 27.708), (70.167, 29.001)]),
    ("V", "/NRESET", 70.167, 29.001, 0.6, 0.3),
    ("T", "/NRF_EN", "F", 0.15, [(70.75, 27.625), (70.75, 28.288), (70.733, 28.306)]),
    ("V", "/NRF_EN", 70.733, 28.306, 0.6, 0.3),
    ("T", "/SIM_RST", "F", 0.15, [(73.75, 27.625), (73.885, 28.5)]),
    ("V", "/SIM_RST", 73.885, 28.5, 0.6, 0.3),
    ("T", "/SIM_IO", "F", 0.15, [(74.25, 27.625), (74.25, 27.95), (74.45, 28.15), (74.45, 28.8), (78.3, 28.8), (78.6, 28.75)]),
    ("V", "/SIM_IO", 78.6, 28.75, 0.6, 0.3),
    ("T", "/SIM_CLK", "F", 0.15, [(74.75, 27.625), (74.75, 28.45), (77.55, 28.45), (77.75, 28.25)]),
    ("V", "/SIM_CLK", 77.75, 28.25, 0.6, 0.3),
    ("T", "/SIM_VCC", "F", 0.15, [(75.25, 27.625), (75.25, 28.1), (76.75, 28.1), (76.95, 27.9)]),
    ("V", "/SIM_VCC", 76.95, 27.9, 0.6, 0.3),
    # --- SWD bundle on B.Cu: down past the C18/VDD_SIP vias, west under the SIM contact row, SW
    # past the SIM holder's corner, south to J4. SWDIO/SWDCLK swap order on F.Cu at J4.
    ("T", "/SWDCLK", "B", 0.15, [(67.1, 28.55), (67.1, 33.0), (62.5, 33.0), (60.0, 35.5), (60.0, 43.3)]),
    ("V", "/SWDCLK", 60.0, 43.3, 0.6, 0.3),
    ("T", "/SWDCLK", "F", 0.15, [(60.0, 43.3), (58.835, 43.3)]),
    ("T", "/SWDIO", "B", 0.15, [(67.95, 29.3), (67.85, 29.4), (67.85, 33.3), (62.8, 33.3), (60.6, 35.5), (60.6, 42.03)]),
    ("V", "/SWDIO", 60.6, 42.03, 0.6, 0.3),
    ("T", "/SWDIO", "F", 0.15, [(60.6, 42.03), (58.835, 42.03)]),
    ("T", "/NRESET", "B", 0.15, [(70.167, 29.001), (70.35, 29.184), (70.35, 33.6), (63.1, 33.6), (61.2, 35.5), (61.2, 44.57)]),
    ("V", "/NRESET", 61.2, 44.57, 0.6, 0.3),
    ("T", "/NRESET", "F", 0.15, [(61.2, 44.57), (59.6, 43.935), (58.2, 43.935), (57.85, 43.65)]),
    # NRESET pull-up R19 and VTref (3V3) at J4
    ("T", "/NRESET", "F", 0.15, [(56.92, 38.5), (56.8, 38.62), (56.8, 42.95), (57.15, 43.3)]),
    ("T", "/3V3", "F", 0.2, [(57.88, 38.5), (57.88, 38.78), (57.35, 39.4), (57.35, 41.7)]),
    # --- NRF_EN: pin 10 via -> B.Cu under the pad row -> C14.1 -> R10.2 (R10 now beside C14)
    ("T", "/NRF_EN", "B", 0.15, [(70.733, 28.306), (70.087, 27.66), (64.667, 27.66), (64.574, 27.567)]),
    ("V", "/NRF_EN", 64.574, 27.567, 0.6, 0.3),
    ("T", "/NRF_EN", "F", 0.15, [(64.574, 27.567), (63.927, 26.92), (63.8, 26.92), (62.4, 26.89)]),
    # --- VDD_SIP for R10.1: short In2 hop into the VDD_SIP island
    ("T", "/VDD_SIP", "F", 0.3, [(62.4, 27.91), (62.4, 29.2)]),
    ("V", "/VDD_SIP", 62.4, 29.2, 0.6, 0.3),
    ("T", "/VDD_SIP", "In2", 0.3, [(62.4, 29.2), (62.6, 29.4), (66.0, 29.4)]),
    # --- SIM: RST and VCC on B.Cu (as Freerouting found them), CLK and IO under the SIM holder
    # on In2 (they have to cross the RST/VCC and SWD lines), J3 <-> U8 links on F.Cu
    ("T", "/SIM_RST", "B", 0.15, [(73.885, 28.5), (73.885, 31.54), (70.205, 35.22)]),
    ("V", "/SIM_RST", 70.205, 35.22, 0.6, 0.3),
    ("T", "/SIM_RST", "F", 0.15, [(70.205, 35.22), (65.71, 35.22), (65.71, 33.12)]),
    ("T", "/SIM_RST", "F", 0.15, [(65.71, 35.22), (64.48, 36.45), (59.138, 36.45)]),
    ("T", "/SIM_VCC", "B", 0.15, [(76.95, 27.9), (75.225, 29.625), (75.225, 31.557), (74.458, 32.323)]),
    ("V", "/SIM_VCC", 74.458, 32.323, 0.6, 0.3),
    ("T", "/SIM_VCC", "F", 0.15, [(74.458, 32.323), (68.25, 32.323), (68.25, 33.12)]),
    ("T", "/SIM_VCC", "F", 0.15, [(68.25, 32.323), (67.809, 32.323), (66.72, 31.234), (66.72, 31.0)]),
    ("T", "/SIM_VCC", "F", 0.15, [(66.72, 31.234), (66.264, 31.234), (65.075, 32.423), (65.075, 33.776),
                                   (62.966, 35.884), (59.522, 35.884), (59.138, 35.5)]),
    ("T", "/SIM_CLK", "B", 0.15, [(77.75, 28.25), (77.3, 28.7), (77.3, 35.9)]),
    ("V", "/SIM_CLK", 77.3, 35.9, 0.6, 0.3),
    ("T", "/SIM_CLK", "In2", 0.15, [(77.3, 35.9), (61.6, 35.9), (61.6, 32.953)]),
    ("V", "/SIM_CLK", 61.6, 32.953, 0.6, 0.3),
    ("T", "/SIM_CLK", "F", 0.15, [(63.17, 33.12), (62.543, 33.12), (62.376, 32.953), (59.482, 32.953),
                                   (58.0, 34.435), (58.0, 35.58), (57.502, 36.078), (57.13, 36.45), (56.862, 36.45)]),
    ("T", "/SIM_IO", "B", 0.15, [(78.6, 28.75), (78.6, 36.55)]),
    ("V", "/SIM_IO", 78.6, 36.55, 0.6, 0.3),
    ("T", "/SIM_IO", "In2", 0.15, [(78.6, 36.55), (60.55, 36.55), (59.9, 35.9), (59.9, 32.323)]),
    ("V", "/SIM_IO", 59.9, 32.323, 0.6, 0.3),
    ("T", "/SIM_IO", "F", 0.15, [(56.862, 34.55), (59.089, 32.323), (64.44, 32.323), (64.44, 33.12)]),
    # --- SIM_DET: B.Cu under the module to its right side, down, In2 hop under the SIM lines
    ("T", "/SIM_DET", "B", 0.15, [(64.4, 21.3), (66.3, 21.3), (70.1, 25.1), (79.0, 25.1), (79.5, 25.6), (79.5, 32.95)]),
    ("V", "/SIM_DET", 79.5, 32.95, 0.6, 0.3),
    ("T", "/SIM_DET", "In2", 0.15, [(79.5, 32.95), (73.5, 32.95)]),
    ("V", "/SIM_DET", 73.5, 32.95, 0.6, 0.3),
    ("T", "/SIM_DET", "F", 0.15, [(73.5, 32.95), (70.82, 32.95)]),
]

LAYER = {"F": F, "B": B, "In2": IN2}


# ----------------------------------------------------------------------------- helpers
def is_via(t):
    return t.Type() == pcbnew.PCB_VIA_T


def through_vias(board):
    n = 0
    for t in board.GetTracks():
        if is_via(t) and (t.GetViaType() != pcbnew.VIATYPE_THROUGH or t.TopLayer() != F or t.BottomLayer() != B):
            t.SetViaType(pcbnew.VIATYPE_THROUGH)
            t.SetLayerPair(F, B)
            n += 1
    return n


def open_nets(board):
    """Nets with an unconnected item, as KiCad's DRC reports them (board saved to a temp file)."""
    import json
    import subprocess
    tmp = WORK / "finish_tmp.kicad_pcb"
    rep = WORK / "finish_tmp_drc.json"
    pcbnew.ZONE_FILLER(board).Fill(board.Zones())
    pcbnew.SaveBoard(str(tmp), board)
    subprocess.run([str(CLI), "pcb", "drc", "--format", "json", "-o", str(rep), str(tmp)],
                   capture_output=True, text=True)
    d = json.loads(rep.read_text(encoding="utf-8"))
    nets = set()
    for x in d.get("unconnected_items", []):
        for it in x["items"]:
            m = re.search(r"\[(/[^\]]+)\]", it["description"])
            if m:
                nets.add(m.group(1))
    for f in (tmp, rep):
        f.unlink(missing_ok=True)
    return nets


def unconnected(board):
    pcbnew.ZONE_FILLER(board).Fill(board.Zones())
    board.BuildConnectivity()
    return board.GetConnectivity().GetUnconnectedCount(False)


def nudge(board):
    """Move the NUDGE parts; delete GND stubs (locked or not) that end on a moved part's old GND pad
    and on nothing else (the via they lead to stays as stitching)."""
    stale = []
    for ref, (x, y, rot) in NUDGE.items():
        fp = board.FindFootprintByReference(ref)
        old = [p.GetEffectivePolygon(F) for p in fp.Pads() if p.GetNetname() == "/GND"]
        fp.SetPosition(AR.V2(x, y))
        fp.SetOrientationDegrees(rot)
        stale += old
    pads = [p for fp in board.GetFootprints() for p in fp.Pads()]
    gone = []
    for t in board.GetTracks():
        if is_via(t) or t.GetNetname() != "/GND" or t.GetLayer() != F:
            continue
        for e in (t.GetStart(), t.GetEnd()):
            if any(poly.Contains(e) for poly in stale) and not any(p.HitTest(e, 0) for p in pads):
                gone.append(t)
                break
    for t in gone:
        board.Delete(t)
    return len(gone)


def delete_locked(board):
    gone = [t for t in board.GetTracks() if t.IsLocked() and any(
        t.GetNetname() == net and in_box(board, t, box) for net, box in DELETE_LOCKED)]
    for t in gone:
        board.Delete(t)
    return len(gone)


def in_box(board, t, box):
    if box is None:
        return True
    pts = [t.GetPosition()] if is_via(t) else [t.GetStart(), t.GetEnd()]
    return any(AR.in_box(AR.loc(p), box) for p in pts)


def rip(board):
    gone = []
    for net, box in RIP:
        gone += [t for t in board.GetTracks()
                 if not t.IsLocked() and t.GetNetname() == net and in_box(board, t, box) and t not in gone]
    for t in gone:
        board.Delete(t)
    return len(gone)


# ----------------------------------------------------------------------------- DSN with In2
def rect(x0, y0, x1, y1):
    return [(x0, y0), (x1, y0), (x1, y1), (x0, y1)]


def ko_shapes(board, use_in2):
    """autoroute.keepout_shapes() for F/B, plus (use_in2) In2 everywhere outside the window."""
    out = []
    if not use_in2:
        return AR.keepout_shapes(board)
    for lays, kind, data in AR.keepout_shapes(board):
        if kind == "circle" or data in [rect(*r) for r in ((0, 0, BW, AR.EDGE), (0, BH - AR.EDGE, BW, BH),
                                                          (0, 0, AR.EDGE, BH), (BW - AR.EDGE, 0, BW, BH))]:
            lays = lays + [IN2]                 # NPTH holes and the board edge band on In2 too
        out.append((lays, kind, data))
    out.append(([IN2], "poly", rect(0, 0, IN2_X0, BH)))
    for r in IN2_BLOCK:
        out.append(([IN2], "poly", rect(*r)))
    return out


def ko_library(board, use_in2):
    names = {F: "F.Cu", B: "B.Cu", IN2: "In2.Cu"}
    stacks, pins = [], []
    for i, (lays, kind, data) in enumerate(ko_shapes(board, use_in2), 1):
        if kind == "circle":
            cx, cy, d = data
            shapes = "".join(f"\n      (shape (circle {names[ly]} {d * 1000:.1f}))" for ly in lays)
        else:
            xs = [p[0] for p in data]
            ys = [p[1] for p in data]
            cx, cy = (min(xs) + max(xs)) / 2, (min(ys) + max(ys)) / 2
            pts = data + [data[0]]
            rel = "  ".join(f"{(x - cx) * 1000:.1f} {-(y - cy) * 1000:.1f}" for x, y in pts)
            shapes = "".join(f"\n      (shape (polygon {names[ly]} 0  {rel}))" for ly in lays)
        stacks.append(f"\n    (padstack KO_PS_{i}{shapes}\n      (attach off)\n    )")
        pins.append(f"\n      (pin KO_PS_{i} {i} {AR.dsn_pt(cx, cy)})")
    image = "\n    (image KO_IMG" + "".join(pins) + "\n    )"
    return image, "".join(stacks), len(pins)


def edit_dsn(text, board, moved, use_in2):
    """autoroute.edit_dsn(), but In2.Cu may stay as a (windowed) routing layer."""
    drop = r"In1" if use_in2 else r"In[12]"
    text, n = re.subn(r"\s*\(layer " + drop + r"\.Cu\s*\(type \w+\)\s*\(property\s*\(index \d+\)\s*\)\s*\)", "", text)
    if n != (1 if use_in2 else 2):
        raise SystemExit(f"DSN edit: removed {n} inner layer declarations")
    text = re.sub(r"\s*\(shape \((?:circle|rect|polygon|path) " + drop + r"\.Cu [^)]*\)\)", "", text)
    # fixed hand-laid In2 hops are not a routing layer here: leave them out of the wiring (their
    # nets are not routed in this pass)
    text = re.sub(r"\n\s*\(wire \(path " + drop + r"\.Cu [^\n]*", "", text)
    if use_in2:
        text = re.sub(r"\(layer In2\.Cu\s*\(type \w+\)", "(layer In2.Cu\n      (type signal)", text)
    text = re.sub(r"\s*\(plane [^ ]+ \(polygon [^)]*\)\)", "", text)
    text = re.sub(r"\s*\((?:keepout|wire_keepout|via_keepout) \"[^\"]*\" \((?:polygon|rect|circle|path) [^)]*\)\)", "", text)
    text = re.sub(r"\s*\(outline \((?:path|polygon|rect|circle) [^)]*\)\)", "", text)
    for bad in ("In1.Cu", "keepout", "(plane", "(outline") + (() if use_in2 else ("In2.Cu",)):
        if bad in text:
            raise SystemExit(f"DSN edit: '{bad}' still present")
    image, stacks, n_ko = ko_library(board, use_in2)
    text = text.replace("\n  (placement", "\n  (placement\n    (component KO_IMG\n      (place KO1 0 0 front 0)\n    )", 1)
    text = text.replace("\n  (library", "\n  (library" + image + stacks, 1)
    dummies = []
    for real, (dummy, tokens, wiring) in moved.items():
        m = re.search(r"\(net " + re.escape(real) + r"\s*\(pins ([^)]*)\)", text)
        if not m:
            raise SystemExit(f"DSN edit: net {real} not found")
        pins = m.group(1).split()
        keep = [p for p in pins if p.split("@")[0] not in tokens]
        gone = [p for p in pins if p.split("@")[0] in tokens]
        new = f"(net {real}\n      (pins {' '.join(keep)})" if keep else f"(net {real}"
        text = text[:m.start()] + new + text[m.end():]
        pins_txt = f"\n      (pins {' '.join(gone)})" if gone else ""
        text = text.replace("\n  (network", f"\n  (network\n    (net {dummy}{pins_txt}\n    )", 1)
        dummies.append(dummy)
        text = AR.rename_wiring(text, real, dummy, wiring)
    if dummies:
        cls = (f"\n    (class PLANEIGN {' '.join(dummies)}\n      (circuit\n        (use_via \"Via[0-3]_800:400_um\")\n"
               f"      )\n      (rule\n        (width 500)\n        (clearance 200)\n      )\n    )")
        i = text.index("\n  )\n  (wiring")
        text = text[:i] + cls + text[i:]
    return text, n_ko


def sig(t):
    return AR.sig(t)


def freerouting_round(board, keep, rnd, use_in2, import_only):
    ses = WORK / f"finish_r{rnd}.ses"
    if not import_only:
        # everything outside `keep` goes to Freerouting as fixed wiring
        temp = []
        for t in board.GetTracks():
            if not t.IsLocked() and t.GetNetname() not in keep:
                t.SetLocked(True)
                temp.append(t)
        temp_sigs = {sig(t) for t in temp}
        moved, _off = AR.plan_moves(board)
        moved = {k: v for k, v in moved.items() if k in keep}
        if not pcbnew.ExportSpecctraDSN(board, str(AR.RAW_DSN)):
            raise SystemExit("ExportSpecctraDSN failed")
        text, _ = edit_dsn(AR.RAW_DSN.read_text(encoding="utf-8"), board, moved, use_in2)
        text, ignored = AR.split_classes(text, keep)
        dsn = WORK / "finish.dsn"
        dsn.write_text(text, encoding="utf-8")
        dt, fr = AR.run_freerouting(dsn, AR.SES, WORK / "finish_freerouting.log", ignored)
        AR.strip_session(AR.SES)
        ses.write_text(AR.SES.read_text(encoding="utf-8"), encoding="utf-8")
        print(f"  round {rnd}: freerouting {dt:.0f} s, {fr}")
    else:
        temp_sigs = set()
        for t in board.GetTracks():
            if not t.IsLocked() and t.GetNetname() not in keep:
                t.SetLocked(True)
                temp_sigs.add(sig(t))
    before = {sig(t) for t in board.GetTracks() if t.IsLocked()}
    if not pcbnew.ImportSpecctraSES(board, str(ses)):
        raise SystemExit(f"ImportSpecctraSES failed: {ses}")
    # drop exact duplicates of locked items (the session can carry the fixed wiring back)
    seen, dup = set(), []
    for t in board.GetTracks():
        s = sig(t)
        if s in seen:
            dup.append(t)
        seen.add(s)
    for t in dup:
        board.Delete(t)
    have = {sig(t) for t in board.GetTracks()}
    lost = before - have
    if lost:
        raise SystemExit(f"{len(lost)} fixed items lost in the session import, e.g. {sorted(lost)[:3]}")
    for t in board.GetTracks():
        if t.IsLocked() and sig(t) in temp_sigs:
            t.SetLocked(False)
    through_vias(board)


def add_hand(board):
    n = 0
    for item in HAND:
        if item[0] == "T":
            _, net, lay, w, pts = item
            ni = board.FindNet(net)
            for a, b in zip(pts, pts[1:]):
                AR.add_track(board, ni, a, b, w, LAYER[lay]).SetLocked(True)
                n += 1
        else:
            _, net, x, y, d, drill = item
            AR.add_via(board, board.FindNet(net), x, y, d, drill).SetLocked(True)
            n += 1
    return n


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--rounds", type=int, default=0, help="Freerouting passes on what is still open")
    ap.add_argument("--no-in2", action="store_true")
    ap.add_argument("--import-only", action="store_true")
    ap.add_argument("--out", default=str(PCB))
    args = ap.parse_args()
    board = pcbnew.LoadBoard(str(PCB))
    print(f"through vias: {through_vias(board)} vias changed")
    print(f"unconnected at start: {unconnected(board)}")
    print(f"nudged {len(NUDGE)} parts, removed {nudge(board)} stale GND stubs, "
          f"{delete_locked(board)} locked items to re-lay")
    print(f"ripped {rip(board)} unlocked tracks/vias")
    print(f"hand-scripted items: {add_hand(board)}")
    n = unconnected(board)
    print(f"unconnected after the hand routing: {n}")
    if args.rounds and n:
        keep = open_nets(board) - {"/GND"}
        print(f"Freerouting on {len(keep)} nets: {' '.join(sorted(keep))}")
        for rnd in range(1, args.rounds + 1):
            if args.import_only and not (WORK / f"finish_r{rnd}.ses").exists():
                break
            freerouting_round(board, keep, rnd, not args.no_in2, args.import_only)
            n = unconnected(board)
            print(f"  after round {rnd}: {n} unconnected")
            if n == 0:
                break
    print(f"through vias: {through_vias(board)} changed")
    print(f"removed {AR.remove_degenerate(board)} zero-length segments")
    gone = AR.remove_pointless_vias(board)
    print(f"removed {len(gone)} vias joining fewer than two layers: {gone}")
    for i in AR.audit(board):
        print("  AUDIT:", i)
    pcbnew.ZONE_FILLER(board).Fill(board.Zones())
    pcbnew.SaveBoard(args.out, board)
    board.BuildConnectivity()
    print(f"saved {args.out}; unconnected {board.GetConnectivity().GetUnconnectedCount(False)}")
    print("stats:", AR.stats(board))


if __name__ == "__main__":
    main()
