#!/usr/bin/env python3
"""Makes the list of US home electricity plans that Driftwood offers under Electricity rates (car/RateBook.kt).

    python3 -I make_rates.py <wattalog>

The plans come from Wattalog, an open database of electricity companies: https://github.com/cariacou/wattalog (release v2027.1.2). <wattalog> is a copy of that
repository; used are data/us/plans.json, companies.json and plans-left-out.csv, and data/_plans. Wattalog has them from the Utility Rate Database of
OpenEI, National Laboratory of the Rockies, by D. Zimny-Schmitt and J. Huggins (https://openei.org/wiki/Utility_Rate_Database, CC0 1.0, its catalogue
page CC BY 4.0); from Ratebook, those checked there (https://github.com/cbetz/ratebook, data CC0 1.0); and read by itself in the companies' own tariffs: only these
are called checked here. Run it again when Wattalog changed, then RateBookTest, and beside this file make_icons.py for the utilities' pictures and
make_zips.py for where they deliver. Nothing but the Python standard library.

What stays out, and why, is in Wattalog's plans-left-out.csv. Out stay here besides:
  - plans that Wattalog marks as no longer in the company's tariff, or closed to new customers (not_current)
  - plans for the energy alone
  - of two with the same name of one utility the older one
  - a plan for the delivery alone where there is one of that name with the supply, no more than a year and a half older
Of a plan with steps the first one counts (flag t), a charge for peak power is not in it (flag d), nor are daily charges. Nothing is corrected here.

The file, in UTF-8, one thing a line, fields between tabs:
    driftwood-rates 1 <day of the newest entry, yyyymmdd>
    <utility> <number of plans> <newest update, yyyymmdd> <its number at the US Energy Information Administration, or nothing> <day its tariff was checked, yyyymmdd or nothing> <day from which all its checked prices are others, or nothing>      one a utility, by name
    (an empty line)
    =<the utility's place in that list, from 0>                                  then its plans: the checked ones first, then by year, newest first:
    <plan> <in force since, yyyymmdd or nothing> <updated or checked, yyyymmdd> <flags> <prices, dearest first> <hours, as car/Tariff.kt writes them> <holidays that count as weekend, and S where a Saturday does not, or nothing> <names it had before, between |> <day from which its price is another, yyyymmdd or nothing>
Flags: t, d, as above; p: the delivery only; c: checked in the company's own tariff. At the end of a line nothing is written for empty fields.
"""
import collections
import csv
import gzip
import json
import pathlib
import sys

TARGET = pathlib.Path(__file__).resolve().parents[2] / "android/app/src/main/assets/rates/us_rates.txt"
OLD = 15000       # a year and a half between two days as yyyymmdd: what the app calls old


def day(text):
    return (text or "").replace("-", "")


def line(*fields):
    return "\t".join(fields).rstrip("\t")


def entry(p):
    """A plan of Wattalog's -> what its line has."""
    first = [steps[0][0] for steps in p["prices"]]
    flags = "t" * any(len(s) > 1 for s in p["prices"]) + "d" * bool(p.get("demand")) + "p" * (p.get("includes") == "delivery") + "c" * bool(p.get("checked"))
    hours, prices = p["hours"], [round(x, 5) for x in first]
    if prices != sorted(set(prices), reverse=True):
        hours, prices = again(hours, prices)
    return dict(name=p["name"], since=day(p.get("since") or p.get("effective")), updated=max(day(p["updated"]), day(p.get("checked"))), flags=flags,
                prices=",".join(f"{x:.5f}".rstrip("0").rstrip(".") for x in prices), hours=hours, changes=day(p.get("next_change")), holidays=" ".join(filter(None, [p.get("holidays"), "S" * (p.get("saturday") == "weekday")])), was=[])


def again(hours, prices):
    """Prices that differ in their later steps only are one here: the letters anew, dearest first, and hours next to each other at one price as one part."""
    order = sorted(set(prices), reverse=True)
    if len(order) == 1:
        return "", order

    def anew(text):
        out, last, k = "", None, 0
        while k < len(text):
            end = k + 1
            while end < len(text) and text[end].isdigit():
                end += 1
            letter = chr(97 + order.index(prices[ord(text[k]) - 97]))
            if letter != last:
                out += letter + text[k + 1:end]
            last, k = letter, end
        return out
    months, rest = hours.split("|")
    seasons, place = [], {}
    for k, s in enumerate(rest.split(";")):
        days = [anew(d) for d in s.split("/")]
        s = days[0] if len(set(days)) == 1 else "/".join(days)
        if s not in seasons:
            seasons.append(s)
        place[chr(97 + k)] = chr(97 + seasons.index(s))
    return "".join(place[m] for m in months) + "|" + ";".join(seasons), order


def earlier(wattalog):
    """{(company, key of a checked plan): the names of the entries it took the place of}: a saved plan may still be called so."""
    with open(wattalog / "data/us/plans-left-out.csv", encoding="utf-8-sig", newline="") as f:
        names = {r["key"]: r["name"] for r in csv.DictReader(f)}
    return {(f.stem, p["code"]): [names[k] for k in p.get("instead_of", []) if k in names]
            for f in sorted((wattalog / "data/_plans").glob("*.json")) for p in json.loads(f.read_text("utf-8"))["plans"]}


def main(wattalog, target=TARGET):
    us = wattalog / "data/us"
    plans = json.loads((us / "plans.json").read_text("utf-8"))
    companies = {c["id"]: c for c in json.loads((us / "companies.json").read_text("utf-8"))}
    numbers = {i: str(c.get("eiaid") or "") for i, c in companies.items()}
    was = earlier(wattalog)
    books, number, out = collections.defaultdict(dict), {}, collections.Counter()
    for p in plans:
        if p.get("not_current"):
            out["no longer in the tariff"] += 1
            continue
        if p.get("includes") == "supply":
            out["the energy alone"] += 1
            continue
        e = entry(p)
        e["was"] = was.get((p["company"], p["key"]), []) if p.get("checked") else []
        # OpenEI's name of it, which tells the states apart and is in saved plans; a company that OpenEI doesn't have goes by its own
        utility, key = p.get("utility") or companies[p["company"]]["name"], (e["name"], "p" in e["flags"])
        if number.setdefault(utility, numbers[p["company"]]) != numbers[p["company"]]:
            sys.exit(f"{utility}: more than one number")
        had = books[utility].get(key)
        if had:
            out["older, same name"] += 1
        if not had or ("c" in e["flags"], e["updated"], e["since"]) > ("c" in had["flags"], had["updated"], had["since"]):
            books[utility][key] = e
    for book in books.values():
        for name in [n for n, part in book if part and (n, False) in book]:
            if int(book[name, True]["updated"]) - int(book[name, False]["updated"]) < OLD:
                del book[name, True]
                out["with the supply as well"] += 1
        # a name that two plans had, or that one still has, tells nothing
        names = collections.Counter([n for n, _ in book] + [n for e in book.values() for n in set(e["was"])])
        for e in book.values():
            e["was"] = sorted(n for n in set(e["was"]) if names[n] == 1 and "|" not in n)
    newest = max(e["updated"] for b in books.values() for e in b.values())
    # "(Utility Company)" only tells two of one name apart
    short = collections.defaultdict(list)
    for u in books:
        short[u.replace(" (Utility Company)", "")].append(u)
    shown = {us[0]: s for s, us in short.items() if len(us) == 1}
    order = sorted(books, key=lambda u: (shown.get(u, u).lower(), u))
    lines = [f"driftwood-rates 1 {newest}"]
    for u in order:
        all_ = books[u].values()
        ends = [e["changes"] for e in all_ if "c" in e["flags"]]
        last = max(ends) if ends and all(ends) else ""
        lines.append(line(shown.get(u, u), str(len(all_)), max(e["updated"] for e in all_), number[u], max((e["updated"] for e in all_ if "c" in e["flags"]), default=""), last))
    lines.append("")
    for i, u in enumerate(order):
        lines.append(f"={i}")
        for e in sorted(books[u].values(), key=lambda e: ("c" not in e["flags"], -int(e["updated"][:4]), e["name"].lower(), e["name"], e["flags"])):
            lines.append(line(e["name"], e["since"], e["updated"], e["flags"], e["prices"], e["hours"], e["holidays"], "|".join(e["was"]), e["changes"]))
    text = "\n".join(lines) + "\n"
    target.write_text(text, "utf-8", newline="\n")
    print(f"{sum(map(len, books.values()))} plans of {len(books)} utilities, up to {newest}: {len(text.encode())} bytes, {len(gzip.compress(text.encode()))} compressed")
    print("left out:", dict(out), "- checked:", sum("c" in e["flags"] for b in books.values() for e in b.values()), "- delivery only:", sum(k[1] for b in books.values() for k in b))


if __name__ == "__main__":
    main(*map(pathlib.Path, sys.argv[1:]))
