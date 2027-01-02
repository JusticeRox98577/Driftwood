#!/usr/bin/env python3
"""Makes the utilities' pictures that Driftwood shows beside their names under Electricity rates (car/UtilityIcons.kt).

    python3 -I make_icons.py <wattalog> [--sheet <new folder>]

The pictures come from Wattalog, an open database of electricity companies: https://github.com/cariacou/wattalog (release v2027.1.1). <wattalog> is
a copy of that repository; used are data/us/companies.csv, logos/logos.csv and the pictures they name. Run it again when Wattalog or
assets/rates/us_rates.txt changed, then UtilityIconsTest. It writes assets/rates/icons/ anew and assets/utility-icons.NOTICE. Needs Pillow and numpy.

A utility and its picture are matched by the utility's number at the US Energy Information Administration, which both files have, never by
name. Out stay: utilities Driftwood doesn't list, pictures Wattalog itself calls doubtful (unless somebody looked: SEEN), pictures under 24
pixels, and what the sets below name.

What is done to a picture: a white box around the mark becomes transparent, from the edges inwards, so that white inside the mark stays; empty edges are cut; it is made smaller, to 64 pixels
at most (the list shows it at about 40 on the car). Never larger, and no color of a mark is changed. Hundreds of cooperatives have the sign of one association: of each such sign there is one picture, a clean one.

Each is then compared with the grounds the app has behind it. One that can't be seen on the dark ones or the light ones is marked so, and the
app draws a thin edge of light or shade around it there, unless the utility has a version of its own for dark grounds: then that one is there.

assets/rates/icons/index.txt, fields between tabs, a line a utility: <number> <picture> <marks> <picture for dark grounds, or nothing>
    marks: d, needs an edge on a dark ground; l, on a light one; or nothing. The pictures are WebP, each there once however many share it.
"""
import argparse
import csv
import hashlib
import io
import pathlib
import sys
from concurrent.futures import ThreadPoolExecutor

import numpy as np
from PIL import Image, ImageDraw

ASSETS = pathlib.Path(__file__).resolve().parents[2] / "android/app/src/main/assets"
MOST, LEAST = 64, 24
# What lies behind the list in the looks: cards of Stock, Driftwood, Ocean, Aurora, Terminal (ui/Theme.kt, ui/StockLook.kt)
DARK = ["#2f3033", "#0d3b4f", "#0a1e3a", "#1b123a", "#030804"]
LIGHT = ["#ffffff", "#d6d7dc"]

# What people looked at and decided, by number; look at the sheets again after Wattalog changed.
# A utility goes here that asks for its mark to be taken out:
REMOVED = set()
# The picture is another utility's of the same or a like name, or another town's:
NOT_THEIRS = set()
# Not the utility's or the town's sign but something else of the website's (a padlock, a photo, another club's), or nothing to be made out at this size:
UNCLEAR = set("2412 3701 3813 3986 6152 15385 18813".split())
# Called doubtful, but seen to be theirs: in the full logo too, or it names them:
SEEN = set("""182 560 719 765 1367 1896 2138 2144 2487 4295 4265 4390 5343 5551 5661 6617 6709 6803 7295 7559 8131 9128 10040 10321 10345 10536 10830 11124
    12825 12897 13444 13809 13963 14610 15048 15175 16604 17252 17599 17900 18125 19060 19273 20472 20639 20885 21533 24590 25060 27238 55982""".split())
# The full logo is the same mark in a better picture, and as good as square:
LOGO = {"1325", "1615", "3287", "3938", "5529", "9599", "11811", "15048", "16518", "20153"}
# How near a picture comes to one of the signs (mean difference of 255) to be taken for it: where the collection says it is shared, and elsewhere
SHARED, LIKE = 40, 25.5
# The same sign, by eye; and the same in a color of their own, which stays
SIGN = {"2502", "4509", "13962", "17603", "40222"}
OWN_COLOR = {"14238", "18956", "20997", "22646", "40221"}
# The associations' signs: whose picture of it stands for all.
SIGNS = ["15291", "5438", "7563"]   # the last only where the collection says so: some have him in black and white


def table(path):
    with open(path, encoding="utf-8", newline="") as f:
        return list(csv.DictReader(f))


def lab(rgb):
    c = np.asarray(rgb, float) / 255
    c = np.where(c > .04045, ((c + .055) / 1.055) ** 2.4, c / 12.92)
    xyz = c @ np.array([[.4124, .2126, .0193], [.3576, .7152, .1192], [.1805, .0722, .9505]]) / [.9505, 1, 1.089]
    f = np.where(xyz > .008856, np.cbrt(xyz), 7.787 * xyz + 16 / 116)
    return np.stack([116 * f[..., 1] - 16, 500 * (f[..., 0] - f[..., 1]), 200 * (f[..., 1] - f[..., 2])], -1), xyz[..., 1]


def near(m, n=1):
    """The mask, grown by n pixels."""
    for _ in range(n):
        p = np.pad(m, 1)
        m = m | p[:-2, 1:-1] | p[2:, 1:-1] | p[1:-1, :-2] | p[1:-1, 2:]
    return m


def lost(a, grounds):
    """The share of the mark that runs into the worst of the grounds: what can't be told from it, from the outside inwards up to what can."""
    a = np.pad(a, ((1, 1), (1, 1), (0, 0)))
    on = a[..., 3] > 127
    if not on.any():
        return 1
    color, light = lab(a[..., :3])
    worst = 0
    for g in grounds:
        gc, gl = lab([int(g[i:i + 2], 16) for i in (1, 3, 5)])
        ratio = (np.maximum(light, gl) + .05) / (np.minimum(light, gl) + .05)
        away = np.linalg.norm(color - gc, axis=-1)
        same = ~on | (ratio < 1.9) & (away < 42) | (ratio < 1.5) & (away < 75)     # a deep blue differs in color, yet is hard to see on a dark ground
        reached = ~on
        while True:
            more = near(reached) & same
            if (more == reached).all():
                break
            reached = more
        worst = max(worst, float((reached & on).sum() / on.sum()))
    return worst


def unboxed(a, told):
    """Without the white box around the mark, or None if there is none; told: the collection says there is one."""
    rgb, alpha = a[..., :3].astype(float), a[..., 3]
    solid = alpha > 127
    out = ~solid
    edge = solid & near(np.pad(out, 1, constant_values=True))[1:-1, 1:-1]
    h, w = alpha.shape
    ys, xs = np.nonzero(solid)
    if not len(ys) or solid.sum() < .72 * (np.ptp(ys) + 1) * (np.ptp(xs) + 1):
        return None
    paper = np.median(rgb[edge], 0)     # white, or the off-white of a picture of paper
    if paper.min() < 228:
        return None
    flat = solid & (np.abs(rgb - paper).max(-1) <= 14)
    if (flat & edge).sum() < (.35 if told else .8) * edge.sum():
        return None
    gone = flat & edge
    while True:
        more = near(gone) & flat
        if (more == gone).all():
            break
        gone = more
    gone |= out
    left = ~gone
    if left.sum() < .04 * solid.sum():
        return None
    # along the cut the pixels are a mixture of the mark and the box: take the box out of them. The mark's color is that of the pixel near by
    # that is furthest from the box's; where none is far, it is the noise of a picture that was compressed.
    band = left & near(gone, 2)
    diff = rgb - paper
    far = np.where(left, np.linalg.norm(diff, axis=-1), 0)
    color, most = rgb.copy(), far.copy()
    for dy in range(-2, 3):
        for dx in range(-2, 3):
            f = np.pad(far, 2)[2 + dy:h + 2 + dy, 2 + dx:w + 2 + dx]
            c = np.pad(rgb, ((2, 2), (2, 2), (0, 0)))[2 + dy:h + 2 + dy, 2 + dx:w + 2 + dx]
            color = np.where((f > most)[..., None], c, color)
            most = np.maximum(most, f)
    way = color - paper
    share = np.clip((diff * way).sum(-1) / np.maximum((way ** 2).sum(-1), 1), 0, 1)
    mix = band & (np.abs(diff - share[..., None] * way).max(-1) < 40)      # really that mixture, not a color of its own
    share = np.where(most < 90, share * most / 90, share)
    res = a.copy()
    res[..., 3] = np.where(gone, 0, np.where(mix, np.round(share * alpha), alpha))
    res[..., :3] = np.where(mix[..., None], np.round(color), a[..., :3])
    return res


def trimmed(a):
    ys, xs = np.nonzero(a[..., 3] > 12)
    return a[ys.min():ys.max() + 1, xs.min():xs.max() + 1] if len(ys) else a


def small(a):
    im = Image.fromarray(trimmed(a), "RGBA")
    k = MOST / max(im.size)
    if k >= 1:
        return im
    return im.convert("RGBa").resize([max(1, round(s * k)) for s in im.size], Image.Resampling.LANCZOS).convert("RGBA")


def prepared(path, told):
    """(the picture, whether a box went)"""
    a = np.asarray(Image.open(path).convert("RGBA"))
    cut = unboxed(a, told)
    return small(a if cut is None else cut), cut is not None


def look(im):
    """Small and on white, to compare two pictures by."""
    k = 40 / max(im.size)
    t = im.resize([max(1, round(n * k)) for n in im.size], Image.Resampling.BILINEAR)
    b = Image.new("RGBA", (40, 40), "white")
    b.alpha_composite(t, ((40 - t.width) // 2, (40 - t.height) // 2))
    return np.asarray(b)[..., :3].astype(float)


def weak(im, grounds):
    a = np.asarray(im)
    share = lost(a, grounds)
    square = (a[..., 3] > 127).mean() > .9
    # a colored square with its mark on it reads also where the square itself can't be told from the ground
    return share > (.9 if square else .2 if grounds is DARK else .3)


def written(im):
    b = io.BytesIO()
    im.save(b, "WEBP", method=6, quality=62, alpha_quality=50)
    return b.getvalue()


def main():
    p = argparse.ArgumentParser()
    p.add_argument("wattalog", type=pathlib.Path)
    p.add_argument("--sheet", type=pathlib.Path)
    a = p.parse_args()
    listed = {}
    for line in (ASSETS / "rates/us_rates.txt").read_text("utf-8").split("\n\n")[0].split("\n")[1:]:
        f = line.split("\t")
        if f[3]:
            listed.setdefault(f[3], []).append((f[0], f[2]))
    every = [r for r in table(a.wattalog / "data/us/companies.csv") if r["eiaid"]]
    rows = [r for r in every if r["eiaid"] in listed]
    if len({r["eiaid"] for r in rows}) != len(rows):
        sys.exit("a number twice in companies.csv")
    commons = {r["file"]: r for r in table(a.wattalog / "logos/logos.csv") if r["commons"]}
    done, lines, credits, cells, count = {}, [], {}, [], {}

    def note(what, r):
        count.setdefault(what, []).append(r["eiaid"])

    def picture(r, kind="icon"):
        path = (a.wattalog / r[kind]).resolve()
        if not path.is_relative_to(a.wattalog.resolve()):
            sys.exit(f"{path}")
        if path not in done:
            im, box = prepared(path, kind != "icon_for_dark" and r[kind + "_background"] == "white box")
            done[path] = im, "white box" * box, weak(im, DARK), weak(im, LIGHT)
        return path

    by = {r["eiaid"]: r for r in every}
    signs = [(picture(by[n]), by[n]) for n in SIGNS]
    looks = [look(done[p][0]) for p, _ in signs]
    for r in sorted(rows, key=lambda r: int(r["eiaid"])):
        n, of, source = r["eiaid"], r["icon_of"], r["icon_source"]
        if not r["icon"] or n in REMOVED | NOT_THEIRS | UNCLEAR:
            note("none in the collection" if not r["icon"] else "taken out by hand", r)
            continue
        if r["icon_confidence"] == "doubtful" and n not in SEEN:
            note("doubtful", r)
            continue
        path = picture(r)
        away = [float(np.abs(look(done[path][0]) - x).mean()) for x in looks]
        if of != "shared":
            away.pop()
        if n not in OWN_COLOR and (n in SIGN or min(away) < (SHARED if of == "shared" else LIKE)):
            path, sign = signs[away.index(min(away))]
            of, source = "shared", sign["icon_source"]
        elif n in LOGO or max(done[path][0].size) < LEAST:
            if not r["logo"]:
                note("too small", r)
                continue
            path = picture(r, "logo")
            w, h = done[path][0].size
            if max(w, h) < LEAST or max(w, h) > 1.5 * min(w, h):
                note("too small", r)
                continue
            of, source = r["logo_of"], r["logo_source"]
            note("the full logo", r)
        im, how, dark, light = done[path]
        own = picture(r, "icon_for_dark") if r["icon_for_dark"] and of != "shared" and path == picture(r) else None
        if own:
            dark = done[own][2]
            note("own version on dark", r)
        lines.append((n, path, "d" * dark + "l" * light, own))
        note(f"of: {of}", r)
        for what, yes in (("edge on dark", dark), ("edge on light", light), (how, how)):
            if yes:
                note(what, r)
        for c in commons.values():
            if c["page"] == source:
                credits.setdefault(c["page"], (c, []))[1].append(listed[n][0][0])
        cells.append((r, im, dark, light, how, own and done[own][0]))
    used = list(dict.fromkeys(p for _, path, _, own in lines for p in (path, own) if p))
    with ThreadPoolExecutor() as pool:
        files = {path: (hashlib.sha256(b).hexdigest()[:10] + ".webp", b) for path, b in zip(used, pool.map(lambda x: written(done[x][0]), used))}
    target = ASSETS / "rates/icons"
    target.mkdir(exist_ok=True)
    for old in target.iterdir():
        if old.suffix == ".webp" or old.name == "index.txt":
            old.unlink()
    for name, b in files.values():
        (target / name).write_bytes(b)
    (target / "index.txt").write_text("".join(f"{n}\t{files[path][0]}\t{marks}\t{files[own][0] if own else ''}\n" for n, path, marks, own in lines), "utf-8", newline="\n")
    notice(credits)
    for what, n in count.items():
        print(f"{what}: {len(n)} numbers, {sum(len(listed[x]) for x in n)} in the list")
    print(f"not in the collection: {len(set(listed) - {r['eiaid'] for r in rows})}; pictures: {len({f[0] for f in files.values()})}, {sum({f[0]: len(f[1]) for f in files.values()}.values())} bytes")
    if a.sheet:
        sheets(a.sheet, cells, listed)


def notice(credits):
    text = """Company pictures in rates/icons
===============================

The names and logos of the electricity companies are trademarks of their owners. They are here only so that a driver can recognise the
company. They are not under this project's MIT License, no right to them is given, and nobody endorses, sponsors or approved Driftwood by them.
They come from Wattalog, an open database of electricity companies (https://github.com/cariacou/wattalog), which has most from the companies'
own websites. An owner who wants one removed can open an issue at https://github.com/JusticeRox98577/Driftwood/issues.

Changed: made smaller, and a white box around a mark made transparent.

These come from Wikimedia Commons, under the licence its page there states:

"""
    links = {"CC BY-SA 4.0": " (https://creativecommons.org/licenses/by-sa/4.0/), and so is the picture here"}
    for page, (c, names) in sorted(credits.items(), key=lambda x: x[1][0]["commons"].lower()):
        if c["licence"] != "Public domain" and c["licence"] not in links:
            sys.exit(f"a licence to look at: {c['licence']} {page}")
        text += f"- {c['commons']}, by {c['author']}: {c['licence']}{links.get(c['licence'], '')}\n  {page}\n"
    (ASSETS / "utility-icons.NOTICE").write_text(text, "utf-8", newline="\n")


def edged(im, white):
    """About as the app draws it (car/UtilityIcons.kt), for the sheets."""
    m = 3
    a = Image.new("L", (im.width + 2 * m, im.height + 2 * m))
    a.paste(im.getchannel("A"), (m, m))
    a = np.asarray(a) / 255
    glow = np.zeros_like(a)
    for r, k in ((1, .8), (2, .5)):
        for t in np.linspace(0, 2 * np.pi, 12, endpoint=False):
            glow = np.maximum(glow, k * np.roll(a, (round(r * np.sin(t)), round(r * np.cos(t))), (0, 1)))
    out = Image.new("RGBA", (a.shape[1], a.shape[0]), (255, 255, 255, 0) if white else (0, 0, 0, 0))
    out.putalpha(Image.fromarray(np.uint8(glow * 255)))
    out.alpha_composite(im, (m, m))
    return out


def sheets(folder, cells, listed):
    """Contact sheets, to look at every picture: on dark, on light, each with its edge where it gets one."""
    folder.mkdir(parents=True)
    w, h, across, down = 232, 74, 8, 14
    groups = {"edge": [c for c in cells if c[2] or c[3]], "box": [c for c in cells if c[4]], "all": cells}
    for name, some in groups.items():
        for p in range(0, len(some), across * down):
            sheet = Image.new("RGB", (w * across, h * down), "white")
            d = ImageDraw.Draw(sheet)
            for k, (r, im, dark, light, how, own) in enumerate(some[p:p + across * down]):
                x, y = k % across * w, k // across * h
                for i, (ground, edge, white) in enumerate((("#2f3033", dark, True), ("#0d3b4f", dark, True), ("#ffffff", light, False), ("#d6d7dc", light, False))):
                    d.rectangle((x + 57 * i, y, x + 57 * i + 56, y + 57), fill=ground)
                    v = (own if own and white else im).copy()
                    v.thumbnail((48, 48), Image.Resampling.LANCZOS)
                    v = edged(v, white) if edge else v
                    sheet.paste(v, (x + 57 * i + 28 - v.width // 2, y + 28 - v.height // 2), v)
                d.text((x + 2, y + 59), f"{r['eiaid']} {listed[r['eiaid']][0][0]}"[:36], fill="black")
            sheet.save(folder / f"{name}-{p // (across * down) + 1:02}.png")


if __name__ == "__main__":
    main()
