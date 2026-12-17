#!/usr/bin/python3
"""Import a Freerouting session into nova-hat.kicad_pcb, put back the F.Cu/B.Cu GND pours, fill the zones.

Usage: /usr/bin/python3 hat_import.py path/to/hat.ses   (route_import.py does the same for the Nova Core)
"""
import os
import subprocess
import sys

import pcbnew

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import hat_layout  # noqa: E402  (sets layout.BOARD to the add-on's outline)
import layout  # noqa: E402

PCB = os.environ.get('PCB') or os.path.join(hat_layout.PROJ, 'nova-hat.kicad_pcb')


def pours():
    board = pcbnew.LoadBoard(PCB)
    have = {z.GetLayer() for z in board.Zones() if not z.GetIsRuleArea() and z.GetNetname() == 'GND'}
    for layer in (pcbnew.F_Cu, pcbnew.B_Cu):
        if layer not in have:
            layout.zone(board, board.FindNet('GND'), layer).SetIslandRemovalMode(pcbnew.ISLAND_REMOVAL_MODE_ALWAYS)
    pcbnew.SaveBoard(PCB, board)


def main(ses):
    board = pcbnew.LoadBoard(PCB)
    for t in list(board.GetTracks()):
        board.Remove(t)
    if not pcbnew.ImportSpecctraSES(board, ses):
        sys.exit('SES import failed')
    pcbnew.SaveBoard(PCB, board)
    subprocess.run([sys.executable, __file__, '--pours'], check=True)
    subprocess.run(['kicad-cli', 'pcb', 'drc', '--refill-zones', '--save-board', '-o', os.devnull, PCB],
                   capture_output=True)
    print(f'imported {ses}; pours back; zones filled')


if __name__ == '__main__':
    if sys.argv[1] == '--pours':
        pours()
    else:
        main(sys.argv[1])
