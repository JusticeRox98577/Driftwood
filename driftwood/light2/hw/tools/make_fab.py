"""Write the JLCPCB order set for the routed board into hw/fab/.

Run with any Python 3 (calls kicad-cli from PATH, or the one KICAD_CLI names; close the board in KiCad first):
    python3 light2/hw/tools/make_fab.py            # refuses unless DRC/ERC are clean
    python3 light2/hw/tools/make_fab.py --draft    # writes hw/fab/DRAFT-not-for-order/ whatever DRC says

Gate (all must hold, else no order set is written):
  * ERC (--severity-all): 0 errors.
  * DRC (--schematic-parity --severity-all --refill-zones): 0 errors, 0 unconnected, 0 parity.
Outputs (README.md in the folder is written by hand and left alone):
  gerbers/                              Gerbers (Protel names, X2, mask subtracted from silk) and
                                        Excellon drill (PTH/NPTH separate, mm, absolute) + maps
  nova-light-2-gerbers-drill.zip        the same files, the upload for JLCPCB
  cpl_kicad.csv                         kicad-cli position file, top, mm, --exclude-dnp
  bom_jlcpcb.csv / cpl_jlcpcb.csv       tools/make_bom.py output (fitted parts with an LCSC code)
                                        through kicad-happy translate_bom_pnp.py
  parts_not_placed_by_jlc.csv           fitted parts without an LCSC code
Guards (DESIGN.md 12.4): the export fails if a DNP part or anything that looks like a CAN termination (a
resistor on a CANn_P / CANn_N net, or of 120 or 60 ohm) reaches the JLC BOM or either CPL, or if any BOM
designator is missing from the CPL.
"""
import argparse
import csv
import json
import os
import re
import shutil
import subprocess
import sys
import tempfile
import zipfile
from pathlib import Path

from netlist_read import read_netlist

HW = Path(__file__).resolve().parents[1]
CLI = os.environ.get("KICAD_CLI", "kicad-cli")   # KiCad 10
TRANSLATE = Path(os.environ.get("KICAD_HAPPY", "kicad-happy")) / "skills/bom/scripts/translate_bom_pnp.py"
PCB = HW / "nova-light-2.kicad_pcb"
SCH = HW / "nova-light-2.kicad_sch"
REPORTS = HW / "reports"
ZIP = "nova-light-2-gerbers-drill.zip"
LAYERS = "F.Cu,In1.Cu,In2.Cu,B.Cu,F.Paste,B.Paste,F.Silkscreen,B.Silkscreen,F.Mask,B.Mask,Edge.Cuts"
GENERATED = ("gerbers", ZIP, "cpl_kicad.csv", "bom_jlcpcb.csv",
             "cpl_jlcpcb.csv", "parts_not_placed_by_jlc.csv")
# Why each fitted part without an LCSC code is not placed by JLC, and what to do instead.
NOT_PLACED = {
    "U3": ("nRF9151 not stocked at LCSC (NRF9151-LACA-R7)",
           "JLC Global Sourcing or consign (DigiKey / UK-IE distributor); X-ray after reflow"),
    "J4": ("Tag-Connect footprint: pads only, no part", "none (cable plugs in)"),
    "TP": ("bare test pad, no part", "none (copper only)"),
}


def cli(*args):
    r = subprocess.run([CLI, *args], capture_output=True, text=True)
    if r.returncode != 0:
        sys.exit(f"kicad-cli {' '.join(args[:3])} failed:\n{r.stdout}\n{r.stderr}")
    return r.stdout


def expand(designators):
    out = []
    for part in designators.split(","):
        part = part.strip()
        if not part:
            continue
        if "-" in part:
            a, b = part.split("-")
            pre = a.rstrip("0123456789")
            out += [f"{pre}{i}" for i in range(int(a[len(pre):]), int(b[len(pre):]) + 1)]
        else:
            out.append(part)
    return out


def is_termination(value):
    """120 or 60 ohm in any usual spelling: 120, 120R, 121R 1%, 60.4R 0.25W"""
    m = re.match(r"(\d+(?:\.\d+)?)\s*(?:R|ohm|Ω)?(?![\w.])", value.strip(), re.I)
    return bool(m) and (114 <= float(m.group(1)) <= 126 or 57 <= float(m.group(1)) <= 63)


def forbidden(comps, nets):
    """refs that must not be ordered -> why"""
    bad = {r: "DNP" for r, c in comps.items() if c["dnp"]}
    for n in nets:
        if re.fullmatch(r"/?CAN\d+_[PN]", n["name"]):
            bad.update({r: f"resistor on {n['name']}" for r, _ in n["nodes"] if re.fullmatch(r"RN?\d+", r)})
    bad.update({r: f"termination value {c['value']}" for r, c in comps.items()
                if re.fullmatch(r"RN?\d+", r) and is_termination(c["value"])})
    return bad


def gate():
    cli("sch", "erc", "--severity-all", "--format", "json", "-o", str(REPORTS / "erc.json"), str(SCH))
    erc = json.loads((REPORTS / "erc.json").read_text(encoding="utf-8"))
    erc_err = sum(1 for s in erc.get("sheets", []) for v in s.get("violations", []) if v.get("severity") == "error")
    erc_all = sum(len(s.get("violations", [])) for s in erc.get("sheets", []))
    cli("pcb", "drc", "--schematic-parity", "--severity-all", "--refill-zones", "--format", "json",
        "-o", str(REPORTS / "drc.json"), str(PCB))
    drc = json.loads((REPORTS / "drc.json").read_text(encoding="utf-8"))
    errors = sum(1 for v in drc["violations"] if v["severity"] == "error")
    warnings = sum(1 for v in drc["violations"] if v["severity"] == "warning")
    unconnected = len(drc["unconnected_items"])
    parity = len(drc["schematic_parity"])
    print(f"ERC: {erc_err} errors, {erc_all} violations in all")
    print(f"DRC: {errors} errors, {warnings} warnings, {unconnected} unconnected, {parity} parity")
    return erc_err == 0 and errors == 0 and unconnected == 0 and parity == 0


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--draft", action="store_true", help="write DRAFT-not-for-order/ even if the gate fails")
    args = ap.parse_args()
    clean = gate()
    if not clean and not args.draft:
        sys.exit("gate failed: not writing the order set (use --draft for a draft)")
    out = HW / "fab" / ("DRAFT-not-for-order" if args.draft else "")
    out.mkdir(parents=True, exist_ok=True)
    for name in GENERATED:
        p = out / name
        if p.is_dir():
            shutil.rmtree(p)
        elif p.exists():
            p.unlink()
    gdir = out / "gerbers"
    gdir.mkdir()

    cli("pcb", "export", "gerbers", "-l", LAYERS, "--subtract-soldermask", "--check-zones",
        "-o", f"{gdir}/", str(PCB))
    cli("pcb", "export", "drill", "--format", "excellon", "--excellon-separate-th", "--excellon-units", "mm",
        "--drill-origin", "absolute", "--generate-map", "--map-format", "gerberx2", "-o", f"{gdir}/", str(PCB))
    files = sorted(p for p in gdir.iterdir() if p.is_file())
    with zipfile.ZipFile(out / ZIP, "w", zipfile.ZIP_DEFLATED) as z:
        for p in files:
            z.write(p, p.name)
    cli("pcb", "export", "pos", "--format", "csv", "--units", "mm", "--side", "front", "--exclude-dnp",
        "-o", str(out / "cpl_kicad.csv"), str(PCB))

    r = subprocess.run([sys.executable, str(HW / "tools" / "make_bom.py")], capture_output=True, text=True, cwd=HW)
    if r.returncode != 0:
        sys.exit(r.stdout + r.stderr)
    print(r.stdout.strip())
    for kind, src, dst, extra in (("bom", REPORTS / "bom_jlc.csv", out / "bom_jlcpcb.csv", []),
                                  ("pnp", out / "cpl_kicad.csv", out / "cpl_jlcpcb.csv",
                                   ["--units", "mm", "--bom", str(out / "bom_jlcpcb.csv")])):
        r = subprocess.run([sys.executable, "-I", str(TRANSLATE), kind, str(src), "-o", str(dst), *extra],
                           capture_output=True, text=True)
        if r.returncode != 0:
            sys.exit(r.stdout + r.stderr)

    # Guards
    bom_refs = [d for row in csv.DictReader((out / "bom_jlcpcb.csv").open(encoding="utf-8"))
                for d in expand(row["Designator"])]
    cpl_refs = [row["Designator"] for row in csv.DictReader((out / "cpl_jlcpcb.csv").open(encoding="utf-8"))]
    raw_refs = [row["Ref"] for row in csv.DictReader((out / "cpl_kicad.csv").open(encoding="utf-8"))]
    with tempfile.TemporaryDirectory() as tmp:
        net = Path(tmp) / "board.net"
        cli("sch", "export", "netlist", "-o", str(net), str(SCH))
        never = forbidden(*read_netlist(net))
    bad = {r: never[r] for r in set(bom_refs) | set(cpl_refs) | set(raw_refs) if r in never}
    if bad:
        sys.exit(f"GUARD: must not be ordered, but in the JLC files: {dict(sorted(bad.items()))}")
    if set(bom_refs) != set(cpl_refs) or len(bom_refs) != len(set(bom_refs)):
        sys.exit(f"BOM/CPL mismatch: only BOM {sorted(set(bom_refs) - set(cpl_refs))}, "
                 f"only CPL {sorted(set(cpl_refs) - set(bom_refs))}")

    # Fitted parts JLC will not place (no LCSC code)
    rows = []
    for r in csv.DictReader((REPORTS / "bom.csv").open(encoding="utf-8")):
        if r["DNP"].strip() or r["LCSC Part #"].strip():
            continue
        for ref in expand(r["Designator"]):
            key = ref if ref in NOT_PLACED else re.sub(r"\d+$", "", ref)
            why, route = NOT_PLACED.get(key, ("no LCSC code", "check before ordering"))
            rows.append([ref, r["Value"], r["Footprint"], r["MPN"] or "n/a", r["Manufacturer"] or "n/a", 1, why, route])
    rows.sort(key=lambda x: (re.sub(r"\d", "", x[0]), int(re.sub(r"\D", "", x[0]) or 0)))
    with (out / "parts_not_placed_by_jlc.csv").open("w", newline="", encoding="utf-8") as f:
        w = csv.writer(f, lineterminator="\n")
        w.writerow(["Designator", "Value", "Footprint", "MPN", "Manufacturer", "Qty", "Why", "Route"])
        w.writerows(rows)
    lines = sum(1 for _ in csv.DictReader((out / "bom_jlcpcb.csv").open(encoding="utf-8")))
    print(f"{out}: {len(files)} Gerber/drill files zipped; JLC BOM {lines} lines, {len(bom_refs)} placements; "
          f"CPL {len(cpl_refs)} rows; not placed by JLC: {', '.join(x[0] for x in rows)}")


if __name__ == "__main__":
    main()
