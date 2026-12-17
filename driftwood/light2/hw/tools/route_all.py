"""Route everything route_critical.py left open with the 3-layer grid router (no Freerouting).

    python3 tools/route_all.py
1. Plane fanout (autoroute.plane_fanout): a stub + via into In1 GND or the In2 5V_CAN / 3V3_CAN
   island for every pad of those nets that can have one; locked.
2. route_fixups.route_nets on every other net (and the plane nets' off-plane pads): A* on a
   0.05 mm raster over F.Cu, B.Cu and In2.Cu (In2 outside the power islands and RF keep-outs;
   In1 stays a solid GND plane), shortest nets first, rip-up and reroute of unlocked copper.
3. Through vias, zero-length segments and single-layer vias removed, zones refilled, saved.
Freerouting 2.6.0 (Java) was tried first (tools/autoroute.py, kept): it stalled at 68 open
connections on two layers and ~95 on three; this router finishes the board.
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


def stitch(board, pitch=3.0):
    """GND vias on a grid wherever one clears everything: ties the F.Cu / B.Cu / In2 GND pours to
    In1 so no pour fragment is left floating."""
    ob = AR.Obstacles(board)
    n = 0
    y = 1.2
    while y < AR.BH - 1.0:
        x = 1.2 + (0.0 if int(y / pitch) % 2 else pitch / 2)
        while x < AR.BW - 1.0:
            if AR.via_ok(ob, "/GND", x, y, 0.3) and all(math.dist((x, y), f) > 2.0 for f in G.FIDUCIALS):
                v = AR.add_via(board, board.FindNet("/GND"), x, y, 0.6, 0.3)
                ob.vias.append(v)
                n += 1
            x += pitch
        y += pitch
    return n


def main():
    board = pcbnew.LoadBoard(str(PCB))
    old = [t for t in board.GetTracks() if not t.IsLocked()]
    for t in old:
        board.Delete(t)
    fan, rep = AR.plane_fanout(board)
    for t in fan:
        t.SetLocked(True)
    for net, (done, failed) in rep.items():
        print(f"plane fanout {net}: {done} vias, {len(failed)} pads left to the router", flush=True)
    nets = sorted({p.GetNetname() for fp in board.GetFootprints() for p in fp.Pads()
                   if p.GetNetname() and not p.GetNetname().startswith("unconnected-") and p.GetNetname() != "/GND"})
    t0 = time.time()
    log = []
    left = route_nets(board, nets, log, order="short", rrr=True, layer_cost=(1.0, 1.1, 1.25))
    print(f"grid router: {left} joins left open, {time.time() - t0:.0f} s", flush=True)
    for x in log:
        if "NO PATH" in x or "needs a look" in x:
            print("   ", x)
    print(f"GND stitching vias: {stitch(board)}")
    AR.fix_vias_and_widths(board)
    print(f"removed {AR.remove_degenerate(board)} zero-length segments")
    gone = AR.remove_pointless_vias(board)
    print(f"removed {len(gone)} single-layer vias")
    pcbnew.ZONE_FILLER(board).Fill(board.Zones())
    pcbnew.SaveBoard(str(PCB), board)
    board.BuildConnectivity()
    print(f"saved; KiCad unconnected now {board.GetConnectivity().GetUnconnectedCount(False)}")


if __name__ == "__main__":
    main()
