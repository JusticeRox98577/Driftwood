#!/usr/bin/python3
"""Autoroute icc-adapter.kicad_pcb with Freerouting around the hand-drawn power and I-CAN1 copper.

  dsn    write a Specctra DSN: copper pours removed, routing keep-outs over the 20 A pours, hand tracks protected
  ses    import a Freerouting session (replaces the tracks; the hand tracks come back from the session as wires)
  all    dsn, run Freerouting (FR_JAR, under xvfb-run), ses, refill the pours

Usage: /usr/bin/python3 icc_route.py all     (FR_JAR=/path/to/freerouting.jar, WORK=scratch dir)
Freerouting 2.5 was used. icc_layout.py rebuilds the unrouted board.
"""
import json
import re
import shutil
import os
import subprocess
import sys

import pcbnew

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import icc_layout as L  # noqa: E402

WORK = os.environ.get('WORK', '/tmp/icc-route')
FR_JAR = os.environ.get('FR_JAR', os.path.join(WORK, 'fr.jar'))
DSN = os.path.join(WORK, 'icc-adapter.dsn')
SES = os.path.join(WORK, 'icc-adapter.ses')
MARGIN = float(os.environ.get('MARGIN', '0.02'))


def dsn():
    # built fresh by icc_layout (this KiCad's Python bindings break on zones of a loaded board)
    os.makedirs(WORK, exist_ok=True)
    subprocess.run([sys.executable, os.path.join(HERE, 'icc_layout.py'), '--dsn', DSN], check=True)
    # clearances + MARGIN so the router's neck-downs, widened to 0.2 mm afterwards, still pass KiCad's DRC
    txt = open(DSN).read()
    assert '(unit um)' in txt
    txt = re.sub(r'\(clearance (\d+)\)', lambda g: f'(clearance {int(g.group(1)) + int(MARGIN * 1000)})', txt)
    open(DSN, 'w').write(txt)


def ses():
    board = pcbnew.LoadBoard(L.PCB)
    for t in list(board.GetTracks()):
        board.Remove(t)
    if not pcbnew.ImportSpecctraSES(board, SES):
        sys.exit('SES import failed')
    pcbnew.SaveBoard(L.PCB, board)
    subprocess.run([sys.executable, __file__, 'fix'], check=True)
    # kicad-cli fills the pours (pcbnew's filler is unreliable from Python in this KiCad build)
    subprocess.run(['kicad-cli', 'pcb', 'drc', '--refill-zones', '--save-board', '-o', os.devnull, L.PCB],
                   capture_output=True)
    print('imported', SES)


HAND_NETS = {n for n, *_ in L.TRACKS if n != 'GND'}
MIN_W = 0.2


def fix():
    """After the import (fresh process): put the hand-drawn tracks back exactly as icc_layout draws them, and widen
    the autorouter's neck-downs to the 0.2 mm minimum."""
    board = pcbnew.LoadBoard(L.PCB)
    hand_gnd = {(round(a[0], 3), round(a[1], 3), round(b[0], 3), round(b[1], 3))
                for n, _, _, pts in L.TRACKS if n == 'GND' for a, b in zip(pts, pts[1:])}
    gone = 0
    for t in list(board.GetTracks()):
        n = t.GetNetname()
        s, e = pcbnew.ToMM(t.GetStart()), pcbnew.ToMM(t.GetEnd())
        key = (round(s[0], 3), round(s[1], 3), round(e[0], 3), round(e[1], 3))
        if n in HAND_NETS or (n == 'GND' and (key in hand_gnd or t.GetClass() == 'PCB_VIA'
                                               and any(abs(s[0] - x) < 0.01 and abs(s[1] - y) < 0.01
                                                       for nn, (x, y), *_ in L.VIAS if nn == 'GND'))):
            board.Remove(t)
            gone += 1
        elif t.GetClass() == 'PCB_TRACK' and t.GetWidth() < pcbnew.FromMM(MIN_W):
            t.SetWidth(pcbnew.FromMM(MIN_W))
    L.add_tracks(board, lambda name: board.FindNet(name))
    pcbnew.SaveBoard(L.PCB, board)
    print(f'hand copper restored ({gone} imported items replaced)')


STITCH_PITCH = 3.0
VIA_D, VIA_DRILL = 0.6, 0.3


def drc_json():
    rpt = os.path.join(WORK, 'drc.json')
    subprocess.run(['kicad-cli', 'pcb', 'drc', '--format', 'json', '--refill-zones', '--save-board', '-o', rpt, L.PCB],
                   capture_output=True)
    return json.load(open(rpt))


def stitch():
    """GND stitching vias on a grid wherever they clear everything else by 0.6 mm: they tie the top and bottom
    floods together (the top flood is cut into islands by the routing). Vias KiCad's DRC objects to are removed."""
    board = pcbnew.LoadBoard(L.PCB)
    gnd = board.FindNet('GND')
    others = [p for p in board.GetPads() if p.GetNetname() != 'GND'] + \
             [t for t in board.GetTracks() if t.GetNetname() != 'GND']
    npth = [p for p in board.GetPads() if p.GetAttribute() == pcbnew.PAD_ATTRIB_NPTH]
    gnd_items = [p for p in board.GetPads() if p.GetNetname() == 'GND' and p.GetAttribute() != pcbnew.PAD_ATTRIB_NPTH]
    smd_yards = []
    for fp in board.GetFootprints():
        if fp.GetAttributes() & pcbnew.FP_SMD:
            smd_yards.append(fp.GetCourtyard(pcbnew.F_CrtYd).BBox())
    acc = pcbnew.FromMM(VIA_D / 2 + 0.6)
    n = 0
    y = L.Y1 + 1.5
    while y < L.Y2 - 1.2:
        x = L.X1 + 1.5
        while x < L.X2 - 1.2:
            pos = pcbnew.VECTOR2I_MM(x, y)
            inside_power = any(L.in_poly(x, y, poly) for poly in (L.KL30_POLY,))
            clear = not inside_power and not any(it.HitTest(pos, acc) for it in others) and \
                not any(p.HitTest(pos, pcbnew.FromMM(VIA_D / 2 + 0.5)) for p in npth + gnd_items) and \
                not any(bb.Contains(pos) for bb in smd_yards)
            if clear:
                v = pcbnew.PCB_VIA(board)
                v.SetPosition(pos); v.SetWidth(pcbnew.FromMM(VIA_D)); v.SetDrill(pcbnew.FromMM(VIA_DRILL)); v.SetNet(gnd)
                board.Add(v)
                n += 1
            x += STITCH_PITCH
        y += STITCH_PITCH
    pcbnew.SaveBoard(L.PCB, board)
    print(f'{n} stitching vias placed')


def prune():
    """Delete the stitching vias that KiCad's DRC flags (clearance, dangling, ...) and the autorouter's dangling
    leftovers (a via or stub of a connection it gave up on)."""
    d = drc_json()
    bad = {i['uuid'] for v in d['violations'] for i in v['items'] if i['description'].startswith('Via [GND]')}
    bad |= {i['uuid'] for v in d['violations'] if v['type'] in ('via_dangling', 'track_dangling')
            for i in v['items'] if i['description'].startswith(('Via [', 'Track ['))}
    hand = {(round(x, 3), round(y, 3)) for nn, (x, y), *_ in L.VIAS}
    board = pcbnew.LoadBoard(L.PCB)
    gone = 0
    for t in list(board.GetTracks()):
        if t.m_Uuid.AsString() not in bad or t.GetNetname() in HAND_NETS:
            continue
        p = pcbnew.ToMM(t.GetPosition() if t.GetClass() == 'PCB_VIA' else t.GetStart())
        if (round(p[0], 3), round(p[1], 3)) not in hand:
            board.Remove(t)
            gone += 1
    pcbnew.SaveBoard(L.PCB, board)
    print(f'{gone} stitching vias removed')
    return gone


def route(passes=int(os.environ.get('PASSES', '60'))):
    cmd = ['xvfb-run', '-a', 'java', '-jar', FR_JAR, '-de', DSN, '-do', SES, '-mp', str(passes)]
    with open(os.path.join(WORK, 'route.log'), 'w') as log:
        subprocess.run(cmd, stdout=log, stderr=subprocess.STDOUT, timeout=1500)
    if not os.path.exists(SES):
        sys.exit('Freerouting wrote no session; see route.log')


if __name__ == '__main__':
    step = sys.argv[1] if len(sys.argv) > 1 else 'all'
    if step == 'dsn':
        dsn()
    elif step == 'ses':
        ses()
    elif step in ('fix', 'stitch', 'prune'):
        {'fix': fix, 'stitch': stitch, 'prune': prune}[step]()
        # this KiCad build's bindings can crash while tearing down a modified board: the board is saved, skip it
        sys.stdout.flush()
        os._exit(0)
    else:
        # Freerouting's result moves with the clearance margin: try a few, keep the first clean board (else the best)
        best = None
        for MARGIN in [float(m) for m in os.environ.get('MARGINS', '0.02 0.05 0.03 0.01 0.04 0.0 0.06').split()]:
            env = dict(os.environ, MARGIN=str(MARGIN))
            subprocess.run([sys.executable, __file__, 'dsn'], check=True, env=env)
            if os.path.exists(SES):
                os.remove(SES)
            route()
            subprocess.run([sys.executable, __file__, 'ses'], check=True)
            subprocess.run([sys.executable, __file__, 'stitch'], check=True)
            for _ in range(3):
                if not int(subprocess.run([sys.executable, __file__, 'prune'], capture_output=True, text=True)
                           .stdout.split()[-4] or 0):
                    break
            d = drc_json()
            bad = len(d['violations']) + len(d['unconnected_items'])
            print(f'margin {MARGIN}: {len(d["violations"])} DRC items, {len(d["unconnected_items"])} unconnected')
            if best is None or bad < best[0]:
                best = (bad, MARGIN)
                shutil.copy(L.PCB, os.path.join(WORK, 'best.kicad_pcb'))
            if bad == 0:
                break
        shutil.copy(os.path.join(WORK, 'best.kicad_pcb'), L.PCB)
        print(f'kept margin {best[1]} ({best[0]} DRC items + unconnected)')
