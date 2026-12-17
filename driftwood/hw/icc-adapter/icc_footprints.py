#!/usr/bin/python3
"""Write the adapter's own footprints to hw/icc-adapter/icc.pretty (needs KiCad's pcbnew module).

  Molex_stAK50h_160013-0641_2x28_Hybrid_Horizontal   car-side header (Molex SD-160013-0001 rev A16)
  ICC_Pigtail_2x28_SolderHoles                        solder holes for the pigtail to the ICC
  Fuseholder_Blade_Mini_Littelfuse_01530008Z          MINI blade fuse holder (LCSC C206907, EasyEDA land pattern)

Run: /usr/bin/python3 icc_footprints.py
"""
import os
import sys

import pcbnew

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import icc_common as C  # noqa: E402

LIB = os.path.join(HERE, 'icc.pretty')
MM = pcbnew.FromMM
V = pcbnew.VECTOR2I_MM


def new_fp(name, descr, tags, tht=True):
    fp = pcbnew.FOOTPRINT(None)
    fp.SetFPID(pcbnew.LIB_ID('icc', name))
    fp.SetLibDescription(descr)
    fp.SetKeywords(tags)
    fp.SetAttributes(pcbnew.FP_THROUGH_HOLE if tht else pcbnew.FP_SMD)
    fp.Reference().SetText('REF**')
    fp.Value().SetText(name)
    for f, y in ((fp.Reference(), 0), (fp.Value(), 0)):
        f.SetTextSize(V(1, 1)); f.SetTextThickness(MM(0.15))
    fp.Value().SetLayer(pcbnew.F_Fab)
    return fp


def pad(fp, num, x, y, size, drill, shape=pcbnew.PAD_SHAPE_CIRCLE):
    p = pcbnew.PAD(fp)
    p.SetNumber(num)
    p.SetShape(shape)
    p.SetAttribute(pcbnew.PAD_ATTRIB_PTH)
    p.SetLayerSet(pcbnew.PAD.PTHMask())
    p.SetSize(V(size, size))
    p.SetDrillSize(V(drill, drill))
    p.SetPosition(V(x, y))
    fp.Add(p)
    return p


def npth(fp, x, y, d, dy=None):
    p = pcbnew.PAD(fp)
    p.SetNumber('')
    p.SetAttribute(pcbnew.PAD_ATTRIB_NPTH)
    p.SetLayerSet(pcbnew.PAD.UnplatedHoleMask())
    if dy is None:
        p.SetShape(pcbnew.PAD_SHAPE_CIRCLE)
        p.SetSize(V(d, d)); p.SetDrillSize(V(d, d))
    else:
        p.SetShape(pcbnew.PAD_SHAPE_OVAL)
        p.SetDrillShape(pcbnew.PAD_DRILL_SHAPE_OBLONG)
        p.SetSize(V(d, dy)); p.SetDrillSize(V(d, dy))
    p.SetPosition(V(x, y))
    fp.Add(p)
    return p


def line(fp, layer, a, b, w=0.12):
    s = pcbnew.PCB_SHAPE(fp, pcbnew.SHAPE_T_SEGMENT)
    s.SetLayer(layer); s.SetWidth(MM(w))
    s.SetStart(V(*a)); s.SetEnd(V(*b))
    fp.Add(s)


def rect(fp, layer, x1, y1, x2, y2, w=0.12):
    for a, b in (((x1, y1), (x2, y1)), ((x2, y1), (x2, y2)), ((x2, y2), (x1, y2)), ((x1, y2), (x1, y1))):
        line(fp, layer, a, b, w)


def poly(fp, layer, pts, w=0.12, fill=True):
    s = pcbnew.PCB_SHAPE(fp, pcbnew.SHAPE_T_POLY)
    s.SetLayer(layer); s.SetWidth(MM(w)); s.SetFilled(fill)
    s.SetPolyPoints([V(*p) for p in pts])
    fp.Add(s)


def text(fp, s, x, y, layer=pcbnew.F_SilkS, h=0.8, th=0.15, ang=0):
    t = pcbnew.PCB_TEXT(fp)
    t.SetText(s)
    t.SetLayer(layer)
    t.SetTextSize(V(h, h)); t.SetTextThickness(MM(th))
    t.SetPosition(V(x, y))
    if ang:
        t.SetTextAngleDegrees(ang)
    if layer in (pcbnew.B_SilkS, pcbnew.B_Fab):
        t.SetMirrored(True)
    fp.Add(t)


def save(fp):
    os.makedirs(LIB, exist_ok=True)
    io = pcbnew.PCB_IO_KICAD_SEXPR()
    io.FootprintSave(LIB, fp)


def header():
    fp = new_fp('Molex_stAK50h_160013-0641_2x28_Hybrid_Horizontal',
                'Molex stAK50h two-bay infotainment hybrid header, 56 circuits (bay A key 4, bay B key 1), right angle, '
                'mates with 160014-0014 (bay A) and 160014-0011 (bay B). Molex SD-160013-0001 rev A16; pads A1..A29, '
                'B1..B29 as numbered looking into the header; position 7 of each bay is the plastic blank',
                'Molex stAK50h 160013 hybrid header 0.50 1.20 automotive infotainment')
    for bay in 'AB':
        for n in range(1, 30):
            x, y = C.header_xy(bay, n)
            if n == C.BLANK:                 # the drawing keeps the hole; the housing has no terminal there
                npth(fp, x, y, C.LARGE_DRILL)
            elif C.is_large(n):
                pad(fp, C.pad_name(bay, n), x, y, C.LARGE_PAD, C.LARGE_DRILL)
            else:
                pad(fp, C.pad_name(bay, n), x, y, C.SMALL_PAD, C.SMALL_DRILL)
    for sx in (-1, 1):
        npth(fp, sx * C.PEG_X, 0, C.PEG_HOLE)
    wf, wr = C.HOUSING_W_FRONT / 2, C.HOUSING_W_REAR / 2
    yf, yr = C.HOUSING_FRONT, C.HOUSING_REAR
    ystep = yf + 19.20                                   # front block (shroud) depth on the drawing
    # fabrication outline: the whole housing, the shroud overhangs the board edge by 1.75 mm
    for a, b in (((-wf, yf), (wf, yf)), ((wf, yf), (wf, ystep)), ((wf, ystep), (wr, ystep)), ((wr, ystep), (wr, yr)),
                 ((wr, yr), (-wr, yr)), ((-wr, yr), (-wr, ystep)), ((-wr, ystep), (-wf, ystep)), ((-wf, ystep), (-wf, yf))):
        line(fp, pcbnew.F_Fab, a, b, 0.1)
    line(fp, pcbnew.F_Fab, (0, yf), (0, yf + 1.5), 0.1)
    # silkscreen: the housing outline on the board (from the board edge back), 0.15 outside the body
    o = 0.15
    ye = C.EDGE_Y + 0.35
    for a, b in (((-wf - o, ye), (-wf - o, ystep)), ((wf + o, ye), (wf + o, ystep)),
                 ((-wf - o, ystep), (-wr - o, ystep)), ((wf + o, ystep), (wr + o, ystep)),
                 ((-wr - o, ystep), (-wr - o, yr + o)), ((wr + o, ystep), (wr + o, yr + o)),
                 ((-wr - o, yr + o), (wr + o, yr + o))):
        line(fp, pcbnew.F_SilkS, a, b, 0.15)
    # mating direction and bays, inside the outline (visible before the header goes on)
    poly(fp, pcbnew.F_SilkS, [(0, ye + 0.2), (-1.0, ye + 1.8), (1.0, ye + 1.8)])
    text(fp, 'CAR PLUG IN', 0, ye + 2.9, h=1.0)
    text(fp, 'BAY A: KEY 4', 9.5, 4.5, h=1.0)
    text(fp, '160014-0014 BLACK', 9.5, 6.3, h=1.0)
    text(fp, 'BAY B: KEY 1', -9.5, 4.5, h=1.0)
    text(fp, '160014-0011 GREY', -9.5, 6.3, h=1.0)
    text(fp, 'A9..15', 9.74, 10.6, h=0.8)
    text(fp, 'B9..15', -9.74, 10.6, h=0.8)
    # pin 1 of each bay: a triangle behind the housing pointing at the pin's column
    for bay in 'AB':
        x, _ = C.header_xy(bay, 1)
        poly(fp, pcbnew.F_SilkS, [(x, yr + o + 0.15), (x - 0.45, yr + o + 0.75), (x + 0.45, yr + o + 0.75)])
    # bottom: every circuit number beside its pin (the side where the tails are soldered and probed)
    for bay in 'AB':
        s = 1 if bay == 'A' else -1
        for n in range(1, 30):
            x, y = C.header_xy(bay, n)
            if C.is_large(n):
                text(fp, str(n), x + s * 2.0, y, pcbnew.B_SilkS, h=0.8)
            else:
                text(fp, str(n), x, y - 1.5, pcbnew.B_SilkS, h=0.8)
        text(fp, f'BAY {bay} (BOTTOM VIEW)', s * 9.7, 9.0, pcbnew.B_SilkS, h=1.0)
    # courtyard: housing + 0.25
    c = 0.25
    poly(fp, pcbnew.F_CrtYd, [(-wf - c, yf - c), (wf + c, yf - c), (wf + c, ystep), (wr + c, ystep), (wr + c, yr + c),
                              (-wr - c, yr + c), (-wr - c, ystep), (-wf - c, ystep)], 0.05, fill=False)
    fp.Reference().SetPosition(V(0, 1.0))
    fp.Reference().SetLayer(pcbnew.F_Fab)
    fp.Value().SetPosition(V(0, 2.8))
    save(fp)


def pigtail():
    fp = new_fp('ICC_Pigtail_2x28_SolderHoles',
                'Solder holes for the ICC-side pigtail: 1.0 mm2 wires on circuits 1-8, 0.35 mm2 on 9-29, '
                'numbered as the stAK50h cavities (A = bay A, B = bay B)',
                'pigtail wire solder holes stAK50h')
    for bay in 'AB':
        for n in range(1, 30):
            if n == C.BLANK:
                continue
            x, y = C.pigtail_xy(bay, n)
            y -= C.PIG_ROWS['PL1']           # footprint origin on the first row, centre line
            if (bay, n) in C.PIG_SPECIAL:
                big = C.is_large(n)
                pad(fp, C.pad_name(bay, n), x, y, *((C.PIG_LARGE_PAD, C.PIG_LARGE_DRILL) if big
                                                    else (C.PIG_SMALL_PAD, C.PIG_SMALL_DRILL)))
                lx, ly = {5: (x, y + 2.0), 9: (x + 1.55, y + 1.1), 16: (x, y - 1.5)}[n]
                text(fp, C.pad_name(bay, n), lx, ly, h=0.8)
                continue
            if C.is_large(n):
                pad(fp, C.pad_name(bay, n), x, y, C.PIG_LARGE_PAD, C.PIG_LARGE_DRILL)
                text(fp, C.pad_name(bay, n), x, y - 1.85, h=0.8)
            else:
                pad(fp, C.pad_name(bay, n), x, y, C.PIG_SMALL_PAD, C.PIG_SMALL_DRILL)
                text(fp, C.pad_name(bay, n), x, y - 1.5, h=0.8)
    ys = [v - C.PIG_ROWS['PL1'] for v in C.PIG_ROWS.values()]
    rect(fp, pcbnew.F_CrtYd, -20.0, min(ys) - 2.5, 20.0, max(ys) + 1.2, 0.05)
    fp.Reference().SetPosition(V(0, -2.5)); fp.Reference().SetLayer(pcbnew.F_Fab)
    fp.Value().SetPosition(V(0, 16.5))
    save(fp)


def fuseholder():
    fp = new_fp('Fuseholder_Blade_Mini_Littelfuse_01530008Z',
                'Littelfuse MINI 153-PC single vertical fuse holder 01530008Z (LCSC C206907) for MINI blade fuses '
                '(Littelfuse 297 series). Land pattern from LCSC/EasyEDA: pins 7.62 x 3.45 mm diagonal, 1.40 mm holes',
                'fuse holder mini blade automotive 01530008Z')
    pad(fp, '1', -1.727, 3.81, 2.4, 1.4)
    pad(fp, '2', 1.727, -3.81, 2.4, 1.4)
    npth(fp, 0, 0, 3.81)
    rect(fp, pcbnew.F_Fab, -4.83, -7.24, 4.83, 7.24, 0.1)
    rect(fp, pcbnew.F_SilkS, -4.98, -7.39, 4.98, 7.39, 0.15)
    text(fp, '5A', 2.6, 3.8, h=1.0)
    rect(fp, pcbnew.F_CrtYd, -5.1, -7.5, 5.1, 7.5, 0.05)
    fp.Reference().SetPosition(V(-2.4, -3.6)); fp.Reference().SetLayer(pcbnew.F_SilkS)
    fp.Value().SetPosition(V(0, 8.5))
    save(fp)


def tie_slots():
    """Four 1.6 x 4 mm slots: one cable tie per bay holds the pigtail bundle (strain relief for the solder joints)."""
    fp = new_fp('Cable_Tie_Slots_4x_1.6x4mm', 'Four 1.6 x 4 mm slots for two 2.5 mm cable ties (pigtail strain relief)',
                'cable tie slot strain relief')
    fp.SetAttributes(pcbnew.FP_EXCLUDE_FROM_BOM | pcbnew.FP_EXCLUDE_FROM_POS_FILES | pcbnew.FP_BOARD_ONLY)
    for x in C.TIE_SLOTS_X:
        npth(fp, x, 0, C.TIE_SLOT_W, C.TIE_SLOT_L)
    x0, x1 = min(C.TIE_SLOTS_X) - 1.3, max(C.TIE_SLOTS_X) + 1.3
    rect(fp, pcbnew.F_CrtYd, x0, -2.3, x1, 2.3, 0.05)
    for f in (fp.Reference(), fp.Value()):
        f.SetLayer(pcbnew.F_Fab); f.SetVisible(False)
    save(fp)


if __name__ == '__main__':
    header()
    pigtail()
    fuseholder()
    tie_slots()
    print('footprints in', LIB)
