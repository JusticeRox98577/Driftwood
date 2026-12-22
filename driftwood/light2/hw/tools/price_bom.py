"""Price reports/bom_jlc.csv at live LCSC breaks for 10 and 100 boards, split by block.

Run with any Python 3 (after make_bom.py):  python3 light2/hw/tools/price_bom.py
Uses the lcsc skill's search script (kicad-happy). Writes reports/bom_priced.csv.
Each line is bought for N boards, rounded up to the first price break (LCSC's minimum),
at the break price that quantity reaches. Parts without an LCSC code (nRF9151, pads) are
not in bom_jlc.csv and are not priced here.
"""
import csv
import json
import os
import re
import subprocess
import sys
from pathlib import Path

HW = Path(__file__).resolve().parents[1]
JLC = HW / "reports" / "bom_jlc.csv"
OUT = HW / "reports" / "bom_priced.csv"
SEARCH = Path(os.environ.get("KICAD_HAPPY", "kicad-happy")) / "skills/lcsc/scripts/search_lcsc.py"

# CAN section refs (gen_schematic.py): the 5V_CAN switch, the 3V3_CAN buck, the INT gate and the SPI series
# resistors of both buses, plus every 3-digit channel ref (CH1-CH8). The U5 buck also feeds the Wi-Fi: core.
CAN_SHARED = {"Q4", "Q5", "R15", "R16", "R20", "C30", "C22", "C49",
              "U7", "L3", "R47", "R48", "R55", "C25", "C36", "C38", "C39",
              "U11", "C27", "R23", "R24", "R25", "R29", "TP8", "TP9"}
FLASH = {"U15", "C35", "C37", "R26", "R27", "R28"}


def block(ref):
    if ref in FLASH:
        return "flash"
    if ref in CAN_SHARED or re.fullmatch(r"[A-Z]+[1-8]\d\d", ref):
        return "can"
    return "core"


def lookup(code):
    r = subprocess.run([sys.executable, str(SEARCH), code, "--details", "--json"],
                       capture_output=True, text=True, encoding="utf-8")
    d = json.loads(r.stdout)
    c = d["components"][0]
    prices = sorted(c.get("prices") or [], key=lambda p: p["min_qty"])
    if not prices:
        print(f"  {code}: no price breaks returned, using unit price {c.get('price_usd')} at qty 1", file=sys.stderr)
        prices = [{"min_qty": 1, "price": c.get("price_usd") or 0.0}]
    return c["is_basic"], c["stock"], prices


def line_cost(prices, qty_per_board, boards):
    need = qty_per_board * boards
    buy = max(need, prices[0]["min_qty"])
    unit = prices[0]["price"]
    for p in prices:
        if buy >= p["min_qty"]:
            unit = p["price"]
    return buy * unit / boards


def main():
    rows = list(csv.DictReader(JLC.open(encoding="utf-8")))
    out, tot = [], {}
    ext = {"core": set(), "can": set(), "flash": set()}
    for r in rows:
        refs = r["Designator"].split(",")
        is_basic, stock, prices = lookup(r["LCSC Part #"])
        by = {}
        for ref in refs:
            by.setdefault(block(ref), []).append(ref)
        for b, rs in by.items():
            q = len(rs)
            c10, c100 = line_cost(prices, q, 10), line_cost(prices, q, 100)
            tot[(b, 10)] = tot.get((b, 10), 0) + c10
            tot[(b, 100)] = tot.get((b, 100), 0) + c100
            if not is_basic:
                ext[b].add(r["LCSC Part #"])
            out.append([b, ",".join(rs), r["Comment"], r["MPN"], r["LCSC Part #"],
                        "Basic" if is_basic else "Ext/Pref", stock, q, f"{c10:.4f}", f"{c100:.4f}"])
    with OUT.open("w", newline="", encoding="utf-8") as f:
        w = csv.writer(f, lineterminator="\n")
        w.writerow(["Block", "Refs", "Value", "MPN", "LCSC", "JLC type", "Stock", "Qty/board", "$/board @10", "$/board @100"])
        w.writerows(sorted(out))
    for b in ("core", "can", "flash"):
        print(f"{b:6} @10 ${tot.get((b, 10), 0):6.2f}  @100 ${tot.get((b, 100), 0):6.2f}  "
              f"non-Basic types: {len(ext[b])} {sorted(ext[b])}")
    print(f"wrote {OUT.name}")


if __name__ == "__main__":
    main()
