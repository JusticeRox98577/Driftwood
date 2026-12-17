"""Minimal reader for KiCad 10 S-expression netlists (kicad-cli sch export netlist).

Used by gen_pcb.py (KiCad's Python) and handy from plain Python too:
    python tools/netlist_read.py   -> prints ref, value, footprint, dnp
"""
import re
from pathlib import Path

_TOK = re.compile(r'\(|\)|"(?:[^"\\]|\\.)*"|[^\s()"]+')


def parse_sexpr(text):
    stack, cur = [], []
    for m in _TOK.finditer(text):
        t = m.group(0)
        if t == "(":
            stack.append(cur)
            cur = []
        elif t == ")":
            done = cur
            cur = stack.pop()
            cur.append(done)
        elif t.startswith('"'):
            cur.append(t[1:-1].replace('\\"', '"').replace("\\\\", "\\"))
        else:
            cur.append(t)
    return cur[0]


def _find(node, key):
    for n in node:
        if isinstance(n, list) and n and n[0] == key:
            return n
    return None


def _val(node, key, default=""):
    n = _find(node, key)
    return n[1] if n and len(n) > 1 else default


def read_netlist(path):
    tree = parse_sexpr(Path(path).read_text(encoding="utf-8"))
    comps = {}
    for c in _find(tree, "components")[1:]:
        ref = _val(c, "ref")
        props = {}
        for p in c[1:]:
            if isinstance(p, list) and p[0] == "property":
                props[_val(p, "name")] = _val(p, "value")
        fields = {}
        fl = _find(c, "fields")
        for f in (fl[1:] if fl else []):
            if isinstance(f, list) and f[0] == "field":
                fields[_val(f, "name")] = f[2] if len(f) > 2 and isinstance(f[2], str) else ""
        sp = _find(c, "sheetpath")
        tstamps = _find(c, "tstamps")
        comps[ref] = {
            "ref": ref,
            "value": _val(c, "value"),
            "footprint": _val(c, "footprint"),
            "dnp": "dnp" in props,
            "props": props,
            "fields": fields,
            "sheet_tstamp": _val(sp, "tstamps", "/") if sp else "/",
            "tstamp": tstamps[1] if tstamps and len(tstamps) > 1 else "",
        }
    nets = []
    for n in _find(tree, "nets")[1:]:
        nodes = [(_val(x, "ref"), _val(x, "pin")) for x in n[1:]
                 if isinstance(x, list) and x[0] == "node"]
        nets.append({"code": int(_val(n, "code")), "name": _val(n, "name"), "nodes": nodes})
    return comps, nets


if __name__ == "__main__":
    hw = Path(__file__).resolve().parents[1]
    comps, nets = read_netlist(hw / "ocean-live-device.net")
    for r in sorted(comps, key=lambda r: (re.sub(r"\d", "", r), int(re.sub(r"\D", "", r) or 0))):
        c = comps[r]
        print(f'{r:6} {c["value"][:22]:22} {c["footprint"]:60} {"DNP" if c["dnp"] else ""}')
    print(len(comps), "parts,", len(nets), "nets")
