#!/usr/bin/env python3
"""ICC Y-split adapter: the circuit. Writes the schematic, the symbol library icc.kicad_sym, parts.json and the
library tables into hw/icc-adapter. Uses the schematic writer in hw/tools/gen.py (read only).

Run: python3 icc_design.py
"""
import json
import os
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
TOOLS = os.path.join(HERE, '..', 'tools')
sys.path.insert(0, HERE)
sys.path.insert(0, TOOLS)
import gen  # noqa: E402
from sexpr import Sym as S, dump  # noqa: E402
import icc_common as C  # noqa: E402

gen.PROJECT = 'icc-adapter'
FIT = 'I'


def _prop(name, val, y, hide=False):
    eff = [S('effects'), [S('font'), [S('size'), 1.27, 1.27]]]
    if hide:
        eff.append([S('hide'), S('yes')])
    return [S('property'), name, val, [S('at'), 0, y, 0], eff]


FONT = [S('effects'), [S('font'), [S('size'), 1.27, 1.27]]]


def make_symbol(name, ref, units, footprint='', desc='', width=25.4):
    """units: list of pin lists [(number, name, etype)], drawn with the pins split left/right."""
    node = [S('symbol'), name, [S('pin_names'), [S('offset'), 1.016]],
            [S('exclude_from_sim'), S('no')], [S('in_bom'), S('yes')], [S('on_board'), S('yes')],
            _prop('Reference', ref, 2.54), _prop('Value', name, 0),
            _prop('Footprint', footprint, -2.54, True), _prop('Datasheet', '', -5.08, True),
            _prop('Description', desc, -7.62, True)]
    for u, pins in enumerate(units, start=1):
        half = (len(pins) + 1) // 2
        left, right = pins[:half], pins[half:]
        rows = max(len(left), len(right))
        top = 2.54 * ((rows + 1) // 2)
        sub = [S('symbol'), f'{name}_{u}_1',
               [S('rectangle'), [S('start'), -width / 2, top + 2.54], [S('end'), width / 2, top - 2.54 * rows],
                [S('stroke'), [S('width'), 0.254], [S('type'), S('default')]], [S('fill'), [S('type'), S('background')]]]]
        for side, plist in ((-1, left), (1, right)):
            for i, (num, pname, et) in enumerate(plist):
                sub.append([S('pin'), S(et), S('line'), [S('at'), side * (width / 2 + 2.54), top - 2.54 * i,
                                                         0 if side < 0 else 180],
                            [S('length'), 2.54], [S('name'), pname, FONT], [S('number'), num, FONT]])
        node.append(sub)
    return node


def symbols():
    units = []
    for bay in 'AB':
        units.append([(C.pad_name(bay, n), C.net_of(bay, n), 'passive') for n in range(1, 30) if n != C.BLANK])
    hyb = make_symbol('ICC_Hybrid_2x29', 'J', units, '',
                      'ICC main connector, Molex stAK50h two-bay hybrid: bay A and bay B; '
                      'position 7 of each bay is the plastic blank (no pin)', width=30.48)
    esd = make_symbol('PESD2CAN', 'D', [[('1', 'L1', 'passive'), ('3', 'COM', 'passive'), ('2', 'L2', 'passive')]],
                      'Package_TO_SOT_SMD:SOT-23', 'CAN bus ESD protection, two TVS to a common pin 3', width=10.16)
    return {'ICC_Hybrid_2x29': hyb, 'PESD2CAN': esd}


SYMS = symbols()
gen._libs['icc'] = SYMS          # the writer loads 'icc:' symbols from here (and embeds them in the schematic)


def P(ref, lib_id, value, fp, pins, lcsc='', mpn='', mfr='', note='', fit=FIT):
    return gen.Part(ref, lib_id, value, fp, pins, lcsc=lcsc, mpn=mpn, mfr=mfr, fit=fit, note=note)


def build():
    sh = gen.Sheet('adapter', 'ICC Y-split: stAK50h pass-through with the SuperNova tap')
    sh.note('Every circuit of both bays passes straight through, header J1 (car plug) to the pigtail J2 (ICC).\n'
            'The ICC sees the factory wiring. The blank position 7 of each bay has no blade and no net.\n'
            'KL30 (A1) and GND (A5): 20 A copper, both layers. I-CAN1 (A9/A16) and the tap: 120 ohm pair, stub < 30 mm.')
    sh.note('Nova Core leads J3 (Micro-Fit 3.0 2x3, = Nova J1) and J6 (GH 11, = Nova J2), straight 1:1 cables: KL30 through a 5 A MINI blade fuse (F1) so a short on our side\n'
            'cannot blow RF22; ignition A10 through 10k (sense only); I-CAN1 straight (nothing in series), PESD2CAN.\n'
            'Video card leads J4/J5 (GH 4): A28 (CID wake, cable #28) to card 1 and A27 (cluster wake) to card 2, each\n'
            'through a 0.5 A PTC (the card drives the wire to 12 V at up to 0.2 A while Nova holds the screen); no pull-downs.')
    hp = {}
    for bay in 'AB':
        for n in range(1, 30):
            if n != C.BLANK:
                hp[C.pad_name(bay, n)] = C.net_of(bay, n)
    sh.add(P('J1', 'icc:ICC_Hybrid_2x29', 'Car plug (stAK50h 56)', C.FP_HEADER, hp, 'C17224360', '1600130641', 'Molex',
             'Right-angle THT, 2.10 mm tails. Bay A key 4 (160014-0014), bay B key 1 (160014-0011). Through-hole assembly'))
    sh.add(P('J2', 'icc:ICC_Hybrid_2x29', 'To ICC (pigtail)', C.FP_PIGTAIL, hp, note='Pads only: hand-soldered pigtail'))
    lead = C.lead_pins('J3')
    lead['MP'] = 'GND'
    sh.add(P('J3', 'Connector_Generic_MountingPin:Conn_02x03_Top_Bottom_MountingPin', 'Nova Core power lead',
             'Connector_Molex:Molex_Micro-Fit_3.0_43045-0610_2x03-1MP_P3.00mm_Horizontal', lead,
             'C7545789', '430450610', 'Molex',
             'Micro-Fit 3.0 2x3 right angle SMD, the same part and pin-out as Nova Core J1: straight 1:1 lead, '
             '43025-0600 plug on both ends'))
    har = {str(p): net for c, p, net, *_ in C.LEAD if c == 'J6'}
    har['MP'] = 'GND'
    sh.add(P('J6', 'Connector_Generic_MountingPin:Conn_01x11_MountingPin', 'Nova Core CAN lead (GH 11)',
             'Connector_JST:JST_GH_SM11B-GHS-TB_1x11-1MP_P1.25mm_Horizontal', har,
             'C595172', 'SM11B-GHS-TB(LF)(SN)', 'JST',
             'GH 11, the same part and pin-out as Nova Core J2: 2/3 GND, 4 CAN1_H, 5 CAN1_L; straight 1:1 lead'))
    for ref in ('J4', 'J5'):
        gh = {str(p): net for c, p, net, *_ in C.LEAD if c == ref}     # None: spare pin, no-connect flag
        gh['MP'] = 'GND'
        sh.add(P(ref, 'Connector_Generic_MountingPin:Conn_01x04_MountingPin', 'Video card lead (GH 4)',
                 'Connector_JST:JST_GH_SM04B-GHS-TB_1x04-1MP_P1.25mm_Horizontal', gh,
                 'C189895', 'SM04B-GHS-TB(LF)(SN)', 'JST', 'GH 4 to a video card J4: 1 wake, 2/3 spare, 4 ICC ground. J4: CID wake A28 to card 1; J5: cluster wake A27 to card 2'))
    sh.add(P('F1', 'Device:Fuse', '5A MINI blade', C.FP_FUSE, {'1': 'KL30', '2': 'KL30_F'}, 'C206907', '01530008Z',
             'Littelfuse', 'Holder only: fit a 5 A MINI blade fuse (Littelfuse 0297005.WXNV, LCSC C151093) by hand'))
    for ref, src, dst in (('F2', 'A28_CID_WAKE', 'WAKE28_TAP'), ('F3', 'A27_IDS_WAKE', 'WAKE27_TAP')):
        sh.add(P(ref, 'Device:Polyfuse_Small', '0.5A', 'Fuse:Fuse_1206_3216Metric', {'1': src, '2': dst},
                 'C883126', 'BSMD1206-050-30V', 'BHFUSE',
                 "Hold 0.5 A, trip 1 A, 30 V: passes the card's 0.2 A wake drive with margin when hot, opens on a short"))
    sh.add(P('R1', 'Device:R', '10k', 'Resistor_SMD:R_1206_3216Metric', {'1': 'A10_KL15', '2': 'IGN_SENSE'},
             'C17902', '1206W4F1002T5E', 'UNI-ROYAL'))
    sh.add(P('D1', 'icc:PESD2CAN', 'PESD2CAN', 'Package_TO_SOT_SMD:SOT-23',
             {'1': 'A16_ICAN1_L', '2': 'A09_ICAN1_H', '3': 'GND'}, 'C75176', 'PESD2CAN,215', 'Nexperia',
             'CAN ESD on the tap, 24 V working, 25 pF per line'))
    return [sh]


def write_lib(path):
    node = [S('kicad_symbol_lib'), [S('version'), 20241209], [S('generator'), 'icc_design'],
            [S('generator_version'), '10.0']] + list(SYMS.values())
    open(path, 'w').write(dump(node) + '\n')


def main():
    sheets = build()
    gen.write_project(sheets, HERE, 'Ocean Live ICC Y-split adapter (stAK50h pass-through + SuperNova tap)')
    write_lib(os.path.join(HERE, 'icc.kicad_sym'))
    open(os.path.join(HERE, 'sym-lib-table'), 'w').write(
        '(sym_lib_table\n  (version 7)\n  (lib (name "icc")(type "KiCad")(uri "${KIPRJMOD}/icc.kicad_sym")(options "")'
        '(descr "ICC adapter symbols"))\n)\n')
    open(os.path.join(HERE, 'fp-lib-table'), 'w').write(
        '(fp_lib_table\n  (version 7)\n  (lib (name "icc")(type "KiCad")(uri "${KIPRJMOD}/icc.pretty")(options "")'
        '(descr "ICC adapter footprints"))\n)\n')
    parts = [p for s in sheets for p in s.parts]
    json.dump([{'ref': p.ref, 'value': p.value, 'footprint': p.footprint, 'lcsc': p.lcsc, 'mpn': p.mpn,
                'mfr': p.mfr, 'fit': p.fit, 'note': p.note, 'sheet': s.name,
                'pins': {k: v for k, v in p.conn.items() if v},
                'nc': {n: nm for _, n, nm, *_ in gen.symbol_pins(p.lib_id) if p.conn.get(n) is None}}
               for s in sheets for p in s.parts],
              open(os.path.join(HERE, 'parts.json'), 'w'), indent=1)
    print(f'{len(parts)} parts')


if __name__ == '__main__':
    main()
