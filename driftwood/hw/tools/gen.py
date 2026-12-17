"""Generate KiCad 10 schematics from a Python netlist description.

Every symbol pin gets a global label with its net name (or a no-connect flag), so the
schematic is a faithful, ERC-checkable picture of the netlist in the design files.
"""
import copy
import math
import os
import re
import uuid

from sexpr import Sym, parse, dump, find, first

S = Sym
KICAD_SYM = '/usr/share/kicad/symbols'
PROJECT = 'nova-core'
NS = uuid.UUID('6f1c2a4e-9b7d-4d1e-8c55-0b7a3e2f9d10')


def uid(*parts):
    return str(uuid.uuid5(NS, '/'.join(str(p) for p in parts)))


# ---------------------------------------------------------------- symbol libraries
_libs = {}
CUSTOM = {}          # name -> symbol node (for the project library "nova")
FLAGNO = [0]


def _load(lib):
    if lib not in _libs:
        path = f'{KICAD_SYM}/{lib}.kicad_sym'
        node = parse(open(path).read())
        _libs[lib] = {e[1]: e for e in find(node, 'symbol')}
    return _libs[lib]


def lib_symbol(lib_id):
    """Flattened library symbol node, named lib_id."""
    lib, name = lib_id.split(':')
    if lib == 'nova':
        node = copy.deepcopy(CUSTOM[name])
    else:
        syms = _load(lib)
        node = copy.deepcopy(syms[name])
        ext = first(node, 'extends')
        if ext:
            parent = copy.deepcopy(lib_symbol(f'{lib}:{ext[1]}'))
            pname = parent[1].split(':')[1]
            child_props = {p[1]: p for p in find(node, 'property')}
            new = [S('symbol'), name]
            for e in parent[2:]:
                if isinstance(e, list) and e[0] == 'property' and e[1] in child_props:
                    new.append(child_props.pop(e[1]))
                elif isinstance(e, list) and e[0] == 'symbol':
                    e[1] = name + e[1][len(pname):]
                    new.append(e)
                else:
                    new.append(e)
            # properties only on the child
            idx = max(i for i, e in enumerate(new) if isinstance(e, list) and e[0] == 'property')
            for p in child_props.values():
                new.insert(idx + 1, p)
            node = new
    node[1] = lib_id
    return node


def symbol_pins(lib_id):
    """[(unit, number, name, etype, x, y, angle)] in symbol coordinates (y up)."""
    node = lib_symbol(lib_id)
    out = []
    for sub in find(node, 'symbol'):
        m = re.search(r'_(\d+)_(\d+)$', sub[1])
        unit = int(m.group(1))
        style = int(m.group(2))
        if style > 1:
            continue
        for p in find(sub, 'pin'):
            at = first(p, 'at')
            out.append((unit, str(first(p, 'number')[1]), str(first(p, 'name')[1]),
                        str(p[1]), float(at[1]), float(at[2]), float(at[3]) if len(at) > 3 else 0.0))
    return out


def symbol_units(lib_id):
    units = sorted({u for u, *_ in symbol_pins(lib_id)} - {0})
    return units or [1]


# ---------------------------------------------------------------- design model
class Part:
    def __init__(self, ref, lib_id, value, footprint, pins, lcsc='', mpn='', mfr='',
                 fit='SPF', desc='', note=''):
        self.ref, self.lib_id, self.value, self.footprint = ref, lib_id, value, footprint
        self.lcsc, self.mpn, self.mfr, self.fit, self.desc, self.note = lcsc, mpn, mfr, fit, desc, note
        self.conn = {}          # pin number -> net or None
        allp = symbol_pins(lib_id)
        by_num = {n: (nm, t) for _, n, nm, t, *_ in allp}
        by_name = {}
        for _, n, nm, *_ in allp:
            by_name.setdefault(nm, []).append(n)
        for key, net in pins.items():
            key = str(key)
            if key in by_num:
                self.conn[key] = net
            elif key in by_name:
                for n in by_name[key]:
                    self.conn[n] = net
            else:
                raise KeyError(f'{ref}: no pin {key!r} on {lib_id} '
                               f'(pins: {sorted(by_name)})')
        missing = [f'{n}:{nm}' for n, (nm, t) in by_num.items()
                   if n not in self.conn and t not in ('no_connect', 'free')]
        if missing:
            raise ValueError(f'{ref} ({lib_id}): unassigned pins {missing}')


class Sheet:
    def __init__(self, name, title):
        self.name, self.title, self.parts, self.notes = name, title, [], []

    def add(self, *parts):
        self.parts.extend(parts)
        return parts[0] if len(parts) == 1 else parts

    def note(self, text):
        self.notes.append(text)


# ---------------------------------------------------------------- writer helpers
def font(size=1.27):
    return [S('font'), [S('size'), size, size]]


def prop(name, value, x, y, hide=False, ang=0):
    eff = [S('effects'), font()]
    if hide:
        eff.append([S('hide'), S('yes')])
    return [S('property'), name, value, [S('at'), x, y, ang], eff]


def snap(v, g=2.54):
    return round(v / g) * g


def label_node(net, x, y, pin_angle, key):
    # pin angle = direction from the connection point into the body
    ang = {0: 180, 180: 0, 90: 270, 270: 90}[int(pin_angle) % 360]
    just = 'right' if ang in (180, 270) else 'left'
    return [S('global_label'), net, [S('shape'), S('passive')], [S('at'), x, y, ang],
            [S('fields_autoplaced'), S('yes')],
            [S('effects'), font(), [S('justify'), S(just)]],
            [S('uuid'), uid('lbl', key)],
            [S('property'), 'Intersheetrefs', '${INTERSHEET_REFS}', [S('at'), x, y, 0],
             [S('effects'), font(), [S('hide'), S('yes')]]]]


def text_node(text, x, y, key, size=2.0):
    return [S('text'), text, [S('exclude_from_sim'), S('no')], [S('at'), x, y, 0],
            [S('effects'), font(size), [S('justify'), S('left'), S('top')]], [S('uuid'), uid('txt', key)]]


def annotate(sheets):
    """Number every 'X?' reference: sheet n uses n*100+1 upwards per prefix."""
    used = {p.ref for sh in sheets for p in sh.parts if not p.ref.endswith('?')}
    for i, sh in enumerate(sheets, start=1):
        counters = {}
        for p in sh.parts:
            if p.ref.endswith('?'):
                pre = p.ref[:-1]
                n = counters.get(pre, i * 100)
                while True:
                    n += 1
                    if f'{pre}{n}' not in used:
                        break
                counters[pre] = n
                p.ref = f'{pre}{n}'
                used.add(p.ref)
    refs = [p.ref for sh in sheets for p in sh.parts]
    dup = {r for r in refs if refs.count(r) > 1}
    if dup:
        raise ValueError(f'duplicate references {sorted(dup)}')


def write_project(sheets, outdir, title, power_nets_extra=()):
    FLAGNO[0] = 0
    annotate(sheets)
    os.makedirs(outdir, exist_ok=True)
    root_uuid = uid('root')
    # nets that need a PWR_FLAG: have power_in pins but no power_out pin anywhere
    types = {}
    for sh in sheets:
        for p in sh.parts:
            for unit, num, nm, t, *_ in symbol_pins(p.lib_id):
                net = p.conn.get(num)
                if net:
                    types.setdefault(net, set()).add(t)
    flag_nets = sorted(n for n, t in types.items() if 'power_in' in t and 'power_out' not in t)
    flag_nets += [n for n in power_nets_extra if n not in flag_nets]

    sheet_entries = []
    for page, sh in enumerate(sheets, start=2):
        sheet_uuid = uid('sheet', sh.name)
        path = f'/{root_uuid}/{sheet_uuid}'
        lib_ids, items = set(), []
        x0, y0 = 30.0, 30.0
        for i, t in enumerate(sh.notes):          # design notes at the top of the sheet
            items.append(text_node(t, x0, y0, (sh.name, 'note', i), size=2.5))
            y0 += 4.2 * (t.count('\n') + 1) + 6
        y0 += 6
        x, y, row_h = x0, y0, 0.0
        max_w = 0
        for p in sh.parts:
            lib_ids.add(p.lib_id)
            pins = symbol_pins(p.lib_id)
            units = symbol_units(p.lib_id)
            for unit in units:
                upins = [q for q in pins if q[0] in (0, unit)]
                xs = [q[4] for q in upins] or [0]
                ys = [q[5] for q in upins] or [0]
                lab = max([len(p.conn.get(q[1]) or '') for q in upins] + [4]) * 1.0 + 6
                w = (max(xs) - min(xs)) + 2 * lab + 10
                h = (max(ys) - min(ys)) + 16
                if x + w > 560:
                    x, y, row_h = x0, y + row_h, 0
                sx = snap(x + lab + 3 - min(xs))
                sy = snap(y + 8 + max(ys))
                items.append(symbol_instance(p, unit, sx, sy, path, upins))
                for q in upins:
                    _, num, nm, t, px, py, pa = q
                    ex, ey = round(sx + px, 2), round(sy - py, 2)
                    net = p.conn.get(num)
                    key = (sh.name, p.ref, unit, num)
                    if net:
                        items.append(label_node(net, ex, ey, pa, key))
                    elif t != 'no_connect':
                        items.append([S('no_connect'), [S('at'), ex, ey], [S('uuid'), uid('nc', key)]])
                x += w
                row_h = max(row_h, h)
                max_w = max(max_w, x)
        # power flags on the first sheet that uses each net
        flags_here = []
        for net in flag_nets:
            if sh is next(s for s in sheets if any(net in pp.conn.values() for pp in s.parts) or
                          (net in power_nets_extra and s is sheets[0])):
                flags_here.append(net)
        if flags_here:
            lib_ids.add('power:PWR_FLAG')
            y += row_h + 10
            fx = x0
            for net in flags_here:
                fpins = symbol_pins('power:PWR_FLAG')
                sx, sy = snap(fx + 10), snap(y + 10)
                fake = type('F', (), {})()
                FLAGNO[0] += 1
                fake.ref, fake.lib_id, fake.value, fake.footprint = f'#FLG{FLAGNO[0]:03d}', 'power:PWR_FLAG', 'PWR_FLAG', ''
                fake.lcsc = fake.mpn = fake.mfr = fake.desc = fake.note = ''
                fake.fit = ''
                fake.conn = {fpins[0][1]: net}
                items.append(symbol_instance(fake, 1, sx, sy, path, fpins, flag=True))
                _, num, nm, t, px, py, pa = fpins[0]
                items.append(label_node(net, sx + px, sy - py, pa, (sh.name, 'flag', net)))
                fx += 22 + len(net) * 1.3
                if fx > 540:
                    fx, y = x0, y + 20
            row_h = 20
        total_h = y + row_h + 20
        ny = total_h
        paper = paper_for(max(max_w, 300) + 20, ny + 20)
        node = [S('kicad_sch'), [S('version'), 20250114], [S('generator'), 'nova-gen'],
                [S('generator_version'), '10.0'], [S('uuid'), uid('file', sh.name)],
                paper, [S('title_block'), [S('title'), sh.title], [S('company'), 'Ocean Live'],
                                [S('rev'), 'A'], [S('comment'), 1, 'Generated by hw/tools/gen.py - edit the Python design, not this file']],
                [S('lib_symbols')] + [lib_symbol(l) for l in sorted(lib_ids)]]
        node += items
        node.append([S('sheet_instances'), [S('path'), '/', [S('page'), str(page)]]])
        open(os.path.join(outdir, f'{sh.name}.kicad_sch'), 'w').write(dump(node) + '\n')
        sheet_entries.append((sh, sheet_uuid, page))

    # root sheet
    items = []
    for i, (sh, su, page) in enumerate(sheet_entries):
        cx, cy = 30 + (i % 4) * 70, 40 + (i // 4) * 40
        items.append([S('sheet'), [S('at'), cx, cy], [S('size'), 55, 25],
                      [S('exclude_from_sim'), S('no')], [S('in_bom'), S('yes')], [S('on_board'), S('yes')],
                      [S('dnp'), S('no')], [S('fields_autoplaced'), S('yes')],
                      [S('stroke'), [S('width'), 0.1524], [S('type'), S('solid')]],
                      [S('fill'), [S('color'), 0, 0, 0, 0.0]], [S('uuid'), su],
                      prop('Sheetname', sh.title, cx, cy - 0.7),
                      prop('Sheetfile', f'{sh.name}.kicad_sch', cx, cy + 25.6),
                      [S('instances'), [S('project'), PROJECT,
                                        [S('path'), f'/{root_uuid}', [S('page'), str(page)]]]]])
    root = [S('kicad_sch'), [S('version'), 20250114], [S('generator'), 'nova-gen'],
            [S('generator_version'), '10.0'], [S('uuid'), root_uuid], [S('paper'), 'A3'],
            [S('title_block'), [S('title'), title], [S('company'), 'Ocean Live'], [S('rev'), 'A']],
            [S('lib_symbols')]] + items + [[S('sheet_instances'), [S('path'), '/', [S('page'), '1']]]]
    open(os.path.join(outdir, f'{PROJECT}.kicad_sch'), 'w').write(dump(root) + '\n')


def paper_for(w, h):
    for name, pw, ph in (('A3', 420, 297), ('A2', 594, 420), ('A1', 841, 594), ('A0', 1189, 841)):
        if w <= pw and h <= ph:
            return [S('paper'), name]
    return [S('paper'), 'User', math.ceil(w), math.ceil(h)]


DNP_EMPTY_FIT = False     # True: parts with fit '' (fitted in no build) are marked DNP (set by xpi_build.py)


def symbol_instance(p, unit, x, y, path, upins, flag=False):
    pins = sorted({q[1] for q in upins})
    ys = [q[5] for q in upins] or [0]
    node = [S('symbol'), [S('lib_id'), p.lib_id], [S('at'), x, y, 0], [S('unit'), unit],
            [S('exclude_from_sim'), S('no')], [S('in_bom'), S('no' if flag else 'yes')],
            [S('on_board'), S('no' if flag else 'yes')],
            [S('dnp'), S('yes' if DNP_EMPTY_FIT and not flag and p.fit == '' else 'no')],
            [S('fields_autoplaced'), S('yes')], [S('uuid'), uid('sym', p.ref, unit)],
            prop('Reference', p.ref, x, y - max(ys) - 3, hide=flag),
            prop('Value', p.value, x, y - max(ys) - 5.5 if not flag else y + 3),
            prop('Footprint', p.footprint, x, y, hide=True),
            prop('Datasheet', '', x, y, hide=True),
            prop('Description', p.desc, x, y, hide=True)]
    if not flag:
        for k, v in (('LCSC', p.lcsc), ('MPN', p.mpn), ('Manufacturer', p.mfr), ('Fit', p.fit),
                     ('Note', p.note)):
            node.append(prop(k, v, x, y, hide=True))
    for n in pins:
        node.append([S('pin'), n, [S('uuid'), uid('pin', p.ref, unit, n)]])
    node.append([S('instances'), [S('project'), PROJECT,
                                  [S('path'), path, [S('reference'), p.ref], [S('unit'), unit]]]])
    return node
