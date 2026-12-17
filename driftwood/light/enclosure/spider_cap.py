"""Spider-port (DLC1) cap: twist-lock, no screws.

It covers the 8 Deutsch pins pushed into the spider port, so they can't be
knocked loose, and takes the cable's pull so the pins never do.

The interface numbers (bore 40.45 mm, 3 bayonet tracks 1.65 mm deep, about 85 degrees
of turn over 7 mm) were measured from the Pulse spider-port cap (MakerWorld
"Fisker Ocean spider port cap for Pulse", designed to fit the car's port). This
is a new part built around those measurements, not a copy: the screws are gone,
the lock clicks into a detent, and the cable is held by a zip tie on an inside
anchor.

Run:  python3 spider_cap.py     (needs manifold3d, numpy; matplotlib for the pictures)
Coordinates: Z = 0 is the open mouth that slides over the port; the closed end is at Z < 0.

Printing (Flashforge Creator 5 Pro): floor down, mouth up, no supports, one material. Black ASA
like the box (it sits under the dash too). PLA only for a test fit on the car.

The script ends with a CHECK. It cannot test the fit on the car (we have no drawing of the
port). It tests the cap against its own numbers: a plug the size of the port's coupling goes
in, a lug follows each track from entry to end and only touches the click bump, the cable
passes, and no wall is thinner than MIN_WALL.
"""
import math
import os
import sys

import numpy as np
from manifold3d import Manifold

sys.dont_write_bytecode = True   # no __pycache__ folder next to the print files
import enclosure as e  # noqa: E402  helpers: cyl_z, cone_z, box, round_hole, write_stl, render

HERE = os.path.dirname(os.path.abspath(__file__))
SEG = 96                # used for every round face of the cap (enclosure.py's own default is 64)
MIN_WALL = 2.0          # check: thinnest wall allowed outside the tracks
LUG_PLAY = 0.2          # check: the test lug is this much smaller than the track, per side
FOOT_CHAMFER = 0.4      # 45-degree chamfer on the edge that sits on the plate (elephant foot)

# ---- interface to the car's spider port (from the Pulse cap) ----
BORE_R = 20.25          # sliding fit over the port's coupling (Pulse: 20.22)
BORE_DEPTH = 21.5       # step inside that the port's front stops against
GROOVE_R = 21.95        # bayonet track depth (Pulse: 21.9)
GROOVE_W = 3.6          # track width along the axis (Pulse: about 3.5)
STARTS = (90.0, 210.0, 330.0)  # track entries, 120 degrees apart
# Track centre line (angle from its entry, Z), read from the Pulse cap slices.
TRACK = [(0, 1.5), (0, -1.0), (-10, -2.0), (-20, -3.2), (-30, -4.5), (-40, -5.4),
         (-50, -6.25), (-60, -6.9), (-70, -7.25), (-80, -7.5), (-88, -7.5)]
DETENT_AT = -76.0       # angle of the click bump (lug passes it, then rests behind it)
DETENT_H = 0.35         # how far the bump narrows the track

# ---- body ----
OUT_R = 24.75           # 49.5 mm outside
CAVITY_R = 18.9         # room for pin backs, crimps and wire bends
CAVITY_BOTTOM = -50.0
FLOOR_T = 3.0
CABLE_D = 7.0           # Cat5e jacket is about 5.5-6.2 mm
GRIP_RIBS = 18          # outside ribs to turn it by hand


def radial_cyl(theta_deg, z, d, r0, r1):
    """Short cylinder pointing out from the axis at angle theta, height z."""
    c = Manifold.cylinder(r1 - r0, d / 2, d / 2, 32).rotate((0, 90, 0)).translate((r0, 0, z))
    return c.rotate((0, 0, theta_deg))


def track(start):
    pts = [(start + a, z) for (a, z) in TRACK]
    segs = []
    for (a0, z0), (a1, z1) in zip(pts, pts[1:]):
        segs.append(Manifold.hull(radial_cyl(a0, z0, GROOVE_W, BORE_R - 1.0, GROOVE_R)
                                  + radial_cyl(a1, z1, GROOVE_W, BORE_R - 1.0, GROOVE_R)))
    t = segs[0]
    for s in segs[1:]:
        t = t + s
    return t


def detent(start):
    # a small rounded ridge on the track's lower flank, near the end: the lug
    # rides over it (DETENT_H) and then sits behind it, so vibration can't turn the cap off
    a = start + DETENT_AT
    flank = -7.5 - GROOVE_W / 2
    return radial_cyl(a, flank - 0.6 + DETENT_H, 1.2, BORE_R - 0.2, GROOVE_R - 0.05)


def make_cap():
    z_bot = CAVITY_BOTTOM - FLOOR_T
    # outside, with a small chamfer on the bottom edge (the edge on the print plate)
    body = e.cyl_z(0, 0, z_bot + FOOT_CHAMFER, 0, 2 * OUT_R, SEG) + e.cone_z(0, 0, z_bot, z_bot + FOOT_CHAMFER + 0.01, 2 * (OUT_R - FOOT_CHAMFER), 2 * OUT_R, SEG)
    # grip ribs on the outside (lower half, clear of the mouth)
    rib = Manifold.cube((1.2, 1.6, (-12) - z_bot - FOOT_CHAMFER)).translate((OUT_R - 0.6, -0.8, z_bot + FOOT_CHAMFER))
    for i in range(GRIP_RIBS):
        body = body + rib.rotate((0, 0, 360.0 * i / GRIP_RIBS))
    # bore + cavity. round_hole() makes the many-sided "circle" touch the true circle with its
    # flats, so the bore is never smaller than BORE_R (it used to be 0.05 mm small).
    body = body - e.cyl_z(0, 0, -BORE_DEPTH, 1, e.round_hole(2 * BORE_R, SEG), SEG)
    body = body - e.cyl_z(0, 0, CAVITY_BOTTOM, -BORE_DEPTH + 0.01, 2 * CAVITY_R, SEG)
    # 45-degree chamfer from the bore down to the cavity (no overhang when printed mouth-up)
    body = body - Manifold.cylinder(BORE_R - CAVITY_R, CAVITY_R, BORE_R, SEG).translate((0, 0, -BORE_DEPTH - (BORE_R - CAVITY_R) + 0.01))
    # mouth lead-in chamfer
    body = body - Manifold.cylinder(1.0, BORE_R, BORE_R + 1.0, SEG).translate((0, 0, -0.99))
    # bayonet tracks with a click detent each
    for s in STARTS:
        body = body - track(s)
        body = body + (detent(s) - e.cyl_z(0, 0, -20, 2, e.round_hole(2 * BORE_R, SEG) + 0.02, SEG))
    # cable exit through the floor (off-centre, next to the tie anchor), with chamfers
    cx = -6.0
    body = body - e.cyl_z(cx, 0, z_bot - 1, CAVITY_BOTTOM + 1, e.round_hole(CABLE_D, SEG), SEG)
    body = body - Manifold.cylinder(1.5, CABLE_D / 2 + 1.5, CABLE_D / 2, SEG).translate((cx, 0, z_bot - 0.01))
    # zip-tie anchor inside, beside the exit: a block with a tunnel across it
    ax = cx + CABLE_D / 2 + 1.0
    anchor = e.box(ax, -5, CAVITY_BOTTOM - 0.01, ax + 6.0, 5, CAVITY_BOTTOM + 7.0)
    # tunnel along X (towards the cable): the tie goes through it and round the cable
    anchor = anchor - e.box(ax - 1, -2.0, CAVITY_BOTTOM + 1.0, ax + 7, 2.0, CAVITY_BOTTOM + 3.0)
    body = body + (anchor ^ e.cyl_z(0, 0, CAVITY_BOTTOM - 1, 0, 2 * CAVITY_R - 0.4, SEG))
    return body, z_bot


def check(cap, z_bot):
    """Self-check (see the top of the file). Returns True when everything passes."""
    ok = True
    print("\nCheck (the cap against its own numbers; NOT a fit check on the car):")

    def line(what, good, detail):
        nonlocal ok
        ok = ok and good
        print("  %-46s %s  %s" % (what, detail, "OK" if good else "FAIL"))

    line("one solid piece", len(cap.decompose()) == 1 and cap.status().name == "NoError", "%d piece(s)" % len(cap.decompose()))
    # the port's coupling as a plain plug, 0.1 mm smaller in radius than the bore
    plug = e.cyl_z(0, 0, -BORE_DEPTH + 0.1, 5, 2 * (BORE_R - 0.1), SEG)
    ov = (plug ^ cap).volume()
    line("coupling plug %.1f mm goes in to the step" % (2 * (BORE_R - 0.1)), ov < 0.01, "overlap %.3f mm3" % ov)
    # a lug walking each track: free everywhere, except that it must touch the click bump
    for s in STARTS:
        free, bump = 0.0, 0.0
        steps = []
        for (a0, z0), (a1, z1) in zip(TRACK, TRACK[1:]):
            for t in np.linspace(0, 1, 6, endpoint=False):
                steps.append((a0 + (a1 - a0) * t, z0 + (z1 - z0) * t))
        steps.append(TRACK[-1])
        for (a, z) in steps:
            lug = radial_cyl(s + a, z, GROOVE_W - 2 * LUG_PLAY, BORE_R - 0.5, GROOVE_R - LUG_PLAY)
            ov = (lug ^ cap).volume()
            if abs(a - DETENT_AT) < 6:
                bump = max(bump, ov)
            else:
                free = max(free, ov)
        line("track at %3.0f deg: lug runs free" % s, free < 0.01, "worst overlap %.3f mm3" % free)
        line("track at %3.0f deg: lug meets the click bump" % s, bump > 0.01, "overlap %.3f mm3 at the bump" % bump)
    cable = e.cyl_z(-6.0, 0, z_bot - 5, CAVITY_BOTTOM + 5, 6.2, SEG)   # Cat5e at its fattest
    ov = (cable ^ cap).volume()
    line("6.2 mm cable through the floor hole", ov < 0.01, "overlap %.3f mm3" % ov)
    wall = OUT_R - GROOVE_R
    line("wall outside the tracks", wall >= MIN_WALL, "%.2f mm (needs %.1f)" % (wall, MIN_WALL))
    b = cap.bounding_box()
    line("fits the %d mm plate height" % e.PLATE_Z, b[5] - b[2] <= e.PLATE_Z, "%.1f mm tall" % (b[5] - b[2]))
    print("CAP CHECK:", "PASS" if ok else "FAIL")
    return ok


def main():
    cap, z_bot = make_cap()
    printed = cap.translate((0, 0, -z_bot))  # floor on the bed, mouth up
    e.write_stl(printed, os.path.join(HERE, "spider-port-cap.stl"))
    print("cap: %.1f mm diameter, %.1f mm tall, %.1f cm3 (about %.0f g in ASA)" % (2 * OUT_R + 1.2, -z_bot, cap.volume() / 1000, cap.volume() / 1000 * 1.07))
    ok = check(cap, z_bot)
    # a short section view to check the tracks
    half = cap ^ e.box(-30, 0, z_bot - 1, 30, 30, 2)
    e.render([(half, "#d9d4c7")], os.path.join(HERE, "preview-spider-cap-section.png"), 20, -90,
             "Spider-port cap, cut in half: bore, twist-lock tracks, cable exit, tie anchor")
    e.render([(printed, "#d9d4c7")], os.path.join(HERE, "preview-spider-cap.png"), 35, -60,
             "Spider-port cap as printed (mouth up)")
    return ok


if __name__ == "__main__":
    raise SystemExit(0 if main() else 1)
