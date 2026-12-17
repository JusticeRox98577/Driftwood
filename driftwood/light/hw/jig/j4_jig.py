"""J4 flashing jig for the Nova Light: Dupont male pins pressed onto the Tag-Connect pads.

Frame: origin at J4's centre, board top surface Z=0, +X toward the SIM holder, +Y away from
the board's bottom edge (the edge is at Y=-4.7). Pads 2, 4, 5 get contact pins (tilted so the
2.54 mm housings fit). A wall on the board's bottom edge and a tab against the SIM holder place it.
Run: python3 j4_jig.py  ->  j4_jig.stl (already flipped: flat top on the bed, no supports).
"""
import math, numpy as np, manifold3d as m3, trimesh

SOCK = 2.90      # Dupont housing socket (2.54 nominal + FDM shrink); 2.80 if loose, 3.00 if tight
CHAN = 1.2       # metal pin channel
Z_SH = 4.2       # shoulder: where a housing bottoms out
TOP = 10.0       # flat top (goes on the bed); 6 mm of housing grip is enough
WALL = 0.9
TILT = math.radians(35)
A2, A4, A5 = 45, -45, 180

pegs = []   # the NPTH holes are not used
pins = [((0.635, 1.27), A2), ((0.635, 0.0), A4), ((-0.635, -1.27), A5)]   # pads 2, 4, 5

def axis(p, ang, tilt):
    a = math.radians(ang)
    d = np.array([math.sin(tilt) * math.cos(a), math.sin(tilt) * math.sin(a), math.cos(tilt)])
    return np.array([p[0], p[1], 0.0]), d

def place(solid, tip, d, ang):
    # solid is built along +Z from the tip; rotate about Z (face toward splay), tilt, translate
    tilt = math.degrees(math.acos(d[2]))
    return solid.rotate([0, 0, 0]).rotate([0, tilt, 0]).rotate([0, 0, ang]).translate(list(tip))

def prism(w, z0, z1, d):
    # square prism along the axis between heights z0 and z1 (measured in Z)
    L0, L1 = z0 / d[2], z1 / d[2]
    return m3.Manifold.cube([w, w, L1 - L0]).translate([-w / 2, -w / 2, L0])

def cyl(r, z0, z1, d):
    L0, L1 = z0 / d[2], z1 / d[2]
    return m3.Manifold.cylinder(L1 - L0, r, r, 32).translate([0, 0, L0])

axes = [(axis(p, 0, 0), 0) for p in pegs] + [(axis(p, a, TILT), a) for p, a in pins]

# outer body: hull of a base block and each socket's outer wall at the top
parts = [m3.Manifold.cube([6.0, 8.9, Z_SH]).translate([-3.4, -4.7, 0])]
for (tip, d), a in axes:
    parts.append(place(prism(SOCK + 2 * WALL, Z_SH, TOP + 3, d), tip, d, a))
body = m3.Manifold.batch_hull(parts)
body = body ^ m3.Manifold.cube([60, 60, TOP]).translate([-30, -30, 0])   # flat top, nothing below Z=0

# underside: clear 1.5 mm everywhere except three feet; 3 mm over the SIM holder (X > 2.4)
feet = [([-2.5, -4.6], [4.8, 2.7]), ([-2.75, -1.0], [1.0, 3.5]), ([1.45, -1.5], [0.85, 2.5])]
under = m3.Manifold.cube([60, 60, 1.5]).translate([-30, -30, -0.01])
for (x, y), (w, h) in feet:
    under = under - m3.Manifold.cube([w, h, 2]).translate([x, y, -0.5])
body = body - under - m3.Manifold.cube([30, 60, 3.0]).translate([2.4, -30, -0.01])

# sockets and channels
for (tip, d), a in axes:
    body = body - place(prism(SOCK, Z_SH, TOP + 5, d), tip, d, a)
    body = body - place(cyl(CHAN / 2, -1, Z_SH + 0.5, d), tip, d, a)

# location without the NPTH holes:
#  - Y: a wall against the board's bottom edge (Y=-4.7), next to J4
#  - X: a tab against the SIM holder's left wall. From the SIM304-TZ7P 3D model: the metal wall is
#    at x=-6.19 from the holder's centre (board x 168.0), i.e. board x 161.81 = jig X +3.61, from
#    0.68 to 1.25 mm high, running from board y 93.9 to 107.4.
# Both grow straight from the top face, so it prints upside down with no supports.
G = 0.30
EB = -4.7 - G
LOW = -2.4                                                                    # wall reaches below the board top
wall_b = (m3.Manifold.cube([4.8, 1.5, TOP - LOW]).translate([-2.5, EB - 1.5, LOW])
          + m3.Manifold.cube([4.8, EB + 1.5 + 4.0, TOP]).translate([-2.5, EB - 1.5, 0.0]))
SIM_X = 3.61 - 0.25                                                           # tab face, 0.1 mm off the holder
tab = m3.Manifold.cube([SIM_X - 2.0, 5.0, TOP - 0.75]).translate([2.0, -1.5, 0.75])   # board y 99.8-104.8
body = body + wall_b + tab
# printed pegs into J4's three 0.99 mm locating holes (these set the position; the wall and tab
# are now only rough guides, with extra clearance so they never fight the pegs)
for x, y in [(0.0, 2.54), (-1.016, -2.54), (1.016, -2.54)]:
    body = body + m3.Manifold.cylinder(1.0, 0.40, 0.33, 24).translate([x, y, -1.0])       # peg, 1 mm into the board
    body = body + m3.Manifold.cylinder(1.6, 0.75, 0.75, 24).translate([x, y, 0.0])        # stem up to the body
for (tip, d), a in axes:                                                      # re-cut sockets through the add-ons
    body = body - place(prism(SOCK, Z_SH, TOP + 5, d), tip, d, a)
    body = body - place(cyl(CHAN / 2, -1, Z_SH + 0.5, d), tip, d, a)

# lead-in at each socket mouth (the print's first layers, where elephant's foot shrinks holes)
for (tip, d), a in axes:
    body = body - place(prism(SOCK + 0.5, TOP - 0.8, TOP + 5, d), tip, d, a)

# sanity: sockets must not touch each other
socks = [place(prism(SOCK + 0.6, Z_SH, TOP, d), tip, d, a) for (tip, d), a in axes]
for i in range(len(socks)):
    for j in range(i + 1, len(socks)):
        v = (socks[i] ^ socks[j]).volume()
        assert v < 1e-6, f"sockets {i},{j} too close ({v:.3f} mm3)"

for (tip, d), a in axes:                                                      # pin paths must be clear
    v = (place(cyl(0.3, 0.2, TOP - 0.2, d), tip, d, a) ^ body).volume()
    assert v < 1e-6, f"pin path blocked ({v:.3f} mm3)"

out = body.rotate([180, 0, 0]).translate([0, 0, TOP])   # upside down for printing: a ROTATION (a mirror would swap the pad columns)
mesh = out.to_mesh()
tm = trimesh.Trimesh(vertices=mesh.vert_properties[:, :3], faces=mesh.tri_verts)
tm.export(__file__.replace('.py', '.stl'))
print("volume %.0f mm3, size %s" % (tm.volume, np.round(tm.extents, 1)))
