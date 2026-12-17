#!/usr/bin/env python3
"""SuperNova shipping box artwork: per-face print files, flat preview, quick-start card.

Box: tuck-lid mailer (roll-end tuck front), INSIDE 13 x 8 x 2 in.
All art is 1 unit = 1 pt (72/in). Faces get 0.125 in bleed.
"""
import os, subprocess, math

OUT = os.path.dirname(os.path.abspath(__file__))
os.makedirs(OUT, exist_ok=True)
PT = 72.0
L, W, D = 13.0, 8.0, 2.0          # inside length, width (front-back), depth, inches
BLEED = 0.125
SAFE = 0.25

NAVY, DEEP, INK, MUTED, CYAN, GREEN = "#0B2545", "#071A33", "#EAF4FF", "#A9C4E0", "#5CE1E6", "#7EE0B5"
HEAD = "SG Bold"
HEADM = "SG Medium"
BODY = "Inter"

DEFS = f"""
<defs>
 <linearGradient id="arc" x1="0" y1="1" x2="1" y2="0">
  <stop offset="0" stop-color="#2F8BF0"/><stop offset="1" stop-color="#3EE6C4"/>
 </linearGradient>
 <linearGradient id="bolt" x1="0" y1="0" x2="0" y2="1">
  <stop offset="0" stop-color="#FFFFFF"/><stop offset="1" stop-color="#BDEFFF"/>
 </linearGradient>
 <radialGradient id="glow" cx="0.5" cy="0.45" r="0.6">
  <stop offset="0" stop-color="#16407A"/><stop offset="1" stop-color="{NAVY}"/>
 </radialGradient>
 <pattern id="waves" width="96" height="24" patternUnits="userSpaceOnUse">
  <path d="M0 12 Q24 2 48 12 T96 12" fill="none" stroke="#123463" stroke-width="1.2"/>
 </pattern>
</defs>"""


def arc_path(cx, cy, r, a0, a1):
    x0, y0 = cx + r * math.cos(math.radians(a0)), cy + r * math.sin(math.radians(a0))
    x1, y1 = cx + r * math.cos(math.radians(a1)), cy + r * math.sin(math.radians(a1))
    large = 1 if (a1 - a0) % 360 > 180 else 0
    return f"M{x0:.2f} {y0:.2f} A{r} {r} 0 {large} 1 {x1:.2f} {y1:.2f}"


def logo(x, y, size):
    """Gauge + bolt mark, redrawn as vector from the 512 px app icon. (x,y) = top-left."""
    s = size / 512.0
    return f"""<g transform="translate({x:.2f} {y:.2f}) scale({s:.4f})">
  <path d="{arc_path(256, 252, 166, 133, 356)}" fill="none" stroke="url(#arc)" stroke-width="30" stroke-linecap="round"/>
  <path d="{arc_path(256, 252, 166, 356, 407)}" fill="none" stroke="#5E7390" stroke-opacity="0.55" stroke-width="30" stroke-linecap="round"/>
  <path d="M284 142 L196 274 L254 274 L224 370 L320 236 L262 236 Z" fill="url(#bolt)" stroke="url(#bolt)" stroke-width="6" stroke-linejoin="round"/>
</g>"""


def text(x, y, s, size, fill=INK, font=BODY, anchor="start", weight="normal", ls=0, extra=""):
    s = s.replace("&", "&amp;")
    return (f'<text x="{x:.2f}" y="{y:.2f}" font-family="{font}" font-size="{size}" fill="{fill}" '
            f'text-anchor="{anchor}" font-weight="{weight}" letter-spacing="{ls}" {extra}>{s}</text>')


# ---------------- faces (content drawn in a w x h pt box, origin top-left, no bleed) -------------

def face_lid(w, h):
    cx = w / 2
    g = [f'<rect x="-20" y="-20" width="{w+40}" height="{h+40}" fill="url(#glow)"/>',
         f'<rect x="-20" y="{h*0.78}" width="{w+40}" height="{h*0.22+20}" fill="url(#waves)" opacity="0.8"/>']
    ls = 2.3 * PT
    g.append(logo(cx - ls / 2, h * 0.14, ls))
    g.append(text(cx, h * 0.14 + ls + 0.55 * PT, "SUPERNOVA", 0.62 * PT, INK, HEAD, "middle", ls=0.06 * PT))
    g.append(text(cx, h * 0.14 + ls + 0.95 * PT, "BY OCEAN LIVE", 0.2 * PT, CYAN, HEADM, "middle", ls=0.12 * PT))
    g.append(text(cx, h - 0.45 * PT, "oceanlive.org", 0.2 * PT, MUTED, HEADM, "middle", ls=0.02 * PT))
    return "\n".join(g)


def face_front(w, h):
    g = [f'<rect x="-20" y="-20" width="{w+40}" height="{h+40}" fill="{NAVY}"/>',
         f'<rect x="-20" y="{h*0.55}" width="{w+40}" height="{h}" fill="url(#waves)" opacity="0.8"/>']
    ls = 0.95 * PT
    tw = 3.6 * PT
    x0 = w / 2 - (ls + 0.2 * PT + tw) / 2
    g.append(logo(x0, (h - ls) / 2, ls))
    g.append(text(x0 + ls + 0.2 * PT, h / 2 + 0.06 * PT, "SUPERNOVA", 0.42 * PT, INK, HEAD, ls=0.05 * PT))
    g.append(text(x0 + ls + 0.22 * PT, h / 2 + 0.34 * PT, "BY OCEAN LIVE", 0.14 * PT, CYAN, HEADM, ls=0.1 * PT))
    return "\n".join(g)


def face_side(w, h, line1, line2):
    g = [f'<rect x="-20" y="-20" width="{w+40}" height="{h+40}" fill="{NAVY}"/>']
    g.append(text(w / 2, h / 2 - 0.02 * PT, line1, 0.2 * PT, INK, HEAD, "middle", ls=0.08 * PT))
    g.append(text(w / 2, h / 2 + 0.28 * PT, line2, 0.14 * PT, MUTED, BODY, "middle"))
    return "\n".join(g)


def face_back(w, h):
    g = [f'<rect x="-20" y="-20" width="{w+40}" height="{h+40}" fill="{NAVY}"/>']
    g.append(text(w / 2, h / 2 + 0.07 * PT, "OCEAN LIVE", 0.26 * PT, INK, HEAD, "middle", ls=0.3 * PT))
    return "\n".join(g)


def face_bottom(w, h):
    g = [f'<rect x="-20" y="-20" width="{w+40}" height="{h+40}" fill="{NAVY}"/>']
    x, y = 0.9 * PT, 1.4 * PT
    g.append(logo(x, y - 0.5 * PT, 0.9 * PT))
    g.append(text(x + 1.1 * PT, y, "Ocean Live LLC", 0.24 * PT, INK, HEAD))
    g.append(text(x + 1.1 * PT, y + 0.3 * PT, "oceanlive.org", 0.16 * PT, MUTED, BODY))
    lines = ["CONTAINS ELECTRONICS", "Keep dry. Do not crush.", "", "Please recycle this box."]
    for i, s in enumerate(lines):
        g.append(text(x, h - 1.9 * PT + i * 0.28 * PT, s, 0.16 * PT if i else 0.18 * PT,
                      INK if i == 0 else MUTED, HEAD if i == 0 else BODY, ls=0.06 * PT if i == 0 else 0))
    # space left white-ish for a shipping label area is not needed: label goes on the lid or bottom freely
    return "\n".join(g)


def face_inside_lid(w, h):
    # printed on the inside (white board). Light theme: navy ink on white.
    g = [f'<rect x="-20" y="-20" width="{w+40}" height="{h+40}" fill="#F4F8FC"/>']
    cx = w / 2
    g.append(logo(cx - 0.6 * PT, 0.9 * PT, 1.2 * PT).replace('stroke="#5E7390"', 'stroke="#9AAAC0"')
             .replace('url(#bolt)', NAVY))
    g.append(text(cx, 3.0 * PT, "Thanks for being early.", 0.48 * PT, NAVY, HEAD, "middle"))
    body = ["You're one of the first Fisker Ocean owners to get a SuperNova.",
            "Start with the quick-start card, then follow the install guide.",
            "Stuck at any point? Tell us. We'll help you through it remotely."]
    for i, s in enumerate(body):
        g.append(text(cx, 3.6 * PT + i * 0.32 * PT, s, 0.18 * PT, "#24456E", BODY, "middle"))
    g.append(text(cx, h - 1.0 * PT, "oceanlive.org/help", 0.22 * PT, "#1B6FB8", HEADM, "middle"))
    g.append(text(cx, h - 0.6 * PT, "— Justice, Ocean Live", 0.16 * PT, "#5A7391", BODY, "middle",
                  extra='font-style="italic"'))
    return "\n".join(g)


FACES = {
    # name: (width_in, height_in, painter)
    "1-lid-top":      (L, W, face_lid),
    "2-front":        (L, D, face_front),
    "3-left-side":    (W, D, lambda w, h: face_side(w, h, "HANDLE WITH CARE", "Electronics inside · this side up")),
    "4-right-side":   (W, D, lambda w, h: face_side(w, h, "MADE FOR THE FISKER OCEAN", "SuperNova · by Ocean Live")),
    "5-back":         (L, D, face_back),
    "6-bottom":       (L, W, face_bottom),
    "7-inside-lid":   (L, W, face_inside_lid),
}


def svg_doc(w, h, body, x0=0, y0=0):
    return (f'<svg xmlns="http://www.w3.org/2000/svg" width="{w/PT}in" height="{h/PT}in" '
            f'viewBox="{x0} {y0} {w} {h}">{DEFS}\n{body}\n</svg>')


def render(svg, base, png_dpi=300, pdf=True):
    p = f"{OUT}/{base}.svg"
    open(p, "w").write(svg)
    if pdf:
        subprocess.run(["rsvg-convert", "-f", "pdf", "-o", f"{OUT}/{base}.pdf", p], check=True)
    if png_dpi:
        subprocess.run(["rsvg-convert", "-d", str(png_dpi), "-p", str(png_dpi), "-o", f"{OUT}/{base}.png", p], check=True)


def face_with_bleed(name, wi, hi, painter, guides=False):
    w, h, b = wi * PT, hi * PT, BLEED * PT
    body = f'<g>{painter(w, h)}</g>'
    if guides:
        body += (f'<rect x="0" y="0" width="{w}" height="{h}" fill="none" stroke="#FF2D55" stroke-width="0.75"/>'
                 f'<rect x="{SAFE*PT}" y="{SAFE*PT}" width="{w-2*SAFE*PT}" height="{h-2*SAFE*PT}" fill="none" '
                 f'stroke="#00C2FF" stroke-width="0.75" stroke-dasharray="4 3"/>')
    return svg_doc(w + 2 * b, h + 2 * b, body, -b, -b)


# ---------------- flat preview (approximate roll-end tuck-front dieline) -------------------------

def flat_preview():
    """Approximate RETF mailer flat, outside face up. NOT a die line for cutting: the supplier's
    template wins. Shows which art goes on which panel and which way up."""
    u = PT
    Lp, Wp, Dp = L * u, W * u, D * u
    tuck = 0.9 * u
    m = 0.6 * u
    x0 = m + 2 * Dp                          # center column left edge
    rows = [("tuck", tuck), ("lidflap", Dp), ("lid", Wp), ("back", Dp), ("base", Wp), ("front", Dp), ("frontin", Dp)]
    ys, y = {}, m
    for k, hh in rows:
        ys[k] = y; y += hh
    tw, th = x0 + Lp + 2 * Dp + m, y + m + 0.5 * u
    cut = 'fill="none" stroke="#E0245E" stroke-width="1.2"'
    fold = 'fill="none" stroke="#1A9E5C" stroke-width="1" stroke-dasharray="6 4"'
    g = [f'<rect width="{tw}" height="{th}" fill="#FFFFFF"/>']

    def place(name, x, y, w, h, rot):
        wi, hi, painter = FACES[name]
        fw, fh = wi * u, hi * u
        inner = painter(fw, fh)
        clip = f"c{name}{int(x)}{int(y)}"
        # rotate art so it reads correctly once folded
        if rot == 0:
            tr = f"translate({x} {y})"
        elif rot == 180:
            tr = f"translate({x+w} {y+h}) rotate(180)"
        elif rot == 90:
            tr = f"translate({x+w} {y}) rotate(90)"
        else:
            tr = f"translate({x} {y+h}) rotate(-90)"
        return (f'<clipPath id="{clip}"><rect x="{x}" y="{y}" width="{w}" height="{h}"/></clipPath>'
                f'<g clip-path="url(#{clip})"><g transform="{tr}">{inner}</g></g>')

    # visible-from-outside panels
    g.append(place("1-lid-top", x0, ys["lid"], Lp, Wp, 180))     # read from the front, top of art toward hinge
    g.append(place("5-back", x0, ys["back"], Lp, Dp, 0))
    g.append(place("6-bottom", x0, ys["base"], Lp, Wp, 0))
    g.append(place("2-front", x0, ys["front"], Lp, Dp, 180))     # front wall folds up off the base
    g.append(place("3-left-side", x0 - Dp, ys["base"], Dp, Wp, 90))
    g.append(place("4-right-side", x0 + Lp, ys["base"], Dp, Wp, -90))
    # tucked / inner panels: plain navy
    for k in ("tuck", "lidflap", "frontin"):
        g.append(f'<rect x="{x0}" y="{ys[k]}" width="{Lp}" height="{dict(rows)[k]}" fill="{DEEP}"/>')
    for x in (x0 - 2 * Dp, x0 + Lp + Dp):
        g.append(f'<rect x="{x}" y="{ys["base"]}" width="{Dp}" height="{Wp}" fill="{DEEP}"/>')
    # dust flaps on lid flap ends
    ear = Dp - 0.1 * u
    for x in (x0 - ear, x0 + Lp):
        g.append(f'<rect x="{x}" y="{ys["lidflap"]+3}" width="{ear}" height="{Dp-6}" fill="{DEEP}"/>')
        g.append(f'<rect x="{x}" y="{ys["lidflap"]+3}" width="{ear}" height="{Dp-6}" {cut}/>')
    # back-wall side tabs
    for x in (x0 - Dp * 0.9, x0 + Lp):
        g.append(f'<rect x="{x}" y="{ys["back"]+4}" width="{Dp*0.9}" height="{Dp-8}" fill="{DEEP}" />')
        g.append(f'<rect x="{x}" y="{ys["back"]+4}" width="{Dp*0.9}" height="{Dp-8}" {cut}/>')
    # outlines
    g.append(f'<path d="M{x0} {ys["lidflap"]} L{x0+Lp} {ys["lidflap"]} L{x0+Lp-0.3*u} {ys["tuck"]} '
             f'L{x0+0.3*u} {ys["tuck"]} Z" {cut}/>')
    g.append(f'<rect x="{x0}" y="{ys["lidflap"]}" width="{Lp}" height="{ys["frontin"]+Dp-ys["lidflap"]}" {cut}/>')
    g.append(f'<rect x="{x0-2*Dp}" y="{ys["base"]}" width="{Lp+4*Dp}" height="{Wp}" {cut}/>')
    for k in ("lid", "back", "base", "front", "frontin"):
        g.append(f'<line x1="{x0}" y1="{ys[k]}" x2="{x0+Lp}" y2="{ys[k]}" {fold}/>')
    g.append(f'<line x1="{x0}" y1="{ys["base"]+Wp}" x2="{x0+Lp}" y2="{ys["base"]+Wp}" {fold}/>')
    for x in (x0 - Dp, x0, x0 + Lp, x0 + Lp + Dp):
        g.append(f'<line x1="{x}" y1="{ys["base"]}" x2="{x}" y2="{ys["base"]+Wp}" {fold}/>')
    labels = {"tuck": "tuck tab (inside)", "lidflap": "lid front flap (tucks inside)",
              "frontin": "front wall, inner roll"}
    for k, s in labels.items():
        g.append(text(x0 + Lp / 2, ys[k] + dict(rows)[k] / 2 + 4, s, 10, MUTED, BODY, "middle"))
    g.append(text(m, th - 0.35 * u,
                  f"SuperNova mailer, inside {L:g} x {W:g} x {D:g} in. PREVIEW ONLY: red = cut, green dashed = fold. "
                  f"Drop the face files into the box maker's own template.", 11, "#333", BODY))
    return svg_doc(tw, th, "\n".join(g))


# ---------------- quick-start card, 5 x 7 in, two sides ----------------------------------------

def card_front(w, h):
    g = [f'<rect x="-20" y="-20" width="{w+40}" height="{h+40}" fill="url(#glow)"/>']
    g.append(logo(0.4 * PT, 0.4 * PT, 0.8 * PT))
    g.append(text(1.35 * PT, 0.78 * PT, "SUPERNOVA", 0.3 * PT, INK, HEAD, ls=0.05 * PT))
    g.append(text(1.37 * PT, 1.02 * PT, "QUICK START", 0.13 * PT, CYAN, HEADM, ls=0.12 * PT))
    y = 1.6 * PT
    g.append(text(0.45 * PT, y, "IN THE BOX", 0.13 * PT, CYAN, HEADM, ls=0.1 * PT))
    items = ["SuperNova unit", "ICC connector board", "Power lead and CAN lead",
             "Video cables and wake leads", "Spare 5 A fuses", "This card"]
    for i, s in enumerate(items):
        yy = y + 0.32 * PT + i * 0.27 * PT
        g.append(f'<rect x="{0.45*PT}" y="{yy-0.13*PT}" width="{0.15*PT}" height="{0.15*PT}" rx="2" '
                 f'fill="none" stroke="{MUTED}" stroke-width="1"/>')
        g.append(text(0.72 * PT, yy, s, 0.15 * PT, INK, BODY))
    y = 3.75 * PT
    g.append(text(0.45 * PT, y, "BEFORE YOU START", 0.13 * PT, CYAN, HEADM, ls=0.1 * PT))
    notes = ["Nothing is cut or spliced. Everything plugs in",
             "between the car's own connectors.",
             "Unplug it and the car is back to stock.",
             "Never fit a bigger fuse than the one supplied.",
             "Safety warning lights always stay on.",
             "Drive Assist is not self-driving."]
    for i, s in enumerate(notes):
        g.append(text(0.45 * PT, y + 0.3 * PT + i * 0.24 * PT, s, 0.14 * PT, INK, BODY))
    g.append(text(w / 2, h - 0.4 * PT, "Install guide and help: oceanlive.org/help", 0.14 * PT, MUTED,
                  HEADM, "middle"))
    return "\n".join(g)


def card_back(w, h):
    g = [f'<rect x="-20" y="-20" width="{w+40}" height="{h+40}" fill="#F4F8FC"/>']
    g.append(text(0.45 * PT, 0.75 * PT, "Three steps", 0.3 * PT, NAVY, HEAD))
    steps = [("1", "Read the install guide first", ["oceanlive.org/help. You or your installer",
                                                     "fit it; we help remotely if you get stuck."]),
             ("2", "Car off, then plug it in", ["Connector board between the car's plugs",
                                                "at the ICC. Video cards inline with the",
                                                "centre screen and driver display cables."]),
             ("3", "Pair it in the Ocean Live app", ["Sign in, scan the code on the unit,",
                                                     "and follow the checks in the app."])]
    y = 1.35 * PT
    for n, title, lines in steps:
        g.append(f'<circle cx="{0.65*PT}" cy="{y-0.06*PT}" r="{0.2*PT}" fill="{NAVY}"/>')
        g.append(text(0.65 * PT, y, n, 0.2 * PT, "#FFFFFF", HEAD, "middle"))
        g.append(text(1.05 * PT, y, title, 0.17 * PT, NAVY, HEAD))
        for i, s in enumerate(lines):
            g.append(text(1.05 * PT, y + 0.27 * PT + i * 0.23 * PT, s, 0.14 * PT, "#24456E", BODY))
        y += 0.55 * PT + len(lines) * 0.23 * PT
    # cover box, filled in per order
    by = h - 1.75 * PT
    g.append(f'<rect x="{0.45*PT}" y="{by}" width="{w-0.9*PT}" height="{1.1*PT}" rx="8" fill="#FFFFFF" '
             f'stroke="#C9D6E6" stroke-width="1"/>')
    g.append(text(0.65 * PT, by + 0.32 * PT, "YOUR COVER", 0.13 * PT, "#1B6FB8", HEADM, ls=0.1 * PT))
    g.append(f'<rect x="{0.65*PT}" y="{by+0.5*PT}" width="{0.15*PT}" height="{0.15*PT}" rx="2" fill="none" stroke="{NAVY}"/>')
    g.append(text(0.9 * PT, by + 0.63 * PT, "3 years of hardware and support", 0.14 * PT, NAVY, BODY))
    g.append(f'<rect x="{0.65*PT}" y="{by+0.78*PT}" width="{0.15*PT}" height="{0.15*PT}" rx="2" fill="none" stroke="{NAVY}"/>')
    g.append(text(0.9 * PT, by + 0.91 * PT, "90 days   ·   Serial: ______________", 0.14 * PT, NAVY, BODY))
    g.append(text(w / 2, h - 0.35 * PT, "Ocean Live LLC · oceanlive.org", 0.12 * PT, "#5A7391", BODY, "middle"))
    return "\n".join(g)


if __name__ == "__main__":
    for name, (wi, hi, painter) in FACES.items():
        render(face_with_bleed(name, wi, hi, painter), f"face-{name}")
        render(face_with_bleed(name, wi, hi, painter, guides=True), f"proof-{name}", png_dpi=100, pdf=False)
    render(flat_preview(), "flat-preview", png_dpi=60)
    for nm, fn in (("front", card_front), ("back", card_back)):
        render(face_with_bleed(nm, 5, 7, fn), f"card-{nm}")
    print("ok", OUT)
