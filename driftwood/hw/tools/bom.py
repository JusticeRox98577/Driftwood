#!/usr/bin/env python3
"""Write a JLC BOM per variant (Flare, Quasar, SuperNova) from nova-core/parts.json."""
import csv, json, os
from collections import OrderedDict
HERE = os.path.dirname(os.path.abspath(__file__))
import sys
NAME = sys.argv[1] if len(sys.argv) > 1 else 'nova-core'
OUT = os.path.join(HERE, '..', NAME, 'bom')
VARIANTS = ({'C': 'video-card'} if NAME == 'video-card' else {'B': 'nova-box'} if NAME in ('nova-hat', 'nova-xpi')
            else {'S': 'flare', 'P': 'quasar', 'F': 'supernova'})
NOT_BY_JLC = ('TagConnect', 'Pads only')

def main():
    parts = json.load(open(os.path.join(HERE, '..', NAME, 'parts.json')))
    os.makedirs(OUT, exist_ok=True)
    for code, name in VARIANTS.items():
        rows = OrderedDict()
        for p in parts:
            if code not in p['fit'] or not p['lcsc']:
                continue
            k = p['lcsc']   # one line per LCSC part: JLC flags two lines with the same part
            rows.setdefault(k, {'Comment': p['value'], 'Designator': [], 'Footprint': p['footprint'].split(':')[1],
                                'LCSC Part #': p['lcsc'], 'MPN': p['mpn'], 'Manufacturer': p['mfr'], 'Notes': p['note']})
            rows[k]['Designator'].append(p['ref'])
        with open(os.path.join(OUT, f'bom_{name}.csv'), 'w', newline='') as f:
            w = csv.DictWriter(f, fieldnames=['Comment', 'Designator', 'Footprint', 'LCSC Part #', 'MPN',
                                              'Manufacturer', 'Quantity', 'Notes'])
            w.writeheader()
            for r in rows.values():
                r['Quantity'] = len(r['Designator'])
                r['Designator'] = ','.join(sorted(r['Designator'], key=lambda s: (s.rstrip('0123456789'), int(''.join(c for c in s if c.isdigit()) or 0))))
                w.writerow(r)
        n = sum(len(r['Designator'].split(',')) for r in rows.values())
        print(f'{name:12} {len(rows):3} lines, {n:3} placements')

if __name__ == '__main__':
    main()
