"""Stage 3 of the nRF9151 escape: route the board after the GPIO map rev B (tools/apply_pinmap.py).

Run with KiCad's own Python (has pcbnew):
    "C:\\Program Files\\KiCad\\10.0\\bin\\python.exe" tools\\finish_route3.py [--fresh] [--passes N]
then tools/check_pcb.py (DRC with schematic parity + SVG exports) and tools/render_copper.py.

It works on hw/ocean-live-device.kicad_pcb in place:
  1. In2.Cu 5V0 (frees U3's left and top sides for In2 hops):
     - the 2.0 mm In2 strip down to FB1 (x 59.3-61.3, y 13.8-32.0) is removed. FB1 / C10 are fed
       instead by a 0.9 mm B.Cu track down x 63.4 (between the divider column and U3's left pads)
       from a 0.8/0.4 via in the band at (63.4, 10.0) to a 0.8/0.4 via at (63.4, 28.6), then
       0.6 mm F.Cu to FB1.1. 0.9 mm x 35 um outer copper = 0.032 mm2, the strip was 2.0 mm x
       15.2 um = 0.030 mm2; the old strip also reached FB1 through one 0.8/0.4 via and 0.5 mm
       F.Cu, which stay the narrowest parts (FB1.1 - C10.1 tie, unchanged).
     - the band (y 9.4-13.8) gets a gap at x 63.9-67.7 so In2 hops from U3's top side can pass
       north; the two band parts are bridged by a 0.9 mm B.Cu track from the (63.4, 10.0) via to
       a 0.8/0.4 via at (68.2, 10.7) in the right part (U2 / C11 side).
     In1 stays a solid GND plane; the RF line and its keepout, the buck loop and the CAN pairs are
     not touched.
  2. CAN4_INT is ripped (its B.Cu jog sat where the new 5V0 feed runs) and re-routed.
  3. Freerouting, at most 3 runs of up to N passes each, on every net that is still open. In2 is a
     routing layer only for x >= IN2_X0 and outside IN2_BLOCK (both 5V0 band parts, the buck 5V0
     area, the VDD_SIP island, the RF keepout). The runs are saved as autoroute/finish_rp<N>.ses
     and re-imported by default; --fresh runs Freerouting again.
  4. HAND3: hand-scripted copper for whatever the runs leave open.
  5. Clean-up: through vias only, zero-length segments, dangling vias / free-ended tracks (DRC
     driven, repeated), zones refilled, saved, stats printed.
"""
import argparse
import re
import subprocess
import sys
import time
from pathlib import Path

import pcbnew

sys.path.insert(0, str(Path(__file__).resolve().parent))
import autoroute as AR  # noqa: E402
import finish_route as FR  # noqa: E402
import finish_route2 as FR2  # noqa: E402

PCB = AR.PCB
WORK = AR.WORK
F, B, IN2 = pcbnew.F_Cu, pcbnew.B_Cu, pcbnew.In2_Cu
ROUNDS = ["p1", "p2", "p3"]

# In2 5V0 zones (board-local mm): left = buck area + band up to the gap; right = band past the gap
ZONE_5V0_LEFT = [(31.0, 0.5), (47.0, 0.5), (47.0, 9.4), (63.9, 9.4), (63.9, 13.8), (31.0, 13.8)]
ZONE_5V0_RIGHT = [(67.7, 9.4), (79.0, 9.4), (79.0, 13.8), (67.7, 13.8)]

FEED = [
    ("V", "/5V0", 63.4, 10.0, 0.8, 0.4),
    ("T", "/5V0", "B", 0.9, [(63.4, 10.0), (63.4, 18.2), (62.6, 19.0), (62.6, 25.6), (60.25, 30.85)]),  # to the old 0.8/0.4 via
    ("T", "/5V0", "B", 0.9, [(63.4, 10.0), (68.65, 10.95)]),                # band bridge
    ("V", "/5V0", 68.65, 10.95, 0.8, 0.4),
    # the D5 / R19 / J4 3V3 group: its In2 link from VDD_GPIO now ends on the group's own via
    # (59.55, 29.5) instead of a via at (61.4, 27.6) + F.Cu to D5.1, which sat on the feed's path
    ("T", "/3V3", "In2", 0.2, [(61.4, 27.6), (59.55, 29.5)]),
]
# (net, kind, coords) removed before FEED goes in: the 3V3 via (61.4, 27.6) and its F.Cu to D5.1
DELETE3 = [("/3V3", "V", (61.4, 27.6)),
           ("/3V3", "T", ((61.4, 27.6), (61.1, 28.3))), ("/3V3", "T", ((61.1, 28.3), (61.1, 29.4))),
           ("/3V3", "T", ((61.1, 29.4), (60.65, 29.85))), ("/3V3", "T", ((60.65, 29.85), (60.5, 29.85)))]
RIP_NETS = ["/CAN4_INT"]

IN2_X0 = 50.0
IN2_BLOCK = [
    (31.0, 0.0, 47.2, 9.6),                 # In2 5V0 area over the buck output
    (46.8, 9.2, 64.1, 14.0),                # In2 5V0 band, left part
    (67.5, 9.2, 79.3, 14.0),                # In2 5V0 band, right part
    (65.5, 28.9, 77.3, 32.5),               # In2 VDD_SIP island
    (75.4, 16.2, AR.BW, 23.5),              # RF_KEEPOUT
]

# hand-scripted copper after the router runs: ("T", net, layer, width, [(x, y), ...]) |
# ("V", net, x, y, d, drill)
HAND3 = [
    # 3V3 to VDD_GPIO: the via moves from (68.2, 14.35) up the F.Cu diagonal to (68.75, 13.8) and the
    # B.Cu feed runs round the top-left corner of U3 at y 15.6 instead of diagonally across it, so
    # the top-side pins get via room above them
    ("V", "/3V3", 68.75, 13.8, 0.6, 0.3),
    ("T", "/3V3", "F", 0.4, [(68.75, 13.8), (69.57, 12.98)]),
    ("T", "/3V3", "B", 0.3, [(68.75, 13.8), (68.75, 15.6), (65.9, 15.6), (65.9, 16.4), (64.75, 17.55), (64.75, 19.2)]),
    # CAN_PWR_EN (pin 59): up to a via, In2 north through the band gap, west above the band at
    # y 7.4, via up beside R16
    ("T", "/CAN_PWR_EN", "F", 0.15, [(66.75, 16.38), (66.75, 14.8)]),
    ("V", "/CAN_PWR_EN", 66.75, 14.8, 0.6, 0.3),
    ("T", "/CAN_PWR_EN", "In2", 0.15, [(66.75, 14.8), (64.6, 12.65), (64.6, 8.2), (63.4, 7.4), (54.4, 7.4),
                                       (53.15, 8.65), (53.15, 9.05)]),
    ("V", "/CAN_PWR_EN", 53.15, 9.05, 0.6, 0.3),
    ("T", "/CAN_PWR_EN", "F", 0.15, [(53.15, 9.05), (53.3, 8.11)]),
    # MEAS_EN (pin 58): F.Cu only, up the gap between U15's right pads and the 3V3 via, round R14
    # to R9.1
    ("T", "/MEAS_EN", "F", 0.15, [(67.25, 16.38), (67.25, 15.35), (67.9, 14.7), (67.9, 8.4), (67.4, 7.9),
                                  (66.45, 7.9), (65.8, 7.25)]),
]
# (net, kind, coords) removed before HAND3: the old 3V3 via (68.2, 14.35) and its F/B.Cu tracks;
# (net, None, box) removes every item of the net lying wholly inside the box
DEL_H3 = [("/3V3", "V", (68.2, 14.35)),
          ("/3V3", "T", ((68.2, 14.35), (69.57, 12.98))), ("/3V3", "T", ((68.2, 14.35), (64.75, 17.8))),
          ("/3V3", "T", ((64.75, 17.8), (64.75, 19.2))),
          # VBAT_SENSE branch to the DNP ADC U4 (In2 up x 66.0 under U3's left pads): it walled off
          # the band gap; U4.1 is left for later (only needed if U4 is fitted)
          ("/VBAT_SENSE", None, (65.5, 0.0, 68.5, 26.2))]



def near(p, q):
    return abs(p[0] - q[0]) < 0.03 and abs(p[1] - q[1]) < 0.03


def delete_items(board, spec):
    gone = []
    for t in board.GetTracks():
        for net, kind, c in spec:
            if t.GetNetname() != net:
                continue
            if kind is None:
                pts = [AR.loc(t.GetPosition())] if FR.is_via(t) else [AR.loc(t.GetStart()), AR.loc(t.GetEnd())]
                if all(AR.in_box(p, c) for p in pts):
                    gone.append(t)
                    break
            elif kind == "V" and FR.is_via(t) and near(AR.loc(t.GetPosition()), c):
                gone.append(t)
                break
            elif kind == "T" and not FR.is_via(t):
                ends = (AR.loc(t.GetStart()), AR.loc(t.GetEnd()))
                if (near(ends[0], c[0]) and near(ends[1], c[1])) or (near(ends[0], c[1]) and near(ends[1], c[0])):
                    gone.append(t)
                    break
    for t in gone:
        board.Delete(t)
    return len(gone)


def add_items(board, items):
    n = 0
    for item in items:
        if item[0] == "T":
            _, net, lay, w, pts = item
            ni = board.FindNet(net)
            for a, b in zip(pts, pts[1:]):
                AR.add_track(board, ni, a, b, w, FR.LAYER[lay]).SetLocked(True)
                n += 1
        else:
            _, net, x, y, d, drill = item
            AR.add_via(board, board.FindNet(net), x, y, d, drill).SetLocked(True)
            n += 1
    return n


def set_outline(zone, pts):
    ol = zone.Outline()
    ol.RemoveAllContours()
    ol.NewOutline()
    for x, y in pts:
        ol.Append(AR.V2(x, y))


def in2_5v0(board):
    left = [z for z in board.Zones() if z.GetZoneName() == "5V0_In2"]
    if not left:
        raise SystemExit("5V0_In2 zone not found")
    z = left[0]
    if any(z2.GetZoneName() == "5V0_In2_R" for z2 in board.Zones()):
        return "already done"
    set_outline(z, ZONE_5V0_LEFT)
    r = z.Duplicate(False)
    if not isinstance(r, pcbnew.ZONE):
        r = pcbnew.Cast_to_ZONE(r)
    r.SetZoneName("5V0_In2_R")
    set_outline(r, ZONE_5V0_RIGHT)
    board.Add(r)
    def near(p, q):
        return abs(p[0] - q[0]) < 0.03 and abs(p[1] - q[1]) < 0.03
    gone = []
    for t in board.GetTracks():
        for net, kind, c in DELETE3:
            if t.GetNetname() != net:
                continue
            if kind == "V" and FR.is_via(t) and near(AR.loc(t.GetPosition()), c):
                gone.append(t)
            elif kind == "T" and not FR.is_via(t):
                ends = (AR.loc(t.GetStart()), AR.loc(t.GetEnd()))
                if (near(ends[0], c[0]) and near(ends[1], c[1])) or (near(ends[0], c[1]) and near(ends[1], c[0])):
                    gone.append(t)
    for t in gone:
        board.Delete(t)
    rip = [t for t in board.GetTracks() if t.GetNetname() in RIP_NETS]
    for t in rip:
        board.Delete(t)
    n = add_items(board, FEED)
    return f"strip removed, band gap x 63.9-67.7, {len(gone)} old 3V3 items, {len(rip)} {RIP_NETS} items ripped, {n} feed items"


def run_freerouting(passes):
    def run(dsn, ses, log, ignored=(), fanout=False):
        cmd = [str(AR.FREEROUTING), "-de", str(dsn), "-do", str(ses), "-mp", str(passes), *AR.FR_FLAGS,
               "--router.autorouter.ignore_net_classes=" + ",".join(AR.IGNORED_CLASSES + list(ignored))]
        t0 = time.time()
        if ses.exists():
            ses.unlink()
        with open(log, "w", encoding="utf-8") as lf:
            try:
                subprocess.run(cmd, stdout=lf, stderr=subprocess.STDOUT, cwd=str(WORK), timeout=900)
            except subprocess.TimeoutExpired:
                pass
        txt = log.read_text(encoding="utf-8", errors="replace")
        m = re.findall(r"\((\d+) unrouted and (\d+) violations\)", txt)
        if "Exception" in txt or not ses.exists():
            raise SystemExit(f"Freerouting failed, see {log}")
        return time.time() - t0, (m[-1] if m else None)
    return run


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--fresh", action="store_true", help="run Freerouting instead of re-importing the SES files")
    ap.add_argument("--passes", type=int, default=1,
                    help="passes per run; Freerouting 2.5.0 hangs in its board-history serializer after pass 1 when > 1")
    ap.add_argument("--rounds", type=int, default=3)
    ap.add_argument("--stage", choices=["prep", "route", "all"], default="all")
    ap.add_argument("--out", default=str(PCB))
    args = ap.parse_args()
    FR.IN2_X0 = IN2_X0
    FR.IN2_BLOCK = IN2_BLOCK
    AR.run_freerouting = run_freerouting(args.passes)
    board = pcbnew.LoadBoard(str(PCB))
    if args.stage in ("prep", "all"):
        print("In2/FB1:", in2_5v0(board))
        print(f"unconnected after prep: {FR.unconnected(board)}")
    if args.stage in ("route", "all"):
        for tag in ROUNDS[:args.rounds]:
            keep = FR.open_nets(board) - {"/GND"}
            if not keep:
                break
            print(f"round {tag}: {len(keep)} nets: {' '.join(sorted(keep))}")
            FR.freerouting_round(board, keep, tag, True, not args.fresh)
            print(f"  after round {tag}: {FR.unconnected(board)} unconnected")
        print(f"removed {AR.remove_degenerate(board)} zero-length segments")
        gone = FR2.remove_dangling(board)
        print(f"removed {len(gone)} dangling vias/tracks: {gone}")
        print(f"deleted {delete_items(board, DEL_H3)} items for HAND3")
        print(f"hand-scripted items: {add_items(board, HAND3)}")
        print(f"through vias: {FR.through_vias(board)} changed")
        gone = FR2.remove_dangling(board)
        print(f"removed {len(gone)} dangling vias/tracks: {gone}")
        for i in AR.audit(board):
            print("  AUDIT:", i)
    pcbnew.ZONE_FILLER(board).Fill(board.Zones())
    pcbnew.SaveBoard(args.out, board)
    board.BuildConnectivity()
    print(f"saved {args.out}; unconnected {board.GetConnectivity().GetUnconnectedCount(False)}")
    print("stats:", AR.stats(board))


if __name__ == "__main__":
    main()
