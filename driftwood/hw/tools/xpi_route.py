#!/usr/bin/python3
"""Route the Nova Box XPI-3576 add-on (hw/nova-xpi) with Freerouting 1.9, then finish it in KiCad.

  0. GND fan-out on the placed board (gndfan.py: a stub + via beside every GND SMD pad), locked.
  1. DSN export from a copy of the board: the outer GND pours are left out, and each F.Cu power pour (V12_RAW,
     V12_F, V12, V12_XPI) becomes an F.Cu track/via keep-out of the same shape, so no signal crosses or punctures it.
     The poured nets leave the netlist (the pours carry them), In1.Cu is declared a plane layer (the solid GND plane:
     the router puts nothing on it; GND pads reach it through their own vias).
  2. Freerouting (headless, under Xvfb).
  3. Session imported into the real board (pours kept), zones filled, GND fanout (gndfan.py), GND stitching
     (stitch.py), isolated pour pieces tied down (fragstitch.py, padfan.py), last open pairs (finroute.py, never on
     In1), via clean-up (viaclean.py: duplicates, near-duplicates, dangling vias and stubs, vias in pads), pour
     pieces with a single via get a second (gndtie.py, FRAG_MIN=2), KiCad DRC, then xpi_check.py.
     If a pad is still walled in, padvia.py REF PAD tries a direct stub + via; failing that, rip the blocking
     tracks and let finroute.py route them again.
  The buck converter's fixed tracks and vias (locked, xpi_layout.BUCK_TRACKS) are kept through all of this; its
  local F.Cu GND pour ('buck GND') is a router keep-out like the 12 V pours.
  All vias are 0.6 mm / 0.3 mm drill; tracks 0.15 mm minimum (the board's net classes, xpi_layout.py).

Usage: /usr/bin/python3 xpi_route.py path/to/freerouting-1.9.0.jar [passes]
Each board edit runs in its own process (a second LoadBoard in one process misbehaves in this KiCad build).
"""
import json
import os
import re
import subprocess
import sys
import tempfile

HERE = os.path.dirname(os.path.abspath(__file__))
PCB = os.path.join(HERE, '..', 'nova-xpi', 'nova-xpi.kicad_pcb')
PY = '/usr/bin/python3'
MARGIN = float(os.environ.get('MARGIN', '0.02'))
VIA = {'VIA_D': '0.6', 'VIA_DRILL': '0.3', 'TRK_W': '0.3', 'CLEAR': '0.16', 'HOLE_CLEAR': '0.26'}


def export(dsn):
    import pcbnew
    sys.path.insert(0, HERE)
    import xpi_layout as X
    src = PCB
    if not os.environ.get('KEEP_TRACKS'):        # route from scratch (set KEEP_TRACKS=1 to keep existing copper)
        src = os.path.join(os.path.dirname(dsn), 'notracks.kicad_pcb')
        open(src, 'w').write(strip_tracks(open(PCB).read()))
    board = pcbnew.LoadBoard(src)
    for z in list(board.Zones()):
        if z.GetIsRuleArea():
            continue
        name = z.GetNetname()
        if z.GetLayer() == pcbnew.In2_Cu and name == 'GND':      # In2 spare-area GND pour: filled after routing
            board.Remove(z)
        elif z.GetLayer() in (pcbnew.F_Cu, pcbnew.B_Cu) and name in X.POURED + ('GND',):
            if name != 'GND' or z.GetZoneName() == 'buck GND':
                ko = pcbnew.ZONE(board)
                ko.SetIsRuleArea(True); ko.SetDoNotAllowTracks(True); ko.SetDoNotAllowVias(True)
                ko.SetDoNotAllowPads(False); ko.SetDoNotAllowFootprints(False); ko.SetDoNotAllowZoneFills(False)
                ls = pcbnew.LSET(); ls.AddLayer(z.GetLayer())
                ko.SetLayerSet(ls); ko.SetZoneName(z.GetZoneName())
                src = z.Outline().Outline(0)
                o = ko.Outline(); o.NewOutline()
                for i in range(src.PointCount()):
                    p = src.CPoint(i)
                    o.Append(p.x, p.y)
                board.Add(ko)
            board.Remove(z)
    if not pcbnew.ExportSpecctraDSN(board, dsn):
        sys.exit('DSN export failed')
    t = open(dsn).read()
    assert '(unit um)' in t
    t = re.sub(r'(\(layer In1\.Cu\s*\(type )signal', r'\1power', t)
    # the board's "In1: GND plane only" rule area: Freerouting reads a wire keep-out on a plane layer as a via
    # keep-out too (no vias at all); the plane layer type already keeps its tracks off In1
    t = re.sub(r'\(wire_keepout "[^"]*" \(polygon In1\.Cu[^)]*\)\s*\)', '', t)
    m = int(MARGIN * 1000)
    t = re.sub(r'\(clearance (\d+)\)', lambda g: f'(clearance {int(g.group(1)) + m})', t)
    # drop the poured nets from the netlist and from their class
    for n in X.POURED:
        t = drop_block(t, rf'\(net "?{n}"?\s')
    t = re.sub(r'(\(class \S+)((?:\s+[^\s()]+)*)', lambda g: g.group(1) + ' '.join(
        [''] + [w for w in g.group(2).split() if w.strip('"') not in X.POURED]), t)
    t = drop_block(t, r'\(class HighCurrent\s+\(circuit')       # no nets left in it
    open(dsn, 'w').write(t)
    print('DSN written', dsn)


def strip_tracks(t):
    """The board text without its top-level segments, arcs and vias, except locked ones (removing them through
    pcbnew crashes the later DSN export in this KiCad build)."""
    out, i = [], 0
    for g in re.finditer(r'\n\t\((segment|arc|via)\s', t):
        if g.start() < i:
            continue
        depth = 0
        for j in range(g.start() + 1, len(t)):
            if t[j] == '(':
                depth += 1
            elif t[j] == ')':
                depth -= 1
                if depth == 0:
                    break
        out.append(t[i:g.start()])
        if '(locked yes)' in t[g.start():j + 1]:
            out.append(t[g.start():j + 1])
        i = j + 1
    out.append(t[i:])
    return ''.join(out)


def drop_block(t, head):
    """Remove each s-expression that starts with the regex head (matching parentheses)."""
    while True:
        g = re.search(head, t)
        if not g:
            return t
        i = g.start()
        depth = 0
        for j in range(i, len(t)):
            if t[j] == '(':
                depth += 1
            elif t[j] == ')':
                depth -= 1
                if depth == 0:
                    break
        t = t[:i] + t[j + 1:]


def import_ses(ses):
    import pcbnew
    board = pcbnew.LoadBoard(PCB)
    gone = [t for t in board.GetTracks() if not t.IsLocked()]
    for t in gone:
        board.Remove(t)
    if not pcbnew.ImportSpecctraSES(board, ses):
        sys.exit('SES import failed')
    pcbnew.SaveBoard(PCB, board)
    print('imported', ses)


def drop_fixed_copies():
    """The session carries the fixed (protected) wires and vias too: drop the imported copies of the locked items."""
    import pcbnew
    board = pcbnew.LoadBoard(PCB)
    items = list(board.GetTracks())
    key = lambda t: (t.GetClass(), t.GetLayer() if t.GetClass() != 'PCB_VIA' else -1, t.GetNetCode(),
                     frozenset(((t.GetStart().x, t.GetStart().y), (t.GetEnd().x, t.GetEnd().y))))
    fixed = {key(t) for t in items if t.IsLocked()}
    dup = [t for t in items if not t.IsLocked() and key(t) in fixed]
    for t in dup:
        board.Remove(t)
    pcbnew.SaveBoard(PCB, board)
    print(f'dropped {len(dup)} imported copies of fixed tracks/vias')


def drc(path=PCB):
    rpt = tempfile.mktemp(suffix='.json')
    subprocess.run(['kicad-cli', 'pcb', 'drc', '--format', 'json', '--severity-error', '--schematic-parity',
                    '--refill-zones', '--save-board', '-o', rpt, path], capture_output=True)
    d = json.load(open(rpt))
    os.remove(rpt)
    return d


def summary():
    d = drc()
    errs = [v for v in d['violations'] if v['severity'] == 'error']
    kinds = {}
    for v in errs:
        kinds[v['type']] = kinds.get(v['type'], 0) + 1
    print(f'DRC: {len(errs)} errors {kinds}, {len(d["unconnected_items"])} unconnected, '
          f'{len(d.get("schematic_parity", []))} parity')
    return d


def tool(name, *args):
    env = dict(os.environ, PCB=PCB, **VIA)
    subprocess.run([PY, os.path.join(HERE, name), *args], env=env, check=False)


def lock_gnd():
    """Lock every GND track and via (the fan-out made before routing), so the router routes around them."""
    import pcbnew
    board = pcbnew.LoadBoard(PCB)
    n = 0
    for t in board.GetTracks():
        if t.GetNetname() == 'GND' and not t.IsLocked():
            t.SetLocked(True)
            n += 1
    pcbnew.SaveBoard(PCB, board)
    print(f'locked {n} GND fan-out tracks/vias')


def main(jar, passes):
    work = tempfile.mkdtemp(prefix='xpi_route_')
    dsn, ses = os.path.join(work, 'xpi.dsn'), os.path.join(work, 'xpi.ses')
    if not os.environ.get('KEEP_TRACKS'):
        # GND fan-out first, on the empty board: every GND SMD pad gets its stub + via beside the pad while there is
        # room (afterwards the tracks wall some pads in, and a via in the pad is not allowed); the router keeps them
        tool('gndfan.py')
        subprocess.run([PY, __file__, '--lockgnd'], check=True)
    subprocess.run([PY, __file__, '--export', dsn], check=True)
    java = os.environ.get('JAVA') or next((p for p in ('/usr/lib/jvm/java-21-openjdk-amd64/bin/java',) if os.path.exists(p)), 'java')
    with open(os.path.join(work, 'fr.log'), 'w') as log:
        subprocess.run(['xvfb-run', '-a', java, '-jar', jar, '-de', dsn, '-do', ses, '-mp', str(passes), '-oit', '0.1'],
                       stdout=log, stderr=subprocess.STDOUT)
    if not os.path.exists(ses) or not os.path.getsize(ses):
        sys.exit(f'Freerouting wrote no session; see {work}/fr.log')
    finish(ses)
    print('work files in', work)


def finish(ses):
    subprocess.run([PY, __file__, '--import', ses], check=True)
    subprocess.run([PY, __file__, '--dedupe'], check=True)
    post()


def post():
    summary()
    tool('stitch.py', '3.0')
    tool('fragstitch.py')
    # pads left on cut-off pour pieces: a stub + via each (finroute GND mode), then any open signal pairs
    os.environ['FR_LAYERS'] = 'F.Cu,In2.Cu,B.Cu'
    tool('padfan.py')
    tool('finroute.py')
    tool('viaclean.py')
    os.environ['FRAG_MIN'] = '2'           # every outer GND pour piece: two vias or more where they fit
    tool('gndtie.py')
    tool('viaclean.py')
    summary()
    subprocess.run([PY, os.path.join(HERE, 'xpi_check.py')])


if __name__ == '__main__':
    if sys.argv[1] == '--export':
        export(sys.argv[2])
    elif sys.argv[1] == '--import':
        import_ses(sys.argv[2])
    elif sys.argv[1] == '--lockgnd':
        lock_gnd()
    elif sys.argv[1] == '--dedupe':
        drop_fixed_copies()
    elif sys.argv[1] == '--post':             # the steps after the import (on the board as it stands)
        post()
    elif sys.argv[1] == '--finish':           # import a session written earlier, then the rest
        finish(sys.argv[2])
    elif sys.argv[1] == '--drc':
        summary()
    else:
        main(sys.argv[1], int(sys.argv[2]) if len(sys.argv) > 2 else 40)
