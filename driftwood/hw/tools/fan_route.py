#!/usr/bin/python3
"""Route the case fan header (J1101 + PTC F1101, sheet 11) on the routed Nova Core (2026-12-01).

Run after build.py and addparts.py have put the two parts on the board (positions in layout.ADDED):
  /usr/bin/python3 fan_route.py fan    then  addtracks.py nova-core fan_routes.json fan
KiCad DRC (--refill-zones) is the judge afterwards. fan_routes.json is the record of what is on the board.

V12_SW: a short top-side stub from the SS16 D106 (its anode pad is V12_SW) to F1101 pin 1.
FAN_12V: F1101 pin 2 to J1101 pin 1 (the router picks the layers; top first).
GND: J1101 pin 2 gets a short track and a 0.6 mm via to the ground planes; the top pour reaches it and both
hold-down tabs too. The one stitching via in the way of that via goes (the new via takes its place).
"""
import os
import sys

import mazeroute as M

HERE = os.path.dirname(os.path.abspath(__file__))
PCB = os.path.join(HERE, '..', 'nova-core', 'nova-core.kicad_pcb')
OUT = os.path.join(HERE, 'fan_routes.json')


def fan(R):
    # V12_SW: D106 anode pad straight across to the PTC (0.5 mm, the 'Power' width; the fan takes 0.1 A)
    d = R.pad('D106', '2')
    f1 = R.pad('F1101', '1')
    n = R.route('V12_SW', f1, d, ['F.Cu'], w=0.5, margin=2.0)
    if n is None:
        sys.exit('V12_SW: no path')
    # FAN_12V: PTC to the header, class width 0.4 mm
    f2 = R.pad('F1101', '2')
    j1 = R.pad('J1101', '1')
    n = R.route('FAN_12V', f2, j1, ['F.Cu', 'In2.Cu', 'In3.Cu'], w=0.4, via=(0.6, 0.3), margin=4.0,
                lcost=[1.0, 1.5, 1.5], via_cost=40)
    if n is None:
        sys.exit('FAN_12V: no path')
    # GND: pin 2, a track out of the pad's far end and a via (the tabs are on the top pour)
    x, y = R.pad('J1101', '2')
    R.add_track('GND', 'F.Cu', 0.4, [(x, y), (x - 4.0, y)])
    R.add_via('GND', x - 4.0, y, 0.6, 0.3)


if __name__ == '__main__':
    what = sys.argv[1]
    R = M.Router(PCB)
    {'fan': fan}[what](R)
    R.save(OUT, what)
