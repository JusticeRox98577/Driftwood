"""Export reports/bom.csv (kicad-cli) and derive reports/bom_jlc.csv (fitted parts with an LCSC code).
Run with any Python 3 from hw/:  python tools/make_bom.py
"""
import csv
import subprocess
from pathlib import Path

HW = Path(__file__).resolve().parents[1]
CLI = r"C:\Program Files\KiCad\10.0\bin\kicad-cli.exe"
BOM = HW / "reports" / "bom.csv"
JLC = HW / "reports" / "bom_jlc.csv"

subprocess.run([CLI, "sch", "export", "bom",
                "--fields", "Reference,Value,Footprint,MPN,Manufacturer,LCSC,${DNP},${QUANTITY}",
                "--labels", "Designator,Value,Footprint,MPN,Manufacturer,LCSC Part #,DNP,Qty",
                "--group-by", "Value,Footprint,MPN,${DNP}",
                "-o", str(BOM), str(HW / "ocean-live-device.kicad_sch")], check=True)

rows = list(csv.DictReader(BOM.open(encoding="utf-8")))
with JLC.open("w", newline="", encoding="utf-8") as f:
    w = csv.writer(f, lineterminator="\n")
    w.writerow(["Comment", "Designator", "Footprint", "LCSC Part #", "MPN", "Manufacturer", "Quantity", "Notes"])
    n = 0
    for r in rows:
        if r["DNP"].strip() or not r["LCSC Part #"].strip():
            continue
        refs = []
        for part in r["Designator"].split(","):
            part = part.strip()
            if "-" in part:  # expand ranges such as R23-R25
                a, b = part.split("-")
                pre = a.rstrip("0123456789")
                refs += [f"{pre}{i}" for i in range(int(a[len(pre):]), int(b[len(pre):]) + 1)]
            else:
                refs.append(part)
        w.writerow([r["Value"], ",".join(refs), r["Footprint"], r["LCSC Part #"], r["MPN"],
                    r["Manufacturer"], r["Qty"], ""])
        n += 1
print(f"wrote {BOM.name} ({len(rows)} lines) and {JLC.name} ({n} fitted LCSC lines)")
