#!/usr/bin/python3
"""Simple placeholder 3D models (VRML) for the custom footprints that have no maker model.
Outline and height only, so renders look complete and clearances can be judged by eye.
Replace with the makers' STEP models when available. Then links the models into the
footprint libraries and into the boards. Usage: /usr/bin/python3 make_3d_models.py"""
import os, re, pcbnew
HERE = os.path.dirname(os.path.abspath(__file__)); HW = os.path.join(HERE, '..')
U = 2.54  # KiCad VRML unit = 0.1 inch
BLACK, GOLD, SILVER, NAVY, RED = (0.08,)*3, (0.85, 0.68, 0.25), (0.75,)*3, (0.12, 0.2, 0.3), (0.7, 0.1, 0.1)

def box(x0, y0, x1, y1, z0, z1, c):
    cx, cy, cz = (x0+x1)/2/U, -(y0+y1)/2/U, (z0+z1)/2/U
    return (f"Transform {{ translation {cx:.4f} {cy:.4f} {cz:.4f} children Shape {{ appearance Appearance {{ material Material {{ diffuseColor {c[0]} {c[1]} {c[2]} }} }} "
            f"geometry Box {{ size {abs(x1-x0)/U:.4f} {abs(y1-y0)/U:.4f} {abs(z1-z0)/U:.4f} }} }} }}\n")

def cyl(d, h, c):
    return (f"Transform {{ rotation 1 0 0 1.5708 translation 0 0 {h/2/U:.4f} children Shape {{ appearance Appearance {{ material Material {{ diffuseColor {c[0]} {c[1]} {c[2]} }} }} "
            f"geometry Cylinder {{ radius {d/2/U:.4f} height {h/U:.4f} }} }} }}\n")

MODELS = {  # footprint name: (library dir, shapes dir, VRML body)
 'SMARC_MXM3_Foxconn_AS0B826-S43B': ('lib/nova.pretty', 'lib/nova.3dshapes', box(-4.5, -3.0, 86.5, 3.0, 0, 4.3, BLACK)),
 'HSD_Rosenberger_D4S20L-40MA5_Horizontal': ('lib/nova.pretty', 'lib/nova.3dshapes', box(-6.3, -1.6, 6.3, 9.4, 0, 12.5, NAVY) + box(-3.5, 9.4, 3.5, 11.8, 4.0, 11.0, SILVER)),
 'M.2_KeyB_LOTES_APCI0078-P002A': ('lib/nova.pretty', 'lib/nova.3dshapes', box(-11.0, -4.5, 11.0, 2.5, 0, 4.2, BLACK)),
 'Qorvo_DWM3001C_LCC-48': ('lib/nova.pretty', 'lib/nova.3dshapes', box(-9.5, -16.3, 9.5, 9.7, 0, 2.6, (0.15, 0.35, 0.2)) + box(-8.0, -6.0, 8.0, 8.0, 2.6, 2.7, SILVER)),
 'SMT_Nut_M2.5_SMTSO2515': ('lib/nova.pretty', 'lib/nova.3dshapes', cyl(4.4, 1.5, SILVER)),
 'SMT_Nut_M2_SMTSO2015': ('lib/nova.pretty', 'lib/nova.3dshapes', cyl(3.6, 1.5, SILVER)),
 'Molex_stAK50h_160013-0641_2x28_Hybrid_Horizontal': ('icc-adapter/icc.pretty', 'icc-adapter/icc.3dshapes', box(-20.2, -10.6, 20.2, 6.0, 0, 14.0, (0.6, 0.6, 0.62))),
 'Fuseholder_Blade_Mini_Littelfuse_01530008Z': ('icc-adapter/icc.pretty', 'icc-adapter/icc.3dshapes', box(-4.9, -7.3, 4.9, 7.3, 0, 9.0, BLACK) + box(-4.0, -5.5, 4.0, 5.5, 9.0, 16.0, RED)),
}
VAR = {'lib/nova.3dshapes': '${KIPRJMOD}/../lib/nova.3dshapes', 'icc-adapter/icc.3dshapes': '${KIPRJMOD}/icc.3dshapes'}

for name, (lib, shapes, body) in MODELS.items():
    wrl = os.path.join(HW, shapes, name + '.wrl')
    open(wrl, 'w').write('#VRML V2.0 utf8\n# Placeholder body (outline and height only), Ocean Live\n' + body)
    p = os.path.join(HW, lib, name + '.kicad_mod'); t = open(p).read()
    if '(model' not in t:
        t = t.rstrip()
        assert t.endswith(')')
        t = t[:-1] + f'\t(model "{VAR[shapes]}/{name}.wrl"\n\t\t(offset (xyz 0 0 0))\n\t\t(scale (xyz 1 1 1))\n\t\t(rotate (xyz 0 0 0))\n\t)\n)\n'
        open(p, 'w').write(t)

for brd in ('nova-core/nova-core', 'video-card/video-card', 'icc-adapter/icc-adapter'):
    path = os.path.join(HW, brd + '.kicad_pcb'); b = pcbnew.LoadBoard(path); n = 0
    for fp in b.GetFootprints():
        name = fp.GetFPID().GetLibItemName().wx_str()
        if name in MODELS and not len(fp.Models()):
            m = pcbnew.FP_3DMODEL(); m.m_Filename = f'{VAR[MODELS[name][1]]}/{name}.wrl'
            fp.Models().append(m); n += 1
    if n: pcbnew.SaveBoard(path, b)
    print(brd, 'models added:', n)
