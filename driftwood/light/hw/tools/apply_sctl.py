"""SCTL rev C on the ROUTED board: CAN1-3_SCTL move from the nRF9151 to each MCP2518FD's GPIO0.

Run with KiCad's own Python (has pcbnew):
    "C:\\Program Files\\KiCad\\10.0\\bin\\python.exe" tools\\apply_sctl.py
then tools/apply_txguard.py (TX-link fields and position-file exclusion, 2026-11-18),
tools/check_pcb.py (DRC with schematic parity), tools/render_copper.py and tools/make_fab.py.

Schematic (tools/gen_schematic.py, 2026-11-18): each CH1-CH3 transceiver silent pin S is driven
through Rn08 (1 k) from its own controller's INT0/GPIO0/XSTBY pin (Un01 pin 9) instead of from the
nRF9151 (U3 pads 69/73/77, P0.10/P0.13/P0.16, now no-connect). Rn07 (10 k to 3V3_CAN) still holds S
high (silent) whenever GPIO0 is an input: MCP2518FD IOCON POR values are PM0 = 1 (GPIO),
TRIS0 = 1 (input), XSTBYEN = 0 (DS20006027A, Register 3-2). CH4 is unchanged (S tied to VIO).
This replaces the ~45 mm CAN1_SCTL / CAN3_SCTL routes from U3 and the never-routed CAN2_SCTL.

The board is not regenerated from gen_pcb.py. This script is repeatable: it always starts from
autoroute/before-sctl.kicad_pcb (made from the current board on the first run; it is copied over
hw/ocean-live-device.kicad_pcb and loaded from there so the real .kicad_pro rules are used) and
  1. sets every pad's net from ocean-live-device.net (tools/apply_pinmap.set_pad_nets): U3.69/73/77
     -> unconnected-(U3-...), U101/U201/U301.9 -> /CANn_SCTL (6 pads), and copies the changed
     Notes fields (R108/R208/R308, U101-U401) onto the footprints for schematic parity,
  2. prunes the copper left on the wrong net (tools/apply_pinmap.prune): the old CAN1_SCTL and
     CAN3_SCTL routes end on U3 pads of another net now, so both are removed completely
     (21 + 36 items, ~126 mm, all unlocked; CAN2_SCTL had no copper),
  3. phase 1: Freerouting, one pass per run (-mp 1), at most MAX_RUNS runs, F.Cu/B.Cu only (In1/In2
     dropped from the DSN), every net outside `keep` fixed, via tools/finish_route.freerouting_round.
     Run 1 keeps the SCTL nets plus NEIGHBOURS (rippable, left unchanged in practice); later runs
     keep the SCTL nets plus whatever is still open. Routes CAN2_SCTL and CAN3_SCTL,
  4. phase 2 (CH1): rips CAN1_CS_C and the CAN_MOSI_C piece under U101 (RIP_*), routes CAN1_SCTL
     alone, then runs on whatever is still open until nothing is (CS_C and MOSI go back below it),
  5. refills the zones and saves hw/ocean-live-device.kicad_pcb.
Every run's session is kept as autoroute/finish_rsctl<run>.ses and re-imported on later runs, so a
rebuild gives the same copper; --fresh runs Freerouting again. Result (2026-11-18): 0 unconnected,
DRC 0 errors, parity clean; nets changed: CAN1/2/3_SCTL, CAN1_CS_C, CAN_MOSI_C. No locked copper
is touched (the script refuses if a locked SCTL item would go; finish_route checks fixed items).
"""
import argparse
import shutil
import sys
from pathlib import Path

import pcbnew

sys.path.insert(0, str(Path(__file__).resolve().parent))
import apply_pinmap as AP  # noqa: E402
import finish_route as FR  # noqa: E402
from netlist_read import read_netlist  # noqa: E402

HW = Path(__file__).resolve().parents[1]
PCB = HW / "ocean-live-device.kicad_pcb"
BACKUP = HW / "autoroute" / "before-sctl.kicad_pcb"
OX, OY = 100.0, 60.0          # board origin (gen_pcb.py); ROUTES are absolute KiCad mm
F, B = pcbnew.F_Cu, pcbnew.B_Cu
LAYER = {"F": F, "B": B}
W = 0.15
VIA = (0.6, 0.3)
SCTL = ("/CAN1_SCTL", "/CAN2_SCTL", "/CAN3_SCTL")
FR_ROUND = "sctl"             # -> autoroute/finish_rsctl<run>.ses

# ("T", net, layer, [(x, y), ...]) polyline, ("V", net, x, y) through via. Absolute mm.
# Hand-placed copper, applied before Freerouting (none needed so far).
ROUTES = []
# Local unlocked nets Freerouting may rip up and re-route to make room (all short, inside one channel
# row: controller CS after its 1 k / 10 k, and SDO up to its 33 R). Never INT, SPI bus or power.
NEIGHBOURS = {f"/CAN{n}_{s}" for n in (1, 2, 3) for s in ("CS_C", "SDO")}
MAX_RUNS = 4
# CH1: U101.9 is boxed in on F by the locked SCK (F.Cu y 74.65 above, pad 10 / via stub to the west)
# and by CAN1_CS_C (y 77.23) and CAN_MOSI_C (y 77.70) running east under pads 10-8. Phase 2 rips
# CAN1_CS_C completely and the CAN_MOSI_C piece from U101.11 to the via (147.0, 78.3), routes
# CAN1_SCTL first, then lets Freerouting put CS_C and MOSI back underneath it.
RIP_NETS = {"/CAN1_CS_C"}
RIP_SEGS = [("/CAN_MOSI_C", (147.0, 78.3), (146.4, 77.7)), ("/CAN_MOSI_C", (146.4, 77.7), (143.2, 77.7)),
            ("/CAN_MOSI_C", (143.2, 77.7), (142.4, 77.323))]
PHASE2 = [("c1", {"/CAN1_SCTL"})]           # then runs on whatever is still open


def mm(v):
    return pcbnew.FromMM(v)


def add_routes(board, routes):
    n = 0
    for it in routes:
        net = board.FindNet(it[1])
        if net is None:
            raise SystemExit(f"net {it[1]} not on the board")
        if it[0] == "V":
            v = pcbnew.PCB_VIA(board)
            v.SetPosition(pcbnew.VECTOR2I(mm(it[2]), mm(it[3])))
            v.SetWidth(mm(VIA[0]))
            v.SetDrill(mm(VIA[1]))
            v.SetViaType(pcbnew.VIATYPE_THROUGH)
            v.SetLayerPair(F, B)
            v.SetNet(net)
            board.Add(v)
            n += 1
            continue
        _, _, layer, pts = it
        for a, b in zip(pts, pts[1:]):
            t = pcbnew.PCB_TRACK(board)
            t.SetStart(pcbnew.VECTOR2I(mm(a[0]), mm(a[1])))
            t.SetEnd(pcbnew.VECTOR2I(mm(b[0]), mm(b[1])))
            t.SetWidth(mm(W))
            t.SetLayer(LAYER[layer])
            t.SetNet(net)
            board.Add(t)
            n += 1
    return n


def near(p, x, y, tol=0.002):
    return abs(pcbnew.ToMM(p.x) - x) <= tol and abs(pcbnew.ToMM(p.y) - y) <= tol


def rip(board):
    gone = []
    for t in list(board.GetTracks()):
        if t.IsLocked():
            continue
        if t.GetNetname() in RIP_NETS:
            gone.append(t)
            continue
        if t.Type() == pcbnew.PCB_VIA_T:
            continue
        for net, a, b in RIP_SEGS:
            if t.GetNetname() == net and ((near(t.GetStart(), *a) and near(t.GetEnd(), *b))
                                          or (near(t.GetStart(), *b) and near(t.GetEnd(), *a))):
                gone.append(t)
    if len(gone) < len(RIP_SEGS):
        raise SystemExit("phase 2: copper to rip not found")
    for t in gone:
        board.Delete(t)
    return len(gone)


def sync_fields(board):
    """Copy changed symbol fields (the Rn08 / Un01 Notes) from the netlist onto the footprints, as
    Update PCB from Schematic would, so schematic parity stays clean."""
    comps, _nets = read_netlist(AP.NET)
    out = []
    for c in comps.values():
        fp = board.FindFootprintByReference(c["ref"])
        if fp is None:
            continue
        for f in fp.GetFields():
            name = f.GetName()
            if name in c["fields"] and name not in ("Reference", "Value", "Footprint") and f.GetText() != c["fields"][name]:
                f.SetText(c["fields"][name])
                out.append(f"{c['ref']}.{name}")
    return out


def sctl_items(board):
    return [t for t in board.GetTracks() if t.GetNetname() in SCTL]


def describe(t):
    r = lambda v: round(pcbnew.ToMM(v), 3)  # noqa: E731
    if t.Type() == pcbnew.PCB_VIA_T:
        return f"{t.GetNetname().lstrip('/')} via ({r(t.GetPosition().x)}, {r(t.GetPosition().y)})"
    return (f"{t.GetNetname().lstrip('/')} {t.GetBoard().GetLayerName(t.GetLayer())} "
            f"({r(t.GetStart().x)}, {r(t.GetStart().y)}) -> ({r(t.GetEnd().x)}, {r(t.GetEnd().y)})")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--fresh", action="store_true", help="run Freerouting again instead of re-importing the saved sessions")
    args = ap.parse_args()
    if not BACKUP.exists():
        shutil.copy2(PCB, BACKUP)
        print(f"backup: {BACKUP}")
    # Load the board under its own name: pcbnew.SaveBoard also writes <name>.kicad_pro from the
    # project the board was loaded with, so loading the backup directly would replace the real
    # design rules and net classes with KiCad defaults.
    shutil.copy2(BACKUP, PCB)
    board = pcbnew.LoadBoard(str(PCB))
    if board.GetDesignSettings().m_TrackMinWidth != pcbnew.FromMM(0.15):
        raise SystemExit("project design rules not loaded (expected min track 0.15 mm)")
    before = {describe(t): t.IsLocked() for t in sctl_items(board)}
    changed, nets = AP.set_pad_nets(board)
    for ref, num, old, new in sorted(changed):
        print(f"  {ref}.{num}: {old} -> {new}")
    print(f"{len(changed)} pads changed net; nets {sorted(nets)}")
    print(f"fields updated: {', '.join(sync_fields(board)) or 'none'}")
    print(f"added {add_routes(board, ROUTES)} tracks/vias")
    gone = AP.prune(board, nets | set(SCTL))
    keep = set(SCTL) | NEIGHBOURS
    for run in range(1, MAX_RUNS + 1):
        ses = FR.WORK / f"finish_r{FR_ROUND}{run}.ses"
        FR.freerouting_round(board, keep, f"{FR_ROUND}{run}", False, ses.exists() and not args.fresh)
        still = FR.open_nets(board)
        print(f"  after run {run}: open nets {sorted(still)}")
        if not still:
            break
        keep = still | set(SCTL)
    if "/CAN1_SCTL" in still:
        print(f"phase 2: ripped {rip(board)} tracks/vias of CAN1_CS_C / CAN_MOSI_C under U101")
        runs = PHASE2 + [(f"c{k}", None) for k in range(2, MAX_RUNS + 1)]
        for tag, keep in runs:
            keep = keep or FR.open_nets(board)
            if not keep:
                break
            ses = FR.WORK / f"finish_r{FR_ROUND}{tag}.ses"
            FR.freerouting_round(board, keep, f"{FR_ROUND}{tag}", False, ses.exists() and not args.fresh)
            still = FR.open_nets(board)
            print(f"  after run {tag} ({', '.join(sorted(keep))}): open nets {sorted(still)}")
    after = {describe(t) for t in sctl_items(board)}
    removed = [d for d in before if d not in after]
    locked = [d for d in removed if before[d]]
    if locked:
        raise SystemExit("refusing: locked copper would be removed: " + "; ".join(locked))
    print(f"removed {len(gone)} old SCTL tracks/vias:")
    for d in removed:
        print("  -", d)
    print("SCTL copper now:")
    for d in sorted(after):
        print("  +" if d not in before else "   ", d)
    pcbnew.ZONE_FILLER(board).Fill(board.Zones())
    pcbnew.SaveBoard(str(PCB), board)
    board.BuildConnectivity()
    print(f"saved {PCB.name}; unconnected {board.GetConnectivity().GetUnconnectedCount(False)}")


if __name__ == "__main__":
    main()
