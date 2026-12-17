# J4 flashing jig (Nova Light)

Holds three male Dupont jumper pins (Elegoo M-F) on J4 pads 2, 4 and 5, so the board can be flashed
without soldering. Three printed pegs drop into J4's small locating holes and set the position; a
wall on the board's bottom edge and a tab beside the SIM holder guide it on.

- **Print:** `j4_jig.stl` as oriented (flat face on the bed), no supports, 0.2 mm layers, PLA/PETG,
  15-20 % infill, 3 walls. About 1.3 cm3 of plastic.
- **Pins:** push the black housing of each male pin fully into its square socket. Pin tips poke a
  little past the jig's feet; they slide back by themselves when the jig is pressed down.
- **Which socket is which** (looking down on the jig as it sits on the board, arm running to the right):
  the socket leaning **up-right** = pad 2 (SWDIO, Pico GP3); **down-right** = pad 4 (SWDCLK, Pico GP2);
  **left** = pad 5 (GND, Pico GND).
- **Use:** set it on the board against the bottom edge and the SIM holder, wiggle until the three
  pegs drop into the holes and it sits flat, press down. Hold it with a finger while flashing (10-20 s), or use a rubber band.
- Sockets loose or tight: change `SOCK` in `j4_jig.py` (2.60 / 2.70) and run `python3 j4_jig.py`
  (needs `pip install manifold3d trimesh`).
