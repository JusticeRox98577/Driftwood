#!/usr/bin/python3
"""Import a Freerouting session into nova-core.kicad_pcb, restore the outer GND pours and fill zones.

Usage: /usr/bin/python3 route_import.py path/to/nova-core.ses
Freerouting is run on a DSN exported without the F.Cu/B.Cu GND pours (it treats large pours as planes
and stops routing signals on that layer); they are added back here.
"""
import os
import subprocess
import sys

import pcbnew

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import layout  # noqa: E402

PCB = os.environ.get('PCB') or os.path.join(layout.PROJ, 'nova-core.kicad_pcb')


def ensure_pours():
    """Add the F.Cu/B.Cu GND pours if the board lacks them (run in a fresh process: after
    ImportSpecctraSES the SWIG wrappers of this KiCad build return untyped objects)."""
    board = pcbnew.LoadBoard(PCB)
    zs = [board.GetArea(i) for i in range(board.GetAreaCount())]
    have = {z.GetLayer() for z in zs if not z.GetIsRuleArea() and z.GetNetname() == 'GND'}
    missing = [l for l in (pcbnew.F_Cu, pcbnew.B_Cu) if l not in have]
    for layer in missing:
        layout.zone(board, board.FindNet('GND'), layer)
    if missing:
        pcbnew.SaveBoard(PCB, board)


def main(ses):
    board = pcbnew.LoadBoard(PCB)
    for t in list(board.GetTracks()):
        board.Remove(t)
    if not pcbnew.ImportSpecctraSES(board, ses):
        sys.exit('SES import failed')
    pcbnew.SaveBoard(PCB, board)
    subprocess.run([sys.executable, __file__, '--pours'], check=True)
    # fill with kicad-cli: pcbnew's ZONE_FILLER segfaults on this board
    subprocess.run(['kicad-cli', 'pcb', 'drc', '--refill-zones', '--save-board', '-o', os.devnull, PCB],
                   capture_output=True)
    print(f'imported {ses}; zones filled; saved {PCB}')


if __name__ == '__main__':
    if sys.argv[1] == '--pours':
        ensure_pours()
    else:
        main(sys.argv[1])
