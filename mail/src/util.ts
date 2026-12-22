/** Small helpers shared by the Worker. */

const API_HEADERS: Record<string, string> = {
  "Cache-Control": "no-store",
  "X-Content-Type-Options": "nosniff",
  "X-Robots-Tag": "noindex, nofollow",
  "Referrer-Policy": "no-referrer",
};

export function json(data: unknown, init: ResponseInit = {}): Response {
  const headers = new Headers(init.headers);
  for (const [k, v] of Object.entries(API_HEADERS)) if (!headers.has(k)) headers.set(k, v);
  headers.set("Content-Type", "application/json; charset=utf-8");
  return new Response(JSON.stringify(data), { ...init, headers });
}

export function fail(status: number, error: string, extra: Record<string, unknown> = {}): Response {
  return json({ error, ...extra }, { status });
}

export function withApiHeaders(res: Response): Response {
  const out = new Response(res.body, res);
  for (const [k, v] of Object.entries(API_HEADERS)) if (!out.headers.has(k)) out.headers.set(k, v);
  return out;
}

export function randomToken(bytes = 32): string {
  const b = crypto.getRandomValues(new Uint8Array(bytes));
  return base64url(b);
}

export function base64url(bytes: Uint8Array): string {
  return toBase64(bytes).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/, "");
}

export function toBase64(bytes: Uint8Array): string {
  let bin = "";
  const chunk = 0x8000;
  for (let i = 0; i < bytes.length; i += chunk) {
    bin += String.fromCharCode(...bytes.subarray(i, i + chunk));
  }
  return btoa(bin);
}

export async function sha256(data: string | Uint8Array): Promise<ArrayBuffer> {
  const bytes = typeof data === "string" ? new TextEncoder().encode(data) : data;
  return crypto.subtle.digest("SHA-256", bytes);
}

export async function sha256hex(data: string | Uint8Array): Promise<string> {
  return [...new Uint8Array(await sha256(data))].map((b) => b.toString(16).padStart(2, "0")).join("");
}

/** Time-sortable id: 9 base36 chars of milliseconds, then 10 random ones. */
export function newId(now = Date.now()): string {
  const rnd = [...crypto.getRandomValues(new Uint8Array(10))].map((b) => (b % 36).toString(36)).join("");
  return now.toString(36).padStart(9, "0") + rnd;
}

export function escapeHtml(s: string): string {
  return s.replace(/[&<>"']/g, (c) => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;" })[c]!);
}

/** Lowercase, trim, drop a +tag. Returns "" for anything that is not one plain address. */
export function canonicalAddress(input: string): string {
  const a = String(input ?? "").trim().toLowerCase();
  const m = /^([a-z0-9._%+-]+)@([a-z0-9-]+(?:\.[a-z0-9-]+)+)$/.exec(a);
  if (!m) return "";
  const local = m[1].split("+")[0];
  return local ? `${local}@${m[2]}` : "";
}

export function isValidAddress(a: string): boolean {
  return /^[^\s@<>()",;:\[\]]{1,64}@[a-z0-9-]+(?:\.[a-z0-9-]+)*\.[a-z]{2,}$/i.test(a) && a.length <= 254;
}

/** One header line: no line breaks, limited length. */
export function oneLine(s: unknown, max = 998): string {
  return String(s ?? "").replace(/[\r\n\t]+/g, " ").replace(/[\u0000-\u001f\u007f]/g, "").trim().slice(0, max);
}

/** Lines of a text, whatever ends them: CRLF, CR, LF, or U+2028/U+2029 pasted from a document. */
export function splitLines(text: string): string[] {
  return text.replace(/\r\n?|[\u2028\u2029]/g, "\n").split("\n");
}

/** A URL as written in running text, without the punctuation that ends the sentence or an unbalanced ")". */
export function trimUrl(url: string): string {
  let end = url.length;
  let open = 0;
  let close = 0;
  for (const c of url) {
    if (c === "(") open++;
    else if (c === ")") close++;
  }
  for (; end > 0; end--) {
    const c = url[end - 1];
    if (c === ")" && close > open) close--;
    else if (!".,;:!?".includes(c)) break;
  }
  return url.slice(0, end);
}

/** One line of plain text as HTML: everything escaped, http(s) URLs passed (raw) to `link`, which returns safe HTML. */
export function linkify(line: string, link: (url: string) => string): string {
  let out = "";
  let last = 0;
  for (const m of line.matchAll(/\bhttps?:\/\/[^\s<>"']+/g)) {
    const url = trimUrl(m[0]);
    if (!/^https?:\/\/./.test(url)) continue;
    out += escapeHtml(line.slice(last, m.index)) + link(url);
    last = m.index + url.length;
  }
  return out + escapeHtml(line.slice(last));
}

/** Whole Message-IDs that fit in `max` characters: the first one, then as many of the newest as fit. */
export function fitReferences(ids: string[], max = 4000): string {
  if (!ids.length) return "";
  const newest = ids[ids.length - 1];
  const keep: string[] = [];
  let room = max - newest.length;
  const first = ids[0];
  const withFirst = ids.length > 1 && first.length + 1 <= room;
  if (withFirst) room -= first.length + 1;
  for (let i = ids.length - 2; i >= (withFirst ? 1 : 0); i--) {
    if (ids[i].length + 1 > room) break;
    room -= ids[i].length + 1;
    keep.unshift(ids[i]);
  }
  return [...(withFirst ? [first] : []), ...keep, newest].join(" ");
}

/** The Message-IDs in a References header, in order, each once (the last place it appears wins). */
export function messageIds(header: string): string[] {
  const ids = header.match(/<[^<>\s]{1,500}>/g) ?? [];
  return [...new Set(ids.reverse())].reverse();
}

/** Named character references emails really use. Their case matters (&Uuml; and &uuml;). */
const ENTITIES = new Map<string, string>([
  ["amp", "&"], ["lt", "<"], ["gt", ">"], ["quot", '"'], ["apos", "'"], ["AMP", "&"], ["LT", "<"], ["GT", ">"], ["QUOT", '"'],
  ["euro", "€"], ["ndash", "–"], ["mdash", "—"], ["hellip", "…"], ["bull", "•"], ["trade", "™"],
  ["lsquo", "‘"], ["rsquo", "’"], ["sbquo", "‚"], ["ldquo", "“"], ["rdquo", "”"], ["bdquo", "„"], ["lsaquo", "‹"], ["rsaquo", "›"],
  ["OElig", "Œ"], ["oelig", "œ"], ["Scaron", "Š"], ["scaron", "š"], ["Yuml", "Ÿ"],
  ["larr", "←"], ["uarr", "↑"], ["rarr", "→"], ["darr", "↓"], ["minus", "−"], ["check", "✓"],
  ["ensp", " "], ["emsp", " "], ["thinsp", " "],
  // U+00A0 to U+00FF, in order.
  ...(
    "nbsp iexcl cent pound curren yen brvbar sect uml copy ordf laquo not shy reg macr deg plusmn sup2 sup3 acute micro para middot cedil " +
    "sup1 ordm raquo frac14 frac12 frac34 iquest Agrave Aacute Acirc Atilde Auml Aring AElig Ccedil Egrave Eacute Ecirc Euml Igrave Iacute " +
    "Icirc Iuml ETH Ntilde Ograve Oacute Ocirc Otilde Ouml times Oslash Ugrave Uacute Ucirc Uuml Yacute THORN szlig agrave aacute acirc " +
    "atilde auml aring aelig ccedil egrave eacute ecirc euml igrave iacute icirc iuml eth ntilde ograve oacute ocirc otilde ouml divide " +
    "oslash ugrave uacute ucirc uuml yacute thorn yuml"
  )
    .split(" ")
    .map((name, i): [string, string] => [name, String.fromCharCode(0xa0 + i)]),
  // Invisible: hyphenation hints, joiners and direction marks.
  ["shy", ""], ["zwnj", ""], ["zwj", ""], ["lrm", ""], ["rlm", ""],
]);
function decodeEntities(s: string): string {
  return s.replace(/&(?:#(\d{1,7})|#x([0-9a-f]{1,6})|([a-z][a-z0-9]{1,7}));/gi, (all, dec, hex, name) => {
    if (name) return ENTITIES.get(name) ?? all;
    const n = dec ? parseInt(dec, 10) : parseInt(hex, 16);
    return n > 0 && n <= 0x10ffff && !(n >= 0xd800 && n <= 0xdfff) ? String.fromCodePoint(n) : all;
  });
}

const SKIP_CONTENT = new Set(["style", "script", "head", "title"]);
const BLOCK = new Set(
  "address article aside blockquote br center dd div dl dt fieldset figcaption figure footer form h1 h2 h3 h4 h5 h6 header hr li main nav ol p pre section table tr ul".split(" "),
);

/** The web address an <a> tag points at, or "". Very long ones (tracking links) are left out. */
function linkOf(tag: string): string {
  const m = /\shref\s{0,20}=\s{0,20}(?:"([^"]*)"|'([^']*)'|([^\s>]+))/i.exec(tag.slice(0, 5000));
  const url = m ? decodeEntities(m[1] ?? m[2] ?? m[3]).trim() : "";
  return /^https?:\/\/[^\s<>"]+$/i.test(url) && url.length <= 1000 ? url : "";
}

/**
 * The words of an HTML email as plain text, with a line break per block. One pass over the input, so hostile
 * markup (a few hundred KB of "<") costs no more than its length. Stops once `max` characters are out.
 * With `links`, the address of a link follows its words: "Track your parcel <https://...>".
 */
export function htmlToText(html: string, max = 400_000, links = false): string {
  let out = "";
  let i = 0;
  // The open link: its address and its words so far.
  let href = "";
  let words = "";
  const add = (s: string) => {
    const t = decodeEntities(s).replace(/\s+/g, " ");
    out += t;
    if (href) words += t;
  };
  const unclosed = new Set<string>();
  while (i < html.length && out.length < max) {
    const lt = html.indexOf("<", i);
    if (lt < 0) {
      add(html.slice(i));
      break;
    }
    if (lt > i) add(html.slice(i, lt));
    if (html.startsWith("<!--", lt) && !unclosed.has("--")) {
      const end = html.indexOf("-->", lt + 4);
      if (end >= 0) {
        i = end + 3;
        continue;
      }
      unclosed.add("--");
    }
    const name = /^<(\/?)([a-z][a-z0-9]{0,30}|[!?])/i.exec(html.slice(lt, lt + 40));
    if (!name) {
      out += "<";
      i = lt + 1;
      continue;
    }
    const gt = html.indexOf(">", lt);
    if (gt < 0) break; // a tag that never ends: nothing readable follows
    i = gt + 1;
    const tag = name[2].toLowerCase();
    if (SKIP_CONTENT.has(tag) && !name[1] && !unclosed.has(tag)) {
      const close = new RegExp(`</${tag}`, "gi");
      close.lastIndex = i;
      const m = close.exec(html);
      if (m) {
        const end = html.indexOf(">", m.index);
        i = end < 0 ? html.length : end + 1;
      } else unclosed.add(tag);
    }
    if (links && tag === "a") {
      // A link around a picture has no words, and one that spells out its address doesn't need it twice.
      if (href && words.trim() && !words.includes(href.replace(/^https?:\/\/|\/$/gi, ""))) out += ` <${href}>`;
      href = name[1] ? "" : linkOf(html.slice(lt, gt));
      words = "";
    }
    if (BLOCK.has(tag)) out += "\n";
    else if (tag === "td" || tag === "th") out += " ";
  }
  return out
    .split("\n")
    .map((l) => l.replace(/ +/g, " ").trim())
    .join("\n")
    .replace(/\n{3,}/g, "\n\n")
    .trim()
    .slice(0, max);
}

/** Collapse text for a list preview. Only the start is read: the preview is 200 characters. */
export function snippetOf(text: string, html: string): string {
  const s = text ? text.slice(0, 20_000) : html ? htmlToText(html, 2_000) : "";
  return s.replace(/\s+/g, " ").trim().slice(0, 200);
}

export function getCookie(req: Request, name: string): string | null {
  const header = req.headers.get("Cookie");
  if (!header) return null;
  for (const part of header.split(";")) {
    const i = part.indexOf("=");
    if (i < 0) continue;
    if (part.slice(0, i).trim() === name) return part.slice(i + 1).trim();
  }
  return null;
}
