"""Stage 2 of the nRF9151-escape finish: run AFTER tools/finish_route.py (which leaves 15 open).

Run with KiCad's own Python (has pcbnew):
    "C:\\Program Files\\KiCad\\10.0\\bin\\python.exe" tools\\finish_route2.py [--fresh]
then tools/check_pcb.py (DRC with schematic parity + SVG exports).

It works on hw/ocean-live-device.kicad_pcb in place:
  1. Freerouting, 3 single-pass rounds (the brief's limit) on the nets that are still open, with
     a WIDER In2.Cu window than finish_route.py: In2 is a routing layer for x >= 35.8 mm (so it may
     cross the In2 3V3_CAN area under the CAN controllers, which then flows round the track), but
     never on the In2 5V0 band/strip, the VDD_SIP island or under the RF line (RF_KEEPOUT); nothing
     on In2 left of x 35.8 (transceivers, CAN pairs, buck loop). In1 stays a solid GND plane.
     By default the rounds are re-imported from autoroute/finish_rs2x<N>.ses (made on 2026-11-17);
     --fresh runs Freerouting again instead.
  2. HAND2: hand-scripted tracks/vias for what could be closed by hand.
  3. Clean-up: through vias only, zero-length segments removed, then (DRC-driven, repeated) every
     dangling via and every track with a free end is deleted, zones refilled, saved, stats printed.
Whatever is still open after this is listed in design-v0.1.md section 8.5 as hand-route items.
"""
import argparse
import json
import subprocess
import sys
from pathlib import Path

import pcbnew

sys.path.insert(0, str(Path(__file__).resolve().parent))
import autoroute as AR  # noqa: E402
import finish_route as FR  # noqa: E402

PCB = AR.PCB
WORK = AR.WORK
CLI = FR.CLI
ROUNDS = ["s2x1", "s2x2", "s2x3"]          # autoroute/finish_r<tag>.ses

# In2 window for these rounds (board-local mm): In2 allowed for x >= IN2_X0 minus these boxes
IN2_X0 = 35.8
IN2_BLOCK = [
    (31.0, 0.0, 47.2, 9.6),                 # In2 5V0 area (left part, over the buck output)
    (46.8, 9.2, 79.3, 14.0),                # In2 5V0 band to U2
    (59.1, 13.6, 61.5, 32.2),               # In2 5V0 strip down to FB1
    (65.5, 28.9, 77.3, 32.5),               # In2 VDD_SIP island
    (75.4, 16.2, AR.BW, 23.5),              # RF_KEEPOUT (no tracks on In2/B.Cu under the 50 ohm line)
]

# hand-scripted copper: ("T", net, layer, width, [(x, y), ...]) | ("V", net, x, y, d, drill)
HAND2 = [
    # 3V3: the pull-up / LED / C21 group (R12, R13, R14, C21, TP5) to U2's 3V3 output. F.Cu is
    # closed by CAN1_SCTL (y 10.21) and the C8/C17 GND pads, so: via on the R14-C21 track, B.Cu
    # down between MEAS_EN (x 68.82) and the C17 GND via, via onto U2's F.Cu 3V3 track (y 12.98)
    ("V", "/3V3", 69.9, 7.98, 0.6, 0.3),
    ("T", "/3V3", "B", 0.3, [(69.9, 7.98), (69.9, 9.6), (69.6, 9.9), (69.6, 13.45)]),
    ("V", "/3V3", 69.6, 13.45, 0.6, 0.3),
    ("T", "/3V3", "F", 0.3, [(69.6, 13.45), (69.6, 12.98)]),
    # 3V3: the D5 clamp / R19 NRESET pull-up / J4 VTref group to the nRF's VDD_GPIO 3V3 via
    # (63.6, 19.75). In2 hop (low current, 0.2 mm) south through the space the removed escape
    # stubs left, east of the escape-via column, round the CAN3_INT/CAN4_INT/NRF_EN vias, to a via
    # at (61.4, 27.6) just east of the In2 5V0 strip (it narrows the strip locally to 59.3-60.9),
    # then F.Cu down past D5.2 to D5.1
    ("T", "/3V3", "In2", 0.2, [(63.6, 19.75), (65.1, 19.75), (65.1, 24.6), (64.3, 25.4), (64.3, 26.3),
                               (63.9, 26.7), (62.3, 26.7), (61.4, 27.6)]),
    ("V", "/3V3", 61.4, 27.6, 0.6, 0.3),
    ("T", "/3V3", "F", 0.2, [(61.4, 27.6), (61.1, 28.3), (61.1, 29.4), (60.65, 29.85), (60.5, 29.85)]),
    # U4 (DNP ADC) corner, after R13/R14 swap places (SWAP): SCL straight down from its via to
    # R14.2, SDA from U4.4 down to R13.2, and U4.5 (3V3) through a via between U4's pad rows and an
    # In2 hop to the 3V3 via (69.9, 7.98) above
    ("T", "/I2C_SCL", "F", 0.15, [(67.74, 4.71), (68.0, 4.97), (68.0, 6.09)]),
    ("T", "/I2C_SDA", "F", 0.15, [(70.14, 3.95), (70.14, 4.5), (69.2, 5.44), (69.2, 6.09)]),
    ("T", "/3V3", "F", 0.2, [(70.14, 3.0), (69.1, 3.0)]),
    ("V", "/3V3", 69.1, 3.0, 0.6, 0.3),
    ("T", "/3V3", "In2", 0.2, [(69.1, 3.0), (69.9, 3.8), (69.9, 7.98)]),
]

# placement swap (board-local mm, rotation): the two 4.7k I2C pull-ups trade places so SCL (U4
# pin 3, left) and SDA (U4 pin 4, right) no longer cross; the old SCL B.Cu loop round U4 goes
SWAP = {"R13": (69.2, 6.6, 90), "R14": (68.0, 6.6, 90)}
# (net, box): copper (locked or not) with an end or via inside the box is deleted before HAND2
DELETE2 = [
    ("/I2C_SDA", (67.9, 3.8, 70.3, 6.2)),     # old SDA diagonal U4.4 -> R13.2
    ("/I2C_SCL", (68.5, 2.4, 72.3, 5.1)),     # old SCL B.Cu loop round U4 and its F.Cu tail
]


def swap_and_delete(board):
    for ref, (x, y, rot) in SWAP.items():
        fp = board.FindFootprintByReference(ref)
        fp.SetPosition(AR.V2(x, y))
        fp.SetOrientationDegrees(rot)
    gone = [t for t in board.GetTracks()
            if any(t.GetNetname() == net and FR.in_box(board, t, box) for net, box in DELETE2)]
    for t in gone:
        board.Delete(t)
    return len(gone)


def add_hand(board):
    print(f"swapped {' / '.join(SWAP)}, deleted {swap_and_delete(board)} old I2C items at U4")
    n = 0
    for item in HAND2:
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


def drc(board, tag):
    tmp = WORK / f"fr2_{tag}.kicad_pcb"
    rep = WORK / f"fr2_{tag}_drc.json"
    pcbnew.ZONE_FILLER(board).Fill(board.Zones())
    pcbnew.SaveBoard(str(tmp), board)
    subprocess.run([str(CLI), "pcb", "drc", "--severity-all", "--format", "json", "-o", str(rep), str(tmp)],
                   capture_output=True, text=True)
    d = json.loads(rep.read_text(encoding="utf-8"))
    for f in (tmp, rep, tmp.with_suffix(".kicad_prl"), tmp.with_suffix(".kicad_pro")):
        f.unlink(missing_ok=True)
    return d


def remove_dangling(board):
    """Delete dangling vias and tracks with a free end, as KiCad's DRC reports them, until none."""
    total = []
    for rnd in range(12):
        d = drc(board, f"dangle{rnd}")
        ids = set()
        for v in d.get("violations", []):
            if v["type"] in ("via_dangling", "track_dangling"):
                ids |= {i["uuid"] for i in v["items"]}
        gone = [t for t in board.GetTracks() if t.m_Uuid.AsString() in ids]
        if not gone:
            break
        for t in gone:
            what = "via" if FR.is_via(t) else "track"
            p = AR.loc(t.GetPosition() if FR.is_via(t) else t.GetStart())
            total.append(f"{what} {t.GetNetname()} ({p[0]:.2f},{p[1]:.2f})")
            board.Delete(t)
    return total


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--fresh", action="store_true", help="run Freerouting instead of re-importing the SES files")
    ap.add_argument("--out", default=str(PCB))
    args = ap.parse_args()
    FR.IN2_X0 = IN2_X0
    FR.IN2_BLOCK = IN2_BLOCK
    board = pcbnew.LoadBoard(str(PCB))
    print(f"through vias: {FR.through_vias(board)} changed; unconnected at start: {FR.unconnected(board)}")
    for tag in ROUNDS:
        keep = FR.open_nets(board) - {"/GND"}
        if not keep:
            break
        print(f"round {tag}: {len(keep)} nets: {' '.join(sorted(keep))}")
        FR.freerouting_round(board, keep, tag, True, not args.fresh)
        print(f"  after round {tag}: {FR.unconnected(board)} unconnected")
    # dangling escape stubs/vias of the nets left open go first: the HAND2 3V3 In2 hop uses the
    # space the CAN4_CS / CAN3_CS escape vias took
    print(f"removed {AR.remove_degenerate(board)} zero-length segments")
    gone = remove_dangling(board)
    print(f"removed {len(gone)} dangling vias/tracks: {gone}")
    print(f"hand-scripted items: {add_hand(board)}; unconnected: {FR.unconnected(board)}")
    print(f"through vias: {FR.through_vias(board)} changed")
    gone = remove_dangling(board)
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
