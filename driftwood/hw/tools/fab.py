#!/usr/bin/env python3
"""Write the JLCPCB order files for the routed board: Gerbers + drill zip, and BOM + CPL per build.

Refuses to write anything unless KiCad DRC reports 0 errors and 0 unconnected items, and the video card's
connector J1 meets the Nova Core's J11 and J13 pad by pad with the same nets (matecheck.py). For the XPI add-on
(nova-xpi) also 0 schematic parity issues, no drill fault at any severity (hole_to_hole, holes_co_located,
via_dangling) and a pass from xpi_check.py (In1 free of tracks, 12 V pours wide enough and on F.Cu only, no via
in a pad, MH2 clear of 12 V).
"""
import csv, json, math, os, re, shutil, subprocess, sys, zipfile

HERE = os.path.dirname(os.path.abspath(__file__))
NAME = sys.argv[1] if len(sys.argv) > 1 and not sys.argv[1].startswith('-') else 'nova-core'
PROJ = os.path.join(HERE, '..', NAME)
PCB = os.path.join(PROJ, f'{NAME}.kicad_pcb')
OUT = os.path.join(PROJ, 'jlcpcb')
VARIANTS = ({'C': 'video-card'} if NAME == 'video-card' else {'B': 'nova-box'} if NAME in ('nova-hat', 'nova-xpi')
            else {'S': 'flare', 'P': 'quasar', 'F': 'supernova'})
# What the order form and the remark field must say for the Nova Core (gold fingers on the top edge).
FAB_NOTES = """Nova Core: notes for the PCB order (JLCPCB)

Board: 6 layers, 1.6 mm, impedance stack JLC06161H-1080, via-in-pad epoxy filled and capped.
Surface finish: ENIG (not HASL: with HASL the fingers come out tinned).
Gold fingers: YES. Bevel: 30 degrees.
The gold fingers are the 34.3 mm tongue on the top edge (the edge with the two notches and the key slot).
Only this tongue is bevelled. It stands 1.5 mm proud of the rest of that edge.
Delivery: single boards with a routed outline. No V-cut (a V-cut panel cannot be bevelled).
If assembly rails are needed, put them on the LEFT and RIGHT edges, never on the finger edge.
Notches beside the tongue and the key slot: inside corner radius 0.5 mm as drawn (router bit 1.0 mm or smaller).
No solder mask on the fingers (the Gerbers open both rows completely). No copper in the bevel:
the pads end 1.3 mm before the tip and no layer has copper closer than that.

Remark to paste into the order:
"Gold fingers on the top edge tongue, ENIG, 30 degree bevel on the tongue only. Please confirm the tongue
(1.5 mm proud, between two 3.5 mm notches) can be bevelled before production."
"""

LAYERS = ('F.Cu,In1.Cu,In2.Cu,B.Cu' if NAME in ('nova-hat', 'nova-xpi') else 'F.Cu,In1.Cu,In2.Cu,In3.Cu,In4.Cu,B.Cu') + \
    ',F.Paste,B.Paste,F.Silkscreen,B.Silkscreen,F.Mask,B.Mask,Edge.Cuts'


def run(*args):
    r = subprocess.run(args, capture_output=True, text=True)
    if r.returncode:
        sys.exit(f'{" ".join(args)} failed:\n{r.stdout}\n{r.stderr}')
    return r.stdout


DRILL_FAULTS = ('hole_to_hole', 'holes_co_located', 'via_dangling')


def drc_ok():
    rpt = os.path.join(OUT, 'drc.json')
    run('kicad-cli', 'pcb', 'drc', '--format', 'json', '--severity-all', '--schematic-parity', '--refill-zones',
        '-o', rpt, PCB)
    d = json.load(open(rpt))
    errors = [v for v in d['violations'] if v['severity'] == 'error']
    drill = [v for v in d['violations'] if v['type'] in DRILL_FAULTS]
    parity = [v for v in d.get('schematic_parity', []) if v['severity'] != 'ignore']
    print(f'DRC: {len(errors)} errors, {len(d["unconnected_items"])} unconnected, {len(parity)} parity issues, '
          f'{len(drill)} drill faults ({", ".join(DRILL_FAULTS)})')
    os.remove(rpt)
    ok = not errors and not d['unconnected_items']
    if NAME == 'nova-xpi':      # (the older boards keep their own gate)
        ok = ok and not drill and not parity
        r = subprocess.run(['/usr/bin/python3', os.path.join(HERE, 'xpi_check.py'), PCB], capture_output=True, text=True)
        print(r.stdout.strip().splitlines()[-1] if r.stdout.strip() else r.stderr)
        ok = ok and r.returncode == 0
    return ok


def mate_ok():
    """The card's J1 must land on the Nova Core's J11 and J13 pad by pad (matecheck.py): both boards depend on it."""
    r = subprocess.run(['/usr/bin/python3', os.path.join(HERE, 'matecheck.py')], capture_output=True, text=True)
    print((r.stdout + r.stderr).strip())
    return r.returncode == 0


def main():
    if NAME in ('nova-core', 'video-card') and not mate_ok() and '--force' not in sys.argv:
        sys.exit('Not writing order files: the video card connector does not meet the Nova Core connector')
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
    # placement: KiCad position file, then JLC columns, filtered per build by the Fit field
    pos = os.path.join(OUT, 'pos_all.csv')
    run('kicad-cli', 'pcb', 'export', 'pos', '--format', 'csv', '--units', 'mm', '--side', 'both',
        '--exclude-dnp', '-o', pos, PCB)
    parts = {p['ref']: p for p in json.load(open(os.path.join(PROJ, 'parts.json')))}
    rows = list(csv.DictReader(open(pos)))
    os.remove(pos)
    # JLC places its own (EasyEDA) footprint for each LCSC part: origin at the CPL point, turned by the CPL
    # angle. jlc_rot.py matched those footprints to ours; apply its turn and origin offset per part.
    place = json.load(open(os.path.join(PROJ, 'jlc_place.json')))
    for code, name in VARIANTS.items():
        with open(os.path.join(OUT, f'cpl_{name}.csv'), 'w', newline='') as f:
            w = csv.writer(f)
            w.writerow(['Designator', 'Mid X', 'Mid Y', 'Layer', 'Rotation'])
            n = 0
            for r in rows:
                p = parts.get(r['Ref'])
                if not p or code not in p['fit'] or not p['lcsc']:
                    continue
                pl = place.get(p['lcsc'])
                if pl is None:
                    sys.exit(f"{r['Ref']} {p['lcsc']}: not in jlc_place.json, run jlc_rot.py")
                phi = float(r['Rot'])
                a = math.radians(phi)       # KiCad: counter-clockwise on screen, footprint frame y down
                ox = pl['dx'] * math.cos(a) + pl['dy'] * math.sin(a)
                oy = -pl['dx'] * math.sin(a) + pl['dy'] * math.cos(a)
                x, y = float(r['PosX']) + ox, float(r['PosY']) - oy      # pos file: y up
                w.writerow([r['Ref'], f"{x:.4f}mm", f"{y:.4f}mm", 'B' if r['Side'].lower().startswith('b') else 'T',
                            f"{(phi + pl['rot']) % 360:.6f}"])
                n += 1
        shutil.copy(os.path.join(PROJ, 'bom', f'bom_{name}.csv'), os.path.join(OUT, f'bom_{name}.csv'))
        print(f'{name:12} CPL {n} placements')
    if NAME == 'nova-core':
        open(os.path.join(OUT, 'fab_notes.txt'), 'w').write(FAB_NOTES)
    print('Order files in', OUT)


if __name__ == '__main__':
    main()
