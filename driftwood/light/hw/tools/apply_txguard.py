"""TX-link guard on the ROUTED board (review 2026-11-18): R105/R205/R305 can never reach JLC.

Run with KiCad's own Python (has pcbnew), after tools/gen_schematic.py + netlist export, and
again after any rerun of tools/apply_sctl.py (which starts from an older backup):
    "C:\\Program Files\\KiCad\\10.0\\bin\\python.exe" tools\\apply_txguard.py

The CH1-CH3 TX-enable 0 R links are DNP. The schematic now gives them no MPN, Manufacturer or
LCSC (the TX-build part is named only in Notes), so a BOM tool that ignores DNP still has nothing
JLC can match. This script, idempotently:
  1. copies those fields (MPN, Manufacturer, LCSC, Notes) from ocean-live-device.net onto the
     footprints, as Update PCB from Schematic would, so schematic parity stays clean,
  2. sets "Exclude from position files" on the three footprints (no schematic counterpart, so no
     parity change); "Exclude from BOM" is left as the schematic has it (in BOM, marked DNP),
  3. checks they are DNP and that no pad has paste, and refuses to save otherwise.
No copper is touched.
"""
import sys
from pathlib import Path

import pcbnew

sys.path.insert(0, str(Path(__file__).resolve().parent))
from netlist_read import read_netlist  # noqa: E402

HW = Path(__file__).resolve().parents[1]
PCB = HW / "ocean-live-device.kicad_pcb"
NET = HW / "ocean-live-device.net"
LINKS = ("R105", "R205", "R305")
FIELDS = ("MPN", "Manufacturer", "LCSC", "Notes")


def main():
    # Loaded under its own name so SaveBoard keeps the real .kicad_pro (0.15 mm rules).
    board = pcbnew.LoadBoard(str(PCB))
    if board.GetDesignSettings().m_TrackMinWidth != pcbnew.FromMM(0.15):
        raise SystemExit("project design rules not loaded (expected min track 0.15 mm)")
    comps, _nets = read_netlist(NET)
    changed = []
    for ref in LINKS:
        fp = board.FindFootprintByReference(ref)
        c = comps.get(ref)
        if fp is None or c is None:
            raise SystemExit(f"{ref} missing on the board or in the netlist")
        if not fp.IsDNP():
            raise SystemExit(f"{ref} is not DNP on the board")
        for p in fp.Pads():
            if p.IsOnLayer(pcbnew.F_Paste) or p.IsOnLayer(pcbnew.B_Paste):
                raise SystemExit(f"{ref} pad {p.GetNumber()} has paste")
        for name in FIELDS:
            want = c["fields"].get(name, "")
            f = fp.GetField(name)
            if f is None:
                raise SystemExit(f"{ref} has no {name} field")
            if f.GetText() != want:
                f.SetText(want)
                changed.append(f"{ref}.{name}")
        if c["fields"].get("LCSC", "") or c["fields"].get("MPN", ""):
            raise SystemExit(f"{ref} still has an LCSC/MPN in the schematic")
        if not fp.IsExcludedFromPosFiles():
            fp.SetExcludedFromPosFiles(True)
            changed.append(f"{ref}.exclude_from_pos_files")
    if changed:
        pcbnew.SaveBoard(str(PCB), board)
    print(f"changed: {', '.join(changed) or 'nothing'}")


if __name__ == "__main__":
    main()
