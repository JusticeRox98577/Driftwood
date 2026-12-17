#!/usr/bin/python3
"""Add new parts from parts.json to a routed board without touching the existing routing.

layout.py / card_layout.py build a board from scratch and throw the routing away. This script is the
small-change path: it loads the routed board once, adds the footprints that are in parts.json but not on the
board (at the positions given), brings pad nets, values and order fields (LCSC, MPN, maker, fit) of existing
footprints in line with parts.json (a pad whose pin is no longer connected gets its own unconnected net),
and removes loose GND stitching vias that touch the new pads. Route the new nets afterwards
(finroute.py), then fab.py.

Usage: /usr/bin/python3 addparts.py <project> REF=x,y,rot [REF=x,y,rot ...]
The same positions belong in ADDED (layout.py / card_layout.py) so a rebuild puts them there too.
"""
import json
import os
import shutil
import sys

import pcbnew

import layout as L

HERE = os.path.dirname(os.path.abspath(__file__))
MM = pcbnew.FromMM


def main():
    name = sys.argv[1]
    where = {}
    for a in sys.argv[2:]:
        ref, v = a.split('=')
        where[ref] = tuple(float(t) for t in v.split(','))
    proj = os.path.join(HERE, '..', name)
    pcb = os.path.join(proj, f'{name}.kicad_pcb')
    pro = os.path.join(proj, f'{name}.kicad_pro')
    keep = open(pro).read()                    # SaveBoard rewrites the project file: put it back after
    parts = json.load(open(os.path.join(proj, 'parts.json')))
    board = pcbnew.LoadBoard(pcb)
    have = {fp.GetReference(): fp for fp in board.GetFootprints()}

    def net(n):
        ni = board.FindNet(n)
        if ni is None or ni.GetNetCode() <= 0:
            ni = pcbnew.NETINFO_ITEM(board, n)
            board.Add(ni)
        return ni
    new = []
    for p in parts:
        fp = have.get(p['ref'])
        if fp is None:
            if p['ref'] not in where:
                sys.exit(f"{p['ref']} is not on the board and has no position")
            fp = L.load_fp(p['footprint'])
            fp.SetReference(p['ref']); fp.SetValue(p['value'])
            for k, v in (('LCSC', p['lcsc']), ('MPN', p['mpn']), ('Manufacturer', p['mfr']), ('Fit', p['fit'])):
                f = pcbnew.PCB_FIELD(fp, pcbnew.FIELD_T_USER, k)
                f.SetText(v); f.SetVisible(False); f.SetLayer(pcbnew.F_Fab)
                fp.Add(f)
            if not p['fit']:
                fp.SetDNP(True)
            fp.Reference().SetTextSize(pcbnew.VECTOR2I_MM(0.6, 0.6)); fp.Reference().SetTextThickness(MM(0.1))
            x, y, rot = where[p['ref']]
            fp.SetOrientationDegrees(rot)
            fp.SetPosition(pcbnew.VECTOR2I_MM(x, y))
            board.Add(fp)
            new.append(fp)
            print(f"added {p['ref']} {p['value']} at {x}, {y}, {rot}")
        else:
            if fp.GetValue() != p['value']:
                print(f"{p['ref']}: value {fp.GetValue()!r} -> {p['value']!r}")
                fp.SetValue(p['value'])
            # a changed value usually means another part: keep the order fields on the footprint in step
            for k, v in (('LCSC', p['lcsc']), ('MPN', p['mpn']), ('Manufacturer', p['mfr']), ('Fit', p['fit'])):
                f = fp.GetField(k)
                if f is not None and f.GetText() != v:
                    print(f"{p['ref']}: {k} {f.GetText()!r} -> {v!r}")
                    f.SetText(v)
        for pad in fp.Pads():
            n = p['pins'].get(pad.GetNumber())
            if n and pad.GetNetname() != n:
                if fp not in new:
                    print(f"{p['ref']} pad {pad.GetNumber()}: {pad.GetNetname()} -> {n}")
                pad.SetNet(net(n))
            elif not n and fp not in new and pad.GetNumber() and pad.GetNetname() \
                    and not pad.GetNetname().startswith('unconnected-'):
                # a pin the design no longer connects: its own single-pad net, as KiCad's netlist update does
                n = f"unconnected-({p['ref']}-Pad{pad.GetNumber()})"
                print(f"{p['ref']} pad {pad.GetNumber()}: {pad.GetNetname()} -> {n}")
                pad.SetNet(net(n))
        if fp in new:
            L.nc_nets(board, fp, net)
            for pad in fp.Pads():
                c = pad.GetPosition()
                print(f"   pad {pad.GetNumber():>2} {pad.GetNetname():16} {pcbnew.ToMM(c.x):.3f} {pcbnew.ToMM(c.y):.3f}")
    # loose GND stitching vias on or right beside a new pad would short it: take them out
    gone = []
    for fp in new:
        for pad in fp.Pads():
            if pad.GetNetname() == 'GND':
                continue
            for t in board.GetTracks():
                if t.GetClass() != 'PCB_VIA' or t.GetNetname() != 'GND' or t in gone:
                    continue
                bb = pad.GetBoundingBox()
                bb.Inflate(MM(0.12) + t.GetWidth(pcbnew.F_Cu) // 2)      # closer than the 0.1 mm clearance
                if bb.Contains(t.GetPosition()):
                    gone.append(t)
    for t in gone:
        c = t.GetPosition()
        print(f'removed GND stitching via at {pcbnew.ToMM(c.x):.2f}, {pcbnew.ToMM(c.y):.2f} (under a new part)')
        board.Remove(t)
    pcbnew.SaveBoard(pcb, board)
    open(pro, 'w').write(keep)
    print('saved', pcb)


if __name__ == '__main__':
    main()
