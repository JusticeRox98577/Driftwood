#!/usr/bin/env python3
"""Regenerate the Nova Box schematics (hw/nova-box) from box_design.py, list parts, flag missing footprints."""
import json
import os
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import gen, customsym, box_design  # noqa: E402
from build import footprint_exists  # noqa: E402

OUT = os.path.join(HERE, '..', 'nova-box')


def main():
    os.makedirs(OUT, exist_ok=True)
    gen.PROJECT = 'nova-box'   # file names inside the project (gen defaults to the Nova Core's)
    gen.write_project(box_design.SHEETS, OUT, 'Ocean Live Nova Box')
    customsym.write_library(os.path.join(HERE, '..', 'lib', 'nova.kicad_sym'))
    parts = [p for s in box_design.SHEETS for p in s.parts]
    missing = sorted({p.footprint for p in parts if not footprint_exists(p.footprint)})
    print(f'{len(parts)} parts on {len(box_design.SHEETS)} sheets')
    if missing:
        print('MISSING FOOTPRINTS:\n  ' + '\n  '.join(missing))
    json.dump([{'ref': p.ref, 'value': p.value, 'footprint': p.footprint, 'lcsc': p.lcsc, 'mpn': p.mpn,
                'mfr': p.mfr, 'fit': p.fit, 'note': p.note, 'sheet': s.name,
                'pins': {k: v for k, v in p.conn.items() if v}}
               for s in box_design.SHEETS for p in s.parts],
              open(os.path.join(OUT, 'parts.json'), 'w'), indent=1)


if __name__ == '__main__':
    main()
