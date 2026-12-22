const HEADERS: Record<string, string> = {
  "X-Content-Type-Options": "nosniff",
  "Referrer-Policy": "no-referrer",
  "Cache-Control": "no-store",
};

export function json(data: unknown, status = 200, extra: Record<string, string> = {}): Response {
  return new Response(JSON.stringify(data), {
    status,
    headers: { ...HEADERS, "Content-Type": "application/json; charset=utf-8", ...extra },
  });
}

export function plainHeaders(extra: Record<string, string>): Record<string, string> {
  return { ...HEADERS, ...extra };
}

export async function sha256(s: string): Promise<string> {
  const d = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(s));
  return [...new Uint8Array(d)].map((b) => b.toString(16).padStart(2, "0")).join("");
}

export function randomToken(bytes = 32): string {
  const b = crypto.getRandomValues(new Uint8Array(bytes));
  return btoa(String.fromCharCode(...b)).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/, "");
}

/** A token as it arrives from a page: the shape randomToken makes, or "" for anything else. */
export function tokenFrom(v: unknown): string {
  const s = String(v ?? "");
  return /^[A-Za-z0-9_-]{20,100}$/.test(s) ? s : "";
}

/** The request body if it is at most `max` bytes, or null. Stops reading as soon as it is too long. */
export async function readBytes(req: Request, max: number): Promise<Uint8Array | null> {
  if (Number(req.headers.get("Content-Length") ?? "0") > max) return null;
  if (!req.body) return new Uint8Array(0);
  const reader = req.body.getReader();
  const chunks: Uint8Array[] = [];
  let n = 0;
  for (;;) {
    const { done, value } = await reader.read();
    if (done) break;
    n += value.length;
    if (n > max) {
      await reader.cancel().catch(() => {});
      return null;
    }
    chunks.push(value);
  }
  const out = new Uint8Array(n);
  let o = 0;
  for (const c of chunks) {
    out.set(c, o);
    o += c.length;
  }
  return out;
}

/** The body as text, or null when it is over `max` bytes. */
export async function readText(req: Request, max: number): Promise<string | null> {
  const b = await readBytes(req, max);
  return b && new TextDecoder().decode(b);
}

/** A JSON object from text, or null. */
export function jsonObject(raw: string): Record<string, unknown> | null {
  try {
    const v = JSON.parse(raw);
    return v && typeof v === "object" && !Array.isArray(v) ? v : null;
  } catch {
    return null;
  }
}

export const isJson = (req: Request) => (req.headers.get("Content-Type") ?? "").toLowerCase().startsWith("application/json");

/** JSON body of a POST from a page on this site; null when it isn't one. */
export async function readJson(req: Request, maxBytes = 16 * 1024): Promise<Record<string, unknown> | null | "too-big"> {
  if (!isJson(req)) return null;
  const raw = await readText(req, maxBytes);
  return raw === null ? "too-big" : jsonObject(raw);
}

/** A JSON array from a body of at most `max` bytes (whatever its Content-Type), or null. */
export async function readJsonArray(req: Request, max = 256 * 1024): Promise<unknown[] | null> {
  const raw = await readText(req, max);
  try {
    const v = raw === null ? null : JSON.parse(raw);
    return Array.isArray(v) ? v : null;
  } catch {
    return null;
  }
}

/** IPv4 as is, IPv6 by its /64 (one household or phone), like ask-proxy's ipNetwork. */
export function network(ip: string): string {
  const s = ip.trim().toLowerCase().split("%")[0];
  if (!s.includes(":")) return s;
  const v4 = /::ffff:(\d{1,3}(?:\.\d{1,3}){3})$/.exec(s);
  if (v4) return v4[1];
  const parts = s.split("::");
  if (parts.length > 2) return s;
  const head = parts[0] ? parts[0].split(":") : [];
  const tail = parts.length === 2 && parts[1] ? parts[1].split(":") : [];
  const groups = parts.length === 2 ? [...head, ...Array(Math.max(0, 8 - head.length - tail.length)).fill("0"), ...tail] : head;
  if (groups.length !== 8 || !groups.every((g) => /^[0-9a-f]{1,4}$/.test(g))) return s;
  return `${groups.slice(0, 4).map((g) => parseInt(g, 16).toString(16)).join(":")}::/64`;
}

/** The request's network as a counter key: hashed, IPv6 by its /64. "" when there is no address (local tests). */
export async function netKey(req: Request): Promise<string> {
  const ip = req.headers.get("CF-Connecting-IP");
  return ip ? sha256(`hardware:${network(ip)}`) : "";
}

/** The request comes from a page on this site (or from no browser page at all, like curl). */
export function sameOrigin(req: Request): boolean {
  const origin = req.headers.get("Origin");
  if (origin && origin !== new URL(req.url).origin) return false;
  const site = req.headers.get("Sec-Fetch-Site");
  if (site && site !== "same-origin" && site !== "none") return false;
  return true;
}

export function getCookie(req: Request, name: string): string {
  for (const part of (req.headers.get("Cookie") ?? "").split(";")) {
    const i = part.indexOf("=");
    if (i > 0 && part.slice(0, i).trim() === name) return part.slice(i + 1).trim();
  }
  return "";
}

const BUMP_SQL = `INSERT INTO counters (key, count, reset_at) VALUES (?1, 1, ?2)
       ON CONFLICT(key) DO UPDATE SET
         count = CASE WHEN reset_at <= ?3 THEN 1 ELSE count + 1 END,
         reset_at = CASE WHEN reset_at <= ?3 THEN ?2 ELSE reset_at END
       RETURNING count`;

/** Fixed-window counter; returns the count including this one. */
export async function bump(db: D1Database, key: string, windowMs: number, now: number): Promise<number> {
  const row = await db.prepare(BUMP_SQL).bind(key, now + windowMs, now).first<{ count: number }>();
  return row?.count ?? 1;
}

// Like BUMP_SQL, by ?5 at a time, but a counter that would go over its cap (?4) in the current window is left alone
// and no row comes back.
const CAPPED_SQL = `INSERT INTO counters (key, count, reset_at) VALUES (?1, ?5, ?2)
       ON CONFLICT(key) DO UPDATE SET
         count = CASE WHEN reset_at <= ?3 THEN ?5 ELSE count + ?5 END,
         reset_at = CASE WHEN reset_at <= ?3 THEN ?2 ELSE reset_at END
       WHERE counters.reset_at <= ?3 OR counters.count + ?5 <= ?4
       RETURNING count`;

/**
 * Several capped fixed-window counters, all or nothing: each goes up only while it is under its cap, and when one
 * refuses, the ones that did go up are put back, so refused requests don't use up any window. `by`: how much each
 * goes up (1). One database round trip (two when refused). Returns the index of the first counter over its cap, or -1.
 */
export async function bumpCapped(db: D1Database, counters: { key: string; windowMs: number; cap: number; by?: number }[], now: number): Promise<number> {
  if (!counters.length) return -1;
  const rows = await db.batch<{ count: number }>(counters.map((c) => db.prepare(CAPPED_SQL).bind(c.key, now + c.windowMs, now, c.cap, c.by ?? 1)));
  const over = rows.findIndex((r, i) => {
    const count = r.results[0]?.count;
    return count === undefined || count > counters[i].cap;
  });
  if (over >= 0) {
    const counted = counters.filter((_, i) => rows[i].results[0]?.count !== undefined);
    if (counted.length) {
      await db.batch(counted.map((c) => db.prepare("UPDATE counters SET count = MAX(0, count - ?2) WHERE key = ?1").bind(c.key, c.by ?? 1)));
    }
  }
  return over;
}

/** Takes back what bumpCapped counted at `at` for something that didn't happen after all, unless that window is over. */
export async function unbump(db: D1Database, counters: { key: string; windowMs: number; by: number }[], at: number): Promise<void> {
  // a window that began after `at` never counted it
  await db.batch(counters.map((c) => db.prepare("UPDATE counters SET count = MAX(0, count - ?2) WHERE key = ?1 AND reset_at <= ?3").bind(c.key, c.by, at + c.windowMs)));
}

/** Drops expired counters, sign-in links and sessions. */
export async function cleanup(db: D1Database, now: number): Promise<void> {
  await db.batch([
    db.prepare("DELETE FROM counters WHERE reset_at <= ?1").bind(now),
    db.prepare("DELETE FROM login_links WHERE expires_at <= ?1").bind(now),
    db.prepare("DELETE FROM sessions WHERE expires_at <= ?1").bind(now),
  ]);
}

export const escapeHtml = (s: string) =>
  s.replace(/[&<>"']/g, (c) => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;" })[c] as string);
