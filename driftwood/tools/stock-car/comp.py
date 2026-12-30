#!/usr/bin/env python3
"""The app's pictures of the car from above, out of car.js's: the solar roof's lines and the front lamps are drawn here.

    car_top.webp                      closed
    car_front.webp, car_rear.webp     both front doors and the trunk open; both rear doors open: on a larger ground, the
                                      closed car's place begins at LEFT, 0 of it
    car_*_paint.webp                  for each: red the light on the painted body, green what shines on it, blue how much
                                      of the pixel is painted. Green's two lowest bits: 1, the open part changed this
                                      pixel; 2, it is on the open part's edge

ui/CarTop.kt puts them together. Usage: comp.py [folder with car.js's pictures, also for these]     (needs Pillow)
"""
import sys
from pathlib import Path

from PIL import Image, ImageChops, ImageDraw, ImageFilter

DIR = Path(sys.argv[1]) if len(sys.argv) > 1 else Path(__file__).parent
SIZE = (277, 620)               # the closed picture
GROUND = (522, 664)             # the others
LEFT = 122                      # where the closed one begins on them
X, Y = 473, 11                  # and on car.js's, which are twice as big
Z = 6                           # what is drawn here is drawn so much bigger, then made smaller: smooth edges


def picture(name, wide):
    i = Image.open(DIR / f"{name}.png").convert("RGBA")
    x, (w, h) = (X - 2 * LEFT, GROUND) if wide else (X, SIZE)
    return i.crop((x, Y, x + 2 * w, Y + 2 * h))


def small(i):
    return i.resize((i.width // 2, i.height // 2), Image.BOX)


# ---- drawn by us, in the closed picture's pixels ----

over = Image.new("RGBA", (SIZE[0] * Z, SIZE[1] * Z), (0, 0, 0, 0))
d = ImageDraw.Draw(over)


def line(points, colour, width):
    d.line([(x * Z, y * Z) for x, y in points], fill=colour, width=round(width * Z), joint="curve")


def panel(x0, y0, x1, y1, rows, cols):
    """A dark roof panel with its cells."""
    d.rectangle([x0 * Z, y0 * Z, x1 * Z, y1 * Z], fill=(9, 11, 12, 255))
    for i in range(1, cols):
        x = x0 + (x1 - x0) * i / cols
        line([(x, y0), (x, y1)], (22, 26, 28, 255), .5)
    for i in range(1, rows):
        y = y0 + (y1 - y0) * i / rows
        line([(x0, y), (x1, y)], (22, 26, 28, 255), .5)


panel(68, 272.5, 209.5, 393, 10, 9)
panel(68, 395, 209.5, 521.5, 10, 9)
# the solar roof's lines: our own stepped pattern, the same on both sides of the axis (ui/SolarSkyPage.kt runs along them)
TEAL = (28, 86, 98, 255)
for dx, edge, end in ((76, 373, 503), (57, 383, 490), (38, 373, 477), (19, 383, 464), (74, 660, 524), (53, 660, 541), (32, 660, 558)):
    turn = end + (-12 if end > edge else 12)
    half = [(dx, edge), (dx, turn), (dx - 9, turn), (dx - 9, end), (0, end)]
    for side in (1, -1):
        line([(138.5 + side * .82 * x, .82 * y - 26.5) for x, y in half], TEAL, .85)
# the front lamps, lit
for side in (1, -1):
    line([(138.75 + side * x, y) for x, y in ((102, 74), (100.5, 66), (97.5, 56), (92.5, 46), (86, 38), (78, 31.5), (68, 27), (57, 23.5))], (255, 255, 255, 255), 2)
over = over.resize(SIZE, Image.LANCZOS)


# ---- the three pictures ----

def spread(channel, whole):
    """[channel] of the [whole] pixels, carried on over the body's edge: a pixel half on it has the light of its neighbour."""
    out, done = Image.composite(channel, Image.new("L", channel.size), whole), whole
    for _ in range(4):
        near, there = out.filter(ImageFilter.MaxFilter(3)), done.filter(ImageFilter.MaxFilter(3))
        out, done = Image.composite(out, near, done), there
    return out


def share(part, whole):
    return Image.frombytes("L", part.size, bytes(min(255, round(255 * p / w)) if w > 8 else 0 for p, w in zip(part.tobytes(), whole.tobytes())))


def made(state, wide, under=None):
    """The car in [state], its own shadow or none under it, and its light, shine and painted share."""
    car = small(picture(f"raw_{state}", wide).convert("RGBa")).convert("RGBA")
    ours = Image.new("RGBA", car.size)
    ours.paste(over, (LEFT if wide else 0, 0))
    solid = car.getchannel("A")
    car = Image.alpha_composite(car, ours)
    car.putalpha(solid)
    light, _, body, _ = picture(f"shade_{state}", wide).split()
    whole = body.point(lambda v: 255 if v > 250 else 0)
    shine = picture(f"gloss_{state}", wide).getchannel("R")
    light, shine, body = (small(c) for c in (spread(light, whole), spread(shine, whole), body))
    body = share(ImageChops.multiply(body, ImageChops.invert(ours.getchannel("A"))), solid)
    if under:
        car = Image.alpha_composite(under(solid), car)
    return car, light, shine, body


def keep(name, car, light, shine, body, bits=None):
    car.save(DIR / f"{name}.webp", quality=88, method=6, exact=False)
    there = body.point(lambda v: 255 if v else 0)
    light, shine = (ImageChops.multiply(c, there) for c in (light, shine))
    shine = shine.point(lambda v: v & 252)
    if bits:
        shine = ImageChops.add(shine, bits)
    Image.merge("RGB", (light, shine, body)).save(DIR / f"{name}_paint.webp", lossless=True, method=6)
    for n in (f"{name}.webp", f"{name}_paint.webp"):
        print(n, (DIR / n).stat().st_size)


closed = made("closed", False)
keep("car_top", *closed)
flat = Image.new("RGBA", GROUND)
flat.paste(closed[0], (LEFT, 0))
for state, colours in (("front", ((128, 0, 0), (255, 0, 0), (128, 128, 0), (255, 255, 0))), ("rear", ((0, 128, 0), (0, 255, 0)))):
    def shadow(solid):
        """A soft one on the ground, under what stands out of the closed car."""
        out = ImageChops.subtract(solid, flat.getchannel("A"))
        dark = ImageChops.offset(out, 0, 3).filter(ImageFilter.GaussianBlur(5)).point(lambda v: v * 2 // 5)
        return Image.merge("RGBA", (*[Image.new("L", GROUND)] * 3, dark))

    car, *paint = made(state, True, shadow)
    # the doors and the tailgate themselves, by their colours
    part = Image.new("L", GROUND)
    ids = picture(f"ids_{state}", True).convert("RGB").resize(GROUND, Image.NEAREST)
    for c in colours:
        off = ImageChops.difference(ids, Image.new("RGB", GROUND, c)).split()
        off = ImageChops.lighter(ImageChops.lighter(*off[:2]), off[2])
        part = ImageChops.lighter(part, off.point(lambda v: 255 if v < 40 else 0))
    part = part.filter(ImageFilter.MaxFilter(5)).filter(ImageFilter.MinFilter(5))        # (no gaps round the glass)
    off = ImageChops.difference(car, flat).split()
    diff = ImageChops.lighter(ImageChops.lighter(off[0], off[1]), ImageChops.lighter(off[2], off[3]))
    changed = diff.point(lambda v: 255 if v > 5 else 0).filter(ImageFilter.MinFilter(3)).filter(ImageFilter.MaxFilter(5))
    edge = ImageChops.subtract(part, part.filter(ImageFilter.MinFilter(9)))
    bits = Image.frombytes("L", GROUND, bytes((1 if c else 0) + (2 if e else 0) for c, e in zip(changed.tobytes(), edge.tobytes())))
    keep(f"car_{state}", car, *paint, bits)
