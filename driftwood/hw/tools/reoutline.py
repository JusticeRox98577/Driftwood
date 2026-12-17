#!/usr/bin/python3
"""Re-draw the board outline of the routed Nova Core from layout.py, for the expansion tongue (2026-11-30)
and for the wider board with the second video card position J13 (2026-12-02).

layout.py builds a board from scratch and throws the routing away. This is the small-change path for an outline
change: it loads the routed board once, replaces every Edge.Cuts drawing with layout.outline(), adds the
no-pour rule area under the gold fingers (layout.finger_nofill) if it is not there yet, and deletes the loose GND
stitching vias that end up outside the new outline or closer than the edge clearance to it. The rectangular
ground pours follow layout.BOARD (0.5 mm inside the edge), and mounting holes in layout.HOLES that the board
does not have yet are added (MH5, MH6 for the wider board).
Then: kicad-cli pcb drc --refill-zones --save-board.   Usage: /usr/bin/python3 reoutline.py
"""
import os

import pcbnew

import layout as L

HERE = os.path.dirname(os.path.abspath(__file__))
MM = pcbnew.FromMM


def main():
    pcb = os.path.join(L.PROJ, 'nova-core.kicad_pcb')
    pro = os.path.join(L.PROJ, 'nova-core.kicad_pro')
    keep = open(pro).read()                    # SaveBoard rewrites the project file: put it back after
    board = pcbnew.LoadBoard(pcb)
    old = [d for d in board.GetDrawings() if d.GetLayerName() == 'Edge.Cuts']
    for d in old:
        board.Remove(d)
    L.outline(board)
    if not any(board.GetArea(i).GetZoneName().startswith('expansion fingers') for i in range(board.GetAreaCount())):
        L.finger_nofill(board)
    if not any(board.GetArea(i).GetZoneName().startswith('UWB') for i in range(board.GetAreaCount())):
        L.uwb_keepout(board)
    # stitching vias in the cut-outs, in the bevel, or too close to the new edge
    ta, tb = L.EXP_TONGUE
    na, nb = ta - L.EXP_NOTCH_W, tb + L.EXP_NOTCH_W
    ny = L.EXP_TIP_Y + L.EXP_DEPTH + L.EXP_RELIEF
    m = 0.3 + 0.225 + 0.05
    dead = []
    for t in board.GetTracks():
        if t.GetClass() != 'PCB_VIA' or t.GetNetname() != 'GND':
            continue
        x, y = pcbnew.ToMM(t.GetPosition().x), pcbnew.ToMM(t.GetPosition().y)
        in_notch = (na - m < x < ta + m or tb - m < x < nb + m) and y < ny + m
        in_key = L.EXP_KEY[0] - m < x < L.EXP_KEY[1] + m and y < L.EXP_TIP_Y + L.EXP_DEPTH + m
        in_fingers = ta - m < x < tb + m and y < L.EXP_NOFILL_Y + 0.3
        cx0, cx1 = L.CAR_NOTCH
        in_car = cx0 - m < x < cx1 + m and y > L.BOARD[3] - 2.0 - m
        k = L.UWB_KEEPOUT
        in_uwb = k[0] - 0.3 < x < k[2] + 0.3 and y > k[1] - 0.3
        if in_notch or in_key or in_fingers or in_car or in_uwb:
            dead.append(t)
    for t in dead:
        board.Remove(t)
    # ground pours: rectangles 0.5 mm inside layout.BOARD
    x1, y1, x2, y2 = L.BOARD
    nz = 0
    for i in range(board.GetAreaCount()):
        z = board.GetArea(i)
        if z.GetIsRuleArea() or z.GetNetname() != 'GND' or z.Outline().OutlineCount() != 1 \
                or z.Outline().Outline(0).PointCount() != 4:
            continue
        o = z.Outline(); o.RemoveAllContours(); o.NewOutline()
        for x, y in ((x1 + 0.5, y1 + 0.5), (x2 - 0.5, y1 + 0.5), (x2 - 0.5, y2 - 0.5), (x1 + 0.5, y2 - 0.5)):
            o.Append(MM(x), MM(y))
        nz += 1
    # mounting holes that layout.HOLES has and the board does not
    have = {fp.GetReference() for fp in board.GetFootprints()}
    gnd = board.FindNet('GND')
    for i, (hx, hy) in enumerate(L.HOLES):
        if f'MH{i + 1}' in have:
            continue
        mh = L.load_fp('MountingHole:MountingHole_3.2mm_M3_Pad_Via')
        mh.SetReference(f'MH{i + 1}'); mh.SetPosition(pcbnew.VECTOR2I_MM(hx, hy))
        for pad in mh.Pads():
            pad.SetNet(gnd)
        board.Add(mh)
        print(f'added MH{i + 1} at {hx}, {hy}')
    print(f'{nz} ground pours resized to the board')
    pcbnew.SaveBoard(pcb, board)
    open(pro, 'w').write(keep)
    print(f'outline: {len(old)} old Edge.Cuts items replaced; {len(dead)} GND stitching vias removed')
    os._exit(0)        # the removed items must not be freed by Python (KiCad 10.0.8 crashes)


if __name__ == '__main__':
    main()
