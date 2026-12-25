#!/usr/bin/env python3
"""
Builds Driftwood's in-car Help (Settings, Help) from the public Driftwood guide.

One source of truth: the guide on the website (site/public/driftwood-guide.html at the root of this repository; it
was nova-guide.html before the Driftwood rename, which is still read when the new file isn't there).
This script reads its <article>, splits it into sections (each <h2>) and entries (each <h3>, a Troubleshooting
row or a Questions item), turns the HTML into plain lines, then applies nova-help-extra.json next to it:

  - "replace":     fixes for lines the website hasn't caught up with yet (every "find" must still be there, so a
                   changed website makes this script stop instead of shipping a stale fix);
  - "dropLines":   lines to leave out (a line containing the text);
  - "dropEntries": entries of the guide to leave out, because a section added here has them;
  - "addSections": whole sections for features the website doesn't cover yet, placed after a given section;
  - "addEntries":  entries added to the end of an existing section, or, when the section already has one with that
                   title, put in its place (so nothing shows twice); one with "preview": true is about something only the
                   owner's and the testers' builds have, and the public build leaves it out; "owner": true keeps one to
                   the owner's own build;
  - "addLines":    lines added to the end of an entry the website has, for what only the car's Help needs to say;
  - "actions":     buttons on entries ("open the Voice settings", "Check for updates now"), with their labels.

The result is android/app/src/main/assets/help/nova_help.json, which ui/HelpContent.kt reads. Run it again
whenever the guide or the extra file changes, and commit both:

  python3 tools/help/make_help.py [path/to/driftwood-guide.html]
  python3 tools/help/make_help.py --check      (writes nothing; fails when the committed JSON is not what this makes)

Only the standard library is used.
"""
import html
import json
import os
import re
import sys
from html.parser import HTMLParser

HERE = os.path.dirname(os.path.abspath(__file__))
REPO = os.path.abspath(os.path.join(HERE, "..", ".."))
SITE = os.path.abspath(os.path.join(REPO, "..", "site", "public"))
# the renamed guide first, then its name before the Driftwood rename
GUIDES = [os.path.join(SITE, "driftwood-guide.html"), os.path.join(SITE, "nova-guide.html")]
EXTRA = os.path.join(HERE, "nova-help-extra.json")
OUT = os.path.join(REPO, "android", "app", "src", "main", "assets", "help", "nova_help.json")

BLOCKS = {"p", "li", "h2", "h3", "summary", "td", "th"}


class Guide(HTMLParser):
    """A flat list of (kind, text, attrs) blocks from the guide's article, in order."""

    def __init__(self):
        super().__init__(convert_charrefs=True)
        self.blocks = []        # (kind, text, extra)
        self.buf = None         # text of the block being read
        self.kind = None
        self.id = None
        self.skip = 0           # inside the breadcrumbs or the table of contents
        self.list_stack = []    # "ul" / "ol" with a counter
        self.last_span_cls = None
        self.href = None
        self.table = None       # {"head": [...], "rows": [[...]]}
        self.row = None
        self.in_head = False
        self.details = False
        self.arrow = False      # inside a path's arrow (<i>→</i>), written as " → " already

    def handle_starttag(self, tag, attrs):
        a = dict(attrs)
        cls = a.get("class", "") or ""
        if self.skip:
            if tag in ("nav", "ul"):
                self.skip += 1
            return
        if tag == "nav" or (tag == "ul" and "toc" in cls) or (tag == "p" and "file-meta" in cls):
            self.skip = 1
            self.skip_tag = tag
            return
        if tag == "span" and "path" in cls:
            self.last_span_cls = cls       # the next <i> inside a path is its arrow
        if tag in ("ul", "ol"):
            self.list_stack.append([tag, 0])
        elif tag == "i" and "path" in (self.last_span_cls or "") and self.buf is not None:
            self.buf.append(" → ")
            self.arrow = True
            return
        elif tag == "a":
            self.href = a.get("href", "")
            self.link_at = len(self.buf) if self.buf is not None else 0
        elif tag == "br" and self.buf is not None:
            self.buf.append(" ")
        elif tag == "table":
            self.table = {"head": [], "rows": []}
        elif tag == "thead":
            self.in_head = True
        elif tag == "tr" and self.table is not None:
            self.row = []
        elif tag == "details":
            self.blocks.append(("details", "", None))
        if tag in BLOCKS:
            self.buf = []
            self.kind = tag
            self.id = a.get("id")
            if tag == "li" and self.list_stack:
                self.list_stack[-1][1] += 1

    def handle_endtag(self, tag):
        if self.skip:
            if tag in ("nav", "ul") or (tag == "p" and getattr(self, "skip_tag", "") == "p"):
                self.skip -= 1
            return
        if tag == "i":
            self.arrow = False
        if tag in ("ul", "ol") and self.list_stack:
            self.list_stack.pop()
        elif tag == "a":
            if self.href and self.href.startswith("mailto:") and self.buf is not None:
                address = self.href[len("mailto:"):]
                if address not in "".join(self.buf[self.link_at:]):      # "email me" -> "email me (address)"
                    self.buf.append(f" ({address})")
            self.href = None
        elif tag == "table" and self.table is not None:
            self.blocks.append(("table", "", self.table))
            self.table = None
        elif tag == "thead":
            self.in_head = False
        elif tag == "tr" and self.row is not None and self.table is not None:
            (self.table["head"] if self.in_head else self.table["rows"]).append(self.row)
            if self.in_head:
                self.table["head"] = self.row
            self.row = None
        if tag in BLOCKS and self.buf is not None and tag == self.kind:
            text = clean("".join(self.buf))
            self.buf = None
            if tag in ("td", "th"):
                if self.row is not None:
                    self.row.append(text)
                return
            if tag == "li" and self.list_stack:
                kind, n = self.list_stack[-1]
                text = (f"{n}. " if kind == "ol" else "• ") + text
            self.blocks.append((tag, text, self.id))

    def handle_data(self, data):
        if self.skip or self.buf is None or self.arrow:
            return
        self.buf.append(data)


def clean(s):
    s = html.unescape(s)
    s = re.sub(r"\s+", " ", s).strip()
    s = re.sub(r"\s+([,;:)]|\.(?!\w))", r"\1", s)  # not before a file type: "an unlocked .apkm"
    return s


def slug(s):
    return re.sub(r"[^a-z0-9]+", "-", s.lower()).strip("-")[:48]


def table_entries(head, rows):
    """A table as (title or None, lines): Troubleshooting gives one entry per row, the rest give lines."""
    h = [c.lower() for c in head]
    if h[:2] == ["problem", "try this"]:
        return [(r[0], [r[1]]) for r in rows]
    if h[:3] == ["group", "say", "what happens"]:
        groups = {}
        for r in rows:
            groups.setdefault(r[0], []).append(f"Say {r[1]}: {r[2]}")
        return [(f"Say: {g.lower()}", ls) for g, ls in groups.items()]
    if h[:4] == ["section", "setting", "default", "what it does"]:
        groups = {}
        for r in rows:
            line = f"{r[1]}: {r[3]}"
            if r[2] and r[2] not in ("–", "-"):
                line += f" Default: {r[2]}."
            groups.setdefault(r[0], []).append(line)
        return [(g, ls) for g, ls in groups.items()]
    if h[:2] == ["works while driving", "waits for park"]:
        return [(None, ["Works while driving: " + "; ".join(r[0] for r in rows if r[0]) + ".",
                        "Waits for Park: " + "; ".join(r[1] for r in rows if r[1]) + "."])]
    if h[:1] == ["grade"]:
        return [(None, [f"{r[0]} ({r[1]}): {r[2]}" for r in rows])]
    return [(None, [" · ".join(f"{head[i]}: {c}" for i, c in enumerate(r)) for r in rows])]


def parse(guide_html):
    i, j = guide_html.find("<article"), guide_html.find("</article>")
    if i < 0 or j < 0:
        sys.exit("make_help: no <article> in the guide")
    g = Guide()
    g.feed(guide_html[i:j])
    sections = []
    sec = entry = None
    pending_details = False
    after_rows = False

    def new_entry(title):
        nonlocal entry
        entry = {"id": slug(title), "title": title, "lines": [], "actions": []}
        sec["entries"].append(entry)

    for kind, text, extra in g.blocks:
        if kind == "h2":
            sec = {"id": extra or slug(text), "title": text, "entries": []}
            sections.append(sec)
            entry = None
            after_rows = False
            continue
        if sec is None:
            continue                          # the introduction before the first section
        if kind == "h3":
            new_entry(text)
            after_rows = False
        elif kind == "details":
            pending_details = True
        elif kind == "summary" and pending_details:
            new_entry(text)
            pending_details = False
        elif kind == "table":
            rows_as_entries = False
            for title, lines in table_entries(extra["head"], extra["rows"]):
                if title:
                    new_entry(title)
                    rows_as_entries = True
                elif entry is None:
                    new_entry(sec["title"])
                entry["lines"] += lines
            after_rows = rows_as_entries
        elif text and after_rows:
            # a paragraph after a table that became entries ("Still stuck? ...", "Not by voice: ..."): its own
            # entry, named by its opening words, not glued onto the table's last row
            m = re.match(r"^(.{3,40}?[?:])\s", text)
            new_entry(m.group(1).rstrip(":") if m else sec["title"])
            entry["lines"].append(text)
            after_rows = False
        elif text:
            if entry is None:
                new_entry(sec["title"])
            entry["lines"].append(text)
    for s in sections:
        s["entries"] = [e for e in s["entries"] if e["lines"]]
        seen = set()
        for e in s["entries"]:
            base, n = e["id"] or "entry", 2
            while e["id"] in seen or not e["id"]:
                e["id"] = f"{base}-{n}"
                n += 1
            seen.add(e["id"])
    return sections


def apply_extra(sections, extra):
    by_id = {s["id"]: s for s in sections}
    # fixes first, on the website's own lines
    for r in extra.get("replace", []):
        hits = 0
        for s in sections:
            for e in s["entries"]:
                for k, line in enumerate(e["lines"]):
                    if r["find"] in line:
                        e["lines"][k] = line.replace(r["find"], r["with"])
                        hits += 1
        if not hits:
            sys.exit(f"make_help: 'replace' text not in the guide any more: {r['find']!r}")
    for d in extra.get("dropLines", []):
        hits = 0
        for s in sections:
            for e in s["entries"]:
                before = len(e["lines"])
                e["lines"] = [l for l in e["lines"] if d not in l]
                hits += before - len(e["lines"])
        if not hits:
            sys.exit(f"make_help: 'dropLines' text not in the guide any more: {d!r}")
    for d in extra.get("dropEntries", []):
        s = by_id.get(d["section"]) or sys.exit(f"make_help: no section {d['section']!r}")
        kept = [e for e in s["entries"] if e["title"] != d["entry"]]
        if len(kept) == len(s["entries"]):
            sys.exit(f"make_help: no entry {d['entry']!r} in {d['section']!r} for dropEntries")
        s["entries"] = kept
    for add in extra.get("addEntries", []):
        s = by_id.get(add["section"]) or sys.exit(f"make_help: no section {add['section']!r}")
        for e in add["entries"]:
            at = next((k for k, x in enumerate(s["entries"]) if x["title"] == e["title"]), None)
            if at is None:
                s["entries"].append(entry_from_extra(e))
            else:
                s["entries"][at] = entry_from_extra(e)
    for add in extra.get("addLines", []):
        s = by_id.get(add["section"]) or sys.exit(f"make_help: no section {add['section']!r}")
        e = next((e for e in s["entries"] if e["title"] == add["entry"]), None)
        if e is None:
            sys.exit(f"make_help: no entry {add['entry']!r} in {add['section']!r} for addLines")
        e["lines"] += add["lines"]
        e["actions"] += [a for a in add.get("actions", []) if a not in e["actions"]]
    for add in extra.get("addSections", []):
        sec = {"id": add["id"], "title": add["title"], "entries": [entry_from_extra(e) for e in add["entries"]]}
        after = add.get("after")
        idx = next((k for k, s in enumerate(sections) if s["id"] == after), None)
        if after and idx is None:
            sys.exit(f"make_help: no section {after!r} to put {add['id']!r} after")
        sections.insert(len(sections) if idx is None else idx + 1, sec)
        by_id[sec["id"]] = sec
    labels = extra.get("labels", {})
    # actions: on entries whose title contains the given text ("*" = every entry of the section)
    for rule in extra.get("actions", []):
        s = by_id.get(rule["section"]) or sys.exit(f"make_help: no section {rule['section']!r} for actions")
        hits = [e for e in s["entries"] if rule["entry"] == "*" or rule["entry"].lower() in e["title"].lower()]
        if not hits:
            sys.exit(f"make_help: no entry {rule['entry']!r} in {rule['section']!r} for actions")
        for e in hits:
            for a in rule["add"]:
                if a not in e["actions"]:
                    e["actions"].append(a)
    # every settings-reference entry named like a Settings section gets a button to it
    for e in by_id.get("settings", {"entries": []})["entries"]:
        a = "settings:" + e["title"]
        if a in labels and a not in e["actions"]:
            e["actions"].append(a)
    out = []
    for s in sections:
        for e in s["entries"]:
            for a in e["actions"]:
                if a not in labels:
                    sys.exit(f"make_help: no label for action {a!r}")
            e["actions"] = [{"id": a, "label": labels[a]} for a in e["actions"]]
        out.append(s)
    return out


def entry_from_extra(e):
    out = {"id": e.get("id") or slug(e["title"]), "title": e["title"], "lines": list(e["lines"]),
           "actions": list(e.get("actions", []))}
    # what only some builds have; the others leave it out (ui/HelpContent.kt)
    for only in ("preview", "owner"):
        if e.get(only):
            out[only] = True
    return out


def default_guide():
    for g in GUIDES:
        if os.path.exists(g):
            return g
    sys.exit("make_help: no guide at " + " or ".join(GUIDES))


def main():
    args = sys.argv[1:]
    check = "--check" in args
    args = [a for a in args if a != "--check"]
    guide = args[0] if args else default_guide()
    with open(guide, encoding="utf-8") as f:
        sections = parse(f.read())
    with open(EXTRA, encoding="utf-8") as f:
        extra = json.load(f)
    sections = apply_extra(sections, extra)
    doc = {
        "version": 1,
        "title": "Driftwood guide",
        "source": "oceanlive.org/driftwood-guide, with tools/help/nova-help-extra.json",
        "sections": sections,
    }
    text = json.dumps(doc, ensure_ascii=False, indent=1) + "\n"
    if check:
        with open(OUT, encoding="utf-8") as f:
            if f.read() != text:
                sys.exit(f"make_help: {os.path.relpath(OUT, REPO)} is not what this script makes from the guide and "
                         "nova-help-extra.json. Put hand edits in one of those two, then run it without --check.")
        print("make_help: up to date")
        return
    os.makedirs(os.path.dirname(OUT), exist_ok=True)
    with open(OUT, "w", encoding="utf-8") as f:
        f.write(text)
    n = sum(len(s["entries"]) for s in sections)
    print(f"make_help: {len(sections)} sections, {n} entries -> {os.path.relpath(OUT, REPO)}")


if __name__ == "__main__":
    main()
