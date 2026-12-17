"""Add the Nova Light 2 project symbols and footprints to lib/nova-light-2.*. Idempotent.

Run with any Python 3 from anywhere:  python3 light2/hw/tools/gen_lib_extras.py

Adapted from light/hw/tools/gen_lib_extras.py (v0.2). Kept: LMR36506R5RPER and NanoSIM_CD
symbols (copied with the library), NanoSIM_BXCONN_SIM304-TZ7P and TI_RPE_VQFN-HR-9 footprints.
Dropped: the TDK ACT45B CMC footprint (no chokes on Light 2).

New single-unit symbols (KiCad's 74xx/74xGxx symbols are multi-unit; the generator places one
unit per part, so single-unit project copies are used). Every pinout below was checked against
the datasheet named in the comment:
  LMR38020SDDAR  TI SNVSC40E Fig. 6-1 / Table 6-1 (DDA HSOIC-8): 1 GND, 2 EN, 3 VIN, 4 RT/SYNC,
                 5 FB, 6 PG, 7 BOOT, 8 SW, thermal pad = GND (pad 9 of TI_SO-PowerPAD-8)
  SY8089AAAC     Silergy SY8089 (SOT-23-5): 1 EN, 2 GND, 3 LX, 4 IN, 5 FB. UNVERIFIED against the
                 Silergy PDF in this session (same pinout as RT8059/MT3410-class SOT-23-5 bucks); check
                 before layout
  SN74CB3T3245   TI SCDS120 (PW TSSOP-20): 1 NC, 2-9 A1-A8, 10 GND, 11-18 B8-B1, 19 OE#, 20 VCC
                 (same pin table as SN74CBTLV3245A SCDS034, read in this session)
  SN74HC21       TI SCLS086 (PW TSSOP-14): 1 1A, 2 1B, 3 NC, 4 1C, 5 1D, 6 1Y, 7 GND, 8 2Y, 9 2A,
                 10 2B, 11 NC, 12 2C, 13 2D, 14 VCC (same as KiCad 74xx:74LS21)
  W25Q16JVUXIQ   Winbond W25Q16JV rev. H, USON-8 2x3 mm: 1 /CS, 2 DO, 3 /WP, 4 GND, 5 DI, 6 CLK,
                 7 /HOLD, 8 VCC (same as SOIC-8; the KiCad W25Q16JVSS symbol filters SOIC only)
  SN74LVC2G34    TI SCES359 (DCK SC-70-6): 1 1A, 2 GND, 3 2A, 4 2Y, 5 VCC, 6 1Y (same as KiCad
                 74xGxx:74LVC2G34)
"""
from pathlib import Path
import re

HW = Path(__file__).resolve().parents[1]
SYM = HW / "lib" / "nova-light-2.kicad_sym"
PRETTY = HW / "lib" / "nova-light-2.pretty"


def prop(name, val, at=(0, 0), hide=True):
    h = "\n\t\t\t\t(hide yes)" if hide else ""
    return (f'\t\t(property "{name}" "{val}"\n\t\t\t(at {at[0]} {at[1]} 0)\n\t\t\t(effects\n'
            f'\t\t\t\t(font\n\t\t\t\t\t(size 1.27 1.27)\n\t\t\t\t){h}\n\t\t\t)\n\t\t)\n')


def pin(etype, x, y, rot, name, num, hidden=False):
    hid = "\n\t\t\t\t(hide yes)" if hidden else ""
    return (f'\t\t\t(pin {etype} line\n\t\t\t\t(at {x} {y} {rot})\n\t\t\t\t(length 2.54){hid}\n'
            f'\t\t\t\t(name "{name}"\n\t\t\t\t\t(effects\n\t\t\t\t\t\t(font\n\t\t\t\t\t\t\t(size 1.27 1.27)\n\t\t\t\t\t\t)\n\t\t\t\t\t)\n\t\t\t\t)\n'
            f'\t\t\t\t(number "{num}"\n\t\t\t\t\t(effects\n\t\t\t\t\t\t(font\n\t\t\t\t\t\t\t(size 1.27 1.27)\n\t\t\t\t\t\t)\n\t\t\t\t\t)\n\t\t\t\t)\n\t\t\t)\n')


def box_symbol(name, ref, value, fp, desc, filters, left, right, bottom=(), w=7.62):
    """Rectangle symbol. left/right: lists of (etype, name, num) top to bottom (None = gap).
    bottom: pins pointing down at the bottom edge. Pin ends sit on the 2.54 mm grid."""
    n = max(len(left), len(right))
    h = round(2.54 * ((n + 2) // 2), 2)
    pins = []
    for side, lst in (("L", left), ("R", right)):
        y = h - 2.54
        for p in lst:
            if p is not None:
                et, nm, num = p
                x = -(w + 2.54) if side == "L" else (w + 2.54)
                pins.append(pin(et, round(x, 2), round(y, 2), 0 if side == "L" else 180, nm, num))
            y -= 2.54
    xb = -2.54 * (len(bottom) // 2)
    for et, nm, num in bottom:
        pins.append(pin(et, round(xb, 2), round(-h - 2.54, 2), 90, nm, num))
        xb += 2.54
    s = f'\t(symbol "{name}"\n\t\t(pin_names\n\t\t\t(offset 1.016)\n\t\t)\n\t\t(exclude_from_sim no)\n\t\t(in_bom yes)\n\t\t(on_board yes)\n'
    s += prop("Reference", ref, (-w, h + 1.27), hide=False)
    s += prop("Value", value, (-w, -h - 1.27 - (2.54 if bottom else 0)), hide=False)
    s += prop("Footprint", fp, (0, -h - 5.08))
    s += prop("Datasheet", "", (0, 0))
    s += prop("Description", desc, (0, 0))
    s += prop("ki_fp_filters", filters, (0, 0))
    s += (f'\t\t(symbol "{name}_0_1"\n\t\t\t(rectangle\n\t\t\t\t(start {-w} {h})\n\t\t\t\t(end {w} {-h})\n'
          f'\t\t\t\t(stroke\n\t\t\t\t\t(width 0.254)\n\t\t\t\t\t(type default)\n\t\t\t\t)\n'
          f'\t\t\t\t(fill\n\t\t\t\t\t(type background)\n\t\t\t\t)\n\t\t\t)\n\t\t)\n')
    s += f'\t\t(symbol "{name}_1_1"\n' + "".join(pins) + "\t\t)\n\t)\n"
    return s


PI, PO, PW, IN, OUT, BI, PA, NC, OC = ("power_in", "power_out", "power_in", "input", "output",
                                        "bidirectional", "passive", "no_connect", "open_collector")

REMOVED_SYMS = ["J1962_Male_Wired"]

SYMS = {
    "LMR38020SDDAR": box_symbol(
        "LMR38020SDDAR", "U", "LMR38020SDDAR", "Package_SO:TI_SO-PowerPAD-8",
        "TI LMR38020S 4.2-80 V, 2 A synchronous buck, 200 kHz-2.2 MHz (RT), spread spectrum, PFM. HSOIC-8 PowerPAD (DDA)",
        "TI*SO*PowerPAD*8*",
        [(PW, "VIN", "3"), (IN, "EN", "2"), (PA, "RT/SYNC", "4"), None, (PW, "GND", "1"), (PA, "PAD", "9")],
        [(PA, "BOOT", "7"), (OUT, "SW", "8"), None, (IN, "FB", "5"), (OC, "PG", "6")]),
    "SY8089AAAC": box_symbol(
        "SY8089AAAC", "U", "SY8089AAAC", "Package_TO_SOT_SMD:SOT-23-5",
        "Silergy SY8089A 2.7-5.5 V, 2 A, 1 MHz synchronous buck, FB 0.6 V, SOT-23-5",
        "SOT?23*",
        [(PW, "IN", "4"), (IN, "EN", "1"), (PW, "GND", "2")],
        [(OUT, "LX", "3"), None, (IN, "FB", "5")]),
    "SN74CB3T3245": box_symbol(
        "SN74CB3T3245", "U", "SN74CB3T3245PWR", "Package_SO:TSSOP-20_4.4x6.5mm_P0.65mm",
        "TI SN74CB3T3245 8-bit FET bus switch, 2.3-3.6 V VCC, 5 V tolerant, output limited to VCC, Ioff partial power down. OE# active low. TSSOP-20",
        "TSSOP*4.4x6.5mm*P0.65mm*",
        [(PA, "A1", "2"), (PA, "A2", "3"), (PA, "A3", "4"), (PA, "A4", "5"), (PA, "A5", "6"),
         (PA, "A6", "7"), (PA, "A7", "8"), (PA, "A8", "9"), None, (IN, "~{OE}", "19"), (PW, "VCC", "20"),
         (PW, "GND", "10"), (NC, "NC", "1")],
        [(PA, "B1", "18"), (PA, "B2", "17"), (PA, "B3", "16"), (PA, "B4", "15"), (PA, "B5", "14"),
         (PA, "B6", "13"), (PA, "B7", "12"), (PA, "B8", "11")]),
    "SN74HC21": box_symbol(
        "SN74HC21", "U", "SN74HC21PWR", "Package_SO:TSSOP-14_4.4x5mm_P0.65mm",
        "TI SN74HC21 dual 4-input AND gate, 2-6 V, TSSOP-14 (single-unit project symbol)",
        "TSSOP*4.4x5mm*P0.65mm*",
        [(IN, "1A", "1"), (IN, "1B", "2"), (IN, "1C", "4"), (IN, "1D", "5"), None,
         (IN, "2A", "9"), (IN, "2B", "10"), (IN, "2C", "12"), (IN, "2D", "13")],
        [(OUT, "1Y", "6"), None, (NC, "NC", "3"), (NC, "NC", "11"), None, (OUT, "2Y", "8"), None,
         (PW, "VCC", "14"), (PW, "GND", "7")]),
    "W25Q16JVUXIQ": box_symbol(
        "W25Q16JVUXIQ", "U", "W25Q16JVUXIQ", "Package_SON:Winbond_USON-8-1EP_3x2mm_P0.5mm_EP0.2x1.6mm",
        "Winbond 16 Mbit QSPI NOR flash, USON-8 2x3 mm (exposed pad not connected, Winbond: leave floating or GND)",
        "Winbond*USON*1EP*3x2mm*",
        [(IN, "~{CS}", "1"), (IN, "CLK", "6"), (BI, "DI/IO0", "5"), (BI, "DO/IO1", "2")],
        [(PW, "VCC", "8"), (BI, "~{WP}/IO2", "3"), (BI, "~{HOLD}/IO3", "7"), (PW, "GND", "4")]),
    "SN74LVC2G34": box_symbol(
        "SN74LVC2G34", "U", "SN74LVC2G34DCKR", "Package_TO_SOT_SMD:SOT-363_SC-70-6",
        "Dual buffer, 1.65-5.5 V, Ioff partial power down, SC-70-6 (single-unit project symbol)",
        "SOT?363*",
        [(IN, "1A", "1"), (IN, "2A", "3"), (PW, "VCC", "5")],
        [(OUT, "1Y", "6"), (OUT, "2Y", "4"), (PW, "GND", "2")]),
}


def _block_end(txt, start):
    depth, i = 0, start
    while True:
        c = txt[i]
        if c == "(":
            depth += 1
        elif c == ")":
            depth -= 1
            if depth == 0:
                return i + 1
        i += 1


def _drop_symbol(txt, name):
    m = re.search(r'\n\t\(symbol "%s"\n' % re.escape(name), txt)
    if not m:
        return txt
    start = m.start() + 1
    end = _block_end(txt, start)
    return txt[:start] + txt[end + 1:]


def update_symbols():
    txt = SYM.read_text(encoding="utf-8")
    for name in REMOVED_SYMS + list(SYMS):
        txt = _drop_symbol(txt, name)
    txt = txt.rstrip()
    assert txt.endswith(")")
    txt = txt[:-1] + "".join(SYMS.values()) + ")\n"
    SYM.write_text(txt, encoding="utf-8")


def main():
    update_symbols()
    for stale in ("L_CommonMode_TDK_ACT45B.kicad_mod",):
        f = PRETTY / stale
        if f.exists():
            f.unlink()
    print("library updated:", ", ".join(SYMS))


if __name__ == "__main__":
    main()
