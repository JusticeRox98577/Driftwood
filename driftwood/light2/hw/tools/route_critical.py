"""Critical routing for Nova Light 2, laid before the autorouter and LOCKED.

Run after tools/gen_pcb.py, with the system python3 (KiCad 10.0.8, has pcbnew/numpy/PIL):
    python3 tools/route_critical.py
then tools/autoroute.py, tools/route_fixups.py, tools/check_pcb.py.

What it lays (everything else is left to Freerouting):
  1. LTE and GNSS RF lines: 0.32 mm on F.Cu over the solid In1 GND (CPWG, 0.20 mm gap to the
     F.Cu GND pour, about 50 ohm, tools/impedance.py), straight from the nRF9151 pin through the
     series parts to the U.FL, short stubs to the DNP match pads, and a GND via fence each side
     (0.6/0.3 mm vias 0.9 mm off the line centre, about every 1.2 mm).
  2. +12 V harness backbone: J5 pin 1 and J7 pin 1 joined on B.Cu (1.0 mm) in the reserved column
     between the connectors and the CAN ESD, up to the input chain (R8), two 0.8 mm vias at each end.
  3. Grid router (route_fixups.route_nets, A* on a 0.05 mm raster, F.Cu + B.Cu), net by net:
     the 12 V input chain (0.8 mm), the four buck switch nodes, every power net that is not an
     In2 island (0.5 mm, 0.4/0.3 mm only where it must neck down), the 16 CAN bus nets
     (connector -> ESD -> transceiver, 0.20 mm, CAN class clearance 0.20 mm) and the USB pairs
     (J6 -> U34 -> R32/R33 -> RP2040, 0.20 mm).
Each group is locked as soon as it is laid, so later groups route round it and nothing here can
be ripped up by later steps.
"""
import math
import sys
import time
from pathlib import Path

import pcbnew

HW = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(HW / "tools"))
import autoroute as AR  # noqa: E402
import gen_pcb as G  # noqa: E402
from route_fixups import route_nets  # noqa: E402

PCB = HW / "nova-light-2.kicad_pcb"
MM = pcbnew.FromMM
F, B = pcbnew.F_Cu, pcbnew.B_Cu
RF_W = 0.32
FENCE_OFF = 0.9
FENCE_PITCH = 1.2

GROUPS = [
    ("12 V input chain", ["/OBD12", "/OBD12_B", "/VIN_F", "/VBAT_RP"]),
    ("buck switch nodes", ["/BUCK_SW", "/U5_SW", "/U7_LX", "/U10_LX"]),
    ("CAN bus", [f"/CAN{n}_{s}" for n in range(1, 9) for s in ("P", "N")]),
    ("USB", ["/USB_D_P", "/USB_D_N", "/USB_RP_P", "/USB_RP_N"]),
    ("power", ["/VBAT_P", "/5V0_AO", "/5V_SYS", "/5V_AWAKE", "/5V_WIFI", "/3V3_WIFI", "/VBUS", "/3V3", "/VDD_SIP", "/3V3_PROG"]),
]


def pad(board, ref, num):
    for p in board.FindFootprintByReference(ref).Pads():
        if p.GetNumber() == num:
            return p
    raise SystemExit(f"pad {ref}.{num} not found")


def pxy(board, ref, num):
    return AR.loc(pad(board, ref, num).GetPosition())


def track(board, net, a, b, w, layer=F):
    t = pcbnew.PCB_TRACK(board)
    t.SetStart(AR.V2(*a))
    t.SetEnd(AR.V2(*b))
    t.SetWidth(MM(w))
    t.SetLayer(layer)
    t.SetNet(board.FindNet(net))
    t.SetLocked(True)
    board.Add(t)
    return t


def via(board, net, x, y, d=0.6, drill=0.3):
    v = pcbnew.PCB_VIA(board)
    v.SetViaType(pcbnew.VIATYPE_THROUGH)
    v.SetLayerPair(F, B)
    v.SetPosition(AR.V2(x, y))
    v.SetWidth(MM(d))
    v.SetDrill(MM(drill))
    v.SetNet(board.FindNet(net))
    v.SetLocked(True)
    board.Add(v)
    return v


def chain(board, net, pts, w=RF_W):
    for a, b in zip(pts, pts[1:]):
        if math.dist(a, b) > 1e-4:
            track(board, net, a, b, w)


def neck(board, net, ref, num, toward, w=0.2, out=0.45):
    """First 0.45 mm out of a 0.5 mm-pitch nRF pad at 0.2 mm (RF class gap to the GND pins)."""
    p = pxy(board, ref, num)
    dx, dy = toward[0] - p[0], toward[1] - p[1]
    d = math.hypot(dx, dy)
    e = (p[0] + dx / d * out, p[1] + dy / d * out)
    track(board, net, p, e, w)
    return e


def rf_lines(board):
    # LTE: U3.35 -> R11 -> J1, all on y = LTE_Y
    a = pxy(board, "U3", "35")
    r1, r2 = pxy(board, "R11", "1"), pxy(board, "R11", "2")
    j = pxy(board, "J1", "1")
    chain(board, "/ANT_RF", [neck(board, "/ANT_RF", "U3", "35", r1), r1])
    chain(board, "/ANT_UFL", [r2, j])
    for ref, net in (("C19", "/ANT_RF"), ("C20", "/ANT_UFL")):
        p = pxy(board, ref, "1")
        chain(board, net, [p, (p[0], a[1])])
    # GNSS: U3.42 -> R65 -> C24 -> J2, all on x = GPS_X
    g = pxy(board, "U3", "42")
    chain(board, "/GPS_RF", [neck(board, "/GPS_RF", "U3", "42", pxy(board, "R65", "1")), pxy(board, "R65", "1")])
    chain(board, "/GPS_M", [pxy(board, "R65", "2"), pxy(board, "C24", "1")])
    chain(board, "/GPS_UFL", [pxy(board, "C24", "2"), pxy(board, "J2", "1")])
    for ref, num, net in (("C21", "1", "/GPS_RF"), ("C23", "1", "/GPS_M"), ("L5", "2", "/GPS_UFL")):
        p = pxy(board, ref, num)
        chain(board, net, [p, (g[0], p[1])])
    return (a, j), (g, pxy(board, "J2", "1"))


def fences(board, lte, gnss):
    """GND vias both sides of each RF line where they clear everything."""
    ob = AR.Obstacles(board)
    n = 0
    (a, j), (g, k) = lte, gnss
    lines = [((a[0] + 0.9, a[1]), (j[0] - 0.6, j[1])), ((g[0], g[1] - 0.9), (k[0], k[1] + 0.6))]
    for (x0, y0), (x1, y1) in lines:
        L = math.dist((x0, y0), (x1, y1))
        ux, uy = (x1 - x0) / L, (y1 - y0) / L
        nx, ny = -uy, ux
        steps = int(L / FENCE_PITCH) + 1
        for i in range(steps + 1):
            t = min(L, i * FENCE_PITCH)
            cx, cy = x0 + ux * t, y0 + uy * t
            for sgn in (1, -1):
                for off in (FENCE_OFF, FENCE_OFF + 0.3, FENCE_OFF + 0.6):
                    x, y = cx + sgn * nx * off, cy + sgn * ny * off
                    if AR.via_ok(ob, "/GND", x, y, 0.3):
                        ob.vias.append(via(board, "/GND", x, y))
                        n += 1
                        break
    # around each U.FL: two more GND vias on the far side of the GND pads
    for ref in ("J1", "J2"):
        fp = board.FindFootprintByReference(ref)
        for p in fp.Pads():
            if p.GetNetname() != "/GND":
                continue
            px, py = AR.loc(p.GetPosition())
            cx, cy = AR.loc(fp.GetPosition())
            dx, dy = px - cx, py - cy
            d = math.hypot(dx, dy) or 1.0
            for off in (1.0, 1.3, 1.6):
                x, y = px + dx / d * off, py + dy / d * off
                if AR.via_ok(ob, "/GND", x, y, 0.3):
                    ob.vias.append(via(board, "/GND", x, y))
                    n += 1
                    break
    return n


def harness_12v(board):
    j5, j7 = pxy(board, "J5", "1"), pxy(board, "J7", "1")
    r8 = pxy(board, "R8", "1")
    x = 6.55                                   # reserved column (gen_pcb NO_PLACE x 5-8)
    vias5 = [(x, j5[1] - 0.5), (x, j5[1] + 0.5)]
    vias7 = [(x, j7[1] - 0.5), (x, j7[1] + 0.5)]
    top = [(x, G.TOP_BAND - 0.3), (x, G.TOP_BAND - 1.3)]
    for (vx, vy) in vias5 + vias7 + top:
        via(board, "/OBD12", vx, vy, 0.8, 0.4)
    for j, vs in ((j5, vias5), (j7, vias7)):
        track(board, "/OBD12", j, (x, j[1]), 0.6)
        for v in vs:
            track(board, "/OBD12", (x, j[1]), v, 0.8)
    track(board, "/OBD12", top[1], (x, j7[1] + 0.5), 1.0, B)
    track(board, "/OBD12", top[1], top[0], 0.8)
    track(board, "/OBD12", top[1], (r8[0], top[1][1]), 0.8)
    track(board, "/OBD12", (r8[0], top[1][1]), r8, 0.8)


ESCAPE = {   # ref: (via pitch along the side, via distance beyond the pad end)  -- fine-pitch escapes
    "U3": (1.0, 2.6),
    "U30": (0.9, 2.2),
}


def escape_fanout(board, ref, pitch, depth):
    """Fan the signal pins of a fine-pitch part out on F.Cu to one row of vias per side, spread
    to `pitch` (monotonic, so the stubs never cross): every signal then has a via to reach In2/B.Cu
    without fighting its neighbours for the 0.4/0.5 mm-pitch exit. Power, GND, RF and unconnected
    pins are left alone. Returns (vias laid, pins skipped)."""
    fp = board.FindFootprintByReference(ref)
    cx, cy = AR.loc(fp.GetPosition())
    sides = {}
    for p in fp.Pads():
        net = p.GetNetname()
        if (not net or net.startswith("unconnected-") or net == "/GND" or net in AR.POWER
                or net in AR.RF_NETS or net in ("/RP_1V1", "/VDD_SIP")):
            continue
        px, py = AR.loc(p.GetPosition())
        dx, dy = px - cx, py - cy
        if abs(dx) < 1.0 and abs(dy) < 1.0:
            continue
        side = ("x", 1 if dx > 0 else -1) if abs(dx) > abs(dy) else ("y", 1 if dy > 0 else -1)
        sides.setdefault(side, []).append(p)
    ob = AR.Obstacles(board)
    n_via, skipped = 0, []
    for (axis, sgn), pads in sides.items():
        key = (lambda q: AR.loc(q.GetPosition())[1]) if axis == "x" else (lambda q: AR.loc(q.GetPosition())[0])
        pads.sort(key=key)
        lat = [key(q) for q in pads]
        mid = (lat[0] + lat[-1]) / 2
        if ref == "U3" and axis == "y" and sgn < 0:      # top side: keep the vias left of the GNSS line
            mid = lat[-1] - 0.8 - (len(pads) - 1) / 2 * pitch
        for i, p in enumerate(pads):
            px, py = AR.loc(p.GetPosition())
            bb = p.GetBoundingBox()
            half = pcbnew.ToMM(bb.GetWidth() if axis == "x" else bb.GetHeight()) / 2
            t = mid + (i - (len(pads) - 1) / 2) * pitch
            done = False
            for extra in (0.0, 0.4, 0.8):
                d = half + depth + extra
                if axis == "x":
                    end = (px + sgn * half, py)
                    v = (px + sgn * d, t)
                else:
                    end = (px, py + sgn * half)
                    v = (t, py + sgn * d)
                net = p.GetNetname()
                if not AR.via_ok(ob, net, v[0], v[1], 0.3):
                    continue
                if not (AR.seg_ok(ob, net, end, v, 0.15)):
                    continue
                ob.tracks.append(track(board, net, (px, py), end, 0.15))
                ob.tracks.append(track(board, net, end, v, 0.15))
                ob.vias.append(via(board, net, v[0], v[1]))
                n_via += 1
                done = True
                break
            if not done:
                skipped.append(f"{ref}.{p.GetNumber()}")
    return n_via, skipped


def rp2040_core_link(board):
    """RP2040 VREG_VOUT (pin 45) to DVDD (pin 50) under the package body, between the pad row and
    the exposed pad (the pin-45 exit is boxed in by the USB pair outside)."""
    a, b = pxy(board, "U30", "45"), pxy(board, "U30", "50")
    cx, cy = AR.loc(board.FindFootprintByReference("U30").GetPosition())
    sgn = 1 if a[1] < cy else -1                 # toward the body centre
    y = a[1] + sgn * 1.05
    for p, q in ((a, (a[0], y)), ((a[0], y), (b[0], y)), ((b[0], y), b)):
        track(board, "/RP_1V1", p, q, 0.2)


def lock_all(board):
    for t in board.GetTracks():
        t.SetLocked(True)


def main():
    board = pcbnew.LoadBoard(str(PCB))
    for t in list(board.GetTracks()):
        board.Delete(t)
    lte, gnss = rf_lines(board)
    harness_12v(board)
    print(f"RF lines + 12 V backbone laid; fence vias: {fences(board, lte, gnss)}")
    rp2040_core_link(board)
    for ref, (pitch, depth) in ESCAPE.items():
        nv, sk = escape_fanout(board, ref, pitch, depth)
        print(f"escape fan-out {ref}: {nv} vias" + (f"; skipped {', '.join(sk)}" if sk else ""))
    pcbnew.ZONE_FILLER(board).Fill(board.Zones())
    total_open = 0
    for name, nets in GROUPS:
        t0 = time.time()
        log = []
        left = route_nets(board, nets, log, order="short", rrr=False, layer_cost=(1.0, 1.15, 60.0))
        lock_all(board)
        bad = [x for x in log if "NO PATH" in x or "narrower" in x or "needs a look" in x or "not found" in x]
        print(f"{name}: {left} joins open, {time.time() - t0:.0f} s")
        for x in bad:
            print("   ", x)
        total_open += left
    pcbnew.ZONE_FILLER(board).Fill(board.Zones())
    pcbnew.SaveBoard(str(PCB), board)
    print(f"saved {PCB.name}; critical joins left open: {total_open}")


if __name__ == "__main__":
    main()
