#!/usr/bin/python3
"""Work out how JLC will place each part, from JLC/LCSC's own footprint (EasyEDA) for its LCSC code.

JLC puts the EasyEDA footprint's origin at the CPL point, turned by the CPL rotation. For each part this
matches the EasyEDA pads to ours by pad number, finds the quarter turn and offset that line them up, and
writes nova-core/jlc_place.json: {lcsc: {"rot": degrees to add, "dx", "dy": EasyEDA origin in our
footprint's own frame (mm, KiCad axes)}}. fab.py applies it.

Checked against JLC's preview of this board: pin-1 dots on U105, U306, U308, U309, U310 land on our
pin-1 triangles with rot = +theta (JLC and KiCad both count counter-clockwise).
OVERRIDE holds parts whose pads cannot be matched by number (SMARC: different numbering; checked by the
key gap position) or that have no EasyEDA footprint.

Usage: /usr/bin/python3 jlc_rot.py   (needs network; caches in ../nova-core/.easyeda/)
"""
import json, math, os, subprocess, sys, time

HERE = os.path.dirname(os.path.abspath(__file__))
NAME = sys.argv[1] if len(sys.argv) > 1 else 'nova-core'
PROJ = os.path.join(HERE, '..', NAME)
CACHE = os.path.join(HERE, '..', 'nova-core', '.easyeda')   # shared cache
OVERRIDE = {
    'C25725': {'rot': 270, 'dx': 0.0, 'dy': 0.0, 'why': '4D02 array RN201/RN202: EasyEDA numbers the pads the mirrored way '
               'round; each resistor spans the two rows (k to 9-k), so any turn that lines the rows up is the same circuit'},
    'C5743964': {'rot': 180, 'dx': 41.0, 'dy': -0.0625, 'why': 'SMARC J4: key gap matched (pads numbered differently)'},
    'C18209102': {'rot': 0, 'dx': 0.0, 'dy': 0.0, 'why': 'no EasyEDA footprint; 3225 crystal, symmetric by 180'},
    'C294544': {'rot': 0, 'dx': 0.0, 'dy': 0.0, 'why': 'DF40 J11: same pad grid, EasyEDA numbers from the other end'},
    'C6296715': {'rot': 0, 'dx': 0.0, 'dy': -0.35, 'why': 'SIM J7/J10: pads C1..C7/S1..S4 vs 1..7/SH; C1 at the same x'},
    'C88374': {'rot': 270, 'dx': -0.762, 'dy': 0.0, 'why': 'U.FL J8/J9: signal pad 1 to our pad 1, GND 2/3 to our 2'},
    'C397196': {'rot': 270, 'dx': 0.0, 'dy': 0.0, 'why': 'G6K-2F K301-K304: EasyEDA 1/8 (coil) = our A1/A2, 2-4/5-7 = 12,11,14/22,21,24'},
    'C3173738': {'rot': 0, 'dx': 0.0, 'dy': 0.0, 'why': 'HSD J2/J3: no EasyEDA footprint (Global Sourcing); check in the preview'},
    'C2858577': {'rot': 0, 'dx': 0.0, 'dy': 0.0, 'why': 'DF40 receptacle J1: same pad grid, EasyEDA numbers from the other end'},
    'C318884': {'rot': 0, 'dx': 0.0, 'dy': 0.0, 'why': 'SW501: 4 pads 1-4 vs our 1,1,2,2; same grid'},
}


def fetch(code):
    os.makedirs(CACHE, exist_ok=True)
    f = os.path.join(CACHE, code + '.json')
    for _ in range(4):
        try:
            return json.load(open(f))['result']['packageDetail']['dataStr']
        except Exception:
            subprocess.run(['curl', '-s', '-m', '30', '-o', f,
                            f'https://easyeda.com/api/products/{code}/components?version=6.4.19.5'])
            time.sleep(1.5)
    return None


def rot(p, a):
    r = math.radians(a); x, y = p
    return (x * math.cos(r) + y * math.sin(r), -x * math.sin(r) + y * math.cos(r))


def main():
    code = ('import pcbnew, json, sys\n'
            'b = pcbnew.LoadBoard(sys.argv[1]); out = {}\n'
            'for f in b.GetFootprints():\n'
            '    out[f.GetReference()] = [(p.GetNumber(), p.GetFPRelativePosition().x / 1e6, p.GetFPRelativePosition().y / 1e6) for p in f.Pads()]\n'
            'print(json.dumps(out))\n')
    r = subprocess.run(['/usr/bin/python3', '-c', code, os.path.join(PROJ, NAME + '.kicad_pcb')], capture_output=True, text=True)
    kic = json.loads(r.stdout.strip().splitlines()[-1])
    parts = json.load(open(os.path.join(PROJ, 'parts.json')))
    out = {}
    for p in parts:
        c = p['lcsc']
        if not c or not p['fit'] or c in out or p['ref'] not in kic:
            continue
        if c in OVERRIDE:
            out[c] = dict(OVERRIDE[c], ref=p['ref']); continue
        ds = fetch(c)
        if not ds:
            print('no EasyEDA footprint:', c, p['ref']); continue
        ox, oy = float(ds['head']['x']), float(ds['head']['y'])
        ep = {}
        for s in ds['shape']:
            if s.startswith('PAD~'):
                a = s.split('~'); ep.setdefault(a[8], []).append(((float(a[2]) - ox) * 0.254, (float(a[3]) - oy) * 0.254))
        kp = {}
        for n, x, y in kic[p['ref']]:
            kp.setdefault(n, []).append((x, y))
        common = [n for n in kp if n and n in ep]
        if not common:
            print('no common pad numbers:', c, p['ref']); continue
        mean = lambda L: (sum(q[0] for q in L) / len(L), sum(q[1] for q in L) / len(L))
        best = None
        for th in (0, 90, 180, 270):
            pairs = [(mean(kp[n]), mean([rot(q, th) for q in ep[n]])) for n in common]
            t = mean([(a[0] - b[0], a[1] - b[1]) for a, b in pairs])
            err = max(math.hypot(a[0] - b[0] - t[0], a[1] - b[1] - t[1]) for a, b in pairs)
            if best is None or err < best[1]:
                best = (th, err, t)
        th, err, t = best
        if len(common) < 2 or err > 0.35:
            print(f'CHECK {p["ref"]} {c}: {len(common)} pads matched, worst {err:.2f} mm')
        out[c] = {'rot': th % 360, 'dx': round(t[0], 4), 'dy': round(t[1], 4), 'ref': p['ref'],
                  'easyeda': ds['head'].get('c_para', {}).get('package', ''), 'err': round(err, 3), 'pads': len(common)}
    json.dump(out, open(os.path.join(PROJ, 'jlc_place.json'), 'w'), indent=1, sort_keys=True)
    print(len(out), 'parts')


if __name__ == '__main__':
    main()
