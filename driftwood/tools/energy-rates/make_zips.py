#!/usr/bin/env python3
"""Makes the file by which Driftwood finds the electric utilities of a US ZIP code and those nearest to a place (car/UtilityAreas.kt).

    python3 -I make_zips.py <wattalog> <wattalog-nologo.sqlite> <folder> [--fetch]

From Wattalog, an open database of electricity companies: https://github.com/cariacou/wattalog (release v2027.1.5). <wattalog> is a copy of that
repository, <wattalog-nologo.sqlite> a file of its release. The table zip there says who may deliver to a ZIP code, likeliest first, from two
sources: Huggins, J. (2026): "U.S. Electric Utility Companies and Rates: Look-up by Zip Code (2025)", Open Energy Data Initiative, National
Laboratory of the Rockies, CC BY 4.0, https://data.openei.org/submissions/10259; and the counties each utility names in the US Energy Information
Administration's Form 861 (public domain). data/us/zip-codes.csv has the state of a ZIP code. <folder>: the US Census Bureau's gazetteer files of
ZIP code areas and of places (public domain); --fetch downloads them into it. Run it again after make_rates.py, then UtilityAreasTest.
Nothing but the Python standard library. It writes assets/rates/us_zips.dat.

What goes in: the utilities Driftwood has plans for, each under the name in us_rates.txt that fits the ZIP code's state ("PacifiCorp (Utah)");
one whose only plans are for another state is left out there. A small
town's own utility, "City of Pratt, Kansas", is the likeliest at its own town, whatever the sources say: in the ZIP code areas whose middle lies
in it, or else the nearest one; not where the state has two places of that name. In a town of more than SMALL such areas the sources decide:
Cleveland's and Columbus's own utilities are small beside the one around them.

Both sources spread a utility over whole counties, so neighbors overlap: good for offering a choice, not for making it.

The file (not .bin: the app leaves those uncompressed): lines in UTF-8, then bytes.
    driftwood-zips 1 <number of names> <number of lists> <number of ZIP codes>
    <a utility's name in us_rates.txt>                       one a name
    <the places of names in the above, between spaces>       one a list: who may deliver, likeliest first
    for the ZIP codes in rising order, one column after the other, a byte each: ZIP code minus the one before (high, low), list (high, low),
    latitude (high, low) and longitude (high, low) of the area's middle in hundredths of a degree, from -90 and -180; 0 0 0 0: not known
"""
import argparse
import csv
import io
import math
import pathlib
import re
import sqlite3
import sys
import urllib.request
import zipfile

ASSETS = pathlib.Path(__file__).resolve().parents[2] / "android/app/src/main/assets/rates"
YEAR = "2025"
STATES = dict(x.split("=") for x in """AL=Alabama AK=Alaska AZ=Arizona AR=Arkansas CA=California CO=Colorado CT=Connecticut DE=Delaware DC=District_of_Columbia
    FL=Florida GA=Georgia HI=Hawaii ID=Idaho IL=Illinois IN=Indiana IA=Iowa KS=Kansas KY=Kentucky LA=Louisiana ME=Maine MD=Maryland MA=Massachusetts MI=Michigan
    MN=Minnesota MS=Mississippi MO=Missouri MT=Montana NE=Nebraska NV=Nevada NH=New_Hampshire NJ=New_Jersey NM=New_Mexico NY=New_York NC=North_Carolina
    ND=North_Dakota OH=Ohio OK=Oklahoma OR=Oregon PA=Pennsylvania RI=Rhode_Island SC=South_Carolina SD=South_Dakota TN=Tennessee TX=Texas UT=Utah VT=Vermont
    VA=Virginia WA=Washington WV=West_Virginia WI=Wisconsin WY=Wyoming""".split())
STATES = {k: v.replace("_", " ") for k, v in STATES.items()}


def gazetteer(folder, what, fetch):
    name = f"{YEAR}_Gaz_{what}_national"
    path = folder / f"{name}.zip"
    if fetch:
        with urllib.request.urlopen(f"https://www2.census.gov/geo/docs/maps-data/data/gazetteer/{YEAR}_Gazetteer/{name}.zip", timeout=60) as r:
            path.write_bytes(r.read())
    with zipfile.ZipFile(path) as z, z.open(f"{name}.txt") as f:
        for r in csv.DictReader((line.rstrip() for line in io.TextIOWrapper(f, "utf-8-sig")), delimiter="|"):
            yield r, (float(r["INTPTLAT"]), float(r["INTPTLONG"])), math.sqrt(float(r["ALAND_SQMI"]) / math.pi)


def miles(a, b):
    return 3958.8 * math.radians(math.hypot(b[0] - a[0], (b[1] - a[1]) * math.cos(math.radians((a[0] + b[0]) / 2))))


def plain(place):
    """Without what it is: "Pratt city" is Pratt."""
    return re.sub(r" (city|town|village|borough|municipality|city and borough)$", "", place)


SMALL = 3         # ZIP code areas
STATE = re.compile(r"(?: \(|, )(%s)\)?$" % "|".join(STATES.values()))


def names_in(names, state):
    """Those of a number's names that are for this state: of "PacifiCorp" and "PacifiCorp (Utah)" one. "(Utah)" is for Utah only; a town's state says where it is, not whom it serves."""
    groups, there = {}, STATES.get(state)
    for n in names:
        groups.setdefault(STATE.sub("", n), []).append(n)
    for some in groups.values():
        here = [n for n in some if (m := STATE.search(n)) and m[1] == there] or [n for n in some if not n.endswith(")") or not STATE.search(n)]
        yield from here[:1]


def main():
    p = argparse.ArgumentParser()
    p.add_argument("wattalog", type=pathlib.Path)
    p.add_argument("database", type=pathlib.Path)
    p.add_argument("folder", type=pathlib.Path)
    p.add_argument("--fetch", action="store_true")
    a = p.parse_args()
    book = {}
    for line in (ASSETS / "us_rates.txt").read_text("utf-8").split("\n\n")[0].split("\n")[1:]:
        f = line.split("\t")
        if f[3]:
            book.setdefault(f[3], []).append(f[0])
    middle = {r["GEOID"]: at for r, at, _ in gazetteer(a.folder, "zcta", a.fetch)}
    states = {}
    with open(a.wattalog / "data/us/zip-codes.csv", encoding="utf-8-sig", newline="") as f:
        for r in csv.DictReader(f):
            states.setdefault(r["zip"][:3], r["state"])
            states[r["zip"]] = r["state"]
    serve, other = {}, set()
    with sqlite3.connect(f"{a.database.resolve().as_uri()}?mode=ro", uri=True) as db:
        for z, number in db.execute("SELECT z.zip, c.eiaid FROM zip z JOIN company c ON c.id = z.company WHERE c.eiaid IS NOT NULL ORDER BY z.zip, z.likely DESC"):
            state = states.get(z) or states.get(z[:3])
            fit = list(names_in(book.get(str(number), ()), state))
            if fit:
                serve.setdefault(z, []).extend(n for n in fit if n not in serve.get(z, ()))
            elif str(number) in book:
                other.add((str(number), state))
    places = {}
    for r, at, radius in gazetteer(a.folder, "place", a.fetch):
        if not r["NAME"].endswith(" CDP"):
            places.setdefault((plain(r["NAME"]).lower(), STATES.get(r["USPS"])), []).append((at, radius))
    towns = lost = 0
    for name in sorted({n for names in book.values() for n in names}):
        m = re.match(r"(?:City|Town|Village|Borough) of (.+), ([^,]+)$", name)
        if not m:
            continue
        found = places.get((m[1].lower(), m[2]), [])
        if len(found) != 1:
            lost += 1
            continue
        at, radius = found[0]
        away = sorted((miles(at, c), z) for z, c in middle.items() if abs(c[0] - at[0]) < .6)
        own = [z for d, z in away if d <= radius] or [z for d, z in away[:1] if d < 30]
        for z in own if len(own) <= SMALL else ():
            serve[z] = [name] + [n for n in serve.get(z, ()) if n != name]
        towns += 1
    names = sorted(set().union(*serve.values()))
    place = {n: i for i, n in enumerate(names)}
    sets = {"": 0}
    zips = sorted(set(serve) | set(middle))
    columns = [bytearray() for _ in range(8)]
    before = 0
    for z in zips:
        who = sets.setdefault(" ".join(str(place[n]) for n in serve.get(z, ())), len(sets))
        lat, lon = middle.get(z, (-90, -180))
        for k, v in enumerate((int(z) - before, who, round((lat + 90) * 100), round((lon + 180) * 100))):
            columns[2 * k].append(v >> 8)
            columns[2 * k + 1].append(v & 255)
        before = int(z)
    head = "\n".join([f"driftwood-zips 1 {len(names)} {len(sets)} {len(zips)}", *names, *sets, ""])
    (ASSETS / "us_zips.dat").write_bytes(head.encode() + b"".join(columns))
    print(f"{len(names)} names, {towns} towns' own ({lost} not found or twice); {len(zips)} ZIP codes, {len(serve)} with a utility; {len(sets)} lists")
    print(f"only plans of another state: {sorted(other)}")


if __name__ == "__main__":
    if sys.version_info < (3, 9):
        sys.exit("Python 3.9 or newer")
    main()
