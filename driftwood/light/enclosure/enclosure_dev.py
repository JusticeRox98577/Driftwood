"""Nova Light DEV / RESEARCH enclosure: the v0.2 board with JLC's edge rails snapped off, plus the
RP2040-Zero debug probe in its own bay, so the probe wires never move and never lift the J4 pads.

Run:  python3 enclosure_dev.py      (needs manifold3d, numpy; matplotlib for the pictures)

This file only holds the numbers that differ from the customer box. All the geometry, the fit
check and the file writers are in enclosure.py, so a fix made there reaches both boxes.
PLA is fine on the bench. For the car print it in ASA like the customer box (PLA and PETG soften).
"""
import sys

sys.dont_write_bytecode = True   # no __pycache__ folder next to the print files
import enclosure as e  # noqa: E402

# ---------------- JLCPCB edge rails ----------------
# JLC added rails along both long edges (86 x 70 mm order for the 86 x 48 board, 11 mm each). They are snapped off
# before fitting (score line: bend it away from the parts). To keep them on, set RAIL = 11.0.
RAIL = 0.0

# ---------------- debug probe: Waveshare RP2040-Zero (debugprobe firmware) ----------------
PICO_L, PICO_W, PICO_T = 23.5, 18.0, 1.2   # long side (USB-C at one end), short side, PCB thickness
PLUG_W, PLUG_H, PLUG_L = 12.5, 7.0, 25.0    # a big USB-C cable overmold, plugged in
PICO_GAP_X = 4.0                            # board edge to probe bay (u.FL pigtail and wires pass here)

e.configure(
    PROBE_BAY=True, RAIL=RAIL,
    PICO_L=PICO_L, PICO_W=PICO_W, PICO_T=PICO_T, PLUG_W=PLUG_W, PLUG_H=PLUG_H, PLUG_L=PLUG_L, PICO_GAP_X=PICO_GAP_X,
    NAME="dev-enclosure", PRE="dev-", PRODUCT="NOVA LIGHT DEV",
    BATCH_PLATE=False,   # dev boxes are made one at a time
)

if __name__ == "__main__":
    raise SystemExit(0 if e.main() else 1)
