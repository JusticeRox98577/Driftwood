#!/usr/bin/python3
"""Route the touch-passthrough links on the video card (2026-12-03): card MCU PD1/PD2/PD3/PB5 -> 1k (R410-R413)
-> 940N D_GPIO3 (pin 16) and GPIO1-3 (already on the RN201/RN202 pull-down arrays).

Run after card_build.py and addparts.py (positions in card_layout.ADDED):
  /usr/bin/python3 bc_route.py bc    then  addtracks.py video-card bc_routes.json bc
KiCad DRC (--refill-zones) is the judge afterwards. bc_routes.json is the record of what is on the board.
"""
import os
import sys

import mazeroute as M

HERE = os.path.dirname(os.path.abspath(__file__))
PCB = os.path.join(HERE, '..', 'video-card', 'video-card.kicad_pcb')
OUT = os.path.join(HERE, 'bc_routes.json')
MCU_PIN = {0: '39', 1: '40', 2: '41', 3: '44'}
DES = {0: 'DES_DGPIO3', 1: 'DES_GPIO1', 2: 'DES_GPIO2', 3: 'DES_GPIO3'}


def netpad(R, ref, net):
    fp = R.board.FindFootprintByReference(ref)
    p = next(p for p in fp.Pads() if p.GetNetname() == net)
    return M.MM(p.GetPosition().x), M.MM(p.GetPosition().y)


def mcu_leg(R, n):
    return R.route(f'CARD_BC{n}', R.pad(f'R41{n}', '1'), R.pad('U401', MCU_PIN[n]), list(M.CU), w=0.1,
                   via=(0.45, 0.2), margin=4.0, dst_layer='F.Cu', lcost=LCOST, via_cost=30)


def des_leg(R, n):
    src = R.pad(f'R41{n}', '2')
    if n == 0:
        dst, win, dl = R.pad('U201', '16'), None, 'F.Cu'
    else:     # any copper of the net (pin, array pad or the track between them)
        tx, ty = netpad(R, 'RN201', DES[n])
        dst, dl = 'net', None
        win = (min(src[0], tx) - 4, min(src[1], ty) - 4, max(src[0], tx) + 4, max(src[1], ty) + 4)
    # pin 16's run keeps off the top layer between R410 and the 940N: a top track there cuts a GND pour piece off
    lc = [4.0] + LCOST[1:] if n == 0 else LCOST
    return R.route(DES[n], src, dst, list(M.CU), w=0.1, via=(0.45, 0.2), win=win, margin=6.0, dst_layer=dl,
                   lcost=lc, via_cost=30)


LCOST = [1.0, 1.3, 1.3, 1.3, 1.3, 1.6]
# R411/R413 sit beside RN201 (short 940N legs, long MCU legs); R410/R412 sit by the MCU. Short legs first.
ORDER = [(des_leg, 3), (des_leg, 1), (mcu_leg, 2), (mcu_leg, 0), (mcu_leg, 3), (mcu_leg, 1), (des_leg, 0),
         (des_leg, 2)]


def bc(R):
    bad = [(f.__name__, n) for f, n in ORDER if f(R, n) is None]
    if bad:
        sys.exit(f'no path: {bad}')


if __name__ == '__main__':
    what = sys.argv[1]
    R = M.Router(PCB)
    {'bc': bc}[what](R)
    R.save(OUT, what)
