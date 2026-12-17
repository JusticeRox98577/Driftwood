#!/usr/bin/env python3
"""ICC adapter order files, in the same layout as the other boards: jlcpcb/icc-adapter-gerbers-drill.zip (+ gerbers/),
jlcpcb/bom_icc-adapter.csv, jlcpcb/cpl_icc-adapter.csv, and bom/bom_icc-adapter.csv.

Refuses to write anything unless KiCad DRC reports 0 errors, 0 warnings, 0 unconnected items and 0 schematic
parity issues. JLC's placement offsets (jlc_place.json) come from hw/tools/jlc_rot.py, run here with its EasyEDA
cache in hw/icc-adapter/.easyeda (needs network once).

Run: python3 icc_fab.py [--place]     (--place: refresh jlc_place.json first)
"""
import csv
import json
import math
import os
import shutil
import subprocess
import sys
import zipfile
from collections import OrderedDict

HERE = os.path.dirname(os.path.abspath(__file__))
NAME = 'icc-adapter'
PCB = os.path.join(HERE, f'{NAME}.kicad_pcb')
OUT = os.path.join(HERE, 'jlcpcb')
LAYERS = 'F.Cu,B.Cu,F.Paste,B.Paste,F.Silkscreen,B.Silkscreen,F.Mask,B.Mask,Edge.Cuts'
FIT = 'I'


def run(*args):
    r = subprocess.run(args, capture_output=True, text=True)
    if r.returncode:
        sys.exit(f'{" ".join(args)} failed:\n{r.stdout}\n{r.stderr}')
    return r.stdout


def drc_ok():
    rpt = os.path.join(OUT, 'drc.json')
    run('kicad-cli', 'pcb', 'drc', '--format', 'json', '--severity-all', '--schematic-parity', '-o', rpt, PCB)
    d = json.load(open(rpt))
    os.remove(rpt)
    err = [v for v in d['violations'] if v['severity'] == 'error']
    warn = [v for v in d['violations'] if v['severity'] != 'error']
    par = d.get('schematic_parity', [])
    print(f'DRC: {len(err)} errors, {len(warn)} warnings, {len(d["unconnected_items"])} unconnected, '
          f'{len(par)} parity issues')
    return not (err or warn or d['unconnected_items'] or par)


def place():
    """jlc_place.json via hw/tools/jlc_rot.py (read only), its cache redirected into this project."""
    sys.path.insert(0, os.path.join(HERE, '..', 'tools'))
    argv, sys.argv = sys.argv, ['jlc_rot.py', NAME]
    import jlc_rot
    sys.argv = argv
    jlc_rot.CACHE = os.path.join(HERE, '.easyeda')
    # no EasyEDA footprint for the stAK50h header: JLC hand-places it in the drilled pattern (it only fits one way:
    # two locating pegs of the same size, but the pin field is asymmetric); check the pegs and A1 in the preview
    jlc_rot.OVERRIDE['C17224360'] = {'rot': 0, 'dx': 0.0, 'dy': 0.0,
                                     'why': 'stAK50h J1: no EasyEDA footprint; through-hole, the drill pattern fixes it'}
    jlc_rot.main()


def bom(parts):
    rows = OrderedDict()
    for p in parts:
        if FIT not in p['fit'] or not p['lcsc']:
            continue
        rows.setdefault(p['lcsc'], {'Comment': p['value'], 'Designator': [], 'Footprint': p['footprint'].split(':')[1],
                                    'LCSC Part #': p['lcsc'], 'MPN': p['mpn'], 'Manufacturer': p['mfr'],
                                    'Notes': p['note']})['Designator'].append(p['ref'])
    os.makedirs(os.path.join(HERE, 'bom'), exist_ok=True)
    path = os.path.join(HERE, 'bom', f'bom_{NAME}.csv')
    with open(path, 'w', newline='') as f:
        w = csv.DictWriter(f, fieldnames=['Comment', 'Designator', 'Footprint', 'LCSC Part #', 'MPN', 'Manufacturer',
                                          'Quantity', 'Notes'])
        w.writeheader()
        for r in rows.values():
            r['Quantity'] = len(r['Designator'])
            r['Designator'] = ','.join(sorted(r['Designator']))
            w.writerow(r)
    print(f'BOM {len(rows)} lines')
    return path


def main():
    if '--place' in sys.argv or not os.path.exists(os.path.join(HERE, 'jlc_place.json')):
        place()
    if os.path.isdir(OUT):
        shutil.rmtree(OUT)
    os.makedirs(OUT)
    if not drc_ok() and '--force' not in sys.argv:
        sys.exit('Not writing order files: fix DRC first (or pass --force for a review set)')
    g = os.path.join(OUT, 'gerbers')
    os.makedirs(g)
    run('kicad-cli', 'pcb', 'export', 'gerbers', '--layers', LAYERS, '--subtract-soldermask',
        '--use-drill-file-origin', '-o', g + '/', PCB)
    run('kicad-cli', 'pcb', 'export', 'drill', '--format', 'excellon', '--excellon-separate-th',
        '--generate-map', '--map-format', 'gerberx2', '--drill-origin', 'absolute', '--excellon-units', 'mm',
        '-o', g + '/', PCB)
    with zipfile.ZipFile(os.path.join(OUT, f'{NAME}-gerbers-drill.zip'), 'w', zipfile.ZIP_DEFLATED) as z:
        for f in sorted(os.listdir(g)):
            z.write(os.path.join(g, f), f)
    parts = json.load(open(os.path.join(HERE, 'parts.json')))
    by_ref = {p['ref']: p for p in parts}
    pos = os.path.join(OUT, 'pos_all.csv')
    run('kicad-cli', 'pcb', 'export', 'pos', '--format', 'csv', '--units', 'mm', '--side', 'both',
        '--exclude-dnp', '-o', pos, PCB)
    rows = list(csv.DictReader(open(pos)))
    os.remove(pos)
    pl_all = json.load(open(os.path.join(HERE, 'jlc_place.json')))
    with open(os.path.join(OUT, f'cpl_{NAME}.csv'), 'w', newline='') as f:
        w = csv.writer(f)
        w.writerow(['Designator', 'Mid X', 'Mid Y', 'Layer', 'Rotation'])
        n = 0
        for r in rows:
            p = by_ref.get(r['Ref'])
            if not p or FIT not in p['fit'] or not p['lcsc']:
                continue
            pl = pl_all.get(p['lcsc'])
            if pl is None:
                sys.exit(f"{r['Ref']} {p['lcsc']}: not in jlc_place.json (run with --place)")
            phi = float(r['Rot'])
            a = math.radians(phi)
            ox = pl['dx'] * math.cos(a) + pl['dy'] * math.sin(a)
            oy = -pl['dx'] * math.sin(a) + pl['dy'] * math.cos(a)
            x, y = float(r['PosX']) + ox, float(r['PosY']) - oy
            w.writerow([r['Ref'], f'{x:.4f}mm', f'{y:.4f}mm', 'B' if r['Side'].lower().startswith('b') else 'T',
                        f"{(phi + pl['rot']) % 360:.6f}"])
            n += 1
    shutil.copy(bom(parts), os.path.join(OUT, f'bom_{NAME}.csv'))
    print(f'CPL {n} placements; order files in {OUT}')


if __name__ == '__main__':
    main()
