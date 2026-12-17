"""Autoroute everything tools/route_critical.py left open, with Freerouting, keeping the locked
critical routing, then clean the result up.

Light 2 copy of the v0.2 script (light/hw/tools/autoroute.py), adapted: board geometry comes from
gen_pcb.py, two RF lines (LTE + GNSS), In2 islands 5V_CAN / 3V3_CAN / 3V3_PROG / VDD_SIP,
Freerouting is the Java build (app.freerouting:freerouting 2.6.0 executable jar from Maven Central,
path in $FREEROUTING_JAR), with neck-down on so power tracks can enter 0.4/0.5 mm-pitch pads.

Run AFTER tools/route_critical.py, with the system python3 (KiCad 10.0.8, has pcbnew):
    python3 tools/autoroute.py [--rounds N] [--import-only]
then tools/route_fixups.py (grid router for what is left) and tools/check_pcb.py (DRC + renders).

v0.2 notes kept below (the native 2.5.0 CLI is not used any more, the work-arounds still are):

Why it is more than "export DSN, run Freerouting, import SES"
  The Freerouting 2.5.0 native CLI (the only build on this PC) crashes in its board-hash
  serialiser (GraalVM "SerializationConstructorAccessor class not found") as soon as the board
  holds a plane or a keepout (ObstacleArea / ConductionArea / ComponentOutline), and again at the
  start of a second routing pass (java.lang.Number). So:
    - every keepout (board rule areas, footprint rule areas, NPTH holes, plus the extra ones
      below) is handed to Freerouting as a NETLESS PIN of a dummy component "KO1", which is an
      obstacle for every net and is stripped from the session before import;
    - there are no planes in the DSN and In1/In2 are left out of it, so Freerouting routes on
      F.Cu and B.Cu only and every via it makes is a through via;
    - the plane nets are connected to their planes by this script instead ("plane fanout": a short
      stub and a via into In1 GND or the In2 5V0 / 5V_CAN / 3V3_CAN / VDD_SIP area for every pad
      that does not reach one yet). Whatever is then connected to the plane is renamed to a dummy
      net "<net>__PLANE" in the DSN and put in an ignored class, so Freerouting only routes the
      pads that are off the plane (e.g. the LDO output) to the nearest plane-connected copper.
      GND is ignored completely (In1 + pours + pad vias);
    - Freerouting is run one pass at a time (-mp 1) and the result fed back in, for --rounds rounds,
      until KiCad's own connectivity shows no unrouted connection.

Steps
  1. Delete every UNLOCKED track/via (a previous autoroute); keep the locked critical routing.
  2. Plane fanout. These stubs/vias are LOCKED and stay locked (they are the plane connections;
     route_fixups.py may rip up any unlocked copper but not these).
  3. Optional stage 1 (--stage1): route the nRF9151 / SIM / SWD nets first, either with the grid
     router of route_fixups.py ("maze") or with Freerouting alone on those nets ("freerouting");
     the default "none" skips it (it did not help: the escapes still need rip-up, see below).
  4. Rounds: export DSN (pcbnew.ExportSpecctraDSN) -> edit (see above) -> freerouting-cli.exe
     -de <dsn> -do <ses> -mp 1 (fanout and neckdown off, GND + plane class ignored) -> strip the
     session's placement section -> pcbnew.ImportSpecctraSES. KiCad keeps locked tracks/vias
     through the import; the script checks that every one of them survived. Stops after two
     rounds without progress (it settles at about 24 open connections, all round the nRF9151).
  5. Clean up: drop zero-length segments and vias that connect fewer than two copper layers
     (tracks on one side only and no zone of their net on an inner layer); audit Power widths,
     RF area and CAN bus copper.
  6. Refill zones, save, print stats.
The open connections are then finished by tools/route_fixups.py (grid router with rip-up and
reroute), which can move Freerouting's unlocked tracks.

--import-only re-imports autoroute/stage1.ses / stage2.ses (the last round of each stage) instead
of running Freerouting, so the board can be rebuilt exactly.
"""
import argparse
import json
import math
import os
import re
import subprocess
import sys
import time
from pathlib import Path

import pcbnew

HW = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(HW / "tools"))
import gen_pcb as G  # noqa: E402  (board geometry only; nothing is generated on import)

PCB = HW / "nova-light-2.kicad_pcb"
WORK = HW / "autoroute"
RAW_DSN = WORK / "nova-light-2.raw.dsn"
DSN = WORK / "nova-light-2.dsn"
SES = WORK / "nova-light-2.ses"
LOG = WORK / "freerouting.log"
FREEROUTING = Path(os.environ.get("FREEROUTING_JAR", "/tmp/freerouting-2.6.0-executable.jar"))
FR_FLAGS = ["--gui.enabled=false", "--router.fanout.enabled=false", "--router.automatic_neckdown=true",
            "--router.optimizer.enabled=false"]
IGNORED_CLASSES = ["GND", "PLANEIGN"]
# stage 1 routes only the nRF9151 / SIM / SWD signal nets (the tightest escape on the board),
# everything else waits in "<class>__LATER" classes; stage 2 routes the rest around them
PRIORITY_REFS = ("U3", "J3", "J4")

OX, OY = G.OX, G.OY
BW, BH = G.BW, G.BH
MM = pcbnew.FromMM
F, B, IN1, IN2 = pcbnew.F_Cu, pcbnew.B_Cu, pcbnew.In1_Cu, pcbnew.In2_Cu

_PRO = json.loads((HW / "nova-light-2.kicad_pro").read_text(encoding="utf-8"))
POWER = {p["pattern"] for p in _PRO["net_settings"]["netclass_patterns"] if p["netclass"] in ("Power", "Power12")}
_CLR = {c["name"]: c["clearance"] for c in _PRO["net_settings"]["classes"]}
NET_CLR = {p["pattern"]: _CLR[p["netclass"]] for p in _PRO["net_settings"]["netclass_patterns"]}
RF_NETS = {"/ANT_RF", "/ANT_UFL", "/GPS_RF", "/GPS_M", "/GPS_UFL"}
CAN_BUS = re.compile(r"/CAN\d_(P|N)$")
# plane nets and the inner layer their plane is on (order = fanout priority)
PLANES = [("/5V_CAN", IN2), ("/3V3_CAN", IN2), ("/GND", IN1)]

# extra obstacles for Freerouting, board-local mm (x0, y0, x1, y1)
# the RF keep-out areas (gen_pcb.py): non-GND vias banned; F.Cu blocked for non-RF nets in the boxes
RF_AREAS = [(G.U3X + 5.4, G.LTE_Y - 3.2, BW, G.LTE_Y + 3.0), (G.GPS_X - 2.6, 0.0, G.GPS_X + 2.6, G.U3Y - 5.9)]
RF_BOXES = [(G.U3X + 5.6, G.LTE_Y - 1.4, BW, G.LTE_Y + 1.4), (G.GPS_X - 1.0, 0.0, G.GPS_X + 2.4, G.U3Y - 5.9)]
U3_INNER = (G.U3X - 4.8, G.U3Y - 5.3, G.U3X + 4.8, G.U3Y + 5.3)   # inside the nRF9151 pad ring
EDGE = 0.2                                  # + Freerouting's 0.15 clearance >= 0.3 copper-to-edge
NO_VIA_FP = ("U3",)                         # LGA module: no vias under it


def loc(v):
    return (pcbnew.ToMM(v.x) - OX, pcbnew.ToMM(v.y) - OY)


def V2(x, y):
    return pcbnew.VECTOR2I(MM(OX + x), MM(OY + y))


def clr_for(netname):
    return NET_CLR.get(netname, 0.15)


def in_box(p, box, grow=0.0):
    x, y = p
    return box[0] - grow <= x <= box[2] + grow and box[1] - grow <= y <= box[3] + grow


def is_via(t):
    return t.Type() == pcbnew.PCB_VIA_T


# ============================================================================ connectivity
class UF:
    def __init__(self, n):
        self.p = list(range(n))

    def find(self, a):
        while self.p[a] != a:
            self.p[a] = self.p[self.p[a]]
            a = self.p[a]
        return a

    def union(self, a, b):
        a, b = self.find(a), self.find(b)
        if a != b:
            self.p[a] = b


def net_clusters(board, netname, plane_layer):
    """Group the net's pads/tracks/vias into copper-connected clusters (F.Cu/B.Cu only, zones
    ignored) and flag the clusters that reach the net's plane through a via."""
    code = board.FindNet(netname).GetNetCode()
    pads = [p for fp in board.GetFootprints() for p in fp.Pads() if p.GetNetCode() == code]
    tr = [t for t in board.GetTracks() if t.GetNetCode() == code]
    items = pads + tr
    n = len(items)
    uf = UF(n)
    np_ = len(pads)
    segs = [(i, t) for i, t in enumerate(tr, np_) if not is_via(t)]
    vias = [(i, t) for i, t in enumerate(tr, np_) if is_via(t)]
    for i, s in segs:
        ends = (s.GetStart(), s.GetEnd())
        lay = s.GetLayer()
        for j, s2 in segs:
            if j <= i or s2.GetLayer() != lay:
                continue
            if any(s2.HitTest(e, 1000) for e in ends) or any(s.HitTest(e, 1000) for e in (s2.GetStart(), s2.GetEnd())):
                uf.union(i, j)
        for j, v in vias:
            if any(v.HitTest(e, 1000) for e in ends) or s.HitTest(v.GetPosition(), 0):
                uf.union(i, j)
        if lay == F:
            for j, p in enumerate(pads):
                if any(p.HitTest(e, 1000) for e in ends):
                    uf.union(i, j)
    for i, p in enumerate(pads):                 # overlapping pads (USB-C A4/B9 etc.)
        for j in range(i + 1, np_):
            q = pads[j]
            if p.IsOnLayer(F) and q.IsOnLayer(F) and (p.HitTest(q.GetPosition(), 0) or q.HitTest(p.GetPosition(), 0)):
                uf.union(i, j)
    for i, v in vias:
        for j, p in enumerate(pads):
            if p.HitTest(v.GetPosition(), 0):
                uf.union(i, j)
        for j, v2 in vias:
            if j > i and v.HitTest(v2.GetPosition(), 0):
                uf.union(i, j)
    zones = [z for z in board.Zones() if not z.GetIsRuleArea() and z.GetNetCode() == code
             and z.IsOnLayer(plane_layer)]
    groups = {}
    for i in range(n):
        groups.setdefault(uf.find(i), []).append(items[i])
    out = []
    for g in groups.values():
        on_plane = any(is_via(t) and any(z.HitTestFilledArea(plane_layer, t.GetPosition(), 0) for z in zones)
                       for t in g if not isinstance(t, pcbnew.PAD))
        out.append({"items": g, "plane": on_plane,
                    "pads": [x for x in g if isinstance(x, pcbnew.PAD)]})
    return out


# ============================================================================ plane fanout
class Obstacles:
    def __init__(self, board):
        self.pads = [p for fp in board.GetFootprints() for p in fp.Pads()]
        self.tracks = [t for t in board.GetTracks() if not is_via(t)]
        self.vias = [t for t in board.GetTracks() if is_via(t)]
        self.no_via_boxes = []
        for fp in board.GetFootprints():
            if fp.GetReference() in NO_VIA_FP:
                bb = fp.GetCourtyard(pcbnew.F_CrtYd).BBox()
                self.no_via_boxes.append((*loc(pcbnew.VECTOR2I(bb.GetLeft(), bb.GetTop())),
                                          *loc(pcbnew.VECTOR2I(bb.GetRight(), bb.GetBottom()))))
        self.rule_areas = [z for z in list(board.Zones()) + [z for fp in board.GetFootprints() for z in fp.Zones()]
                           if z.GetIsRuleArea()]


def via_ok(ob, net, x, y, r):
    if not (0.3 + r + 0.25 <= x <= BW - 0.3 - r - 0.25 and 0.3 + r + 0.25 <= y <= BH - 0.3 - r - 0.25):
        return False
    for box in ob.no_via_boxes:
        if in_box((x, y), box, r):
            return False
    if net != "/GND" and any(in_box((x, y), a, r + 0.1) for a in RF_AREAS):
        return False
    P = V2(x, y)
    for z in ob.rule_areas:
        blocks = z.GetDoNotAllowVias() or (z.GetDoNotAllowTracks() and not z.GetZoneName().startswith("RF_KEEPOUT"))
        if blocks and z.Outline().Collide(P, MM(r + 0.05)):
            return False
    c = clr_for(net)
    for p in ob.pads:
        nn = p.GetNetname()
        if p.GetAttribute() == pcbnew.PAD_ATTRIB_NPTH:
            if p.HitTest(P, MM(r + 0.35)):
                return False
        elif nn == net:
            if p.HitTest(P, MM(r + 0.02)):               # no via in pad
                return False
        elif p.HitTest(P, MM(r + max(c, clr_for(nn)) + 0.03)):
            return False
    for t in ob.tracks:
        nn = t.GetNetname()
        if nn != net and t.HitTest(P, MM(r + max(c, clr_for(nn)) + 0.03)):
            return False
    for v in ob.vias:
        nn = v.GetNetname()
        gap = 0.3 if nn == net else max(c, clr_for(nn)) + 0.03
        if v.HitTest(P, MM(r + gap)):
            return False
    return True


def seg_ok(ob, net, a, b, w):
    c = clr_for(net)
    n = max(2, int(math.dist(a, b) / 0.05))
    for i in range(n + 1):
        x = a[0] + (b[0] - a[0]) * i / n
        y = a[1] + (b[1] - a[1]) * i / n
        P = V2(x, y)
        for p in ob.pads:
            nn = p.GetNetname()
            if nn != net and p.IsOnLayer(F) and p.HitTest(P, MM(w / 2 + max(c, clr_for(nn)) + 0.02)):
                return False
        for t in ob.tracks:
            nn = t.GetNetname()
            if nn != net and t.GetLayer() == F and t.HitTest(P, MM(w / 2 + max(c, clr_for(nn)) + 0.02)):
                return False
        for v in ob.vias:
            nn = v.GetNetname()
            if nn != net and v.HitTest(P, MM(w / 2 + max(c, clr_for(nn)) + 0.02)):
                return False
    return True


def plane_ok(zones, layer, x, y, r):
    """Via position inside the plane fill with a ring of fill around it."""
    pts = [(x, y)] + [(x + (r + 0.3) * math.cos(a * math.pi / 4), y + (r + 0.3) * math.sin(a * math.pi / 4))
                      for a in range(8)]
    return all(any(z.HitTestFilledArea(layer, V2(px, py), 0) for z in zones) for px, py in pts)


def add_track(board, net, a, b, w, layer=F):
    t = pcbnew.PCB_TRACK(board)
    t.SetStart(V2(*a))
    t.SetEnd(V2(*b))
    t.SetWidth(MM(w))
    t.SetLayer(layer)
    t.SetNet(net)
    board.Add(t)
    return t


def add_via(board, net, x, y, d, drill):
    v = pcbnew.PCB_VIA(board)
    v.SetViaType(pcbnew.VIATYPE_THROUGH)
    v.SetLayerPair(F, B)
    v.SetPosition(V2(x, y))
    v.SetWidth(MM(d))
    v.SetDrill(MM(drill))
    v.SetNet(net)
    board.Add(v)
    return v


def fanout_pad(board, ob, pad, zones, layer):
    net = pad.GetNetname()
    netinfo = pad.GetNet()
    fp = pad.GetParentFootprint()
    px, py = loc(pad.GetPosition())
    fx, fy = loc(fp.GetPosition())
    bb = pad.GetBoundingBox()
    hw, hh = pcbnew.ToMM(bb.GetWidth()) / 2, pcbnew.ToMM(bb.GetHeight()) / 2
    out = (px - fx, py - fy)
    dirs = [(1, 0), (-1, 0), (0, 1), (0, -1), (0.7071, 0.7071), (-0.7071, 0.7071),
            (0.7071, -0.7071), (-0.7071, -0.7071)]
    if math.hypot(*out) > 0.1:
        dirs.sort(key=lambda d: -(d[0] * out[0] + d[1] * out[1]) / math.hypot(*out))
    power = net in POWER
    vias = ((0.8, 0.4), (0.6, 0.3)) if power else ((0.6, 0.3),)
    widths = (0.5, 0.4, 0.3) if power else (0.4, 0.3, 0.25)
    for d, drill in vias:
        r = d / 2
        for extra in (0.0, 0.25, 0.5, 0.8, 1.2, 1.7):
            for dx, dy in dirs:
                reach = abs(dx) * hw + abs(dy) * hh + r + 0.2 + extra
                x, y = px + dx * reach, py + dy * reach
                if not via_ok(ob, net, x, y, r) or not plane_ok(zones, layer, x, y, r):
                    continue
                for w in widths:
                    if seg_ok(ob, net, (px, py), (x, y), w):
                        ob.tracks.append(add_track(board, netinfo, (px, py), (x, y), w))
                        ob.vias.append(add_via(board, netinfo, x, y, d, drill))
                        return (x, y, d, w)
    return None


def plane_fanout(board):
    """Give every plane-net pad that does not reach its plane yet a stub + via into it.
    Returns the list of new items (to lock for Freerouting) and the pads left off the plane."""
    pcbnew.ZONE_FILLER(board).Fill(board.Zones())
    ob = Obstacles(board)
    new, report = [], {}
    for net, layer in PLANES:
        code = board.FindNet(net).GetNetCode()
        zones = [z for z in board.Zones() if not z.GetIsRuleArea() and z.GetNetCode() == code and z.IsOnLayer(layer)]
        done, failed = 0, []
        for cl in net_clusters(board, net, layer):
            if cl["plane"]:
                continue
            for pad in sorted(cl["pads"], key=lambda p: (p.GetParentFootprint().GetReference(), p.GetNumber())):
                n0 = len(ob.vias)
                res = fanout_pad(board, ob, pad, zones, layer)
                tag = f"{pad.GetParentFootprint().GetReference()}.{pad.GetNumber()}"
                if res:
                    new += [ob.tracks[-1], ob.vias[-1]]
                    done += 1
                    if len(ob.vias) > n0:
                        break                 # one via per cluster is enough
                else:
                    failed.append(tag)
        report[net] = (done, failed)
    return new, report


# ============================================================================ DSN
def dsn_pt(x, y):
    return f"{(OX + x) * 1000:.1f} {-(OY + y) * 1000:.1f}"


def keepout_shapes(board):
    """[(layers, 'poly', [(x, y), ...]) | (layers, 'circle', (x, y, d))] in board-local mm."""
    out = []
    zones = list(board.Zones()) + [z for fp in board.GetFootprints() for z in fp.Zones()]
    for z in zones:
        if not z.GetIsRuleArea() or not (z.GetDoNotAllowTracks() or z.GetDoNotAllowVias()):
            continue
        lays = [ly for ly in (F, IN2, B) if z.IsOnLayer(ly)] if z.GetDoNotAllowTracks() else []
        if z.GetDoNotAllowVias():           # a via has copper on every layer
            lays = [F, IN2, B]
        if not lays:
            continue
        ol = z.Outline()
        for i in range(ol.OutlineCount()):
            o = ol.Outline(i)
            out.append((lays, "poly", [loc(o.CPoint(j)) for j in range(o.PointCount())]))
    # In2 power islands: no other net's tracks on In2 inside them (Light 2: In2 is a routing layer
    # everywhere else; the In2 GND fill flows round the tracks, In1 stays a solid GND plane)
    for z in board.Zones():
        if z.GetIsRuleArea() or not z.IsOnLayer(IN2) or z.GetNetname() == "/GND":
            continue
        ol = z.Outline()
        for i in range(ol.OutlineCount()):
            o = ol.Outline(i)
            out.append(([IN2], "poly", [loc(o.CPoint(j)) for j in range(o.PointCount())]))
    for fp in board.GetFootprints():
        for p in fp.Pads():
            if p.GetAttribute() == pcbnew.PAD_ATTRIB_NPTH:
                d = max(pcbnew.ToMM(p.GetDrillSize().x), pcbnew.ToMM(p.GetDrillSize().y)) + 0.5
                out.append(([F, IN2, B], "circle", (*loc(p.GetPosition()), d)))
    rect = lambda x0, y0, x1, y1: [(x0, y0), (x1, y0), (x1, y1), (x0, y1)]  # noqa: E731
    for bx in RF_BOXES:
        out.append(([F], "poly", rect(*bx)))
    out.append(([F], "poly", rect(*U3_INNER)))
    for r in ((0, 0, BW, EDGE), (0, BH - EDGE, BW, BH), (0, 0, EDGE, BH), (BW - EDGE, 0, BW, BH)):
        out.append(([F, IN2, B], "poly", rect(*r)))
    return out


def ko_library(board):
    """Dummy image + padstacks: one netless pin per keepout shape (absolute coordinates, the
    component is placed at 0,0)."""
    names = {F: "F.Cu", IN2: "In2.Cu", B: "B.Cu"}
    stacks, pins = [], []
    for i, (lays, kind, data) in enumerate(keepout_shapes(board), 1):
        if kind == "circle":
            cx, cy, d = data
            shapes = "".join(f"\n      (shape (circle {names[ly]} {d * 1000:.1f}))" for ly in lays)
        else:
            xs = [p[0] for p in data]
            ys = [p[1] for p in data]
            cx, cy = (min(xs) + max(xs)) / 2, (min(ys) + max(ys)) / 2
            pts = data + [data[0]]
            rel = "  ".join(f"{(x - cx) * 1000:.1f} {-(y - cy) * 1000:.1f}" for x, y in pts)
            shapes = "".join(f"\n      (shape (polygon {names[ly]} 0  {rel}))" for ly in lays)
        stacks.append(f"\n    (padstack KO_PS_{i}{shapes}\n      (attach off)\n    )")
        pins.append(f"\n      (pin KO_PS_{i} {i} {dsn_pt(cx, cy)})")
    image = "\n    (image KO_IMG" + "".join(pins) + "\n    )"
    return image, "".join(stacks), len(pins)


def parse_num(s):
    return float(s)


def edit_dsn(text, board, moved):
    """moved: {real_net: (dummy_net, set of pad tokens 'REF-NUM', [(kind, geom)] wiring)}"""
    # 1. three routing layers (F.Cu, In2.Cu, B.Cu): drop the In1 GND plane layer and its shapes
    text, n = re.subn(r"\s*\(layer In1\.Cu\s*\(type \w+\)\s*\(property\s*\(index \d+\)\s*\)\s*\)", "", text)
    if n != 1:
        raise SystemExit(f"DSN edit: expected the In1 layer, removed {n}")
    text = re.sub(r"\s*\(shape \((?:circle|rect|polygon|path) In1\.Cu [^)]*\)\)", "", text)
    # 2. no planes, no keepouts (they become netless pins below), no component outlines
    text = re.sub(r"\s*\(plane [^ ]+ \(polygon [^)]*\)\)", "", text)
    text = re.sub(r"\s*\((?:keepout|wire_keepout|via_keepout) \"[^\"]*\" \((?:polygon|rect|circle|path) [^)]*\)\)", "", text)
    text = re.sub(r"\s*\(outline \((?:path|polygon|rect|circle) [^)]*\)\)", "", text)
    for bad in ("In1.Cu", "keepout", "(plane", "(outline"):
        if bad in text:
            raise SystemExit(f"DSN edit: '{bad}' still present")
    # 3. keepout pins on a dummy component KO1 at 0,0
    image, stacks, n_ko = ko_library(board)
    text = text.replace("\n  (placement", "\n  (placement\n    (component KO_IMG\n      (place KO1 0 0 front 0)\n    )", 1)
    text = text.replace("\n  (library", "\n  (library" + image + stacks, 1)
    # 4. plane-connected copper -> dummy nets in an ignored class
    dummies = []
    for real, (dummy, tokens, wiring) in moved.items():
        m = re.search(r"\(net " + re.escape(real) + r"\s*\(pins ([^)]*)\)", text)
        if not m:
            raise SystemExit(f"DSN edit: net {real} not found")
        pins = m.group(1).split()
        keep = [p for p in pins if p.split("@")[0] not in tokens]
        gone = [p for p in pins if p.split("@")[0] in tokens]
        new = f"(net {real}\n      (pins {' '.join(keep)})" if keep else f"(net {real}"
        if not keep:                                  # drop the now-empty "(pins ...)" list
            text = text[:m.start()] + new + text[m.end():]
        else:
            text = text[:m.start()] + new + text[m.end():]
        pins_txt = f"\n      (pins {' '.join(gone)})" if gone else ""
        text = text.replace("\n  (network", f"\n  (network\n    (net {dummy}{pins_txt}\n    )", 1)
        dummies.append(dummy)
        text = rename_wiring(text, real, dummy, wiring)
    if dummies:
        cls = (f"\n    (class PLANEIGN {' '.join(dummies)}\n      (circuit\n        (use_via \"Via[0-3]_800:400_um\")\n"
               f"      )\n      (rule\n        (width 500)\n        (clearance 200)\n      )\n    )")
        i = text.index("\n  )\n  (wiring")
        text = text[:i] + cls + text[i:]
    return text, n_ko


def split_classes(text, keep):
    """Move every net not in `keep` into an ignored copy "<class>__LATER" of its class (same
    rules). Returns the new text and the names of the classes to ignore."""
    ignored = []

    def repl(m):
        name, toks, body = m.group(1), m.group(2), m.group(3)
        if name in IGNORED_CLASSES:
            return m.group(0)
        nets = re.findall(r'"[^"]*"|[^\s()]+', toks)
        k = [t for t in nets if t.strip('"') in keep]
        lt = [t for t in nets if t.strip('"') not in keep]
        out = ""
        if k:
            out += f"\n    (class {name} {' '.join(k)}{body}"
        if lt:
            out += f"\n    (class {name}__LATER {' '.join(lt)}{body}"
            ignored.append(f"{name}__LATER")
        return out

    text = re.sub(r"\n    \(class (\S+)((?:\s+(?:\"[^\"]*\"|[^\s()\"]+))*)(\s*\(circuit.*?\n    \))", repl, text, flags=re.S)
    return text, ignored


def priority_nets(board):
    s = set()
    for ref in PRIORITY_REFS:
        for p in board.FindFootprintByReference(ref).Pads():
            n = p.GetNetname()
            if n and not n.startswith("unconnected-") and n != "/GND" and n not in POWER:
                s.add(n)
    return s


def open_connections(board, nets):
    """Unrouted connections on plain signal nets, by copper clusters (no zones involved)."""
    return sum(len(net_clusters(board, n, IN1)) - 1 for n in nets)


def rename_wiring(text, real, dummy, wiring):
    """Rename fixed wires/vias of `real` that belong to plane clusters to `dummy`."""
    segs = [g for k, g in wiring if k == "T"]
    vias = [g for k, g in wiring if k == "V"]

    def close(a, b, tol=2.5):
        return abs(a[0] - b[0]) <= tol and abs(a[1] - b[1]) <= tol

    def fix_wire(m):
        body = m.group(0)
        nums = list(map(parse_num, m.group(2).split()))
        pts = [(nums[k], nums[k + 1]) for k in range(1, len(nums) - 1, 2)]
        lay = m.group(1)
        for sl, a, b in segs:
            if sl == lay and len(pts) == 2 and ((close(pts[0], a) and close(pts[1], b)) or (close(pts[0], b) and close(pts[1], a))):
                return body.replace(f"(net {real})", f"(net {dummy})")
        return body

    def fix_via(m):
        body = m.group(0)
        p = (parse_num(m.group(1)), parse_num(m.group(2)))
        if any(close(p, v) for v in vias):
            return body.replace(f"(net {real})", f"(net {dummy})")
        return body

    text = re.sub(r"\(wire \(path (\S+) ([\d.\s-]+)\)\(net " + re.escape(real) + r"\)\(type fix\)\)", fix_wire, text)
    text = re.sub(r"\(via \"[^\"]+\"\s+([\d.-]+) ([\d.-]+) \(net " + re.escape(real) + r"\)\(type fix\)\)", fix_via, text)
    return text


def dsn_xy(v):
    x, y = loc(v)
    return ((OX + x) * 1000, -(OY + y) * 1000)


def plan_moves(board):
    """For each In2 plane net: the copper already on the plane is ignored by Freerouting, except
    the plane cluster closest to the off-plane pads (the anchor), which stays a routing target."""
    moved, offplane = {}, {}
    for net, layer in PLANES:
        if net == "/GND":
            continue
        cls = net_clusters(board, net, layer)
        off = [c for c in cls if not c["plane"]]
        on = [c for c in cls if c["plane"]]
        offplane[net] = [f"{p.GetParentFootprint().GetReference()}.{p.GetNumber()}" for c in off for p in c["pads"]]
        if not on:
            continue
        anchor = None
        if off:
            def dist(c):
                return min(math.dist(loc(a.GetPosition()), loc(b.GetPosition()))
                           for a in c["items"] for b in sum((o["items"] for o in off), []))
            anchor = min(on, key=dist)
        tokens, wiring = set(), []
        for c in on:
            if c is anchor:
                continue
            for it in c["items"]:
                if isinstance(it, pcbnew.PAD):
                    tokens.add(f"{it.GetParentFootprint().GetReference()}-{it.GetNumber()}")
                elif is_via(it):
                    wiring.append(("V", dsn_xy(it.GetPosition())))
                else:
                    wiring.append(("T", (board.GetLayerName(it.GetLayer()), dsn_xy(it.GetStart()), dsn_xy(it.GetEnd()))))
        moved[net] = (net + "__PLANE", tokens, wiring)
    return moved, offplane


# ============================================================================ Freerouting
def run_freerouting(dsn, ses, log, ignored=(), fanout=False):
    flags = [f.replace("fanout.enabled=false", "fanout.enabled=true") if fanout else f for f in FR_FLAGS]
    cmd = ["java", "-Xmx2500m", "-jar", str(FREEROUTING), "-de", str(dsn), "-do", str(ses), "-mp", os.environ.get("FR_PASSES", "25"), *flags,
           "--router.autorouter.ignore_net_classes=" + ",".join(IGNORED_CLASSES + list(ignored))]
    t0 = time.time()
    if ses.exists():
        ses.unlink()
    with open(log, "w", encoding="utf-8") as lf:
        try:
            subprocess.run(cmd, stdout=lf, stderr=subprocess.STDOUT, cwd=str(WORK), timeout=int(os.environ.get("FR_TIMEOUT", "2400")))
        except subprocess.TimeoutExpired:
            pass
    txt = log.read_text(encoding="utf-8", errors="replace")
    m = re.findall(r"\((\d+) unrouted and (\d+) violations\)", txt)
    if not ses.exists():
        raise SystemExit(f"Freerouting failed, see {log}")
    return time.time() - t0, (m[-1] if m else None)


def strip_session(ses):
    t = ses.read_text(encoding="utf-8")
    i = t.find("\n  (placement")
    if i >= 0:
        j = t.index("\n  (routes", i)
        t = t[:i] + t[j:]
    ses.write_text(t, encoding="utf-8")


# ============================================================================ cleanup / audit
def zone_layers_at(board, netcode, pos):
    lays = set()
    for z in board.Zones():
        if z.GetIsRuleArea() or z.GetNetCode() != netcode:
            continue
        for lay in (F, IN1, IN2, B):
            if z.IsOnLayer(lay) and z.HitTestFilledArea(lay, pos, 0):
                lays.add(lay)
    return lays


def remove_degenerate(board):
    gone = [t for t in board.GetTracks() if not is_via(t) and not t.IsLocked() and t.GetLength() < MM(0.002)]
    for t in gone:
        board.Delete(t)
    return len(gone)


def remove_pointless_vias(board):
    pcbnew.ZONE_FILLER(board).Fill(board.Zones())
    by_net, pads_by_net = {}, {}
    for t in board.GetTracks():
        if not is_via(t):
            by_net.setdefault(t.GetNetCode(), []).append(t)
    for fp in board.GetFootprints():
        for p in fp.Pads():
            pads_by_net.setdefault(p.GetNetCode(), []).append(p)
    gone = []
    for v in [t for t in board.GetTracks() if is_via(t) and not t.IsLocked()]:
        pos, r = v.GetPosition(), v.GetWidth(F) // 2
        lays = set()
        for t in by_net.get(v.GetNetCode(), []):
            if any(math.hypot(e.x - pos.x, e.y - pos.y) <= r for e in (t.GetStart(), t.GetEnd())) or t.HitTest(pos, 0):
                lays.add(t.GetLayer())
        for p in pads_by_net.get(v.GetNetCode(), []):
            if p.HitTest(pos, r):
                lays.add(F)
        lays |= zone_layers_at(board, v.GetNetCode(), pos)
        if len(lays) < 2:
            gone.append((v.GetNetname(), tuple(round(c, 2) for c in loc(pos)), sorted(board.GetLayerName(x) for x in lays)))
            board.Delete(v)
    return gone


def audit(board):
    issues = []
    for t in board.GetTracks():
        if t.IsLocked():
            continue
        nn = t.GetNetname()
        if is_via(t):
            if nn != "/GND" and any(in_box(loc(t.GetPosition()), a, 0.3) for a in RF_AREAS):
                issues.append(f"non-GND via in RF area: {nn} at {loc(t.GetPosition())}")
            continue
        a, b = loc(t.GetStart()), loc(t.GetEnd())
        w = pcbnew.ToMM(t.GetWidth())
        if nn in POWER and w < 0.5 - 1e-6:
            issues.append(f"Power track {nn} {w:.2f} mm ({a[0]:.2f},{a[1]:.2f})->({b[0]:.2f},{b[1]:.2f})")
        if CAN_BUS.match(nn):
            issues.append(f"new CAN bus copper {nn} {a}->{b}")
        if nn != "/GND" and nn not in RF_NETS and any(in_box(a, r) or in_box(b, r) for r in RF_AREAS):
            issues.append(f"non-GND track in RF area: {nn} {a}->{b}")
    return issues


def stats(board):
    vias = [t for t in board.GetTracks() if is_via(t)]
    tr = [t for t in board.GetTracks() if not is_via(t)]
    by_layer = {}
    for t in tr:
        key = f"{board.GetLayerName(t.GetLayer())} {'locked' if t.IsLocked() else 'unlocked'}"
        by_layer[key] = by_layer.get(key, 0.0) + pcbnew.ToMM(t.GetLength())
    return {"vias": len(vias), "vias_locked": sum(v.IsLocked() for v in vias),
            "vias_gnd": sum(v.GetNetname() == "/GND" for v in vias), "segments": len(tr),
            "length_mm": {k: round(v, 1) for k, v in sorted(by_layer.items())},
            "total_length_mm": round(sum(by_layer.values()), 1)}


def unconnected(board):
    pcbnew.ZONE_FILLER(board).Fill(board.Zones())
    board.BuildConnectivity()
    return board.GetConnectivity().GetUnconnectedCount(False)


def sig(t):
    if is_via(t):
        return ("V", t.GetNetname(), tuple(round(c, 3) for c in loc(t.GetPosition())))
    a = tuple(round(c, 3) for c in loc(t.GetStart()))
    b = tuple(round(c, 3) for c in loc(t.GetEnd()))
    return ("T", t.GetLayer(), t.GetNetname(), *sorted([a, b]), round(pcbnew.ToMM(t.GetWidth()), 3))


def fix_vias_and_widths(board):
    """KiCad 10's Specctra import marks its vias blind/buried F.Cu-B.Cu (v0.2 finish_route note):
    make every via a plain through via; Freerouting's neck-down can leave tracks under the
    0.15 mm board minimum: bring them back to 0.15 mm (DRC then checks the clearance)."""
    nv = nt = 0
    for t in board.GetTracks():
        if is_via(t):
            if t.GetViaType() != pcbnew.VIATYPE_THROUGH:
                t.SetViaType(pcbnew.VIATYPE_THROUGH)
                t.SetLayerPair(F, B)
                nv += 1
        elif t.GetWidth() < MM(0.15):
            t.SetWidth(MM(0.15))
            nt += 1
    print(f"vias made through: {nv}; tracks widened to 0.15 mm: {nt}")


# ============================================================================ main
def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--rounds", type=int, default=10)
    ap.add_argument("--rounds1", type=int, default=6)
    ap.add_argument("--stage1", choices=("none", "maze", "freerouting"), default="none")
    ap.add_argument("--order", choices=("short", "long"), default="short")
    ap.add_argument("--fanout1", action="store_true", help="Freerouting fanout in stage-1 round 1")
    ap.add_argument("--import-only", action="store_true")
    args = ap.parse_args()
    WORK.mkdir(exist_ok=True)

    board = pcbnew.LoadBoard(str(PCB))
    old = [t for t in board.GetTracks() if not t.IsLocked()]
    for t in old:
        board.Delete(t)
    critical = {sig(t) for t in board.GetTracks()}
    print(f"removed {len(old)} unlocked tracks/vias; {len(critical)} locked (critical) items kept")

    fan, rep = plane_fanout(board)
    for t in fan:
        t.SetLocked(True)                # fixed for Freerouting, unlocked again at the end
    fan_sigs = {sig(t) for t in fan}
    for net, (done, failed) in rep.items():
        print(f"plane fanout {net}: {done} vias" + (f"; no room at {', '.join(failed)}" if failed else ""))
    print(f"unconnected before autorouting: {unconnected(board)}")

    prio = priority_nets(board)
    stage_ses = [WORK / "stage1.ses", WORK / "stage2.ses"]
    stage1 = set()
    print(f"stage 1 nets ({len(prio)}): {' '.join(sorted(prio))}")

    def lock_stage1():
        for t in board.GetTracks():
            if not t.IsLocked():
                t.SetLocked(True)
                stage1.add(sig(t))

    stages = [(1, prio, args.rounds1), (2, None, args.rounds)]
    if args.stage1 == "none":
        stages = stages[1:]
    if args.stage1 == "maze":
        # the nRF9151 / SIM / SWD escapes by the grid router in route_fixups.py (deterministic),
        # because a single Freerouting pass cannot rip up enough to finish them
        from route_fixups import route_nets
        t0 = time.time()
        log = []
        failed = route_nets(board, sorted(prio), log, order=args.order, layer_cost=(1.6, 1.0))
        for line in log:
            print("   ", line)
        print(f"stage 1 (grid router, {args.order} first): {failed} joins left open, {time.time() - t0:.0f} s")
        lock_stage1()
        stages = stages[1:]
    if args.import_only:
        for stage, _keep, _n in stages:
            if not pcbnew.ImportSpecctraSES(board, str(stage_ses[stage - 1])):
                raise SystemExit(f"ImportSpecctraSES failed: {stage_ses[stage - 1]}")
            if stage == 1:
                lock_stage1()
    else:
        for stage, keep, max_rounds in stages:
            best, stall = None, 0
            for rnd in range(1, max_rounds + 1):
                moved, offplane = plan_moves(board)
                if stage == 2 and rnd == 1:
                    for net, pads in offplane.items():
                        if pads:
                            print(f"  off-plane pads routed by Freerouting on {net}: {', '.join(pads)}")
                if not pcbnew.ExportSpecctraDSN(board, str(RAW_DSN)):
                    raise SystemExit("ExportSpecctraDSN failed")
                text, n_ko = edit_dsn(RAW_DSN.read_text(encoding="utf-8"), board, moved)
                ignored = []
                if keep is not None:
                    text, ignored = split_classes(text, keep)
                DSN.write_text(text, encoding="utf-8")
                dt, fr = run_freerouting(DSN, SES, LOG, ignored, fanout=(stage == 1 and rnd == 1 and args.fanout1))
                strip_session(SES)
                if not pcbnew.ImportSpecctraSES(board, str(SES)):
                    raise SystemExit("ImportSpecctraSES failed")
                n_open = open_connections(board, keep) if keep is not None else unconnected(board)
                print(f"stage {stage} round {rnd}: freerouting {dt:.0f} s, open {'stage-1 connections' if keep else 'items (KiCad)'}: {n_open}")
                stage_ses[stage - 1].write_text(SES.read_text(encoding="utf-8"), encoding="utf-8")
                if n_open == 0:
                    break
                stall = stall + 1 if best is not None and n_open >= best else 0
                best = n_open if best is None else min(best, n_open)
                if stall >= 2:
                    print("  no further progress")
                    break
            if stage == 1:                  # keep stage 1 fixed while stage 2 routes around it
                lock_stage1()

    have = {}
    for t in board.GetTracks():
        have[sig(t)] = t
    missing = [s for s in critical | fan_sigs | stage1 if s not in have]
    if missing:
        for s in missing[:10]:
            print("  missing locked item:", s)
        raise SystemExit(f"{len(missing)} locked items did not survive the session import")
    # the plane fanout stays LOCKED (it is part of the plane connection, and route_fixups.py may
    # rip up unlocked copper); stage-1 routing is unlocked again
    for t in board.GetTracks():
        s = sig(t)
        if s not in critical and s not in fan_sigs and t.IsLocked():
            t.SetLocked(False)

    fix_vias_and_widths(board)
    print(f"removed {remove_degenerate(board)} zero-length segments")
    gone = remove_pointless_vias(board)
    print(f"removed {len(gone)} vias that connect fewer than two layers: {gone}")
    for i in audit(board):
        print("  AUDIT:", i)
    print("filling zones ...")
    pcbnew.ZONE_FILLER(board).Fill(board.Zones())
    pcbnew.SaveBoard(str(PCB), board)
    board.BuildConnectivity()
    print(f"saved; KiCad unconnected now {board.GetConnectivity().GetUnconnectedCount(False)}")
    print("stats:", stats(board))


if __name__ == "__main__":
    main()
