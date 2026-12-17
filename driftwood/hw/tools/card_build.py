#!/usr/bin/env python3
"""Regenerate the Nova video card schematics and parts.json (hw/video-card)."""
import json
import os
import shutil
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import gen  # noqa: E402
gen.PROJECT = 'video-card'
import customsym, card_design  # noqa: E402
from build import footprint_exists  # noqa: E402

OUT = os.path.join(HERE, '..', 'video-card')


def main():
    os.makedirs(OUT, exist_ok=True)
    for f in ('sym-lib-table', 'fp-lib-table'):
        shutil.copy(os.path.join(HERE, '..', 'nova-core', f), os.path.join(OUT, f))
    gen.write_project(card_design.SHEETS, OUT, 'Ocean Live Nova video card (universal FPD-Link III interposer)')
    customsym.write_library(os.path.join(HERE, '..', 'lib', 'nova.kicad_sym'))
    parts = [p for s in card_design.SHEETS for p in s.parts]
    print(f'{len(parts)} parts on {len(card_design.SHEETS)} sheets')
    missing = sorted({p.footprint for p in parts if not footprint_exists(p.footprint)})
    if missing:
        print('MISSING FOOTPRINTS:\n  ' + '\n  '.join(missing))
    json.dump([{'ref': p.ref, 'value': p.value, 'footprint': p.footprint, 'lcsc': p.lcsc, 'mpn': p.mpn,
                'mfr': p.mfr, 'fit': p.fit, 'note': p.note, 'sheet': s.name,
                'pins': {k: v for k, v in p.conn.items() if v}}
               for s in card_design.SHEETS for p in s.parts],
              open(os.path.join(OUT, 'parts.json'), 'w'), indent=1)


if __name__ == '__main__':
    main()
