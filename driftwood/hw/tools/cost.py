#!/usr/bin/env python3
"""Estimate JLC part cost per board for each build, from live JLC price breaks.

Counts parts JLC buys and places. Extended-part loading fees ($3 per unique extended part per order)
are spread over the order quantity. Does not include PCB fabrication, assembly labour, the SMARC module,
the M.2 modem card, the video card, harness, antennas or enclosure: see docs/nova-design.md for those.
"""
import json, os, sys, urllib.request
HERE = os.path.dirname(os.path.abspath(__file__))
API = "https://jlcpcb.com/api/overseas-pcb-order/v1/shoppingCart/smtGood/selectSmtComponentList"
VARIANTS = {'S': 'Nova Flare', 'P': 'Nova Quasar', 'F': 'SuperNova'}
QTYS = (5, 50, 500)
_cache = {}


def lookup(code):
    if code not in _cache:
        req = urllib.request.Request(API, data=json.dumps({"keyword": code, "currentPage": 1, "pageSize": 5}).encode(),
                                     headers={"Content-Type": "application/json"})
        for attempt in range(5):
            try:
                rows = (json.load(urllib.request.urlopen(req, timeout=30)).get("data") or {}).get("componentPageInfo", {}).get("list") or []
                break
            except Exception:
                import time
                time.sleep(2 + 3 * attempt)
        else:
            raise
        _cache[code] = next((r for r in rows if r["componentCode"] == code), None)
    return _cache[code]


def unit_price(row, n):
    """Price per piece when buying n pieces (JLC buys at least the first break)."""
    breaks = sorted(row.get('componentPrices') or [], key=lambda b: b['startNumber'])
    n = max(n, breaks[0]['startNumber']) if breaks else n
    price = breaks[0]['productPrice'] if breaks else 0
    for b in breaks:
        if n >= b['startNumber']:
            price = b['productPrice']
    return price, n


def main():
    global VARIANTS
    proj = sys.argv[1] if len(sys.argv) > 1 else 'nova-core'
    if proj == 'video-card':
        VARIANTS = {'C': 'Video card'}
    parts = json.load(open(os.path.join(HERE, '..', proj, 'parts.json')))
    report = {}
    for code, name in VARIANTS.items():
        lines = {}
        for p in parts:
            if code in p['fit'] and p['lcsc']:
                lines.setdefault(p['lcsc'], []).append(p)
        report[name] = {}
        for q in QTYS:
            total, ext, top = 0.0, 0, []
            for lcsc, ps in lines.items():
                row = lookup(lcsc)
                if not row:
                    print(f'  missing price for {lcsc}', file=sys.stderr)
                    continue
                per_board = len(ps)
                price, bought = unit_price(row, per_board * q)
                cost = price * bought / q          # minimum order quantities count against the boards
                total += cost
                if row.get('componentLibraryType') != 'base':
                    ext += 1
                top.append((cost, ps[0]['value'], lcsc))
            fees = 3.0 * ext / q
            report[name][q] = (total, fees, sorted(top, reverse=True)[:6])
    for name, by_q in report.items():
        print(f'\n{name}')
        for q, (total, fees, top) in by_q.items():
            print(f'  {q:>4} boards: parts ${total:7.2f}/board + extended-part fees ${fees:5.2f}/board = ${total + fees:7.2f}')
        print('  biggest at 50:', ', '.join(f'{v} ${c:.2f}' for c, v, _ in by_q[50][2]))


if __name__ == '__main__':
    main()
