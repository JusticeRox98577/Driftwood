"""Add project symbols (nano-SIM with card detect) and footprints (BXCONN SIM304-TZ7P,
TDK ACT45B CAN common-mode choke) to the project library. Idempotent.
v0.2: the J1962 wired-plug symbol and the 5-pad wire footprint are removed (the board now
takes an 11-way JST GH harness connector, a KiCad library part); stale copies are deleted.
Run with any Python 3:  python tools/gen_lib_extras.py
"""
from pathlib import Path
import re

HW = Path(__file__).resolve().parents[1]
SYM = HW / "lib" / "ocean-live-device.kicad_sym"
PRETTY = HW / "lib" / "ocean-live-device.pretty"


def prop(name, val, at=(0, 0), hide=True):
    h = "\n\t\t\t\t(hide yes)" if hide else ""
    return (f'\t\t(property "{name}" "{val}"\n\t\t\t(at {at[0]} {at[1]} 0)\n\t\t\t(effects\n'
            f'\t\t\t\t(font\n\t\t\t\t\t(size 1.27 1.27)\n\t\t\t\t){h}\n\t\t\t)\n\t\t)\n')


def pin(etype, x, y, rot, name, num):
    return (f'\t\t\t(pin {etype} line\n\t\t\t\t(at {x} {y} {rot})\n\t\t\t\t(length 2.54)\n'
            f'\t\t\t\t(name "{name}"\n\t\t\t\t\t(effects\n\t\t\t\t\t\t(font\n\t\t\t\t\t\t\t(size 1.27 1.27)\n\t\t\t\t\t\t)\n\t\t\t\t\t)\n\t\t\t\t)\n'
            f'\t\t\t\t(number "{num}"\n\t\t\t\t\t(effects\n\t\t\t\t\t\t(font\n\t\t\t\t\t\t\t(size 1.27 1.27)\n\t\t\t\t\t\t)\n\t\t\t\t\t)\n\t\t\t\t)\n\t\t\t)\n')


def symbol(name, ref, value, fp, desc, filters, pins, h):
    s = f'\t(symbol "{name}"\n\t\t(pin_names\n\t\t\t(offset 1.016)\n\t\t)\n\t\t(exclude_from_sim no)\n\t\t(in_bom yes)\n\t\t(on_board yes)\n'
    s += prop("Reference", ref, (-5.08, h + 2.54), hide=False)
    s += prop("Value", value, (-5.08, -h - 2.54), hide=False)
    s += prop("Footprint", fp, (0, -h - 5.08))
    s += prop("Datasheet", "", (0, 0))
    s += prop("Description", desc, (0, 0))
    s += prop("ki_fp_filters", filters, (0, 0))
    s += (f'\t\t(symbol "{name}_0_1"\n\t\t\t(rectangle\n\t\t\t\t(start -5.08 {h})\n\t\t\t\t(end 5.08 {-h})\n'
          f'\t\t\t\t(stroke\n\t\t\t\t\t(width 0.254)\n\t\t\t\t\t(type default)\n\t\t\t\t)\n'
          f'\t\t\t\t(fill\n\t\t\t\t\t(type background)\n\t\t\t\t)\n\t\t\t)\n\t\t)\n')
    s += f'\t\t(symbol "{name}_1_1"\n' + "".join(pins) + "\t\t)\n\t)\n"
    return s


REMOVED_SYMS = ["J1962_Male_Wired"]

SYMS = {
    "NanoSIM_CD": symbol(
        "NanoSIM_CD", "J", "NanoSIM_CD", "ocean-live-device:NanoSIM_BXCONN_SIM304-TZ7P",
        "Nano-SIM (4FF) holder with card-detect switch (CD to GND: closed = no card, open = card inserted). Pad names follow ISO 7816 C1-C7.",
        "*SIM*",
        [pin("power_in", -7.62, 7.62, 0, "VCC", "C1"),
         pin("input", -7.62, 5.08, 0, "RST", "C2"),
         pin("input", -7.62, 2.54, 0, "CLK", "C3"),
         pin("bidirectional", -7.62, 0, 0, "I/O", "C7"),
         pin("passive", -7.62, -2.54, 0, "VPP", "C6"),
         pin("passive", -7.62, -5.08, 0, "CD", "CD"),
         pin("power_in", -7.62, -7.62, 0, "GND", "C5"),
         pin("passive", 0, -12.7, 90, "SHIELD", "SH")], 10.16),
}


def _drop_symbol(txt, name):
    m = re.search(r'\n\t\(symbol "%s"\n' % re.escape(name), txt)
    if not m:
        return txt
    start = m.start() + 1
    depth, i = 0, start
    while True:
        c = txt[i]
        if c == "(":
            depth += 1
        elif c == ")":
            depth -= 1
            if depth == 0:
                break
        i += 1
    return txt[:start] + txt[i + 2:]


def update_symbols():
    txt = SYM.read_text(encoding="utf-8")
    for name in REMOVED_SYMS:
        txt = _drop_symbol(txt, name)
    for name, body in SYMS.items():
        m = re.search(r'\n\t\(symbol "%s"\n' % re.escape(name), txt)
        if m:
            # remove the old copy
            start = m.start() + 1
            depth, i = 0, start
            while True:
                c = txt[i]
                if c == "(":
                    depth += 1
                elif c == ")":
                    depth -= 1
                    if depth == 0:
                        break
                i += 1
            txt = txt[:start] + txt[i + 2:]
        txt = txt.rstrip()
        assert txt.endswith(")")
        txt = txt[:-1] + body + ")\n"
    SYM.write_text(txt, encoding="utf-8")


def fp_text(kind, val, x, y, layer, hide=False, size=1.0):
    h = " hide" if hide else ""
    return (f'\t(property "{kind}" "{val}"\n\t\t(at {x} {y} 0)\n\t\t(layer "{layer}"){h and chr(10)+chr(9)+chr(9)+"(hide yes)"}\n'
            f'\t\t(effects\n\t\t\t(font\n\t\t\t\t(size {size} {size})\n\t\t\t\t(thickness 0.15)\n\t\t\t)\n\t\t)\n\t)\n')


def line(x1, y1, x2, y2, layer, w=0.12):
    return (f'\t(fp_line\n\t\t(start {x1} {y1})\n\t\t(end {x2} {y2})\n\t\t(stroke\n\t\t\t(width {w})\n'
            f'\t\t\t(type solid)\n\t\t)\n\t\t(layer "{layer}")\n\t)\n')


def rect(x1, y1, x2, y2, layer, w=0.05):
    return "".join([line(x1, y1, x2, y1, layer, w), line(x2, y1, x2, y2, layer, w),
                    line(x2, y2, x1, y2, layer, w), line(x1, y2, x1, y1, layer, w)])


def gtext(t, x, y, layer, size=0.8):
    return (f'\t(fp_text user "{t}"\n\t\t(at {x} {y} 0)\n\t\t(layer "{layer}")\n\t\t(effects\n\t\t\t(font\n'
            f'\t\t\t\t(size {size} {size})\n\t\t\t\t(thickness 0.12)\n\t\t\t)\n\t\t)\n\t)\n')


def smd(num, x, y, w, h):
    return (f'\t(pad "{num}" smd rect\n\t\t(at {x} {y})\n\t\t(size {w} {h})\n'
            f'\t\t(layers "F.Cu" "F.Paste" "F.Mask")\n\t)\n')


def tht(num, x, y, d, drill, shape="circle"):
    return (f'\t(pad "{num}" thru_hole {shape}\n\t\t(at {x} {y})\n\t\t(size {d} {d})\n\t\t(drill {drill})\n'
            f'\t\t(layers "*.Cu" "*.Mask")\n\t)\n')


def footprint(name, descr, attr, body, ref_y, val_y):
    return (f'(footprint "{name}"\n\t(version 20241229)\n\t(generator "ocean-live-device-gen")\n\t(layer "F.Cu")\n'
            f'\t(descr "{descr}")\n\t(attr {attr})\n'
            + fp_text("Reference", "REF**", 0, ref_y, "F.SilkS")
            + fp_text("Value", name, 0, val_y, "F.Fab")
            + body + ")\n")


def npth(x, y, drill):
    return (f'\t(pad "" np_thru_hole circle\n\t\t(at {x} {y})\n\t\t(size {drill} {drill})\n\t\t(drill {drill})\n'
            f'\t\t(layers "*.Cu" "*.Mask")\n\t)\n')


def npth_slot(x, y, w, h):
    # oval non-plated slot, w x h (mm), long axis along h
    return (f'\t(pad "" np_thru_hole oval\n\t\t(at {x} {y})\n\t\t(size {w} {h})\n\t\t(drill oval {w} {h})\n'
            f'\t\t(layers "*.Cu" "*.Mask")\n\t)\n')


def keepout(pts, layers=("F.Cu",)):
    # Rule area: no tracks, vias, pads or copper pour (footprint-level).
    lay = " ".join(f'"{l}"' for l in layers)
    xy = " ".join(f"(xy {x} {y})" for x, y in pts)
    return (f'\t(zone\n\t\t(net 0)\n\t\t(net_name "")\n\t\t(layers {lay})\n\t\t(name "SIM_contact_keepout")\n'
            f'\t\t(hatch edge 0.5)\n\t\t(connect_pads\n\t\t\t(clearance 0)\n\t\t)\n\t\t(min_thickness 0.25)\n'
            f'\t\t(filled_areas_thickness no)\n\t\t(keepout\n\t\t\t(tracks not_allowed)\n\t\t\t(vias not_allowed)\n'
            f'\t\t\t(pads not_allowed)\n\t\t\t(copperpour not_allowed)\n\t\t\t(footprints allowed)\n\t\t)\n'
            f'\t\t(placement\n\t\t\t(enabled no)\n\t\t\t(sheetname "")\n\t\t)\n'
            f'\t\t(fill\n\t\t\t(thermal_gap 0.5)\n\t\t\t(thermal_bridge_width 0.5)\n\t\t)\n'
            f'\t\t(polygon\n\t\t\t(pts {xy})\n\t\t)\n\t)\n')


CMC_FP = "L_CommonMode_TDK_ACT45B"


def act45b():
    # TDK ACT45B-510-2P-TL003 (LCSC C76584) CAN common-mode choke, 4.5 x 3.2 mm, 4 terminals.
    # Pads from the EasyEDA/LCSC footprint for C76584 ("IND-SMD_4P-L4.5-W3.2-TL"), read
    # through the EasyEDA component API on 2026-11-16: pad 1.40 (x) x 0.90 (y) mm, centres
    # x = +/-2.28 mm, y = +/-1.25 mm. Numbering as EasyEDA: 1 top-left, 2 bottom-left,
    # 3 bottom-right, 4 top-right; windings 1-4 and 2-3 (KiCad symbol
    # Filter:Choke_CommonMode_FerriteCore_1423). Not checked against the TDK land drawing.
    body = ""
    for num, x, y in (("1", -2.28, -1.25), ("2", -2.28, 1.25), ("3", 2.28, 1.25), ("4", 2.28, -1.25)):
        body += smd(num, x, y, 1.40, 0.90)
    body += rect(-2.25, -1.6, 2.25, 1.6, "F.Fab", 0.1)
    body += rect(-3.25, -2.0, 3.25, 2.0, "F.CrtYd")
    body += line(-0.9, -1.75, 0.9, -1.75, "F.SilkS")
    body += line(-0.9, 1.75, 0.9, 1.75, "F.SilkS")
    body += line(-3.2, -1.95, -2.9, -1.95, "F.SilkS")
    return footprint(CMC_FP,
                     "Common-mode choke TDK ACT45B (4.5 x 3.2 mm, 2 lines), pads from the EasyEDA footprint for LCSC C76584. "
                     "Windings 1-4 and 2-3.",
                     "smd", body, -2.8, 2.8)


SIM_FP = "NanoSIM_BXCONN_SIM304-TZ7P"


def sim304():
    # BXCONN SIM304-TZ7P push-push nano-SIM, card detect (LCSC C36936580).
    # Sources: (D) BXCONN drawing SIM304-TZ7P "Recommended PCB layout (top view)", LCSC
    # datasheet PDF; (E) EasyEDA/LCSC footprint for C36936580 ("SIM-SMD_ATOM-A05447-1"),
    # pad table read through the EasyEDA component API on 2026-11-16.
    # Origin = product centre line in X (D: "2*6.5" tabs and "4.83" C3 offset are from it);
    # in Y the origin is half-way between the contact row and the lower shell tabs (E).
    #   contacts: y = -6.74 (E; D: 13.48 contact row -> lower tab centres)
    #   C3 x = -4.83 (D "4.83" to product centre line; E -4.83), pitch 1.27 (D "5*1.27", E)
    #   CD 0.95 right of C5 (D "0.95", E)
    #   contact pads 0.80 x 1.14 (D "0.8", "7*1.14"); C5 and CD 0.70 wide (E) so the
    #   0.95-pitch gap is 0.25 mm instead of 0.15 mm (D would give 0.15 mm)
    #   shell tabs 0.70 x 2.10 (D "4*0.7", "4*2.1"; E), x = +/-6.50 (D "2*6.5"; E),
    #   upper/lower tab centres 12.0 apart (D "2*12"; E: -5.26 / +6.74)
    # Keep-out (D: "no pattern and via hole in this area", 6 cross-hatched areas under the
    # card contacts): drawn as ONE F.Cu rule area covering all six with >= 0.2 mm margin.
    # Its edges were scaled from the drawing image (about +/-0.3 mm), so it is generous.
    # Body outline on F.Fab scaled from the drawing's product contour line (approximate).
    body = ""
    yc = -6.74
    names = ["C3", "C7", "C2", "C6", "C1", "C5"]
    for i, n in enumerate(names):
        w = 0.70 if n == "C5" else 0.80
        body += smd(n, round(-4.83 + 1.27 * i, 3), yc, w, 1.14)
    body += smd("CD", round(-4.83 + 1.27 * 5 + 0.95, 3), yc, 0.70, 1.14)
    for x in (-6.5, 6.5):
        for y in (-5.26, 6.74):
            body += smd("SH", x, y, 0.70, 2.10)
    # keep-out under the card contacts: drawing rows at 5.47..8.27 and ~10.7..14.3 mm
    # below the contact row, x from -4.71 to +2.15 about the centre line
    ko = [(-5.0, -1.5), (2.5, -1.5), (2.5, 8.0), (-5.0, 8.0)]
    body += keepout(ko)
    body += rect(-5.0, -1.5, 2.5, 8.0, "Dwgs.User", 0.1)
    body += gtext("KEEP-OUT F.Cu + vias", -1.25, 3.2, "Dwgs.User", 0.6)
    # body (approximate) and courtyard
    body += rect(-6.1, -5.85, 6.1, 7.45, "F.Fab", 0.1)
    body += rect(-7.15, -7.6, 7.15, 8.1, "F.CrtYd", 0.05)
    # silk: two side lines clear of pads, pin-1 (C3) marker
    body += line(-6.1, -3.9, -6.1, 5.4, "F.SilkS")
    body += line(6.1, -3.9, 6.1, 5.4, "F.SilkS")
    body += line(-5.6, -7.6, -5.1, -7.6, "F.SilkS")
    # card insertion side: card enters/ejects at +Y (bottom); ejected card sticks out ~4.2 mm
    body += line(-4.5, 11.65, 4.5, 11.65, "Dwgs.User", 0.1)
    body += gtext("card ejects this way: +4.2 mm past body (board edge / slot)", 0, 10.6, "Dwgs.User", 0.5)
    return footprint(SIM_FP,
                     "Nano-SIM push-push holder BXCONN SIM304-TZ7P (LCSC C36936580) with card detect. Pads from the BXCONN recommended "
                     "PCB layout and the EasyEDA footprint for C36936580; F.Cu/via keep-out under the card contacts.",
                     "smd", body, -8.6, 9.0)


def main():
    update_symbols()
    PRETTY.mkdir(exist_ok=True)
    (PRETTY / f"{CMC_FP}.kicad_mod").write_text(act45b(), encoding="utf-8")
    (PRETTY / f"{SIM_FP}.kicad_mod").write_text(sim304(), encoding="utf-8")
    for stale in ("NanoSIM_BXCONN_SIM304-TZ7P_DRAFT.kicad_mod", "J1962_WirePads_5.kicad_mod"):
        f = PRETTY / stale
        if f.exists():
            f.unlink()
    print("library updated")


if __name__ == "__main__":
    main()
