#!/usr/bin/python3
"""Check that the video card's J1 really lands on the Nova Core's J11 and J13: pad over pad, by position and by net.

The card is drawn in the Nova Core's coordinates (card_layout.py), so the two board files can be compared
directly. J13 takes the same card moved by layout.CARD2_OFFSET (the card's second position). Every J1 pad must lie over the J11 pad with the same number, and the nets on the two pads must be the
same signal (the two schematics name a few of them differently, see SAME). A pad that is unconnected on the card
may sit over anything. This is geometry, so it does not depend on how a footprint library numbers its pins:
the DF40 has no key, and what matters is which copper meets which.

Usage: /usr/bin/python3 matecheck.py        (exit code 1 and a list when something does not meet)
fab.py runs it before it writes order files for either board.
"""
import json
import os
import re
import subprocess
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
CARD = (os.environ.get('MATE_CARD') or os.path.join(HERE, '..', 'video-card', 'video-card.kicad_pcb'), 'J1')
CORE = os.path.join(HERE, '..', 'nova-core', 'nova-core.kicad_pcb')
TOL_X = 0.05     # mm along the rows: the contacts are on a 0.4 mm pitch
TOL_Y = 0.30     # mm across: plug and receptacle pads of one contact differ by 0.19 mm, the rows are 2.7 mm apart
# card net -> Nova Core net, where the names differ, for each position
SAME = {
    'J11': {'V3V3': 'V3V3M', 'CARD_SCL': 'CARD1_SCL', 'CARD_SDA': 'CARD1_SDA'},     # channel 0 of the I2C switch
    'J13': {'V3V3': 'V3V3M', 'USB_VID_P': 'USB_VID2_P', 'USB_VID_N': 'USB_VID2_N', 'VID_SEL': 'VID2_SEL',
            'VID_ACTIVE': 'VID2_ACTIVE', 'VID_LOCK': 'VID2_LOCK', 'CARD_RST_N': 'CARD2_RST_N',
            'CARD_INT_N': 'CARD2_INT_N', 'CARD_SCL': 'CARD2_SCL', 'CARD_SDA': 'CARD2_SDA',
            'WAKE_12V': 'WAKE2_12V', 'WAKE_ON': 'WAKE2_ON'},
}
# card nets that may meet an open pad, per position. J13 (card 2, driver display) has no camera input on the
# Nova Core: the SMARC module's camera port (CSI1, 4 lanes) goes to J11 only. Card 2 runs with its DS90UB940N
# CSI output disabled (firmware leaves CSI off), so these ten J1 pads are open on purpose there.
OPEN = {'J11': set(),
        'J13': {f'CSI_{l}_{s}' for l in ('CK', '0', '1', '2', '3') for s in 'PN'}}
DSI = {'J11': 'LVDS0', 'J13': 'LVDS1'}     # the Nova Core calls the SMARC LCD0/LCD1 pins LVDS0_x/LVDS1_x


def core_name(net, ref='J11'):
    m = re.fullmatch(r'DSI0_(D(\d)|CLK)([PN])', net)
    if m:
        return f"{DSI[ref]}_{m.group(2) if m.group(2) else 'CK'}_{m.group(3)}"
    return SAME[ref].get(net, net)


def dump(pcb, ref):
    import pcbnew
    fp = pcbnew.LoadBoard(pcb).FindFootprintByReference(ref)
    print(json.dumps([[p.GetNumber(), pcbnew.ToMM(p.GetPosition().x), pcbnew.ToMM(p.GetPosition().y),
                       '' if p.GetNetname().startswith('unconnected-') else p.GetNetname()]
                      for p in fp.Pads() if p.GetNumber().isdigit()]))


def pads(pcb, ref):
    # one LoadBoard per process (hw/README.md)
    out = subprocess.run(['/usr/bin/python3', __file__, '--dump', pcb, ref], capture_output=True, text=True, check=True)
    return json.loads(out.stdout.strip().splitlines()[-1])


def check(ref='J11'):
    sys.path.insert(0, HERE)
    import layout
    dx, dy = (0, 0) if ref == 'J11' else layout.CARD2_OFFSET
    card, core = pads(*CARD), pads(CORE, ref)
    bad = []
    if len(card) != 80 or len(core) != 80:
        bad.append(f'expected 80 contacts each, found {len(card)} (J1) and {len(core)} ({ref})')
    for num, x, y, net in card:
        x, y = x + dx, y + dy
        under = [c for c in core if abs(c[1] - x) <= TOL_X and abs(c[2] - y) <= TOL_Y]
        if len(under) != 1:
            bad.append(f'J1 pad {num} at {x:.2f}, {y:.2f}: {len(under)} {ref} pads under it')
            continue
        cnum, _, _, cnet = under[0]
        if cnum != num:
            bad.append(f'J1 pad {num} ({net or "not connected"}) lies over {ref} pad {cnum} ({cnet or "not connected"})')
        elif net and not cnet and net in OPEN[ref]:
            continue
        elif net and core_name(net, ref) != cnet:
            bad.append(f'{ref} pad {num}: card net {net} meets Nova Core net {cnet or "nothing"}')
    return bad


if __name__ == '__main__':
    if sys.argv[1:2] == ['--dump']:
        dump(sys.argv[2], sys.argv[3])
    else:
        failed = False
        for ref in ('J11', 'J13'):
            problems = check(ref)
            for p in problems:
                print('  ' + p)
            note = f' ({len(OPEN[ref])} CSI pads open on purpose)' if OPEN[ref] else ''
            print(f'J1 on {ref}: {"80 pads meet, nets agree" + note if not problems else str(len(problems)) + " problems"}')
            failed = failed or bool(problems)
        sys.exit(1 if failed else 0)
