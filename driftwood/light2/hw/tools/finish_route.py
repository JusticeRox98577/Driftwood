"""Finish the Light 2 routing after route_all.py (+ route_fixups.py) on the board in place.

    python3 tools/finish_route.py [rounds]
1. Unlock the critical power routing (route_critical.py group "power"/"buck switch nodes") and the
   escape fan-outs, so the rip-up-and-reroute of route_fixups.py may move them. The RF lines and
   fences, the 12 V harness backbone, the CAN bus nets, the USB nets and every plane fan-out via
   stay locked.
2. route_fixups.py rounds (DRC-driven: route every unconnected pair, rip up as needed).
3. GND pour islands: one stitching via into every F.Cu / B.Cu / In2 GND fill island that has room
   for one (ties it to In1), then refill.
"""
import sys
from pathlib import Path

import pcbnew

HW = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(HW / "tools"))
import autoroute as AR  # noqa: E402
import route_fixups as RF  # noqa: E402

PCB = HW / "nova-light-2.kicad_pcb"
KEEP_LOCKED = {"/OBD12", "/GND"} | AR.RF_NETS | {f"/CAN{n}_{s}" for n in range(1, 9) for s in "PN"} \
    | {"/USB_D_P", "/USB_D_N", "/USB_RP_P", "/USB_RP_N"}


def unlock(board):
    n = 0
    for t in board.GetTracks():
        if t.IsLocked() and t.GetNetname() not in KEEP_LOCKED:
            # plane fan-out (stub + via into In2) of 5V_CAN / 3V3_CAN stays locked
            if t.GetNetname() in ("/5V_CAN", "/3V3_CAN"):
                continue
            t.SetLocked(False)
            n += 1
    return n


def stitch_islands(board):
    """One GND via per GND fill island on F.Cu / In2 / B.Cu that has none yet."""
    pcbnew.ZONE_FILLER(board).Fill(board.Zones())
    ob = AR.Obstacles(board)
    gnd = board.FindNet("/GND")
    vias = [AR.loc(v.GetPosition()) for v in board.GetTracks() if AR.is_via(v) and v.GetNetname() == "/GND"]
    added = 0
    for z in board.Zones():
        if z.GetIsRuleArea() or z.GetNetname() != "/GND":
            continue
        for lay in (pcbnew.F_Cu, pcbnew.In2_Cu, pcbnew.B_Cu):
            if not z.IsOnLayer(lay):
                continue
            polys = z.GetFilledPolysList(lay)
            for i in range(polys.OutlineCount()):
                o = polys.Outline(i)
                pts = [AR.loc(o.CPoint(j)) for j in range(o.PointCount())]
                xs, ys = [p[0] for p in pts], [p[1] for p in pts]
                one = pcbnew.SHAPE_POLY_SET()
                one.AddOutline(o)
                if any(xs[0] - 1 <= vx <= max(xs) + 1 and min(ys) - 1 <= vy <= max(ys) + 1
                       and one.Contains(AR.V2(vx, vy)) for vx, vy in vias):
                    continue
                done = False
                y = min(ys) + 0.35
                while y < max(ys) - 0.3 and not done:
                    x = min(xs) + 0.35
                    while x < max(xs) - 0.3:
                        if one.Contains(AR.V2(x, y)) and all(one.Contains(AR.V2(x + dx, y + dy))
                                                            for dx, dy in ((0.32, 0), (-0.32, 0), (0, 0.32), (0, -0.32))) \
                                and AR.via_ok(ob, "/GND", x, y, 0.3):
                            v = AR.add_via(board, gnd, x, y, 0.6, 0.3)
                            ob.vias.append(v)
                            vias.append((x, y))
                            added += 1
                            done = True
                            break
                        x += 0.1
                    y += 0.1
    pcbnew.ZONE_FILLER(board).Fill(board.Zones())
    return added


def main():
    rounds = int(sys.argv[1]) if len(sys.argv) > 1 else 3
    board = pcbnew.LoadBoard(str(PCB))
    print(f"unlocked {unlock(board)} critical-power / escape items", flush=True)
    print(f"GND island vias: {stitch_islands(board)}", flush=True)
    pcbnew.SaveBoard(str(PCB), board)
    sys.argv = [sys.argv[0], str(rounds)]
    RF.main()
    board = pcbnew.LoadBoard(str(PCB))
    print(f"GND island vias (after): {stitch_islands(board)}", flush=True)
    AR.fix_vias_and_widths(board)
    pcbnew.SaveBoard(str(PCB), board)
    board.BuildConnectivity()
    print(f"saved; KiCad unconnected now {board.GetConnectivity().GetUnconnectedCount(False)}")


if __name__ == "__main__":
    main()
