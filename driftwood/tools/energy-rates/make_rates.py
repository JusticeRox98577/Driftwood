#!/usr/bin/env python3
"""Makes the list of US home electricity plans that Driftwood offers under Electricity rates (car/RateBook.kt).

Two sources. The Utility Rate Database (URDB) of OpenEI, National Laboratory of the Rockies (formerly NREL), by D. Zimny-Schmitt and
J. Huggins: https://openei.org/wiki/Utility_Rate_Database. That page is under CC0 1.0, and its catalogue page
(https://data.openei.org/submissions/5) under CC BY 4.0: Driftwood names the source and says what was changed, which is
enough for both. And Ratebook, https://github.com/cbetz/ratebook, packages/ratebook-data/dataset, whose data is under CC0 1.0
(LICENSE-DATA): of it only the plans somebody checked against the utility's own rate sheet (provenance.last_verified), with supply,
delivery and riders in the price and the utility's holidays. Such a plan takes the place of URDB's, unless that one is newer.

To refresh it before a release, with a new folder for what it downloads:

    python3 -I make_rates.py --fetch <new folder> ../../android/app/src/main/assets/rates/us_rates.txt

(without --fetch: what is in the folder already), then run RateBookTest, and beside this file make_icons.py for the utilities' pictures and make_zips.py for where they deliver. Nothing but the Python standard library.

What goes in: residential plans without an end date, whose price per kWh is known for every hour. What doesn't:
  - plans for the energy alone
  - a price below 0, or of $1.50 and more in the normal hours: entry errors, and critical-peak plans, which list their few
    event days as if they were every day
  - an older entry with the same utility and name
  - a plan for the delivery alone where there is one of that name with the supply, no more than a year and a half older
Where the supply is bought separately, a plan may hold the delivery only; URDB says so, in a field or in words: flag p.
Of a plan with tiers the first one counts (flag t), a charge for peak power is not in it (flag d), nor are daily charges. Periods with
the same price are one. Nothing is corrected by hand.

The file, in UTF-8, one thing a line, fields between tabs:
    driftwood-rates 1 <day of the newest entry, yyyymmdd>
    <utility> <number of plans> <newest update, yyyymmdd> <its number at the US Energy Information Administration, or nothing>      one a utility, by name
    (an empty line)
    =<the utility's place in that list, from 0>                                                        then its plans, newest first:
    <plan> <in force since, yyyymmdd or nothing> <updated, yyyymmdd> <flags> <prices, dearest first> <hours, as car/Tariff.kt writes them> <holidays that count as weekend, or nothing>
"""
import csv
import gzip
import json
import os
import re
import sys
import urllib.request
import zipfile

MOST = 1.5
URDB = ("usurdb.csv.gz", "https://openei.org/apps/USURDB/download/usurdb.csv.gz")
RATEBOOK = ("ratebook.zip", "https://codeload.github.com/cbetz/ratebook/zip/refs/heads/main")
DELIVERY = re.compile(r"(delivery|distribution) only|\(unbundled\)|supply charge is not included|does not include any charges associated with generation", re.I)
# Ratebook's plans that don't name their entry in URDB: what they are called there, or None.
CALLED = {"pge-ev2-a": "Electric Vehicle EV2 (Sch)", "sce-tou-d-prime": "TOU-D-PRIME", "sdge-ev-tou-5": "EV-TOU-5"}
# What a utility's own page says where URDB is behind: LADWP changes its adjustment factors every quarter, URDB had April's in January. An entry of URDB's made later wins.
# https://ladwp.com/account/customer-service/electric-rates/residential-rates, read 2027-01-01: R-1A 0.27219 for the first step, R-1B 0.30095 / 0.30095 / 0.27741 from January
# to March. Its June to September prices for 2027 aren't out: here they are the summer's energy charges on that page with this quarter's factors (0.20077), as URDB does it.
# utility: {plan: (read on, in force since, prices, hours, flags)}
OWN = {"Los Angeles Department of Water & Power": {
    "Residential Service (R1A): Zone 1": ("20270101", "20270101", "0.27219", "", "t"),
    "Residential Service (R1A): Zone 2": ("20270101", "20270101", "0.27219", "", "t"),
    "Residential Time of Use (R1B)": ("20270101", "20270101", "0.35935,0.30095,0.27741,0.27351", "aaaaabbbbaaa|c0b600c1200/c0;d0b600a780b1020d1200/d0", ""),
}}
EVENTS = re.compile(r"\bCPP\b|critical[- ]peak", re.I)

# Holidays that count as weekend, for all plans of a utility. URDB has none of them, so only what a utility says itself, with where it says so; Ratebook's
# plans bring their own. The driver can choose them by hand for every other. Codes: car/Tariff.kt, Holiday. "+": one that falls on a Sunday is kept on the Monday.
HOLIDAYS = {
    # Rule 1, "Holiday", as quoted in the utility's answer to SDAP data request 3, question 28:
    # https://www.sdge.com/sites/default/files/regulatory/SDG&E%20Response%20-%20SDAP%20DR%2003.pdf
    "San Diego Gas & Electric Co": "NY PR ME IN LA VE TH CH +",
}
DAYS = dict(new_years_day="NY", mlk_day="MK", washingtons_birthday="PR", memorial_day="ME", juneteenth="JU", independence_day="IN", labor_day="LA",
            columbus_day="CO", veterans_day="VE", thanksgiving="TH", day_after_thanksgiving="AT", christmas="CH")


def clean(text, most=90):
    text = re.sub(r"\s+", " ", text or "").strip()
    return text if len(text) <= most else text[: most - 1].rstrip() + "…"


def day(text):
    return (text or "")[:10].replace("-", "")


def number(text):
    return float(text) if text else 0.0


def runs(hours):
    out, last = "", None
    for h, band in enumerate(hours):
        if band != last:
            out += f"{chr(97 + band)}{h * 60}"
            last = band
    return out


def plan(row):
    """(prices, hours, flags) or why not."""
    try:
        week, end = json.loads(row["energyweekdayschedule"]), json.loads(row["energyweekendschedule"] or row["energyweekdayschedule"])
    except (ValueError, TypeError):
        return "no hours"
    if [len(week), len(end)] != [12, 12] or any(len(d) != 24 for d in week + end):
        return "no hours"
    price = {}
    for p in {p for d in week + end for p in d}:
        key = f"energyratestructure/period{p}/tier0"
        if not row.get(key + "rate"):
            return "no price"
        price[p] = round(number(row[key + "rate"]) + number(row.get(key + "adj")), 5)
    flags = "t" if any(row.get(f"energyratestructure/period{p}/tier1rate") for p in price) else ""
    if any(v and number_or(v) for k, v in row.items() if k and re.match(r"(flat)?demand(rate)?structure/.*rate$", k)):
        flags += "d"
    words = " ".join(row.get(k) or "" for k in ("name", "description", "energycomments", "basicinformationcomments"))
    if row.get("servicetype") == "Delivery" or DELIVERY.search(words):
        flags += "p"
    return written(week, end, price, flags)


def written(week, end, price, flags):
    if min(price.values()) < 0 or max(price.values()) >= MOST:
        return "price out of range"
    if max(price.values()) == 0:
        return "no price"
    prices = sorted(set(price.values()), reverse=True)
    if len(prices) > 26:
        return "too many prices"
    band = {p: prices.index(v) for p, v in price.items()}
    seasons, months = [], ""
    for w, e in zip(week, end):
        s = (runs([band[p] for p in w]), runs([band[p] for p in e]))
        if s not in seasons:
            seasons.append(s)
        months += chr(97 + seasons.index(s))
    hours = "" if len(prices) == 1 else months + "|" + ";".join(w if w == e else f"{w}/{e}" for w, e in seasons)
    return ",".join(f"{v:.5f}".rstrip("0").rstrip(".") for v in prices), hours, flags


def number_or(text):
    try:
        return float(text)
    except ValueError:
        return 0.0


def checked(source):
    """Ratebook's checked plans: [(slug, utility, name, URDB's label of it, since, checked on, (prices, hours, flags), holidays)], and the labels of plans that ended."""
    found, ended = [], set()
    with zipfile.ZipFile(source) as z:
        def read(name):
            if z.getinfo(name).file_size > 4_000_000:
                sys.exit(f"too big: {name}")
            return json.loads(z.read(name))
        folder = next(n for n in z.namelist() if n.endswith("/dataset/manifest.json"))[: -len("manifest.json")]
        listed = read(folder + "manifest.json")
        for m in listed if isinstance(listed, list) else listed["tariffs"]:
            t = read(f"{folder}tariffs/{m['slug']}.json")
            on = day(t["provenance"].get("last_verified"))
            if not on:
                continue
            if t["effective_range"]["end"]:
                ended.add(m["label"])
                continue
            s, periods = t["schedule"], t["energy"]["periods"]
            if t["unsupported"] or t["identity"]["tariff_type"] != "bundled" or any(len(d) != 24 for d in s["weekday"] + s["weekend"]) or [len(s["weekday"]), len(s["weekend"])] != [12, 12]:
                sys.exit(f"look at {m['slug']}")
            price, flags = {}, ""
            for p in {p for d in s["weekday"] + s["weekend"] for p in d}:
                tiers = [round(number(x["rate"]) + number(x.get("adj")), 5) for x in periods[p]["tiers"]]
                price[p] = tiers[0]
                if len(set(tiers)) > 1:
                    flags = "t"
            days = ""
            if s["holiday_policy"] == "as_weekend":
                days = " ".join(c for h, c in DAYS.items() if h in s["holidays"]) + ("" if s.get("holiday_observance") == "actual_day" else " +")
                if set(s["holidays"]) - set(DAYS):
                    sys.exit(f"unknown holiday in {m['slug']}")
            made = written(s["weekday"], s["weekend"], price, flags)
            if isinstance(made, str):
                sys.exit(f"{m['slug']}: {made}")
            found.append((m["slug"], clean(t["identity"]["utility_id"]), clean(t["identity"]["plan_name"]), m.get("label"), day(t["effective_range"]["start"]), on, made, days))
    return found, ended


def main(folder, target, fetch=False):
    csv.field_size_limit(10**9)
    if fetch:
        os.makedirs(folder)
        for name, url in (URDB, RATEBOOK):
            with urllib.request.urlopen(urllib.request.Request(url, headers={"User-Agent": "make_rates"})) as r, open(os.path.join(folder, name), "wb") as f:
                while part := r.read(1 << 20):
                    f.write(part)
    source = os.path.join(folder, URDB[0])
    better, ended = checked(os.path.join(folder, RATEBOOK[0]))
    books, out, labels, numbers = {}, {}, {}, {}
    newest = ""
    with gzip.open(source, "rt", encoding="utf-8", errors="replace", newline="") as f:
        for row in csv.DictReader(f):
            newest = max(newest, day(row.get("latest_update")))
            labels[row["label"]] = clean(row["utility"]), clean(row["name"])
            if row.get("sector") != "Residential" or row.get("enddate"):
                continue
            made = "the energy alone" if row.get("servicetype") == "Energy" else "critical peak" if EVENTS.search(row["name"]) else plan(row)
            if isinstance(made, str):
                out[made] = out.get(made, 0) + 1
                continue
            name = clean(row["name"])
            utility = clean(row["utility"])
            entry = (day(row["latest_update"]), day(row["startdate"]), name, made, HOLIDAYS.get(utility, ""))
            book = books.setdefault(utility, {})
            key = name, "p" in made[2]
            numbers.setdefault(utility, set()).add((row.get("eiaid") or "").removesuffix(".0"))
            if key in book:
                out["older, same name"] = out.get("older, same name", 0) + 1
                if book[key][:2] >= entry[:2]:
                    continue
            book[key] = entry
    for book in books.values():
        for name in [n for n, part in book if part and (n, False) in book]:
            # a year and a half: what the app calls old
            if int(book[name, True][0]) - int(book[name, False][0]) < 15000:
                del book[name, True]
                out["with the supply as well"] = out.get("with the supply as well", 0) + 1
    for label in ended:
        u, n = labels[label]
        for part in (False, True):
            if books[u].pop((n, part), None):
                out["ended"] = out.get("ended", 0) + 1
    replaced = 0
    for slug, utility, name, label, since, on, made, days in better:
        u, n = labels[label] if label else (utility, CALLED[slug])
        was = [books[u].get((x, part)) for x in {n, name} for part in (False, True)]
        if not any(was):
            sys.exit(f"{slug}: no {n} of {u}")
        if max(w[0] for w in was if w) > on:
            print("URDB's is newer:", u, n)
            continue
        for x in {n, name}:
            books[u].pop((x, False), None), books[u].pop((x, True), None)
        books[u][name, False] = on, since, name, made, days
        replaced += 1
    for u, own in OWN.items():
        for name, (on, since, prices, hours, flags) in own.items():
            was = books[u].get((name, False))
            if not was:
                sys.exit(f"no {name} of {u} any more")
            if was[0] > on:
                print("URDB's is newer:", u, name)
                continue
            books[u][name, False] = on, since, name, (prices, hours, flags), was[4]
    newest = max([newest] + [b[5] for b in better] + [o[0] for own in OWN.values() for o in own.values()])
    # "(Utility Company)" only tells two of one name apart
    short = {}
    for u in books:
        short.setdefault(u.replace(" (Utility Company)", ""), []).append(u)
    shown = {us[0]: s for s, us in short.items() if len(us) == 1}
    for u, n in numbers.items():
        if len(n) > 1:
            sys.exit(f"{u}: more than one number: {n}")
    order = sorted(books, key=lambda u: shown.get(u, u).lower())
    lines = [f"driftwood-rates 1 {newest}"]
    for u in order:
        lines.append("\t".join([shown.get(u, u), str(len(books[u])), max(p[0] for p in books[u].values()), *numbers[u]]))
    lines.append("")
    for i, u in enumerate(order):
        lines.append(f"={i}")
        for updated, since, name, (prices, hours, flags), days in sorted(sorted(books[u].values(), key=lambda p: p[2].lower()), key=lambda p: p[0], reverse=True):
            lines.append("\t".join([name, since, updated, flags, prices, hours, days]))
    text = "\n".join(lines) + "\n"
    with open(target, "w", encoding="utf-8", newline="\n") as f:
        f.write(text)
    print(f"{sum(map(len, books.values()))} plans of {len(books)} utilities, up to {newest}: {len(text.encode())} bytes, {len(gzip.compress(text.encode()))} compressed")
    print("left out:", out, "- from Ratebook:", replaced, "- delivery only:", sum(k[1] for b in books.values() for k in b))
    missing = set(HOLIDAYS) - set(books)
    if missing:
        sys.exit(f"no such utility any more: {missing}")


if __name__ == "__main__":
    args = [a for a in sys.argv[1:] if a != "--fetch"]
    main(*args, fetch="--fetch" in sys.argv)
