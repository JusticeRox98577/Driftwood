#!/usr/bin/env python3
"""Look up parts in the JLCPCB/LCSC catalog: python3 jlc.py "MPN or keyword" [...]"""
import json, sys, urllib.request

API = "https://jlcpcb.com/api/overseas-pcb-order/v1/shoppingCart/smtGood/selectSmtComponentList"

def search(keyword, n=5):
    req = urllib.request.Request(API, data=json.dumps(
        {"keyword": keyword, "currentPage": 1, "pageSize": n}).encode(),
        headers={"Content-Type": "application/json"})
    with urllib.request.urlopen(req, timeout=30) as r:
        data = json.load(r)
    return (data.get("data") or {}).get("componentPageInfo", {}).get("list") or []

if __name__ == "__main__":
    for kw in sys.argv[1:]:
        rows = search(kw)
        print(f"== {kw}: {len(rows)} hit(s)")
        for c in rows:
            price = (c.get("componentPrices") or [{}])[0].get("productPrice")
            print(f"  {c['componentCode']:>10}  stock {c.get('stockCount',0):>7}  {c.get('componentLibraryType',''):7} "
                  f"${price}  {c.get('componentModelEn','')}  |  {(c.get('describe') or '')[:70]}")
