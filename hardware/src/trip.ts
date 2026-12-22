/**
 * Trips from the phone: plan a trip in the Ocean Live app (or on the web page), and Driftwood in the car picks it up
 * and starts it. Part of the map gateway (maps.ts): same host, same sign-in, same limits machinery.
 *
 *   POST   /api/maps/trip              phone, web   send a trip (trip JSON v1 below). 201 { trip } + ETag
 *   GET    /api/maps/trips             phone, web   the latest trips (at most 5, at most 30 days old). { trips }
 *   GET    /api/maps/trip/latest       car          the trip waiting to start: 200 { trip } + ETag "<id>.<version>",
 *                                                   304 when If-None-Match is that ETag, 204 when nothing is waiting
 *   GET    /api/maps/trip/{id}         all          one trip + ETag (304 with a matching If-None-Match)
 *   PUT    /api/maps/trip/{id}         phone, web   replace it (If-Match "<id>.<version>" required; 409 + the server's
 *                                                   copy when stale, 428 without). It is sent again: status "ready".
 *   POST   /api/maps/trip/{id}/state   car, phone   { state, device? } with If-Match: "picked_up" | "started" | "done" |
 *                                                   "dismissed". 409 code "version_conflict" or "bad_state"
 *   DELETE /api/maps/trip/{id}         phone, web   remove it
 *   POST   /api/maps/trip/suggest      phone, web   charging stops the car's planner would pick (stopplan.ts), and the
 *                                                   chargers along the route to swap them for
 *   GET    /api/maps/signin/config     web          which sign-ins the page can show { email, google, google_client_id }
 *   POST   /api/maps/signin/start      web          { email }: emails a 6-digit code (the account server's)
 *   POST   /api/maps/signin/verify     web          { email, code }: sets the page's session cookie
 *   POST   /api/maps/signin/google     web          { credential, nonce? } (Google Identity Services ID token), only
 *                                                   when PLAN_GOOGLE is "true"
 *   POST   /api/maps/signout           web          ends the session and clears the cookie
 *   GET    /api/maps/me                web, apps    { signedIn, email?, enabled? }
 *
 * Off unless MAPS and TRIPS are both "true" (404, so the car backs off), and only on SITE_URL's host.
 *
 * Status: "ready" (waiting for a car) -> "picked_up" (a car took it) -> "started" (navigation running) -> "done".
 * "dismissed" (the phone dropped it while "ready", or the car dropped it: Undo) from any of the first three; once a car
 * has it, only device "car" may dismiss it (the car never checks a trip it runs). "replaced": a newer
 * trip was sent while this one was still ready, so at most one trip per account is ever waiting. Every change bumps
 * the version, so with If-Match only the first car to pick a trip up gets it (others get 409); fine for one account
 * with a few cars. Editing a trip (PUT) sends it again: it is "ready" and the car starts the new version.
 *
 * Auth: maps.ts admit() with kinds "trip_read" (GETs; MAPS_TRIP_READ_DAILY 6000 a day, the car polls) and
 * "trip_write" (MAPS_TRIP_WRITE_DAILY 60 a day), both also MAPS_TRIP_PER_MINUTE 30, and they never count against the
 * route/search limits; the suggester is kind "suggest" (MAPS_SUGGEST_DAILY 60, and the usual per-minute, daily,
 * network and all-cars limits, since it is a route plus a charger search). Cars and the app send their Ocean Live
 * session as a Bearer token; the web page has the cookie PLAN_COOKIE (maps.ts sessionToken: only from the page
 * itself). The account must be in MAPS_ACCOUNTS, like maps.
 *
 * Privacy: trips are stored under the hashed account (maps.ts accountHash), never the raw id. The newest 5 per
 * account are kept, none longer than 30 days (trimmed on every new trip and by the daily cleanup). Deleting the
 * account deletes them too (forgetAccount). Nothing about a trip is logged.
 *
 * Trip JSON v1 (validateTrip; unknown keys are dropped, names are trimmed to 120 characters without control
 * characters):
 *   { "v": 1, "name": "Pullman to Othello",
 *     "origin": { "name", "lat", "lon" } | null,          (null: start from wherever the car is)
 *     "destination": { "name", "lat", "lon" },
 *     "profile": "fastest" | "eco",
 *     "stops": [ { "name", "lat", "lon", "charger_id": "node/123" | "way/123" | "relation/123" | "ocm/456" | null,
 *                  "kw": 150 | null, "km_from_start": 84.2 | null,
 *                  "est_arrive_pct": 22 | null, "est_charge_to_pct": 64 | null } ],   0 to 5, in driving order
 *     "start_soc_pct": 80 | null, "reserve_pct": 15 | null,
 *     "planned": { "km": 177.4, "min": 144 } | null }
 * est_*: the suggester's estimate, for showing on the phone only. The car computes its own charge-to % (owner's choice).
 */
import {
  HttpError,
  PLAN_COOKIE,
  USER_AGENT,
  ATTRIBUTION,
  Deadline,
  accountHash,
  admit,
  allowed,
  bad,
  base,
  chargersAlong,
  cookieRequestOk,
  decodePolyline,
  encodePolyline,
  enforce,
  haversineKm,
  hostOf,
  latLon,
  n,
  netHash,
  readBody,
  route,
  sessionToken,
  thinAlong,
  type Env,
  type LatLon,
} from "./maps";
import { json, randomToken } from "./util";
import {
  ECO_TOP_SPEED_KMH,
  MAYBE_DC_KW,
  buildProfile,
  ecoAllowed,
  maybeDc,
  plannedKw,
  seasonalC,
  suggest,
  usable,
  type AlongCharger,
} from "./stopplan";

export const MAX_TRIP_BYTES = 16 * 1024;
export const MAX_STOPS = 5;
export const KEEP_TRIPS = 5;
export const KEEP_MS = 30 * 24 * 3600 * 1000;
const MAX_NAME = 120;
const ID = /^[A-Za-z0-9_-]{22}$/;
export const CHARGER_ID = /^(?:(?:node|way|relation)\/\d{1,15}|ocm\/\d{1,12})$/;
const DEVICE = /^[A-Za-z0-9 _-]{1,24}$/;
const HOUR = 3600_000;
/** Longest wait for the account server (sign-in, /me): it waits 10 s for the sign-in email itself, the page 15 s for us. */
const ACCOUNT_MS = 13_000;
/** Chargers along the route given to the page at most (thinned per stretch above that). */
const MAX_CHARGERS = 300;
const COOKIE_MAX_AGE = 30 * 24 * 3600;

export type TripStatus = "ready" | "picked_up" | "started" | "done" | "dismissed" | "replaced";

export interface TripPlace {
  name: string;
  lat: number;
  lon: number;
}

export interface TripStop extends TripPlace {
  charger_id: string | null;
  kw: number | null;
  km_from_start: number | null;
  est_arrive_pct: number | null;
  est_charge_to_pct: number | null;
}

export interface TripV1 {
  v: 1;
  name: string;
  origin: TripPlace | null;
  destination: TripPlace;
  profile: "fastest" | "eco";
  stops: TripStop[];
  start_soc_pct: number | null;
  reserve_pct: number | null;
  planned: { km: number; min: number } | null;
}

// ── Validation (shared rules; the car's PhoneTrip.parse applies them again) ──────────────────────

class Invalid extends Error {}
const fail = (m: string): never => {
  throw new Invalid(m);
};

/** Trimmed, control and direction-override characters removed, spaces collapsed, at most 120 characters. */
export function cleanName(v: unknown, fallback = ""): string {
  if (v === undefined || v === null) return fallback;
  if (typeof v !== "string") fail("Names are text.");
  const s = (v as string)
    .replace(/[\p{Cc}\u200B-\u200F\u202A-\u202E\u2060-\u2069\uFEFF]/gu, " ")
    .replace(/\s+/g, " ")
    .trim();
  return [...s].slice(0, MAX_NAME).join("") || fallback;
}

function num(v: unknown, what: string, lo: number, hi: number, nullable: true): number | null;
function num(v: unknown, what: string, lo: number, hi: number, nullable: false): number;
function num(v: unknown, what: string, lo: number, hi: number, nullable: boolean): number | null {
  if (v === undefined || v === null) return nullable ? null : fail(`${what} is missing.`);
  const x = typeof v === "number" ? v : NaN;
  if (!Number.isFinite(x) || x < lo || x > hi) fail(`${what} is a number from ${lo} to ${hi}.`);
  return x;
}

function place(v: unknown, what: string, fallbackName: string): TripPlace {
  if (!v || typeof v !== "object" || Array.isArray(v)) fail(`Give ${what} as {name, lat, lon}.`);
  const o = v as Record<string, unknown>;
  return {
    name: cleanName(o.name, fallbackName),
    lat: num(o.lat, `${what} lat`, -90, 90, false),
    lon: num(o.lon, `${what} lon`, -180, 180, false),
  };
}

/** Trip JSON v1 from a request body: the cleaned trip, or why it was refused. */
export function validateTrip(raw: unknown): { trip: TripV1 } | { error: string } {
  try {
    if (!raw || typeof raw !== "object" || Array.isArray(raw)) fail("Send the trip as a JSON object.");
    const o = raw as Record<string, unknown>;
    if (o.v !== undefined && o.v !== 1) fail("This server reads trip version 1.");
    const destination = place(o.destination, "the destination", "Destination");
    const origin = o.origin === undefined || o.origin === null ? null : place(o.origin, "the start", "Start");
    const profile = o.profile === undefined || o.profile === null || o.profile === "fastest" ? "fastest" : o.profile === "eco" ? "eco" : fail('profile is "fastest" or "eco".');
    const rawStops = o.stops === undefined || o.stops === null ? [] : o.stops;
    if (!Array.isArray(rawStops)) fail("stops is a list.");
    if ((rawStops as unknown[]).length > MAX_STOPS) fail(`A trip has at most ${MAX_STOPS} charging stops.`);
    const stops = (rawStops as unknown[]).map((s, i): TripStop => {
      const p = place(s, `stop ${i + 1}`, `Stop ${i + 1}`);
      const so = s as Record<string, unknown>;
      const cid = so.charger_id === undefined || so.charger_id === null ? null : so.charger_id;
      if (cid !== null && (typeof cid !== "string" || !CHARGER_ID.test(cid))) fail(`stop ${i + 1} charger_id isn't a charger from the map.`);
      return {
        ...p,
        charger_id: cid as string | null,
        kw: num(so.kw, `stop ${i + 1} kw`, 1, 1000, true),
        km_from_start: num(so.km_from_start, `stop ${i + 1} km_from_start`, 0, 20_000, true),
        est_arrive_pct: num(so.est_arrive_pct, `stop ${i + 1} est_arrive_pct`, -100, 100, true),
        est_charge_to_pct: num(so.est_charge_to_pct, `stop ${i + 1} est_charge_to_pct`, 10, 100, true),
      };
    });
    let planned: TripV1["planned"] = null;
    if (o.planned !== undefined && o.planned !== null) {
      if (typeof o.planned !== "object" || Array.isArray(o.planned)) fail("planned is {km, min}.");
      const pl = o.planned as Record<string, unknown>;
      planned = { km: num(pl.km, "planned km", 0, 20_000, false), min: num(pl.min, "planned min", 0, 30_000, false) };
    }
    const trip: TripV1 = {
      v: 1,
      name: cleanName(o.name, destination.name),
      origin,
      destination,
      profile,
      stops,
      start_soc_pct: num(o.start_soc_pct, "start_soc_pct", 1, 100, true),
      reserve_pct: num(o.reserve_pct, "reserve_pct", 0, 50, true),
      planned,
    };
    return { trip };
  } catch (e) {
    if (e instanceof Invalid) return { error: e.message };
    throw e;
  }
}

// ── Storage ──────────────────────────────────────────────────────

interface Row {
  account_key: string;
  id: string;
  version: number;
  status: TripStatus;
  taken_by: string | null;
  created: number;
  updated: number;
  data: string;
}

const etagOf = (r: { id: string; version: number }) => `"${r.id}.${r.version}"`;
const view = (r: Row) => ({ id: r.id, version: r.version, status: r.status, taken_by: r.taken_by, created: r.created, updated: r.updated, trip: JSON.parse(r.data) as TripV1 });
const withTag = (r: Row, status = 200) => json({ trip: view(r) }, status, { ETag: etagOf(r) });

/** The "<id>.<version>" inside an If-Match / If-None-Match value (quotes and W/ allowed), or null. */
export function parseTag(h: string | null): { id: string; version: number } | null {
  if (!h) return null;
  const m = /^\s*(?:W\/)?"?([A-Za-z0-9_-]{22})\.(\d{1,9})"?\s*$/.exec(h);
  return m ? { id: m[1], version: Number(m[2]) } : null;
}

async function getRow(env: Env, key: string, id: string, now: number): Promise<Row | null> {
  return env.DB.prepare("SELECT * FROM trips WHERE account_key = ?1 AND id = ?2 AND created > ?3").bind(key, id, now - KEEP_MS).first<Row>();
}

/** Drops trips over 30 days old (the daily cron, index.ts). */
export async function cleanup(env: { DB: D1Database }, now: number): Promise<void> {
  await env.DB.prepare("DELETE FROM trips WHERE created <= ?1").bind(now - KEEP_MS).run();
}

/** Drops every trip of a deleted account (index.ts Trips, asked by ask-proxy when an account is deleted). */
export async function forgetAccount(env: { DB: D1Database }, accountId: string): Promise<number> {
  const r = await env.DB.prepare("DELETE FROM trips WHERE account_key = ?1").bind(await accountHash(accountId)).run();
  return r.meta.changes;
}

async function create(env: Env, key: string, trip: TripV1, now: number): Promise<Row> {
  const id = randomToken(16);
  const db = env.DB;
  await db.batch([
    // at most one trip waits for a car: an older one still waiting is replaced
    db.prepare("UPDATE trips SET status = 'replaced', version = version + 1, updated = ?2 WHERE account_key = ?1 AND status = 'ready'").bind(key, now),
    db.prepare("INSERT INTO trips (account_key, id, version, status, taken_by, created, updated, data) VALUES (?1, ?2, 1, 'ready', NULL, ?3, ?3, ?4)")
      .bind(key, id, now, JSON.stringify(trip)),
    db.prepare("DELETE FROM trips WHERE account_key = ?1 AND created <= ?2").bind(key, now - KEEP_MS),
    db.prepare("DELETE FROM trips WHERE account_key = ?1 AND id NOT IN (SELECT id FROM trips WHERE account_key = ?1 ORDER BY created DESC, rowid DESC LIMIT ?2)")
      .bind(key, KEEP_TRIPS),
  ]);
  return (await getRow(env, key, id, now))!;
}

/** Which states a trip can move to from which. */
const FROM: Record<string, TripStatus[]> = {
  picked_up: ["ready"],
  started: ["ready", "picked_up"],
  done: ["picked_up", "started"],
  dismissed: ["ready", "picked_up", "started"],
};

// ── Account server (ask-proxy) calls for the web sign-in ─────────────────────────────────────────

async function askAccounts(env: Env, req: Request, path: string, init: { method?: string; token?: string; body?: unknown } = {}): Promise<Response> {
  // X-Ocean-No-Create: the account server's web rules (no new accounts, web-length sessions), as on its own web page
  const headers: Record<string, string> = { Accept: "application/json", "User-Agent": USER_AGENT, "X-Ocean-No-Create": "1" };
  if (init.body !== undefined) headers["Content-Type"] = "application/json";
  if (init.token) headers.Authorization = `Bearer ${init.token}`;
  // the visitor's network and language, for the account server's per-network code limit and the email's language
  headers["CF-Connecting-IP"] = req.headers.get("CF-Connecting-IP") ?? "unknown";
  const lang = req.headers.get("Accept-Language");
  if (lang) headers["Accept-Language"] = lang.slice(0, 200);
  const ask = new Request(`${base(env.ACCOUNTS_URL, "https://api.oceanlive.org")}${path}`, {
    method: init.method ?? (init.body !== undefined ? "POST" : "GET"),
    headers,
    body: init.body !== undefined ? JSON.stringify(init.body) : undefined,
    signal: AbortSignal.timeout(ACCOUNT_MS),
  });
  try {
    return env.ACCOUNTS ? await env.ACCOUNTS.fetch(ask) : await fetch(ask);
  } catch {
    throw new HttpError(503, "Can't reach the sign-in service right now. Try again in a minute.", { code: "auth_unavailable" });
  }
}

const cookie = (token: string) => `${PLAN_COOKIE}=${token}; Path=/; Secure; HttpOnly; SameSite=Strict; Max-Age=${COOKIE_MAX_AGE}`;
const clearCookie = () => `${PLAN_COOKIE}=; Path=/; Secure; HttpOnly; SameSite=Strict; Max-Age=0`;

/** Only the planner page itself may use the sign-in endpoints. */
function pageOnly(req: Request, env: Env): void {
  if (!cookieRequestOk(req, env) || req.headers.get("Origin") !== new URL(base(env.SITE_URL, "https://hardware.oceanlive.org")).origin) {
    throw new HttpError(403, "Sign in on the trip planner page.", { code: "origin" });
  }
}

/** /me and /signin/config: a per-network cap per minute, as each asks the account server. */
async function lookupLimit(env: Env, req: Request, now: number): Promise<void> {
  const net = await netHash(req);
  await enforce(env, [{
    key: `maps:m:lookup:${net}`, windowMs: 60_000, cap: n(env.MAPS_AUTH_FAIL_PER_MINUTE, 20) * 3, reason: "lookup", retry: "60",
    msg: "Too many requests from this network. Wait a minute and try again.",
  }], now);
}

async function signinLimit(env: Env, req: Request, now: number): Promise<void> {
  const net = await netHash(req);
  await enforce(env, [{
    key: `maps:h:signin:${net}`, windowMs: HOUR, cap: n(env.PLAN_SIGNIN_PER_HOUR, 20), reason: "signin", retry: "3600",
    msg: "Too many sign-in tries from this network. Try again in an hour.",
  }], now);
}

/** Turns the account server's sign-in answer into the page's cookie (only for accounts in MAPS_ACCOUNTS). */
async function finishSignIn(env: Env, req: Request, res: Response): Promise<Response> {
  const body = (await res.json().catch(() => null)) as { token?: unknown; account?: { id?: unknown; email?: unknown }; error?: unknown } | null;
  if (!res.ok) {
    const err = String(body?.error ?? "");
    if (res.status === 401 && err === "wrong_code") return json({ error: "That code isn't right. Check the email and try again.", code: "wrong_code" }, 401);
    if (res.status === 401 && err === "code_expired") return json({ error: "That code has expired. Ask for a new one.", code: "code_expired" }, 401);
    if (res.status === 401) return json({ error: "That sign-in didn't work. Try again.", code: "invalid" }, 401);
    if (res.status === 404 && err === "no_account") return json({ error: "Make your account in the Ocean Live app first.", code: "no_account" }, 404);
    if (res.status === 409 && err === "email_code_required") {
      return json({ error: "Google can't confirm that this address is yours. Sign in with an email code instead.", code: "email_code_required" }, 409);
    }
    if (res.status === 429) return json({ error: "Too many tries. Wait a while and try again.", code: "rate_limited" }, 429);
    if (res.status === 503) return json({ error: "That sign-in method isn't available right now.", code: "method_unavailable" }, 503);
    return json({ error: "Can't sign in right now. Try again in a minute.", code: "auth_unavailable" }, 502);
  }
  const token = typeof body?.token === "string" && /^[A-Za-z0-9_-]{20,200}$/.test(body.token) ? body.token : null;
  const id = typeof body?.account?.id === "string" ? body.account.id : null;
  if (!token || !id) return json({ error: "Can't sign in right now. Try again in a minute.", code: "auth_unavailable" }, 502);
  if (!allowed(env, id)) {
    // no session is left behind for an account that can't plan trips
    await askAccounts(env, req, "/auth/signout", { token, body: {} }).catch(() => null);
    return json({ error: "Trip planning isn't turned on for this account yet.", code: "not_enabled" }, 403);
  }
  const email = typeof body?.account?.email === "string" ? body.account.email : null;
  return json({ signedIn: true, email }, 200, { "Set-Cookie": cookie(token) });
}

async function signin(req: Request, env: Env, path: string, now: number): Promise<Response> {
  if (path === "/api/maps/signin/config") {
    if (req.method !== "GET") return json({ error: "Use GET." }, 405, { Allow: "GET" });
    await lookupLimit(env, req, now);
    type Cfg = { email?: unknown; googleWebClientId?: unknown } | null;
    const cfg: Cfg = await askAccounts(env, req, "/auth/config")
      .then((res) => (res.ok ? (res.json() as Promise<Cfg>) : null))
      .catch(() => null);
    const clientId = typeof cfg?.googleWebClientId === "string" && cfg.googleWebClientId ? cfg.googleWebClientId : null;
    const google = env.PLAN_GOOGLE === "true" && clientId !== null;
    return json({ email: cfg ? cfg.email === true : true, google, google_client_id: google ? clientId : null });
  }
  if (path === "/api/maps/me") {
    if (req.method !== "GET") return json({ error: "Use GET." }, 405, { Allow: "GET" });
    const token = sessionToken(req, env);
    if (!token) return json({ signedIn: false });
    await lookupLimit(env, req, now);
    const res = await askAccounts(env, req, "/account", { token });
    const fromCookie = !req.headers.has("Authorization");
    if (res.status === 401 || res.status === 404) {
      return json({ signedIn: false }, 200, fromCookie ? { "Set-Cookie": clearCookie() } : {});
    }
    if (!res.ok) throw new HttpError(503, "Can't check the sign-in right now. Try again in a minute.", { code: "auth_unavailable" });
    const a = (await res.json().catch(() => null)) as { id?: unknown; email?: unknown } | null;
    const id = typeof a?.id === "string" ? a.id : null;
    if (!id) return json({ signedIn: false });
    return json({ signedIn: true, email: typeof a?.email === "string" ? a.email : null, enabled: allowed(env, id) });
  }
  if (req.method !== "POST") return json({ error: "Use POST." }, 405, { Allow: "POST" });
  pageOnly(req, env);
  if (path === "/api/maps/signout") {
    const token = sessionToken(req, env);
    if (token) await askAccounts(env, req, "/auth/signout", { token, body: {} }).catch(() => null);
    return json({ signedIn: false }, 200, { "Set-Cookie": clearCookie() });
  }
  await signinLimit(env, req, now);
  const body = await readBody(req, 4096);
  switch (path) {
    case "/api/maps/signin/start": {
      const email = typeof body.email === "string" ? body.email.trim().toLowerCase() : "";
      if (!/^[^\s@]{1,64}@[^\s@]{1,190}\.[^\s@]{2,}$/.test(email)) bad("Enter your email address.");
      const res = await askAccounts(env, req, "/auth/email/start", { body: { email } });
      if (res.ok) {
        // the page sends this ID back with the code: strangers' wrong tries then don't use up this device's
        const id = ((await res.json().catch(() => null)) as { request?: unknown } | null)?.request;
        return json({ ok: true, ...(typeof id === "string" ? { request: id } : {}) });
      }
      if (res.status === 400) return json({ error: "Enter your email address.", code: "bad_email" }, 400);
      if (res.status === 429) return json({ error: "Too many codes asked for. Wait an hour and try again.", code: "rate_limited" }, 429);
      if (res.status === 503) return json({ error: "Email sign-in isn't available right now.", code: "method_unavailable" }, 503);
      return json({ error: "Couldn't send the code. Try again in a minute.", code: "email_failed" }, 502);
    }
    case "/api/maps/signin/verify": {
      const email = typeof body.email === "string" ? body.email.trim().toLowerCase() : "";
      const code = typeof body.code === "string" ? body.code.replace(/\D/g, "") : "";
      if (!email || code.length !== 6) bad("Enter the 6-digit code from the email.");
      const request = typeof body.request === "string" && body.request.length <= 64 ? body.request : undefined;
      return finishSignIn(env, req, await askAccounts(env, req, "/auth/email/verify", { body: { email, code, ...(request ? { request } : {}) } }));
    }
    case "/api/maps/signin/google": {
      if (env.PLAN_GOOGLE !== "true") return json({ error: "Google sign-in isn't set up for this page.", code: "method_unavailable" }, 503);
      const credential = typeof body.credential === "string" && body.credential.length <= 4096 ? body.credential : "";
      if (!credential) bad("Give the Google sign-in as credential.");
      const nonce = typeof body.nonce === "string" && body.nonce.length <= 200 ? body.nonce : undefined;
      return finishSignIn(env, req, await askAccounts(env, req, "/auth/google", { body: { idToken: credential, ...(nonce ? { nonce } : {}) } }));
    }
  }
  return json({ error: "Not found." }, 404);
}

// ── Stop suggestions ─────────────────────────────────────────────

const CHUNK_KM = 250;

function pct(v: unknown, what: string, lo: number, hi: number, d: number): number {
  if (v === undefined || v === null) return d;
  const x = Number(v);
  if (typeof v !== "number" || !Number.isFinite(x) || x < lo || x > hi) bad(`${what} is ${lo} to ${hi}.`);
  return x;
}

/** The route cut into pieces of about CHUNK_KM for chargers-along, each with its km from the start. */
export function routeChunks(points: LatLon[], chunkKm = CHUNK_KM): { points: LatLon[]; startKm: number }[] {
  const out: { points: LatLon[]; startKm: number }[] = [];
  let a = 0;
  let km = 0;
  let startKm = 0;
  for (let i = 1; i < points.length; i++) {
    km += haversineKm(points[i - 1], points[i]);
    if (km - startKm >= chunkKm || i === points.length - 1) {
      out.push({ points: points.slice(a, i + 1), startKm });
      a = i;
      startKm = km;
    }
  }
  return out;
}

const r1 = (x: number) => Math.round(x * 10) / 10;

async function suggestStops(req: Request, env: Env, ctx: ExecutionContext, deadline: Deadline): Promise<Response> {
  const body = await readBody(req, 16 * 1024);
  const origin = latLon(body.origin, "origin");
  const destination = latLon(body.destination, "destination");
  const profile = body.profile === undefined || body.profile === null || body.profile === "fastest" ? "fastest" : body.profile === "eco" ? "eco" : bad('profile is "fastest" or "eco".');
  const startSoc = pct(body.start_soc_pct, "start_soc_pct", 1, 100, 80);
  const reserve = pct(body.reserve_pct, "reserve_pct", 0, 50, 15);
  const stopMin = pct(body.stop_min_pct, "stop_min_pct", 3, 40, 10);
  const minKw = pct(body.min_kw, "min_kw", 20, 350, 50);
  const tempC = body.temp_c === undefined || body.temp_c === null ? null : pct(body.temp_c, "temp_c", -50, 60, 0);
  const rawStops = body.stops === undefined || body.stops === null ? null : body.stops;
  if (rawStops !== null && (!Array.isArray(rawStops) || rawStops.length > MAX_STOPS)) bad(`stops is a list of up to ${MAX_STOPS} chargers.`);
  const picked = (rawStops as unknown[] | null)?.map((s, i) => {
    const p = latLon(s, `stops[${i}]`);
    const o = s as Record<string, unknown>;
    const id = typeof o.charger_id === "string" && CHARGER_ID.test(o.charger_id) ? o.charger_id : null;
    const kw = typeof o.kw === "number" && Number.isFinite(o.kw) && o.kw > 0 && o.kw <= 1000 ? o.kw : null;
    return { ...p, id, kw, name: cleanName(o.name, `Stop ${i + 1}`) };
  }) ?? null;
  const wantChargers = body.include_chargers === undefined ? picked === null : body.include_chargers === true;

  const noSearch = async () => {};
  const ask = (p: "fastest" | "eco") =>
    route(env, ctx, { from: origin, to: destination, profile: p, units: "km", ...(picked ? { via: picked.map((s) => ({ lat: s.lat, lon: s.lon })) } : {}) }, deadline, noSearch);
  // The route time fix (commit d55d83c): the time shown is always the router's own time for the route used, and an
  // eco route that is much slower than the fastest one (over 20 %, at least 10 min) is a detour: use the fastest.
  const [fast, eco] = await Promise.all([ask("fastest"), profile === "eco" ? ask("eco").catch(() => null) : Promise.resolve(null)]);
  const notes: string[] = [];
  if (profile === "eco" && !eco) notes.push("The Eco route isn't available right now, so this uses the fastest route.");
  let used: "fastest" | "eco" = "fastest";
  let r = fast.data as any;
  if (eco) {
    if (ecoAllowed(Number(fast.data.min), Number((eco.data as any).min))) {
      used = "eco";
      r = eco.data;
    } else {
      notes.push("The Eco route is much slower than the fastest one, so this uses the fastest route.");
    }
  }
  const points = decodePolyline(String(r.polyline ?? ""));
  const routeKm = Number(r.km);
  const geoKm = points.reduce((t, p, i) => (i ? t + haversineKm(points[i - 1], p) : 0), 0);
  const kmScale = geoKm > 0 && routeKm > 0 ? Math.min(1.1, Math.max(0.9, routeKm / geoKm)) : 1;

  // chargers along the route, piece by piece (each piece one chargers-along search, cached per tile for a day)
  let partial = false;
  let failed = 0;
  const found = new Map<string, AlongCharger>();
  const chunks = routeChunks(points);
  if (wantChargers || !picked) {
    for (const ch of chunks) {
      if (deadline.left() < 3000) {
        partial = true;
        failed++;
        continue;
      }
      try {
        const got = await chargersAlong(env, ctx, { polyline: encodePolyline(ch.points), corridor_km: 5, dc_only: true }, deadline);
        if (got.data.partial || got.data.truncated) partial = true;
        for (const c of got.data.chargers) {
          const km = (ch.startKm + c.km_from_start) * kmScale;
          const prev = found.get(c.id);
          if (prev && prev.off_route_km <= c.off_route_km) continue;
          found.set(c.id, { id: c.id, name: c.name, operator: c.operator, lat: c.lat, lon: c.lon, kw: c.kw, plugs: c.plugs, km_from_start: km, off_route_km: c.off_route_km });
        }
      } catch {
        partial = true;
        failed++;
      }
    }
  }
  const chargers = [...found.values()].sort((a, b) => a.km_from_start - b.km_from_start);
  if (failed && failed === chunks.length) notes.push("Couldn't look up chargers along the route (the charger services didn't answer). Try again shortly.");
  else if (partial) notes.push("Charger data covers only part of the route right now.");

  const segs = buildProfile(r, used === "eco" ? ECO_TOP_SPEED_KMH : 0);
  const temp = tempC ?? seasonalC(new Date().getUTCMonth() + 1, origin.lat);
  const opts = { startSocPct: startSoc, reservePct: reserve, stopMinPct: stopMin, minKw, cautiousZ: 0.5, tempC: temp, topSpeedKmh: used === "eco" ? ECO_TOP_SPEED_KMH : 0 };

  let fixedList: AlongCharger[] | null = null;
  if (picked) {
    // each picked charger is where its leg ends on the route through them
    const legs = (Array.isArray(r.legs) ? r.legs : []) as { km: number }[];
    let km = 0;
    fixedList = picked.map((p, i) => {
      km += Number(legs[i]?.km ?? 0);
      const known = p.id ? found.get(p.id) : undefined;
      return { id: p.id ?? `stop/${i}`, name: known?.name ?? p.name, operator: known?.operator ?? null, lat: p.lat, lon: p.lon,
        kw: p.kw ?? known?.kw ?? MAYBE_DC_KW, plugs: known?.plugs ?? [], km_from_start: km, off_route_km: 0 };
    });
  }
  const s = suggest(segs, fixedList ?? chargers, opts, fixedList !== null);
  if (!s.feasible) {
    const at = s.gapAtKm !== null ? ` after about ${Math.round(s.gapAtKm)} km` : "";
    notes.unshift(fixedList
      ? `These stops aren't enough: the battery would drop below ${reserve} %${at}.`
      : chargers.length ? `No fast charger within reach${at}; the battery would drop below ${reserve} %.` : "No usable fast charger was found along this route.");
  }
  // a trip holds MAX_STOPS: sending only the first ones would leave the last part without a charge
  const tooMany = s.stops.length > MAX_STOPS;
  if (tooMany) notes.unshift(`This trip needs ${s.stops.length} charging stops, and a trip can hold ${MAX_STOPS}. Split it into two trips.`);
  s.stops.filter((x) => x.powerUnknown).forEach((x) => notes.push(`${x.charger.name ?? "A charger"}: power not listed, planned at ${MAYBE_DC_KW} kW.`));
  if (tempC === null) notes.push(`Planned for a typical ${Math.round(temp)} °C for the season.`);
  notes.push("Driftwood works out how far to charge at each stop when the trip starts.");

  const stopOut = (fixedList ? fixedList : s.stops.map((x) => x.charger)).map((c) => {
    const st = s.stops.find((x) => x.charger === c);
    return {
      name: c.name ?? "Charger", lat: c.lat, lon: c.lon, charger_id: CHARGER_ID.test(c.id) ? c.id : null,
      kw: st?.kw ?? plannedKw(c), power_unknown: maybeDc(c), km_from_start: r1(c.km_from_start), off_route_km: r1(c.off_route_km),
      // the estimate, for the phone to show; null when the plan doesn't charge there
      est_arrive_pct: st ? Math.round(st.arrivePct) : null,
      est_charge_to_pct: st ? Math.round(st.chargeToPct) : null,
      est_charge_min: st ? Math.round(st.chargeMin) : null,
    };
  });
  const listed = wantChargers ? thinAlong(chargers, MAX_CHARGERS, routeKm, new Set(stopOut.map((x) => x.charger_id ?? ""))) : [];
  const cut = wantChargers && listed.length < chargers.length;
  if (cut) notes.push(`There are ${chargers.length} chargers along this route; the ${MAX_CHARGERS} most useful ones are listed, spread over the whole way.`);
  const driveMin = Number(r.min);
  return json({
    profile, profile_used: used, planner: "driftwood-stopplanner-port-1",
    route: { km: routeKm, min: driveMin, polyline: r.polyline, legs: r.legs ?? [] },
    start_soc_pct: startSoc, reserve_pct: reserve, temp_c: temp,
    // false as well when it needs more stops than a trip can hold, so an app that doesn't know the flag warns too
    feasible: s.feasible && !tooMany,
    too_many_stops: tooMany,
    est_arrival_pct: Math.round(s.arrivalPct),
    est_charge_min: Math.round(s.chargeMin),
    est_detour_min: Math.round(s.detourMin),
    est_total_min: Math.round(driveMin + s.chargeMin + s.detourMin),
    energy_kwh: r1(s.energyKwh),
    stops: stopOut,
    chargers: listed.map((c) => ({
      charger_id: c.id, name: c.name, operator: c.operator, lat: c.lat, lon: c.lon, kw: c.kw, planned_kw: plannedKw(c),
      plugs: c.plugs.map((p) => p.type), km_from_start: r1(c.km_from_start), off_route_km: r1(c.off_route_km), usable: usable(c, minKw),
    })),
    chargers_cut: cut,
    partial,
    notes,
    attribution: ATTRIBUTION,
  });
}

// ── Router ───────────────────────────────────────────────────────

/** The paths this file answers (index.ts sends them here instead of maps.handle). */
export function isTripPath(path: string): boolean {
  return path === "/api/maps/trip" || path === "/api/maps/trips" || path.startsWith("/api/maps/trip/") ||
    path.startsWith("/api/maps/signin/") || path === "/api/maps/signout" || path === "/api/maps/me";
}

export async function handle(req: Request, env: Env, ctx: ExecutionContext, path: string, now: number): Promise<Response> {
  if (env.MAPS !== "true" || env.TRIPS !== "true") return json({ error: "Not found." }, 404);
  if (hostOf(req.url) !== hostOf(base(env.SITE_URL, "https://hardware.oceanlive.org"))) return json({ error: "Not found." }, 404);
  try {
    if (path.startsWith("/api/maps/signin/") || path === "/api/maps/signout" || path === "/api/maps/me") return await signin(req, env, path, now);

    if (path === "/api/maps/trip/suggest") {
      if (req.method !== "POST") return json({ error: "Use POST." }, 405, { Allow: "POST" });
      // the phone waits a fixed time from here, so the sign-in check is part of it
      const deadline = new Deadline(n(env.MAPS_SUGGEST_DEADLINE_MS, 45_000));
      await admit(req, env, ctx, "suggest", now);
      return await suggestStops(req, env, ctx, deadline);
    }
    if (path === "/api/maps/trip" || path === "/api/maps/trips" || path === "/api/maps/trip/latest") {
      const method = path === "/api/maps/trip" ? "POST" : "GET";
      if (req.method !== method) return json({ error: `Use ${method}.` }, 405, { Allow: method });
      const { accountKey } = await admit(req, env, ctx, method === "POST" ? "trip_write" : "trip_read", now);
      if (path === "/api/maps/trip") {
        const v = validateTrip(await readBody(req, MAX_TRIP_BYTES));
        if ("error" in v) bad(v.error);
        return withTag(await create(env, accountKey, (v as { trip: TripV1 }).trip, now), 201);
      }
      if (path === "/api/maps/trips") {
        const rows = await env.DB.prepare("SELECT * FROM trips WHERE account_key = ?1 AND created > ?2 ORDER BY created DESC, rowid DESC LIMIT ?3")
          .bind(accountKey, now - KEEP_MS, KEEP_TRIPS).all<Row>();
        return json({ trips: rows.results.map(view) });
      }
      // the car's poll: the one trip waiting, if any
      const row = await env.DB.prepare("SELECT * FROM trips WHERE account_key = ?1 AND status = 'ready' AND created > ?2 ORDER BY updated DESC LIMIT 1")
        .bind(accountKey, now - KEEP_MS).first<Row>();
      if (!row) return new Response(null, { status: 204, headers: { "Cache-Control": "no-store" } });
      const seen = parseTag(req.headers.get("If-None-Match"));
      if (seen && seen.id === row.id && seen.version === row.version) {
        return new Response(null, { status: 304, headers: { ETag: etagOf(row), "Cache-Control": "no-store" } });
      }
      return withTag(row);
    }

    const m = /^\/api\/maps\/trip\/([^/]+)(\/state)?$/.exec(path);
    if (!m || !ID.test(m[1])) return json({ error: "Not found." }, 404);
    const id = m[1];
    const state = m[2] === "/state";
    const allowedMethods = state ? ["POST"] : ["GET", "PUT", "DELETE"];
    if (!allowedMethods.includes(req.method)) return json({ error: `Use ${allowedMethods.join(", ")}.` }, 405, { Allow: allowedMethods.join(", ") });
    const { accountKey } = await admit(req, env, ctx, req.method === "GET" ? "trip_read" : "trip_write", now);
    const current = await getRow(env, accountKey, id, now);
    if (!current) return json({ error: "That trip isn't there any more.", code: "not_found" }, 404);

    if (req.method === "GET") {
      const seen = parseTag(req.headers.get("If-None-Match"));
      if (seen && seen.id === id && seen.version === current.version) return new Response(null, { status: 304, headers: { ETag: etagOf(current), "Cache-Control": "no-store" } });
      return withTag(current);
    }
    const match = parseTag(req.headers.get("If-Match"));
    if (req.method === "DELETE") {
      if (match && (match.id !== id || match.version !== current.version)) {
        return json({ error: "This trip changed since you loaded it.", code: "version_conflict", trip: view(current) }, 409, { ETag: etagOf(current) });
      }
      await env.DB.prepare("DELETE FROM trips WHERE account_key = ?1 AND id = ?2").bind(accountKey, id).run();
      return json({ ok: true });
    }
    if (!match || match.id !== id) return json({ error: 'Send If-Match: "<id>.<version>" of the trip you are changing.', code: "if_match_required" }, 428);
    const conflict = (row: Row) => json({ error: "This trip changed since you loaded it.", code: "version_conflict", trip: view(row) }, 409, { ETag: etagOf(row) });
    if (match.version !== current.version) return conflict(current);

    if (req.method === "PUT") {
      const v = validateTrip(await readBody(req, MAX_TRIP_BYTES));
      if ("error" in v) bad(v.error);
      const row = await env.DB.prepare(
        "UPDATE trips SET data = ?1, version = version + 1, status = 'ready', taken_by = NULL, updated = ?2 WHERE account_key = ?3 AND id = ?4 AND version = ?5 RETURNING *",
      ).bind(JSON.stringify((v as { trip: TripV1 }).trip), now, accountKey, id, match.version).first<Row>();
      if (!row) return conflict((await getRow(env, accountKey, id, now)) ?? current);
      // sent again: any other trip still waiting is replaced, so the car only ever sees this one
      await env.DB.prepare("UPDATE trips SET status = 'replaced', version = version + 1, updated = ?2 WHERE account_key = ?1 AND status = 'ready' AND id != ?3")
        .bind(accountKey, now, id).run();
      return withTag(row);
    }

    // POST /state
    const body = await readBody(req, 1024);
    const to = typeof body.state === "string" ? body.state : "";
    const from = FROM[to];
    if (!from) bad('state is "picked_up", "started", "done" or "dismissed".');
    const device = body.device === undefined || body.device === null ? null : typeof body.device === "string" && DEVICE.test(body.device) ? body.device : bad("device is a short label (letters, digits, spaces, - and _; up to 24).");
    // once a car has it, only the car can drop it (the phone and web page can't stop a trip the car is running)
    const carOnly = to === "dismissed" && current.status !== "ready" && device !== "car";
    if (carOnly || !from.includes(current.status)) {
      const error = carOnly && from.includes(current.status) ? "Your car already has this trip. You can stop it on the car."
        : `This trip is ${current.status.replace("_", " ")}, so it can't be ${to.replace("_", " ")}.`;
      return json({ error, code: "bad_state", trip: view(current) }, 409, { ETag: etagOf(current) });
    }
    const takes = to === "picked_up" || to === "started";
    const row = await env.DB.prepare(
      `UPDATE trips SET status = ?1, version = version + 1, updated = ?2${takes ? ", taken_by = COALESCE(?6, taken_by)" : ""}
       WHERE account_key = ?3 AND id = ?4 AND version = ?5 RETURNING *`,
    ).bind(to, now, accountKey, id, match.version, ...(takes ? [device] : [])).first<Row>();
    if (!row) return conflict((await getRow(env, accountKey, id, now)) ?? current);
    return withTag(row);
  } catch (e) {
    if (e instanceof HttpError) return json({ error: e.message, ...e.extra }, e.status, e.headers);
    throw e;
  }
}

/** For tests: the stored key of an account id. */
export const tripAccountKey = accountHash;
