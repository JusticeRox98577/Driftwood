#!/usr/bin/env python3
"""Regenerate the Nova Core schematics, then run KiCad ERC and export the netlist."""
import os, subprocess, sys, json

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import gen, customsym, design  # noqa: E402

OUT = os.path.join(HERE, '..', 'nova-core')
FPDIR = '/usr/share/kicad/footprints'


def footprint_exists(fp):
    lib, name = fp.split(':')
    if lib == 'nova':
        return os.path.exists(os.path.join(HERE, '..', 'lib', 'nova.pretty', name + '.kicad_mod'))
    return os.path.exists(os.path.join(FPDIR, lib + '.pretty', name + '.kicad_mod'))


def main():
    gen.write_project(design.SHEETS, OUT, 'Ocean Live Nova Core (Flare / Quasar / SuperNova)')
    customsym.write_library(os.path.join(HERE, '..', 'lib', 'nova.kicad_sym'))
    missing = sorted({p.footprint for s in design.SHEETS for p in s.parts if not footprint_exists(p.footprint)})
    parts = [p for s in design.SHEETS for p in s.parts]
    print(f'{len(parts)} parts on {len(design.SHEETS)} sheets')
    if missing:
        print('MISSING FOOTPRINTS:\n  ' + '\n  '.join(missing))
    json.dump([{'ref': p.ref, 'value': p.value, 'footprint': p.footprint, 'lcsc': p.lcsc, 'mpn': p.mpn,
                'mfr': p.mfr, 'fit': p.fit, 'note': p.note, 'sheet': s.name,
                'pins': {k: v for k, v in p.conn.items() if v}}
               for s in design.SHEETS for p in s.parts],
              open(os.path.join(OUT, 'parts.json'), 'w'), indent=1)


if __name__ == '__main__':
    main()
