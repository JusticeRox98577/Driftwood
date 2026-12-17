"""nRF9151 GPIO map rev B on the ROUTED board (run after tools/finish_route2.py).

Run with KiCad's own Python (has pcbnew):
    "C:\\Program Files\\KiCad\\10.0\\bin\\python.exe" tools\\apply_pinmap.py
then tools/finish_route3.py (In2 / FB1 changes and routing of what this opens).

The schematic (tools/gen_schematic.py, nrf_pins) moved most nRF9151 GPIO signals to the side of
U3 that faces where they go (owner decision 2026-11-17, "Reassign pins"). gen_pcb.py still builds
the board with the rev A map (U3_LEGACY below) so that route_critical.py -> autoroute.py ->
finish_route.py -> finish_route2.py reproduce the routed board they were tuned on; this script then:
  1. backs the board up to autoroute/before-pins.kicad_pcb (once; an existing backup is kept),
  2. sets every pad's net from ocean-live-device.net (only U3 pads change: the nets themselves keep
     their names), creating the unconnected-(U3-...) nets of the freed pins,
  3. deletes the copper that now sits on the wrong net: every track or via of a net that changed
     pins and that no longer joins two pads of its own net is pruned back to the last pad, so the
     old escape stubs and the old routes to the moved pins go, and pad-to-pad copper that still
     serves the net (R9-Q3 MEAS_EN, the VBAT_SENSE divider column, U4-R13/R14) stays.
"""
import math
import shutil
import sys
from pathlib import Path

import pcbnew

sys.path.insert(0, str(Path(__file__).resolve().parent))
from netlist_read import read_netlist  # noqa: E402

HW = Path(__file__).resolve().parents[1]
PCB = HW / "ocean-live-device.kicad_pcb"
NET = HW / "ocean-live-device.net"
BACKUP = HW / "autoroute" / "before-pins.kicad_pcb"

# rev A map (2026-11-16) -> used by gen_pcb.py for the legacy routing stages. pad: net
U3_LEGACY = {
    "73": "/VBAT_SENSE", "56": "/MEAS_EN", "57": "/CAN_PWR_EN", "58": "/LED_N", "61": "/CAN_SCK",
    "62": "/CAN_MOSI", "63": "/CAN_MISO", "64": "/CAN1_CS", "67": "/CAN1_INT", "68": "/SIM_DET",
    "69": "/I2C_SDA", "70": "/I2C_SCL", "72": "/CAN2_CS", "74": "/CAN2_INT", "75": "/CAN3_CS",
    "77": "/CAN3_INT", "78": "/CAN4_CS", "79": "/CAN4_INT", "80": "/FLASH_CS", "44": "/CAN1_SCTL",
    "45": "/CAN2_SCTL", "47": "/CAN3_SCTL",
}
# pads that are GPIO in rev B but not connected in rev A get these no-connect names in the legacy
# board (KiCad's own naming of an unconnected symbol pin)
U3_PIN_NAME = {"2": "AIN7{slash}P0.20", "5": "TRACECLK{slash}P0.21", "6": "TRACEDATA0{slash}P0.22",
               "8": "TRACEDATA1{slash}P0.23", "11": "TRACEDATA2{slash}P0.24", "12": "TRACEDATA3{slash}P0.25",
               "44": "P0.26", "45": "P0.27", "47": "P0.28", "48": "P0.29", "49": "P0.30", "50": "P0.31",
               "56": "P0.00", "57": "P0.01", "58": "P0.02", "59": "P0.03", "61": "P0.04", "62": "P0.05",
               "63": "P0.06", "64": "P0.07", "67": "P0.08", "68": "P0.09", "69": "P0.10", "70": "P0.11",
               "72": "P0.12", "73": "AIN0{slash}P0.13", "74": "AIN1{slash}P0.14", "75": "AIN2{slash}P0.15",
               "77": "AIN3{slash}P0.16", "78": "AIN4{slash}P0.17", "79": "AIN5{slash}P0.18",
               "80": "AIN6{slash}P0.19"}


def legacy_net(pad, rev_b_net):
    """Net of U3 pad `pad` in the rev A map (gen_pcb.py legacy stage)."""
    if pad in U3_LEGACY:
        return U3_LEGACY[pad]
    if pad in U3_PIN_NAME and not rev_b_net.startswith("unconnected-"):
        return f"unconnected-(U3-{U3_PIN_NAME[pad]}-Pad{pad})"
    return rev_b_net


def is_via(t):
    return t.Type() == pcbnew.PCB_VIA_T


def set_pad_nets(board):
    _comps, nets = read_netlist(NET)
    want = {(r, p): n["name"] for n in nets for r, p in n["nodes"]}
    changed, moved_nets = [], set()
    for fp in board.GetFootprints():
        ref = fp.GetReference()
        for pad in fp.Pads():
            key = (ref, pad.GetNumber())
            if key not in want:
                continue
            new = want[key]
            old = pad.GetNetname()
            if old == new:
                continue
            ni = board.FindNet(new)
            if ni is None:
                ni = pcbnew.NETINFO_ITEM(board, new)
                board.Add(ni)
            pad.SetNet(ni)
            changed.append((ref, pad.GetNumber(), old, new))
            moved_nets |= {old, new}
    return changed, {n for n in moved_nets if not n.startswith("unconnected-")}


def touches(a, b):
    """True if copper items a and b (track/via/pad of one net) touch."""
    if isinstance(b, pcbnew.PAD):
        a, b = b, a
    if isinstance(a, pcbnew.PAD):
        if is_via(b):
            return a.HitTest(b.GetPosition(), b.GetWidth(pcbnew.F_Cu) // 2)
        return a.IsOnLayer(b.GetLayer()) and any(a.HitTest(e, 0) for e in (b.GetStart(), b.GetEnd()))
    if is_via(a) and is_via(b):
        return False
    if is_via(b):
        a, b = b, a
    if is_via(a):
        pos, r = a.GetPosition(), a.GetWidth(pcbnew.F_Cu) // 2
        return any(math.hypot(e.x - pos.x, e.y - pos.y) <= r for e in (b.GetStart(), b.GetEnd())) or b.HitTest(pos, 0)
    if a.GetLayer() != b.GetLayer():
        return False
    return any(b.HitTest(e, 0) for e in (a.GetStart(), a.GetEnd())) or any(a.HitTest(e, 0) for e in (b.GetStart(), b.GetEnd()))


def free_end(t, others):
    """A track end that touches nothing else of its net (pad, via or track on its layer)."""
    for e in (t.GetStart(), t.GetEnd()):
        hit = False
        for o in others:
            if o is t:
                continue
            if isinstance(o, pcbnew.PAD):
                hit = o.IsOnLayer(t.GetLayer()) and o.HitTest(e, 0)
            elif is_via(o):
                hit = math.hypot(o.GetPosition().x - e.x, o.GetPosition().y - e.y) <= o.GetWidth(pcbnew.F_Cu) // 2
            else:
                hit = o.GetLayer() == t.GetLayer() and (o.HitTest(e, 0))
            if hit:
                break
        if not hit:
            return True
    return False


def prune(board, nets):
    """Delete tracks/vias of `nets` that are dead ends: an item touching at most one other item of
    its net, or a track with a free end. Repeated until nothing changes, so a route whose pad
    changed net is eaten back to the last pad of its own net. Pads are never removed."""
    pads = {}
    for fp in board.GetFootprints():
        for p in fp.Pads():
            if p.GetNetname() in nets:
                pads.setdefault(p.GetNetname(), []).append(p)
    gone_total = []
    while True:
        gone = []
        for net in nets:
            items = [t for t in board.GetTracks() if t.GetNetname() == net]
            allc = items + pads.get(net, [])
            for t in items:
                deg = sum(1 for o in allc if o is not t and touches(t, o))
                if deg <= 1 or (not is_via(t) and free_end(t, allc)):
                    gone.append(t)
        if not gone:
            # whole islands of copper that reach fewer than two pads of their net (a stub from a
            # pad to a via and back, say) go as well
            for net in nets:
                items = [t for t in board.GetTracks() if t.GetNetname() == net]
                comp = {id(t): {id(t)} for t in items}
                for i, a in enumerate(items):
                    for b in items[i + 1:]:
                        if comp[id(a)] is not comp[id(b)] and touches(a, b):
                            merged = comp[id(a)] | comp[id(b)]
                            for k in merged:
                                comp[k] = merged
                seen = set()
                for t in items:
                    c = comp[id(t)]
                    if id(c) in seen:
                        continue
                    seen.add(id(c))
                    members = [o for o in items if id(o) in c]
                    npads = sum(1 for pd in pads.get(net, []) if any(touches(pd, o) for o in members))
                    if npads < 2:
                        gone += members
        if not gone:
            return gone_total
        for t in gone:
            gone_total.append(t.GetNetname())
            board.Delete(t)


def main():
    if not BACKUP.exists():
        shutil.copy2(PCB, BACKUP)
        print(f"backup: {BACKUP}")
    board = pcbnew.LoadBoard(str(PCB))
    changed, nets = set_pad_nets(board)
    for ref, num, old, new in sorted(changed, key=lambda c: (c[0], int(c[1]) if c[1].isdigit() else 0)):
        print(f"  {ref}.{num}: {old} -> {new}")
    print(f"{len(changed)} pads changed net; {len(nets)} signal nets affected")
    gone = prune(board, nets)
    per = {}
    for n in gone:
        per[n] = per.get(n, 0) + 1
    print(f"deleted {len(gone)} tracks/vias left on the wrong net or dangling: "
          + ", ".join(f"{n.lstrip('/')} {c}" for n, c in sorted(per.items())))
    pcbnew.ZONE_FILLER(board).Fill(board.Zones())
    pcbnew.SaveBoard(str(PCB), board)
    board.BuildConnectivity()
    print(f"saved {PCB.name}; unconnected {board.GetConnectivity().GetUnconnectedCount(False)}")


if __name__ == "__main__":
    main()
