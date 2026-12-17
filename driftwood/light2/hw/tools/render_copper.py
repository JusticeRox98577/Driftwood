"""Draw PNG check views of the board copper straight from the .kicad_pcb (no SVG/PDF viewer needed).

Run with the system python3 (KiCad 10.0.8 pcbnew + PIL):
    python3 tools/render_copper.py [outdir] [view ...]
Writes <outdir, default reports>/routed_<view>.png for the views below. Colours: pink = F.Cu GND pour, dark red = F.Cu
pads, olive = GND pads, red = F.Cu tracks, blue = B.Cu tracks, green lines = In2.Cu tracks, green = GND vias, orange = other
vias, magenta outline = rule areas (keepouts), grey = courtyards.
"""
from pathlib import Path

import sys

import pcbnew
from PIL import Image, ImageDraw

HW = Path(__file__).resolve().parents[1]
PCB = HW / "nova-light-2.kicad_pcb"
REP = Path(sys.argv[1]) if len(sys.argv) > 1 else HW / "reports"
OX, OY = 100.0, 60.0                 # must match gen_pcb.py

VIEWS = {                            # name: (x0, y0, x1, y1 board-local mm, px per mm)
    "full": (0, 0, 100, 76, 14),
    "left": (0, 0, 50, 76, 24),
    "right": (48, 0, 100, 76, 24),
    "power": (5, 0, 80, 14, 24),
    "nrf_rf": (64, 0, 100, 34, 40),
    "can_frontend": (0, 12, 26, 46, 40),
    "usb_rp2040": (44, 44, 84, 76, 32),
}


def render(board, name, x0, y0, x1, y1, s):
    w, h = int((x1 - x0) * s), int((y1 - y0) * s)
    im = Image.new("RGB", (w, h), (255, 255, 255))
    d = ImageDraw.Draw(im, "RGBA")

    def px(v):
        return ((pcbnew.ToMM(v.x) - OX - x0) * s, (pcbnew.ToMM(v.y) - OY - y0) * s)

    def poly(ps, fill=None, outline=None):
        for i in range(ps.OutlineCount()):
            o = ps.Outline(i)
            pts = [px(o.CPoint(j)) for j in range(o.PointCount())]
            if len(pts) > 2:
                d.polygon(pts, fill=fill, outline=outline)
            for k in range(ps.HoleCount(i)):
                ho = ps.Hole(i, k)
                hp = [px(ho.CPoint(j)) for j in range(ho.PointCount())]
                if len(hp) > 2:
                    d.polygon(hp, fill=(255, 255, 255))

    for z in board.Zones():
        if z.GetIsRuleArea():
            poly(z.Outline(), outline=(200, 0, 200))
        elif z.GetLayer() == pcbnew.F_Cu:
            poly(z.GetFilledPolysList(pcbnew.F_Cu), fill=(255, 215, 215))
    for fp in board.GetFootprints():
        poly(fp.GetCourtyard(pcbnew.F_CrtYd), outline=(170, 170, 170))
        for p in fp.Pads():
            if p.IsOnLayer(pcbnew.F_Cu):
                poly(p.GetEffectivePolygon(pcbnew.F_Cu),
                     fill=(150, 120, 0) if p.GetNetname() == "/GND" else (190, 30, 30))
    tracks = list(board.GetTracks())
    for layer, col in ((pcbnew.B_Cu, (0, 60, 230, 200)), (pcbnew.In2_Cu, (0, 170, 0, 170)), (pcbnew.F_Cu, (220, 0, 0, 230))):
        for t in tracks:
            if t.Type() == pcbnew.PCB_VIA_T or t.GetLayer() != layer:
                continue
            wd = pcbnew.ToMM(t.GetWidth()) * s
            d.line([px(t.GetStart()), px(t.GetEnd())], fill=col, width=max(1, int(wd)))
            for e in (t.GetStart(), t.GetEnd()):
                x, y = px(e)
                d.ellipse([x - wd / 2, y - wd / 2, x + wd / 2, y + wd / 2], fill=col)
    for t in tracks:
        if t.Type() != pcbnew.PCB_VIA_T:
            continue
        x, y = px(t.GetPosition())
        r = pcbnew.ToMM(t.GetWidth(pcbnew.F_Cu)) / 2 * s
        d.ellipse([x - r, y - r, x + r, y + r], outline=(0, 0, 0),
                  fill=(0, 140, 0) if t.GetNetname() == "/GND" else (230, 140, 0))
        d.ellipse([x - r / 2, y - r / 2, x + r / 2, y + r / 2], fill=(255, 255, 255))
    out = REP / f"routed_{name}.png"
    im.save(out)
    return out


def main():
    board = pcbnew.LoadBoard(str(PCB))
    REP.mkdir(exist_ok=True)
    want = sys.argv[2:] or list(VIEWS)
    for name, v in VIEWS.items():
        if name not in want:
            continue
        print("wrote", render(board, name, *v))


if __name__ == "__main__":
    main()
