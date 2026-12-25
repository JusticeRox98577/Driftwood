#!/usr/bin/env python3
"""The solar roof's lines, the light bar and the rear lamps on car_raw.png (car.js), cut out as car_top.webp.

Usage: comp.py [folder with car_raw.png, also for car_top.webp]     (needs Pillow)
"""
import sys
from pathlib import Path

from PIL import Image, ImageDraw, ImageFilter

DIR = Path(sys.argv[1]) if len(sys.argv) > 1 else Path(__file__).parent
SIZE, HEIGHT = 1200, 620        # the render's side; the finished picture's height
K = SIZE / 820                  # the numbers below are on a picture 820 wide
Z = 3                           # drawn three times as big, then made smaller: smooth edges
CX = 410                        # the car's axis

over = Image.new("RGBA", (SIZE * Z, SIZE * Z), (0, 0, 0, 0))
d = ImageDraw.Draw(over)


def at(x, y):
    return x * K * Z, y * K * Z


def line(points, colour, width):
    d.line([at(*p) for p in points], fill=colour, width=width, joint="curve")


def panel(x0, y0, x1, y1, rows, cols):
    """A dark roof panel with its cells."""
    d.rectangle([at(x0, y0), at(x1, y1)], fill=(9, 11, 12, 255), outline=(30, 34, 36, 255), width=5)
    for i in range(1, cols):
        x = x0 + (x1 - x0) * i / cols
        line([(x, y0 + 2), (x, y1 - 2)], (22, 26, 28, 255), 3)
    for i in range(1, rows):
        y = y0 + (y1 - y0) * i / rows
        line([(x0 + 2, y), (x1 - 2, y)], (22, 26, 28, 255), 3)


def bezier(p0, c0, c1, p1, n=60):
    out = []
    for i in range(n + 1):
        t = i / n
        a, b, c, e = (1 - t) ** 3, 3 * (1 - t) ** 2 * t, 3 * (1 - t) * t * t, t ** 3
        out.append(tuple(a * p0[k] + b * c0[k] + c * c1[k] + e * p1[k] for k in (0, 1)))
    return out


panel(319, 392, 501, 592, 10, 9)
panel(322, 600, 498, 716, 6, 9)
# the solar roof's lines: our own stepped pattern, the same on both sides of the axis
TEAL = (28, 86, 98, 255)
for dx, top, foot in ((76, 402, 576), (57, 412, 558), (38, 402, 540), (19, 412, 522)):
    half = [(dx, top), (dx, foot - 12), (dx - 9, foot - 12), (dx - 9, foot)]
    line([(CX - x, y) for x, y in half] + [(CX + x, y) for x, y in reversed(half)], TEAL, 5)
for dx, top, foot in ((74, 612, 706), (53, 626, 706), (32, 640, 706)):
    half = [(dx, foot), (dx, top + 12), (dx - 9, top + 12), (dx - 9, top)]
    line([(CX - x, y) for x, y in half] + [(CX + x, y) for x, y in reversed(half)], TEAL, 5)
for side in (1, -1):
    def lamp(points, colour, width):
        line(bezier(*[(CX - side * (CX - x), y) for x, y in points]), colour, width)
    lamp(((283, 134), (290, 100), (306, 70), (346, 58)), (255, 255, 255, 255), 22)
    lamp(((283, 690), (292, 730), (306, 752), (368, 764)), (120, 18, 14, 255), 9)

over = over.resize((SIZE, SIZE), Image.LANCZOS)
soft = Image.blend(Image.new("RGBA", over.size, (0, 0, 0, 0)), over.filter(ImageFilter.GaussianBlur(5)), .35)
car = Image.alpha_composite(Image.alpha_composite(Image.open(DIR / "car_raw.png").convert("RGBA"), soft), over)
l, t, r, b = car.getbbox()
car = car.crop((l - 4, t - 4, r + 4, b + 4))
car = car.resize((int(car.size[0] * HEIGHT / car.size[1]), HEIGHT), Image.LANCZOS)
car.save(DIR / "car_top.webp", quality=88, method=6)
print(DIR / "car_top.webp", car.size)
