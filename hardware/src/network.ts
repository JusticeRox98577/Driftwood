/**
 * The Ocean network: how public fast chargers really worked for other Oceans. Opt-in in the car, no account.
 *
 *   POST /api/net/charge     { charger, who, worked, peakKw?, kwh?, minutes? }        201 { ok }
 *   POST /api/net/chargers   { chargers: ["node/123", ...] }  (at most 200)           { chargers: { "node/123": Result } }
 *   POST /api/net/forget     { items: [{ charger, who }, ...] }  (at most 200)        { removed }
 *
 * Off unless NETWORK is "true" (404).
 *
 * Privacy: `who` is SHA-256(the car's random secret + the charger's ID), cut to 32 hex, made in the car. It counts one car
 * once per charger and lets that car take its rows back, but is another one at every charger, so nobody here can follow a car
 * from charger to charger. The server keeps the day, not the time. The network address is only a hashed counter key for the
 * limits (index.ts netKey), never stored with a row, and nothing of a request is logged.
 *
 * Trust: anybody can post, so one report never decides anything: a car counts once a day per charger, results say how many
 * cars they come from, numbers outside what an Ocean can do are refused, and the speed is the middle one, not the best.
 */
import type { Env } from "./env";
import { bump, json, readJson } from "./util";

export const KEEP_DAYS = 365;
/** What counts for a result: older visits say little about a charger today. */
export const COUNT_DAYS = 180;
export const MAX_IDS = 200;
/** D1 takes at most 100 bound values in one statement. */
const CHUNK = 90;
/** Newest visits looked at per charger. */
const PER_CHARGER = 40;
const DAY = 24 * 3600_000;
const HOUR = 3600_000;
const CHARGER = /^(?:(?:node|way|relation)\/\d{1,15}|ocm\/\d{1,12})$/;
const WHO = /^[0-9a-f]{32}$/;
/** An Ocean peaks a little under 200 kW and holds about 113 kWh. */
const MAX_KW = 250;
const MAX_KWH = 130;
const MAX_MINUTES = 24 * 60;

export interface NetworkEnv {
  /** "true" turns the Ocean network on. */
  NETWORK?: string;
}

export interface Result {
  /** Different cars, visits, and how many of those charged. */
  cars: number;
  visits: number;
  worked: number;
  /** The middle one of the visits' highest speeds, kW; null when nobody had one. */
  kw: number | null;
  /** Days since the last visit, and whether that one charged. */
  daysAgo: number;
  lastWorked: boolean;
}

interface Row { charger: string; who: string; day: number; worked: number; peak_kw: number | null }

export const isOn = (env: NetworkEnv) => env.NETWORK === "true";
export const isNetworkPath = (path: string) => path.startsWith("/api/net/");

/** A whole number from 0 to max, null when left out, undefined when it isn't one. */
function whole(v: unknown, max: number): number | null | undefined {
  if (v === undefined || v === null) return null;
  return typeof v === "number" && Number.isFinite(v) && v >= 0 && v <= max ? Math.round(v) : undefined;
}

/** What the visits of one charger (newest first) come to. */
export function summarize(rows: Row[], today: number): Result | null {
  if (!rows.length) return null;
  const kws = rows.flatMap((r) => (r.worked && r.peak_kw ? [r.peak_kw] : [])).sort((a, b) => a - b);
  return {
    cars: new Set(rows.map((r) => r.who)).size,
    visits: rows.length,
    worked: rows.filter((r) => r.worked).length,
    kw: kws.length ? kws[Math.floor((kws.length - 1) / 2)] : null,
    daysAgo: Math.max(0, today - rows[0].day),
    lastWorked: !!rows[0].worked,
  };
}

export async function handle(env: Env & NetworkEnv, req: Request, path: string, now: number, net: string): Promise<Response> {
  if (!isOn(env)) return json({ error: "Not found." }, 404);
  if (req.method !== "POST") return json({ error: "Method not allowed." }, 405, { Allow: "POST" });
  const reading = path === "/api/net/chargers";
  // cars on mobile data share addresses, so the limits are per network and roomy
  if (net && (await bump(env.DB, `net:${reading ? "r" : "w"}:${net}`, HOUR, now)) > (reading ? 600 : 60)) {
    return json({ error: "Too many requests. Try again later." }, 429);
  }
  const body = await readJson(req, 32 * 1024);
  if (!body || body === "too-big") return json({ error: "Bad request." }, 400);
  const today = Math.floor(now / DAY);
  if (path === "/api/net/charge") return charge(env, body, today);
  if (reading) return results(env, body, today);
  if (path === "/api/net/forget") return forget(env, body);
  return json({ error: "Not found." }, 404);
}

async function charge(env: Env, b: Record<string, unknown>, today: number): Promise<Response> {
  const kw = whole(b.peakKw, MAX_KW), kwh = whole(b.kwh, MAX_KWH), minutes = whole(b.minutes, MAX_MINUTES);
  if (typeof b.charger !== "string" || !CHARGER.test(b.charger) || typeof b.who !== "string" || !WHO.test(b.who) ||
      typeof b.worked !== "boolean" || kw === undefined || kwh === undefined || minutes === undefined) {
    return json({ error: "Bad request." }, 400);
  }
  // twice in one day: it worked if either did, with the better numbers
  await env.DB.prepare(
    `INSERT INTO net_charges (charger, who, day, worked, peak_kw, kwh, minutes) VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7)
     ON CONFLICT (charger, who, day) DO UPDATE SET worked = MAX(worked, excluded.worked),
       peak_kw = MAX(COALESCE(peak_kw, 0), COALESCE(excluded.peak_kw, 0)),
       kwh = MAX(COALESCE(kwh, 0), COALESCE(excluded.kwh, 0)),
       minutes = MAX(COALESCE(minutes, 0), COALESCE(excluded.minutes, 0))`,
  ).bind(b.charger, b.who, today, b.worked ? 1 : 0, kw, kwh, minutes).run();
  return json({ ok: true }, 201);
}

async function results(env: Env, b: Record<string, unknown>, today: number): Promise<Response> {
  const ids = b.chargers;
  if (!Array.isArray(ids) || ids.length > MAX_IDS || !ids.every((i) => typeof i === "string" && CHARGER.test(i))) {
    return json({ error: "Bad request." }, 400);
  }
  const all = [...new Set(ids as string[])];
  const out: Record<string, Result> = {};
  for (let i = 0; i < all.length; i += CHUNK) {
    const part = all.slice(i, i + CHUNK);
    const { results: rows } = await env.DB.prepare(
      `SELECT charger, who, day, worked, peak_kw FROM (
         SELECT *, ROW_NUMBER() OVER (PARTITION BY charger ORDER BY day DESC, who) AS n FROM net_charges
         WHERE day > ? AND charger IN (${part.map(() => "?").join(",")})
       ) WHERE n <= ${PER_CHARGER} ORDER BY charger, day DESC, who`,
    ).bind(today - COUNT_DAYS, ...part).all<Row>();
    const by = new Map<string, Row[]>();
    for (const r of rows) by.set(r.charger, [...(by.get(r.charger) ?? []), r]);
    for (const [id, list] of by) out[id] = summarize(list, today)!;
  }
  return json({ chargers: out });
}

async function forget(env: Env, b: Record<string, unknown>): Promise<Response> {
  const items = b.items;
  const ok = (x: any) => x && typeof x.charger === "string" && CHARGER.test(x.charger) && typeof x.who === "string" && WHO.test(x.who);
  if (!Array.isArray(items) || items.length > MAX_IDS || !items.every(ok)) return json({ error: "Bad request." }, 400);
  if (!items.length) return json({ removed: 0 });
  const done = await env.DB.batch(items.map((x) => env.DB.prepare("DELETE FROM net_charges WHERE charger = ? AND who = ?").bind(x.charger, x.who)));
  return json({ removed: done.reduce((n, r) => n + (r.meta.changes ?? 0), 0) });
}

export async function cleanup(env: Env, now: number): Promise<void> {
  await env.DB.prepare("DELETE FROM net_charges WHERE day < ?").bind(Math.floor(now / DAY) - KEEP_DAYS).run();
}
