"""Project footprints (library "nova") built from the datasheet data in hw/lib/*.json."""
import json
import os

from sexpr import Sym as S, dump

HERE = os.path.dirname(os.path.abspath(__file__))
LIB = os.path.join(HERE, '..', 'lib')
OUT = os.path.join(LIB, 'nova.pretty')


def fp_header(name, desc, smd=True):
    return [S('footprint'), name, [S('version'), 20241229], [S('generator'), 'nova-gen'],
            [S('layer'), 'F.Cu'], [S('descr'), desc],
            [S('attr'), S('smd')] if smd else [S('attr'), S('through_hole')],
            [S('property'), 'Reference', 'REF**', [S('at'), 0, -2, 0], [S('layer'), 'F.SilkS'],
             [S('effects'), [S('font'), [S('size'), 1, 1], [S('thickness'), 0.15]]]],
            [S('property'), 'Value', name, [S('at'), 0, 2, 0], [S('layer'), 'F.Fab'],
             [S('effects'), [S('font'), [S('size'), 1, 1], [S('thickness'), 0.15]]]]]


def smd_pad(num, x, y, w, h, shape='rect'):
    return [S('pad'), num, S('smd'), S(shape), [S('at'), round(x, 4), round(y, 4)], [S('size'), w, h],
            [S('layers'), 'F.Cu', 'F.Paste', 'F.Mask']]


def npth(x, y, d):
    return [S('pad'), '', S('np_thru_hole'), S('circle'), [S('at'), x, y], [S('size'), d, d], [S('drill'), d],
            [S('layers'), '*.Cu', '*.Mask']]


def pth(num, x, y, d, pad):
    return [S('pad'), num, S('thru_hole'), S('circle'), [S('at'), x, y], [S('size'), pad, pad], [S('drill'), d],
            [S('layers'), '*.Cu', '*.Mask', 'F.Paste']]


def rect(layer, x1, y1, x2, y2, w=0.1):
    return [S('fp_rect'), [S('start'), x1, y1], [S('end'), x2, y2],
            [S('stroke'), [S('width'), w], [S('type'), S('solid')]], [S('fill'), S('no')], [S('layer'), layer]]


def text(layer, t, x, y):
    return [S('fp_text'), S('user'), t, [S('at'), x, y], [S('layer'), layer],
            [S('effects'), [S('font'), [S('size'), 0.8, 0.8], [S('thickness'), 0.12]]]]


def save(node):
    os.makedirs(OUT, exist_ok=True)
    open(os.path.join(OUT, node[1] + '.kicad_mod'), 'w').write(dump(node) + '\n')


def smarc():
    """SGeT SMARC 2.1.1 Fig. 12 / Foxconn 317-0000-1659. Origin = 1.6 mm locating hole (module left edge).
    KiCad Y = -spec Y: the module body extends toward -Y (up)."""
    n = fp_header('SMARC_MXM3_Foxconn_AS0B826-S43B',
                  'SMARC 2.1.1 314-pin MXM3, Foxconn AS0B826-S43B-7H (1.5 mm stack). S row toward the module.')
    w = 0.30
    # S row: spec puts pads 2.5-4.5 mm from the centreline, Foxconn 2.75-4.75; pad covers both (2.5-4.75)
    for i in range(1, 159):
        x = 1.0 + (i - 1) * 0.5 if i <= 75 else 40.0 + (i - 76) * 0.5
        n.append(smd_pad(f'S{i}', x, -3.625, w, 2.25))
    for i in range(1, 157):
        x = 1.25 + (i - 1) * 0.5 if i <= 74 else 40.25 + (i - 75) * 0.5
        n.append(smd_pad(f'P{i}', x, 3.5, w, 2.0))
    n += [npth(0, 0, 1.6), npth(82.0, 0, 1.1)]
    # hold-down ears: spec centre 3.31 mm outboard, Foxconn 3.00; pad spans both
    for cx in (-3.155, 85.155):
        n.append(smd_pad('MP', cx, 0.98, 3.31, 5.15))
    n += [rect('F.Fab', 0, -50.13, 82, -0.13), text('F.Fab', 'SMARC 82x50 module outline', 41, -25),
          rect('F.CrtYd', -5.0, -5.4, 87.0, 5.0, 0.05), rect('F.SilkS', -1.2, -5.2, 83.2, 4.9, 0.12),
          text('F.SilkS', 'P1/S1', 1, 6)]
    save(n)


def m2():
    d = json.load(open(os.path.join(LIB, 'm2_socket_footprint.json')))
    n = fp_header('M.2_KeyB_LOTES_APCI0078-P002A',
                  'M.2 Key B socket LOTES APCI0078-P002A, H3.2. Origin = mid-point of the peg holes. '
                  'Card lies toward +Y; 42 mm card screw at (0, 40.25) - confirm on a sample.')
    for p in d['pads']:
        n.append(smd_pad(str(p['pin']), p['x'], -p['y'], 0.30, 1.55))
    for t in d['hold_down_tabs']['value']:
        n.append(smd_pad('MP', t['x'], -t['y'], t['w'], t['h']))
    n += [npth(-10.0, 0, 1.1), npth(10.0, 0, 1.6),
          rect('F.Fab', -15.0, -1.75, 15.0, 40.25), text('F.Fab', '3042 card', 0, 20),
          rect('F.CrtYd', -11.3, -6.5, 11.3, 3.6, 0.05), rect('F.SilkS', -11.1, -6.3, 11.1, 3.4, 0.12),
          text('F.SilkS', '1', -9.25, -7.2)]
    save(n)


def nut(name, desc, drill, pad):
    n = fp_header(name, desc, smd=False)
    n += [pth('1', 0, 0, drill, pad), [S('fp_circle'), [S('center'), 0, 0], [S('end'), pad / 2 + 0.3, 0],
                                         [S('stroke'), [S('width'), 0.05], [S('type'), S('solid')]],
                                         [S('fill'), S('no')], [S('layer'), 'F.CrtYd']]]
    save(n)


def goldfinger():
    """Expansion card edge: the SHAPE of a PCI Express x4 card edge (PCI-SIG CEM; KiCad BUS_PCIexpress_x4 has the
    same numbers), with these changes for this board: no Edge.Cuts (the outline belongs to layout.py), the pads
    beside an edge are narrower so they keep more than the 0.3 mm copper-to-edge rule (ends 0.6 mm, key 0.55 mm),
    one solder mask opening over each whole row (no mask slivers between fingers), and the warning text.
    Drawn with the tip toward +Y like the KiCad footprint; the board places it turned 180 degrees.
    Pin n: x = n - 1 for 1..11, x = n + 1 for 12..32. B row on F.Cu, A row on B.Cu. A1 and B31 are the short pads."""
    n = fp_header('Expansion_GoldFingers_2x32_P1.0mm',
                  'Ocean Live expansion gold fingers, 2 x 32, 1.0 mm pitch, PCIe x4 card-edge shape. NOT PCI Express')
    n[6] = [S('attr'), S('exclude_from_pos_files'), S('exclude_from_bom'), S('allow_soldermask_bridges')]
    for row, cu, mask in (('A', 'B.Cu', 'B.Mask'), ('B', 'F.Cu', 'F.Mask')):
        for i in range(1, 33):
            x = i - 1 if i <= 11 else i + 1
            w, dx = 0.7, 0.0
            if i in (1, 32):
                w, dx = 0.6, (0.05 if i == 1 else -0.05)
            if i in (11, 12):
                w, dx = 0.55, (-0.075 if i == 11 else 0.075)
            short = (row, i) in (('A', 1), ('B', 31))
            n.append([S('pad'), f'{row}{i}', S('connect'), S('rect'), [S('at'), round(x + dx, 4), -0.55 if short else 0],
                      [S('size'), w, 3.2 if short else 4.3], [S('layers'), cu, mask]])
        # one mask opening over the row, from 0.2 mm behind the pads to the tip
        n.append([S('fp_rect'), [S('start'), -0.65, -2.35], [S('end'), 33.65, 3.45],
                  [S('stroke'), [S('width'), 0], [S('type'), S('solid')]], [S('fill'), S('yes')], [S('layer'), mask]])
    for layer, mirror in (('F.SilkS', False), ('B.SilkS', True)):
        for t, x in (('OCEAN LIVE EXPANSION', 23.0), ('NOT PCIe', 4.6)):
            eff = [S('effects'), [S('font'), [S('size'), 0.8, 0.8], [S('thickness'), 0.13]]]
            if mirror:
                eff.append([S('justify'), S('mirror')])
            n.append([S('fp_text'), S('user'), t, [S('at'), x, -3.25, 180], [S('layer'), layer], eff])
    n += [rect('F.Fab', -0.65, -4.95, 33.65, 3.45), rect('F.CrtYd', -0.65, -2.4, 33.65, 3.45, 0.05),
          text('F.Fab', 'bevel 30 deg, this edge', 16.5, 4.2)]
    save(n)


def dwm3001c():
    """Qorvo DWM3001C, LCC-48 castellated, 27.1 x 19.13 mm, 1.0 mm pitch; origin at the centre of the pad field.
    Lands per the data sheet rev B section 8.2 figure 5: 0.75 mm wide, about 2.5 mm long, straddling the module edge
    (about 1.4 mm inside, 1.1 mm outside); the side columns' inner edges are 16.27 mm apart (+-8.135).
    The antenna is the pad-free end (y -18.4 to -9.2): no copper under it on any layer and 10 mm of no metal beside
    it (data sheet 7.1): the board adds a rule area."""
    n = fp_header('Qorvo_DWM3001C_LCC-48', 'Qorvo DWM3001C UWB module, LCC-48 27.1 x 19.13 mm')
    xin, xout = 8.135, 9.565 + 1.1                     # side lands: inner edge, outer edge
    yin, yout = 8.6 - 1.4, 8.6 + 1.1                   # bottom lands (module edge at y 8.6)
    for k in range(17):
        n.append(smd_pad(str(k + 1), -(xin + xout) / 2, -8.55 + k, xout - xin, 0.75))
        n.append(smd_pad(str(48 - k), (xin + xout) / 2, -8.55 + k, xout - xin, 0.75))
    for k in range(14):
        n.append(smd_pad(str(18 + k), -6.5 + k, (yin + yout) / 2, 0.75, yout - yin))
    n += [rect('F.Fab', -9.57, -18.5, 9.57, 8.6), rect('F.SilkS', -10.9, -18.65, 10.9, 9.95, 0.12),
          rect('F.Fab', -9.47, -18.37, 9.47, -9.16), text('F.Fab', 'UWB ANTENNA: KEEP OUT', 0, -13.8),
          rect('F.CrtYd', -11.1, -18.75, 11.1, 10.1, 0.05),
          [S('fp_circle'), [S('center'), -11.3, -9.2], [S('end'), -11.15, -9.2],
           [S('stroke'), [S('width'), 0.12], [S('type'), S('solid')]], [S('fill'), S('yes')], [S('layer'), 'F.SilkS']]]
    save(n)


def main():
    smarc()
    m2()
    goldfinger()
    dwm3001c()
    # Sinhoo SMT nuts (PEM SMTSO style): plated hole for the spigot, flange soldered to the ring.
    # Spigot M2 = 3.60 mm (Sinhoo drawing). M2.5 spigot taken as PEM SMTSO-M2.5 (4.22 mm): confirm.
    nut('SMT_Nut_M2_SMTSO2015', 'Sinhoo SMTSO2015CTJ M2 x 1.5 SMT nut', 3.75, 6.0)
    nut('SMT_Nut_M2.5_SMTSO2515', 'Sinhoo SMTSO2515CTJ M2.5 x 1.5 SMT nut; 6 mm GND pad per SMARC 5.7', 4.37, 6.0)


if __name__ == '__main__':
    main()
