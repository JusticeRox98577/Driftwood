#!/usr/bin/env python3
"""Check every LCSC code in the design against the JLC catalog: exists, MPN matches, stock."""
import json, os, sys, urllib.request
from collections import defaultdict
HERE = os.path.dirname(os.path.abspath(__file__))
API = "https://jlcpcb.com/api/overseas-pcb-order/v1/shoppingCart/smtGood/selectSmtComponentList"

def lookup(code):
    req = urllib.request.Request(API, data=json.dumps({"keyword": code, "currentPage": 1, "pageSize": 5}).encode(),
                                 headers={"Content-Type": "application/json"})
    rows = (json.load(urllib.request.urlopen(req, timeout=30)).get("data") or {}).get("componentPageInfo", {}).get("list") or []
    return next((r for r in rows if r["componentCode"] == code), None)

PROJ = sys.argv[1] if len(sys.argv) > 1 else 'nova-core'
parts = json.load(open(os.path.join(HERE, '..', PROJ, 'parts.json')))
by = defaultdict(list)
for p in parts:
    if p['lcsc'] and p['fit']:
        by[p['lcsc']].append(p)
bad = 0
for code, ps in sorted(by.items()):
    r = lookup(code)
    mpn = ps[0]['mpn']
    if not r:
        print(f'MISSING  {code:>10}  {mpn}  ({", ".join(p["ref"] for p in ps)})'); bad += 1; continue
    model = r.get('componentModelEn', '')
    ok = mpn.replace(' ', '').lower()[:8] in model.replace(' ', '').lower() or model.lower()[:8] in mpn.lower()
    flag = '' if ok else '  MPN MISMATCH'
    low = '  LOW STOCK' if r.get('stockCount', 0) < 50 * 1 else ''
    if flag or low: bad += 1
    print(f'{"ok" if not (flag or low) else "CHECK":6} {code:>10}  stock {r.get("stockCount",0):>7}  {model[:28]:28} '
          f'design: {mpn[:24]:24} x{len(ps)}{flag}{low}')
print(f'{len(by)} unique LCSC parts, {bad} need attention')
