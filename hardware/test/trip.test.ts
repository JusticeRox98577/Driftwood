import { createExecutionContext, env, waitOnExecutionContext } from "cloudflare:test";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type { Env } from "../src/env";
import worker, { Trips } from "../src/index";
import { encodePolyline, haversineKm, type LatLon } from "../src/maps";
import { CHARGER_ID, KEEP_MS, cleanup, parseTag, routeChunks, tripAccountKey, validateTrip } from "../src/trip";

const SITE = "https://hardware.oceanlive.org";
const GOOD = "good-session-token-0123456789";
const WEB = "web-session-token-abcdefghijklmnop";
const OTHER = "other-session-token-abcdefghijklm";

// ── The account server (ask-proxy) as the ACCOUNTS binding ───────────────────────────────────────

let accountCalls: { path: string; auth: string; ip: string | null; body: any; noCreate: string | null }[] = [];
const accounts = {
  fetch: async (input: RequestInfo | URL) => {
    const req = input as Request;
    const path = new URL(req.url).pathname;
    const auth = req.headers.get("Authorization") ?? "";
    const body: any = req.method === "POST" ? await req.json().catch(() => null) : null;
    accountCalls.push({ path, auth, ip: req.headers.get("CF-Connecting-IP"), body, noCreate: req.headers.get("X-Ocean-No-Create") });
    const token = auth.replace("Bearer ", "");
    switch (path) {
      case "/account":
        if (token === GOOD || token === WEB) return Response.json({ id: "acct-1", email: "owner@example.com" });
        if (token === OTHER) return Response.json({ id: "acct-other", email: "other@example.com" });
        if (token.startsWith("car-")) return Response.json({ id: `acct-${token}` });
        return Response.json({ error: "signin_required" }, { status: 401 });
      case "/auth/config":
        return Response.json({ email: true, google: true, googleWebClientId: "test-client.apps.googleusercontent.com" });
      case "/auth/email/start":
        if (body?.email === "limit@example.com") return Response.json({ error: "rate_limited" }, { status: 429 });
        return Response.json({ ok: true, request: "request-id-0123456789ab" });
      case "/auth/email/verify":
        if (body?.code !== "123456") return Response.json({ error: "wrong_code" }, { status: 401 });
        if (body.email === "new@example.com") return Response.json({ error: "no_account" }, { status: 404 });
        if (body.email === "owner@example.com") return Response.json({ token: WEB, account: { id: "acct-1", email: body.email } });
        return Response.json({ token: OTHER, account: { id: "acct-other", email: body.email } });
      case "/auth/google":
        if (body?.idToken === "other-mail") return Response.json({ error: "email_code_required" }, { status: 409 });
        if (body?.idToken !== "good-google") return Response.json({ error: "invalid_token" }, { status: 401 });
        return Response.json({ token: WEB, account: { id: "acct-1", email: "owner@example.com" } });
      case "/auth/signout":
        return Response.json({ ok: true });
    }
    return Response.json({ error: "not_found" }, { status: 404 });
  },
} as unknown as Fetcher;

const testEnv = (extra: Partial<Env> = {}): Env => ({
  ...env,
  MAPS: "true",
  TRIPS: "true",
  MAPS_ACCOUNTS: "*",
  ACCOUNTS: accounts,
  PLACES_API: accounts,
  ROUTING_URL: "https://valhalla1.openstreetmap.de",
  ROUTING_MIN_INTERVAL_MS: "0",
  GEOCODE_MIN_INTERVAL_MS: "0",
  OVERPASS_MIN_INTERVAL_MS: "0",
  MAPS_SPEED_LIMITS: "false",
  MAPS_ELEVATION: "false",
  PLAN_GOOGLE: "false",
  ...extra,
});

interface CallOpts {
  method?: string;
  body?: unknown;
  raw?: string;
  token?: string | null;
  auth?: string;
  headers?: Record<string, string>;
  env?: Partial<Env>;
  site?: string;
  /** The planner page's cookie, sent as from the page itself (same-origin) unless page is false. */
  cookie?: string;
  page?: boolean;
}

async function call(path: string, o: CallOpts = {}) {
  const headers = new Headers({ "CF-Connecting-IP": "198.51.100.9", ...(o.headers ?? {}) });
  if (o.auth !== undefined) headers.set("Authorization", o.auth);
  else if (o.token !== null && o.cookie === undefined) headers.set("Authorization", `Bearer ${o.token ?? GOOD}`);
  if (o.cookie !== undefined) headers.set("Cookie", `__Host-olplan=${o.cookie}`);
  if (o.page ?? o.cookie !== undefined) {
    headers.set("Sec-Fetch-Site", "same-origin");
    headers.set("Origin", SITE);
  }
  const hasBody = o.body !== undefined || o.raw !== undefined;
  if (hasBody) headers.set("Content-Type", "application/json");
  const ctx = createExecutionContext();
  const res = await worker.fetch(
    new Request(`${o.site ?? SITE}${path}`, { method: o.method ?? (hasBody ? "POST" : "GET"), headers, body: o.raw ?? (o.body !== undefined ? JSON.stringify(o.body) : undefined) }),
    testEnv(o.env),
    ctx,
  );
  await waitOnExecutionContext(ctx);
  const type = res.headers.get("Content-Type") ?? "";
  return { status: res.status, headers: res.headers, body: type.includes("json") ? ((await res.json()) as any) : await res.text() };
}

const TRIP = {
  v: 1,
  name: "Pullman to Othello",
  origin: { name: "Pullman", lat: 46.73, lon: -117.18 },
  destination: { name: "Othello", lat: 46.83, lon: -119.17 },
  profile: "fastest",
  stops: [{ name: "Ritzville chargers", lat: 47.13, lon: -118.38, charger_id: "node/123", kw: 150, km_from_start: 95, est_arrive_pct: 41, est_charge_to_pct: 55 }],
  start_soc_pct: 72,
  reserve_pct: 15,
  planned: { km: 177.4, min: 144 },
};

const send = (o: CallOpts = {}, trip: unknown = TRIP) => call("/api/maps/trip", { body: trip, ...o });

let calls: { url: URL; body: string }[] = [];
let handlers: Record<string, (url: URL, body: string) => Response | Promise<Response>> = {};

beforeEach(async () => {
  accountCalls = [];
  calls = [];
  handlers = {};
  await env.DB.prepare("DELETE FROM counters").run();
  await env.DB.prepare("DELETE FROM trips").run();
  vi.spyOn(globalThis, "fetch").mockImplementation(async (input, init) => {
    const req = input instanceof Request ? input : new Request(String(input), init);
    const url = new URL(req.url);
    const body = init?.body !== undefined ? String(init.body) : await req.text();
    calls.push({ url, body });
    const h = handlers[url.hostname];
    if (!h) throw new Error(`unexpected fetch ${url}`);
    return h(url, body);
  });
});
afterEach(() => vi.restoreAllMocks());

// ── Validation ───────────────────────────────────────────────────

describe("validateTrip", () => {
  it("keeps a good trip, drops unknown keys and cleans names", () => {
    const v = validateTrip({ ...TRIP, extra: "x", name: "  Pullman\u0007 to\u202E Othello  ", destination: { ...TRIP.destination, secret: 1 } });
    expect("trip" in v).toBe(true);
    const t = (v as any).trip;
    expect(t.name).toBe("Pullman to Othello");
    expect(t).not.toHaveProperty("extra");
    expect(t.destination).toEqual({ name: "Othello", lat: 46.83, lon: -119.17 });
    expect(t.stops[0]).toEqual(TRIP.stops[0]);
    expect(validateTrip({ destination: { lat: 1, lon: 2 } })).toEqual({
      trip: { v: 1, name: "Destination", origin: null, destination: { name: "Destination", lat: 1, lon: 2 }, profile: "fastest", stops: [],
        start_soc_pct: null, reserve_pct: null, planned: null },
    });
    expect((validateTrip({ ...TRIP, name: "x".repeat(300) }) as any).trip.name).toHaveLength(120);
  });

  it("refuses bad trips", () => {
    const bad = (t: unknown) => expect("error" in validateTrip(t)).toBe(true);
    bad(null);
    bad([]);
    bad({ ...TRIP, destination: undefined });
    bad({ ...TRIP, destination: { lat: 91, lon: 0 } });
    bad({ ...TRIP, destination: { lat: "46", lon: 0 } });
    bad({ ...TRIP, origin: { lat: 0, lon: 181 } });
    bad({ ...TRIP, profile: "scenic" });
    bad({ ...TRIP, v: 2 });
    bad({ ...TRIP, stops: Array.from({ length: 6 }, () => TRIP.stops[0]) });
    bad({ ...TRIP, stops: [{ ...TRIP.stops[0], charger_id: "osm:evil" }] });
    bad({ ...TRIP, stops: [{ ...TRIP.stops[0], est_charge_to_pct: 5 }] });
    bad({ ...TRIP, start_soc_pct: 0 });
    bad({ ...TRIP, name: 5 });
    expect(CHARGER_ID.test("ocm/456")).toBe(true);
    expect(CHARGER_ID.test("way/9")).toBe(true);
  });

  it("reads ETags", () => {
    expect(parseTag('"AAAAAAAAAAAAAAAAAAAAAA.3"')).toEqual({ id: "AAAAAAAAAAAAAAAAAAAAAA", version: 3 });
    expect(parseTag('W/"AAAAAAAAAAAAAAAAAAAAAA.3"')).toEqual({ id: "AAAAAAAAAAAAAAAAAAAAAA", version: 3 });
    expect(parseTag("nope")).toBeNull();
    expect(parseTag(null)).toBeNull();
  });
});

// ── Auth and switches ────────────────────────────────────────────

describe("auth", () => {
  it("needs a session and an enabled account", async () => {
    expect((await call("/api/maps/trip/latest", { token: null })).body.code).toBe("signin_required");
    expect((await call("/api/maps/trip/latest", { token: "unknown-token-0123456789" })).status).toBe(401);
    const r = await call("/api/maps/trip/latest", { token: "car-not-listed-123456789", env: { MAPS_ACCOUNTS: "acct-1" } });
    expect(r.status).toBe(403);
    expect(r.body.code).toBe("not_enabled");
    expect((await call("/api/maps/trip/latest", { env: { MAPS_ACCOUNTS: "acct-1" } })).status).toBe(204);
  });

  it("is 404 when trips or maps are off, or on another host", async () => {
    expect((await call("/api/maps/trip/latest", { env: { TRIPS: "false" } })).status).toBe(404);
    expect((await call("/api/maps/trip/latest", { env: { MAPS: "false" } })).status).toBe(404);
    expect((await call("/api/maps/trip/latest", { site: "https://ocean-live-hardware.example.workers.dev" })).status).toBe(404);
    expect((await call("/api/maps/signin/config", { env: { TRIPS: "false" } })).status).toBe(404);
  });

  it("takes the planner page's cookie only from the page itself, and never over an Authorization header", async () => {
    expect((await send({ cookie: WEB })).status).toBe(201);
    expect((await call("/api/maps/trips", { cookie: WEB })).body.trips).toHaveLength(1);
    // no Sec-Fetch-Site (not a browser page of this site)
    expect((await call("/api/maps/trips", { cookie: WEB, page: false })).status).toBe(401);
    // older Safari (no Sec-Fetch-Site): the page's own header, or its Origin; a write still needs the Origin
    expect((await call("/api/maps/trips", { cookie: WEB, page: false, headers: { "X-Plan-Page": "1" } })).status).toBe(200);
    expect((await call("/api/maps/trips", { cookie: WEB, page: false, headers: { Origin: SITE } })).status).toBe(200);
    expect((await send({ cookie: WEB, page: false, headers: { "X-Plan-Page": "1" } })).status).toBe(401);
    expect((await send({ cookie: WEB, page: false, headers: { "X-Plan-Page": "1", Origin: SITE } })).status).toBe(201);
    // cross-site
    expect((await call("/api/maps/trips", { cookie: WEB, page: false, headers: { "Sec-Fetch-Site": "cross-site" } })).status).toBe(401);
    // a write with a foreign Origin
    const r = await send({ cookie: WEB, page: false, headers: { "Sec-Fetch-Site": "same-origin", Origin: "https://evil.example" } });
    expect(r.status).toBe(401);
    // an Authorization header wins, even a broken one
    expect((await call("/api/maps/trips", { cookie: WEB, auth: "Bearer x" })).status).toBe(401);
    const car = await call("/api/maps/trips", { cookie: WEB, auth: "Bearer car-second-account-1234" });
    expect(car.status).toBe(200);
    expect(car.body.trips).toHaveLength(0);
  });
});

// ── The car's poll ───────────────────────────────────────────────

describe("send, poll and state", () => {
  it("POST then latest with an ETag, 304 when unchanged, 204 when nothing waits", async () => {
    expect((await call("/api/maps/trip/latest")).status).toBe(204);
    const s = await send();
    expect(s.status).toBe(201);
    const tag = s.headers.get("ETag")!;
    expect(tag).toBe(`"${s.body.trip.id}.1"`);
    expect(s.body.trip).toMatchObject({ version: 1, status: "ready", taken_by: null, trip: { name: "Pullman to Othello", profile: "fastest" } });
    const l = await call("/api/maps/trip/latest");
    expect(l.status).toBe(200);
    expect(l.headers.get("ETag")).toBe(tag);
    expect(l.headers.get("Cache-Control")).toBe("no-store");
    expect(l.body.trip.trip.stops[0].charger_id).toBe("node/123");
    const again = await call("/api/maps/trip/latest", { headers: { "If-None-Match": tag } });
    expect(again.status).toBe(304);
    expect(again.headers.get("ETag")).toBe(tag);
    // another account sees nothing
    expect((await call("/api/maps/trip/latest", { token: "car-someone-else-12345678" })).status).toBe(204);
  });

  it("the first car to pick it up gets it; then the poll is empty", async () => {
    const s = await send();
    const id = s.body.trip.id;
    const tag = s.headers.get("ETag")!;
    const a = await call(`/api/maps/trip/${id}/state`, { body: { state: "picked_up", device: "car" }, headers: { "If-Match": tag } });
    expect(a.status).toBe(200);
    expect(a.body.trip).toMatchObject({ status: "picked_up", version: 2, taken_by: "car" });
    // a second car with the old ETag
    const b = await call(`/api/maps/trip/${id}/state`, { body: { state: "picked_up", device: "car 2" }, headers: { "If-Match": tag } });
    expect(b.status).toBe(409);
    expect(b.body).toMatchObject({ code: "version_conflict", trip: { status: "picked_up", version: 2 } });
    expect((await call("/api/maps/trip/latest")).status).toBe(204);
    const st = await call(`/api/maps/trip/${id}/state`, { body: { state: "started" }, headers: { "If-Match": a.headers.get("ETag")! } });
    expect(st.body.trip).toMatchObject({ status: "started", version: 3, taken_by: "car" });
    const done = await call(`/api/maps/trip/${id}/state`, { body: { state: "done" }, headers: { "If-Match": st.headers.get("ETag")! } });
    expect(done.body.trip.status).toBe("done");
    // done is final
    const no = await call(`/api/maps/trip/${id}/state`, { body: { state: "dismissed" }, headers: { "If-Match": done.headers.get("ETag")! } });
    expect(no.status).toBe(409);
    expect(no.body.code).toBe("bad_state");
  });

  it("checks state requests", async () => {
    const s = await send();
    const id = s.body.trip.id;
    const tag = s.headers.get("ETag")!;
    expect((await call(`/api/maps/trip/${id}/state`, { body: { state: "started" } })).status).toBe(428);
    expect((await call(`/api/maps/trip/${id}/state`, { body: { state: "flying" }, headers: { "If-Match": tag } })).status).toBe(400);
    expect((await call(`/api/maps/trip/${id}/state`, { body: { state: "done" }, headers: { "If-Match": tag } })).body.code).toBe("bad_state");
    expect((await call(`/api/maps/trip/${id}/state`, { body: { state: "started", device: "<script>" }, headers: { "If-Match": tag } })).status).toBe(400);
    const d = await call(`/api/maps/trip/${id}/state`, { body: { state: "dismissed" }, headers: { "If-Match": tag } });
    expect(d.body.trip.status).toBe("dismissed");
    expect((await call("/api/maps/trip/latest")).status).toBe(204);
  });

  it("once a car has a trip, only the car can drop it", async () => {
    const s = await send();
    const id = s.body.trip.id;
    const a = await call(`/api/maps/trip/${id}/state`, { body: { state: "picked_up", device: "car" }, headers: { "If-Match": s.headers.get("ETag")! } });
    const tag = a.headers.get("ETag")!;
    const phone = await call(`/api/maps/trip/${id}/state`, { body: { state: "dismissed", device: "phone" }, headers: { "If-Match": tag } });
    expect(phone.status).toBe(409);
    expect(phone.body).toMatchObject({ code: "bad_state", error: "Your car already has this trip. You can stop it on the car.", trip: { status: "picked_up" } });
    const car = await call(`/api/maps/trip/${id}/state`, { body: { state: "dismissed", device: "car" }, headers: { "If-Match": tag } });
    expect(car.body.trip.status).toBe("dismissed");
  });

  it("a newer trip replaces one still waiting, so the car only sees the newest", async () => {
    const a = await send();
    const b = await send({}, { ...TRIP, name: "Second" });
    const l = await call("/api/maps/trip/latest");
    expect(l.body.trip.id).toBe(b.body.trip.id);
    const old = await call(`/api/maps/trip/${a.body.trip.id}`);
    expect(old.body.trip).toMatchObject({ status: "replaced", version: 2 });
    // dismissing the newest doesn't bring the older one back
    await call(`/api/maps/trip/${b.body.trip.id}/state`, { body: { state: "dismissed" }, headers: { "If-Match": b.headers.get("ETag")! } });
    expect((await call("/api/maps/trip/latest")).status).toBe(204);
  });
});

describe("edit, delete, isolation, retention", () => {
  it("PUT needs the current version, bumps it and sends the trip again", async () => {
    const s = await send();
    const id = s.body.trip.id;
    const tag = s.headers.get("ETag")!;
    expect((await call(`/api/maps/trip/${id}`, { method: "PUT", body: TRIP })).status).toBe(428);
    const p = await call(`/api/maps/trip/${id}/state`, { body: { state: "picked_up", device: "car" }, headers: { "If-Match": tag } });
    const stale = await call(`/api/maps/trip/${id}`, { method: "PUT", body: { ...TRIP, name: "Edited" }, headers: { "If-Match": tag } });
    expect(stale.status).toBe(409);
    expect(stale.body.trip).toMatchObject({ version: 2, status: "picked_up", trip: { name: "Pullman to Othello" } });
    const ok = await call(`/api/maps/trip/${id}`, { method: "PUT", body: { ...TRIP, name: "Edited", profile: "eco" }, headers: { "If-Match": p.headers.get("ETag")! } });
    expect(ok.status).toBe(200);
    expect(ok.body.trip).toMatchObject({ version: 3, status: "ready", taken_by: null, trip: { name: "Edited", profile: "eco" } });
    const l = await call("/api/maps/trip/latest", { headers: { "If-None-Match": tag } });
    expect(l.status).toBe(200);
    expect(l.headers.get("ETag")).toBe(`"${id}.3"`);
    expect((await call(`/api/maps/trip/${id}`, { method: "PUT", body: { ...TRIP, profile: "x" }, headers: { "If-Match": `"${id}.3"` } })).status).toBe(400);
  });

  it("GET one trip with ETag and 304; DELETE removes it", async () => {
    const s = await send();
    const id = s.body.trip.id;
    const g = await call(`/api/maps/trip/${id}`);
    expect(g.status).toBe(200);
    expect((await call(`/api/maps/trip/${id}`, { headers: { "If-None-Match": g.headers.get("ETag")! } })).status).toBe(304);
    expect((await call(`/api/maps/trip/${id}`, { method: "DELETE", headers: { "If-Match": `"${id}.9"` } })).status).toBe(409);
    expect((await call(`/api/maps/trip/${id}`, { method: "DELETE" })).body).toEqual({ ok: true });
    expect((await call(`/api/maps/trip/${id}`)).status).toBe(404);
    expect((await call("/api/maps/trip/not-an-id")).status).toBe(404);
    expect((await call(`/api/maps/trip/${id}`, { method: "PATCH" })).status).toBe(405);
  });

  it("another account can't read or change a trip", async () => {
    const s = await send();
    const id = s.body.trip.id;
    const other = { token: "car-other-account-123456" };
    expect((await call(`/api/maps/trip/${id}`, other)).status).toBe(404);
    expect((await call(`/api/maps/trip/${id}`, { ...other, method: "PUT", body: TRIP, headers: { "If-Match": s.headers.get("ETag")! } })).status).toBe(404);
    expect((await call(`/api/maps/trip/${id}/state`, { ...other, body: { state: "picked_up" }, headers: { "If-Match": s.headers.get("ETag")! } })).status).toBe(404);
    expect((await call(`/api/maps/trip/${id}`, { ...other, method: "DELETE" })).status).toBe(404);
    expect((await call(`/api/maps/trip/${id}`)).status).toBe(200);
  });

  it("keeps the newest 5 trips and none over 30 days old; stores the hashed account only", async () => {
    const ids: string[] = [];
    for (let i = 0; i < 6; i++) ids.push((await send({}, { ...TRIP, name: `Trip ${i}` })).body.trip.id);
    const list = await call("/api/maps/trips");
    expect(list.body.trips.map((t: any) => t.trip.name)).toEqual(["Trip 5", "Trip 4", "Trip 3", "Trip 2", "Trip 1"]);
    expect((await call(`/api/maps/trip/${ids[0]}`)).status).toBe(404);
    const rows = await env.DB.prepare("SELECT account_key FROM trips").all<{ account_key: string }>();
    expect(new Set(rows.results.map((r) => r.account_key))).toEqual(new Set([await tripAccountKey("acct-1")]));
    expect(JSON.stringify(rows.results)).not.toContain("acct-1");

    // a trip from 31 days ago is gone from the list and the poll, and the daily cleanup deletes it
    const old = Date.now() - KEEP_MS - 86_400_000;
    await env.DB.prepare("UPDATE trips SET created = ?1, updated = ?1").bind(old).run();
    expect((await call("/api/maps/trips")).body.trips).toHaveLength(0);
    expect((await call("/api/maps/trip/latest")).status).toBe(204);
    await cleanup(env, Date.now());
    expect((await env.DB.prepare("SELECT COUNT(*) AS n FROM trips").first<{ n: number }>())!.n).toBe(0);
  });

  it("drops an account's trips when the account server says it was deleted", async () => {
    await send();
    await send({ token: OTHER });
    const trips = new Trips(createExecutionContext(), testEnv());
    expect(await trips.forget("acct-1")).toEqual({ ok: true, deleted: 1 });
    expect(await trips.forget("")).toEqual({ ok: false, deleted: 0 });
    expect((await call("/api/maps/trips")).body.trips).toEqual([]);
    expect((await call("/api/maps/trips", { token: OTHER })).body.trips).toHaveLength(1);
  });

  it("refuses bodies over 16 KB and bad trips", async () => {
    const big = await send({ raw: JSON.stringify({ ...TRIP, name: "x".repeat(17 * 1024) }) });
    expect(big.status).toBe(413);
    const bad = await send({}, { ...TRIP, stops: Array.from({ length: 6 }, () => TRIP.stops[0]) });
    expect(bad.status).toBe(400);
    expect(bad.body.code).toBe("bad_request");
    expect((await call("/api/maps/trip", { method: "GET" })).status).toBe(405);
  });
});

describe("limits", () => {
  it("caps trip changes per day, and trip checks never use up the map requests", async () => {
    const env2 = { MAPS_TRIP_WRITE_DAILY: "2" };
    expect((await send({ env: env2 })).status).toBe(201);
    expect((await send({ env: env2 })).status).toBe(201);
    const r = await send({ env: env2 });
    expect(r.status).toBe(429);
    expect(r.body.reason).toBe("daily_trip_write");
    for (let i = 0; i < 4; i++) expect((await call("/api/maps/trip/latest", { env: { MAPS_DAILY: "1", MAPS_GLOBAL_DAILY: "1" } })).status).toBe(200);
    const read = await call("/api/maps/trip/latest", { env: { MAPS_TRIP_READ_DAILY: "4" } });
    expect(read.status).toBe(429);
    expect(read.body.reason).toBe("daily_trip_read");
  });
});

// ── Web sign-in ──────────────────────────────────────────────────

describe("web sign-in", () => {
  const page = { page: true, token: null } as const;

  it("config shows Google only when PLAN_GOOGLE is on and the account server has a web client id", async () => {
    expect((await call("/api/maps/signin/config", { token: null })).body).toEqual({ email: true, google: false, google_client_id: null });
    expect((await call("/api/maps/signin/config", { token: null, env: { PLAN_GOOGLE: "true" } })).body).toEqual({
      email: true, google: true, google_client_id: "test-client.apps.googleusercontent.com",
    });
  });

  it("emails a code through the account server, only from the page", async () => {
    const r = await call("/api/maps/signin/start", { ...page, body: { email: " Owner@Example.com " } });
    expect(r.body).toEqual({ ok: true, request: "request-id-0123456789ab" });
    const c = accountCalls.find((x) => x.path === "/auth/email/start")!;
    expect(c.body).toEqual({ email: "owner@example.com" });
    expect(c.ip).toBe("198.51.100.9");
    expect((await call("/api/maps/signin/start", { token: null, body: { email: "owner@example.com" } })).status).toBe(403);
    expect((await call("/api/maps/signin/start", { ...page, body: { email: "nope" } })).status).toBe(400);
    expect((await call("/api/maps/signin/start", { ...page, body: { email: "limit@example.com" } })).status).toBe(429);
  });

  it("a right code sets the page cookie (never the token in the body); a wrong one doesn't", async () => {
    const r = await call("/api/maps/signin/verify", { ...page, body: { email: "owner@example.com", code: "123 456" } });
    expect(r.status).toBe(200);
    expect(r.body).toEqual({ signedIn: true, email: "owner@example.com" });
    expect(r.headers.get("Set-Cookie")).toBe(`__Host-olplan=${WEB}; Path=/; Secure; HttpOnly; SameSite=Strict; Max-Age=2592000`);
    expect(JSON.stringify(r.body)).not.toContain(WEB);
    const w = await call("/api/maps/signin/verify", { ...page, body: { email: "owner@example.com", code: "000000" } });
    expect(w.status).toBe(401);
    expect(w.body.code).toBe("wrong_code");
    expect(w.headers.get("Set-Cookie")).toBeNull();
    expect(accountCalls.find((c) => c.path === "/auth/email/verify")!.body).toEqual({ email: "owner@example.com", code: "123456" });
  });

  it("passes on the ID of the code request, so strangers can't use up this device's tries", async () => {
    await call("/api/maps/signin/verify", { ...page, body: { email: "owner@example.com", code: "123456", request: "request-id-0123456789ab" } });
    await call("/api/maps/signin/verify", { ...page, body: { email: "owner@example.com", code: "123456", request: "x".repeat(65) } });
    expect(accountCalls.filter((c) => c.path === "/auth/email/verify").map((c) => c.body.request)).toEqual(["request-id-0123456789ab", undefined]);
  });

  it("never makes an account: asks the account server for its web rules, and says to use the app first", async () => {
    const r = await call("/api/maps/signin/verify", { ...page, body: { email: "new@example.com", code: "123456" } });
    expect(r.status).toBe(404);
    expect(r.body).toMatchObject({ code: "no_account", error: "Make your account in the Ocean Live app first." });
    expect(r.headers.get("Set-Cookie")).toBeNull();
    expect(accountCalls.find((c) => c.path === "/auth/email/verify")!.noCreate).toBe("1");
  });

  it("an account that can't plan trips gets no cookie and its new session is signed out", async () => {
    const r = await call("/api/maps/signin/verify", { ...page, env: { MAPS_ACCOUNTS: "acct-1" }, body: { email: "other@example.com", code: "123456" } });
    expect(r.status).toBe(403);
    expect(r.body.code).toBe("not_enabled");
    expect(r.headers.get("Set-Cookie")).toBeNull();
    expect(accountCalls.some((c) => c.path === "/auth/signout" && c.auth === `Bearer ${OTHER}`)).toBe(true);
  });

  it("Google sign-in only when turned on", async () => {
    expect((await call("/api/maps/signin/google", { ...page, body: { credential: "good-google" } })).status).toBe(503);
    const r = await call("/api/maps/signin/google", { ...page, env: { PLAN_GOOGLE: "true" }, body: { credential: "good-google", nonce: "n1" } });
    expect(r.status).toBe(200);
    expect(r.headers.get("Set-Cookie")).toContain(`__Host-olplan=${WEB};`);
    expect(accountCalls.find((c) => c.path === "/auth/google")!.body).toEqual({ idToken: "good-google", nonce: "n1" });
    expect((await call("/api/maps/signin/google", { ...page, env: { PLAN_GOOGLE: "true" }, body: { credential: "bad" } })).status).toBe(401);
    // Google can't vouch for the address: the page says what to do instead of "try again in a minute".
    const other = await call("/api/maps/signin/google", { ...page, env: { PLAN_GOOGLE: "true" }, body: { credential: "other-mail" } });
    expect(other.status).toBe(409);
    expect(other.body).toEqual({ error: "Google can't confirm that this address is yours. Sign in with an email code instead.", code: "email_code_required" });
  });

  it("me and sign-out", async () => {
    expect((await call("/api/maps/me", { token: null })).body).toEqual({ signedIn: false });
    expect((await call("/api/maps/me", { cookie: WEB })).body).toEqual({ signedIn: true, email: "owner@example.com", enabled: true });
    expect((await call("/api/maps/me", { cookie: WEB, env: { MAPS_ACCOUNTS: "someone-else" } })).body.enabled).toBe(false);
    const gone = await call("/api/maps/me", { cookie: "expired-session-token-0123456789" });
    expect(gone.body).toEqual({ signedIn: false });
    expect(gone.headers.get("Set-Cookie")).toContain("Max-Age=0");
    const out = await call("/api/maps/signout", { cookie: WEB, method: "POST" });
    expect(out.headers.get("Set-Cookie")).toBe("__Host-olplan=; Path=/; Secure; HttpOnly; SameSite=Strict; Max-Age=0");
    expect(accountCalls.some((c) => c.path === "/auth/signout" && c.auth === `Bearer ${WEB}`)).toBe(true);
  });

  it("limits sign-in tries per network", async () => {
    const e = { PLAN_SIGNIN_PER_HOUR: "2" };
    for (let i = 0; i < 2; i++) expect((await call("/api/maps/signin/start", { ...page, env: e, body: { email: "owner@example.com" } })).status).toBe(200);
    expect((await call("/api/maps/signin/start", { ...page, env: e, body: { email: "owner@example.com" } })).status).toBe(429);
  });
});

// ── Stop suggestions ─────────────────────────────────────────────

/** A straight line between two points, a point about every 1 km. */
function line(a: LatLon, b: LatLon): LatLon[] {
  const km = haversineKm(a, b);
  const n = Math.max(2, Math.ceil(km));
  return Array.from({ length: n + 1 }, (_, i) => ({ lat: +(a.lat + ((b.lat - a.lat) * i) / n).toFixed(6), lon: +(a.lon + ((b.lon - a.lon) * i) / n).toFixed(6) }));
}

/** Valhalla /route: one straight leg per pair of locations at 100 km/h (75 km/h with eco costing, a slow detour). */
function valhalla(routeRequests: any[]) {
  return async (url: URL, body: string) => {
    if (url.pathname !== "/route") return new Response("no", { status: 404 });
    const req = JSON.parse(body);
    routeRequests.push(req);
    const kmh = req.costing_options?.auto ? 75 : 100;
    const locs = req.locations as LatLon[];
    let total = 0;
    const legs = [];
    for (let i = 0; i < locs.length - 1; i++) {
      const pts = line(locs[i], locs[i + 1]);
      const km = haversineKm(locs[i], locs[i + 1]);
      total += km;
      legs.push({
        shape: encodePolyline(pts),
        summary: { length: km, time: (km / kmh) * 3600 },
        maneuvers: [
          { type: 1, instruction: "Drive east.", length: km, time: (km / kmh) * 3600, begin_shape_index: 0 },
          { type: 4, instruction: "You have arrived.", length: 0, time: 0, begin_shape_index: pts.length - 1 },
        ],
      });
    }
    return Response.json({ trip: { summary: { length: total, time: (total / kmh) * 3600 }, legs } });
  };
}

describe("POST /api/maps/trip/suggest", () => {
  // About 305 km east along 46.8 N: an 80 % start needs one stop
  const origin = { lat: 46.8, lon: -117.2 };
  const destination = { lat: 46.8, lon: -113.2 };
  const el = (id: number, lon: number, tags: Record<string, string>) => ({ type: "node", id, lat: 46.805, lon, tags: { amenity: "charging_station", ...tags } });
  const elements = [
    el(9001, -115.2, { name: "Halfway Fast", "socket:type1_combo": "4", "socket:type1_combo:output": "150 kW" }),
    el(9002, -115.0, { name: "Tesla only", "socket:nacs": "8", "socket:nacs:output": "250 kW" }),
    el(9003, -116.9, { name: "Slow one", "socket:type2": "2", "socket:type2:output": "11 kW" }),
  ];

  it("suggests the stops the car's planner would pick, with the chargers to swap them for", async () => {
    const reqs: any[] = [];
    handlers["valhalla1.openstreetmap.de"] = valhalla(reqs);
    handlers["overpass-api.de"] = () => Response.json({ elements });
    const r = await call("/api/maps/trip/suggest", { body: { origin, destination, profile: "fastest", start_soc_pct: 80, temp_c: 15 } });
    expect(r.status).toBe(200);
    expect(r.body).toMatchObject({ profile: "fastest", profile_used: "fastest", feasible: true, start_soc_pct: 80, reserve_pct: 15, temp_c: 15 });
    // the router's own time for the route used
    expect(r.body.route.min).toBeCloseTo((r.body.route.km / 100) * 60, 0);
    expect(r.body.stops).toHaveLength(1);
    const st = r.body.stops[0];
    expect(st).toMatchObject({ name: "Halfway Fast", charger_id: "node/9001", kw: 150, power_unknown: false });
    expect(st.est_charge_to_pct).toBeGreaterThan(st.est_arrive_pct);
    expect(st.km_from_start).toBeGreaterThan(140);
    expect(st.km_from_start).toBeLessThan(165);
    expect(r.body.est_arrival_pct).toBeGreaterThanOrEqual(15);
    expect(r.body.est_total_min).toBeGreaterThan(r.body.route.min);
    // the Tesla-only and slow sites are listed but not usable (DC-only search drops the 11 kW one)
    const ids = r.body.chargers.map((c: any) => [c.charger_id, c.usable]);
    expect(ids).toContainEqual(["node/9001", true]);
    expect(ids).toContainEqual(["node/9002", false]);
    expect(ids.find((x: any) => x[0] === "node/9003")).toBeUndefined();
    expect(r.body.notes).toContain("Driftwood works out how far to charge at each stop when the trip starts.");
    expect(reqs).toHaveLength(1);
  });

  it("uses the fastest route when Eco is a much slower detour (the d55d83c rule)", async () => {
    const reqs: any[] = [];
    handlers["valhalla1.openstreetmap.de"] = valhalla(reqs);
    handlers["overpass-api.de"] = () => Response.json({ elements });
    const r = await call("/api/maps/trip/suggest", { body: { origin, destination: { lat: 46.8, lon: -113.3 }, profile: "eco", start_soc_pct: 90, temp_c: 15 } });
    expect(r.status).toBe(200);
    expect(r.body).toMatchObject({ profile: "eco", profile_used: "fastest" });
    expect(r.body.notes[0]).toContain("Eco route is much slower");
    expect(r.body.route.min).toBeCloseTo((r.body.route.km / 100) * 60, 0);
    expect(reqs.some((q) => q.costing_options?.auto)).toBe(true);
  });

  it("estimates the owner's own picks on a route through them", async () => {
    const reqs: any[] = [];
    handlers["valhalla1.openstreetmap.de"] = valhalla(reqs);
    handlers["overpass-api.de"] = () => Response.json({ elements });
    const picks = [{ lat: 46.805, lon: -115.6, charger_id: "ocm/77", kw: 120, name: "My pick" }];
    const r = await call("/api/maps/trip/suggest", { body: { origin, destination, start_soc_pct: 80, temp_c: 15, stops: picks } });
    expect(r.status).toBe(200);
    expect(reqs[0].locations).toHaveLength(3);
    expect(r.body.stops).toHaveLength(1);
    expect(r.body.stops[0]).toMatchObject({ name: "My pick", charger_id: "ocm/77", kw: 120, off_route_km: 0 });
    expect(r.body.stops[0].est_charge_to_pct).toBeGreaterThan(0);
    expect(r.body.chargers).toEqual([]);
    expect(calls.some((c) => c.url.hostname === "overpass-api.de")).toBe(false);
    // not enough: a low start and the only pick too far along to reach
    const low = await call("/api/maps/trip/suggest", { body: { origin, destination, start_soc_pct: 30, temp_c: 15, stops: [{ lat: 46.8, lon: -114, kw: 50 }] } });
    expect(low.body.feasible).toBe(false);
    expect(low.body.notes[0]).toContain("These stops aren't enough");
  });

  it("goes on with the fastest route when only the Eco one can't be had", async () => {
    const works = valhalla([]);
    handlers["valhalla1.openstreetmap.de"] = (url, body) =>
      (JSON.parse(body).costing_options?.auto ? new Response("no", { status: 400 }) : works(url, body));
    handlers["overpass-api.de"] = () => Response.json({ elements });
    const r = await call("/api/maps/trip/suggest", { body: { origin, destination: { lat: 46.8, lon: -113.25 }, profile: "eco", start_soc_pct: 70, temp_c: 15 } });
    expect(r.status).toBe(200);
    expect(r.body).toMatchObject({ profile: "eco", profile_used: "fastest" });
    expect(r.body.notes[0]).toContain("Eco route isn't available");
    expect(r.body.stops.length).toBeGreaterThan(0);
  });

  it("says when a trip needs more stops than it can hold, and lists chargers up to the far end", async () => {
    handlers["valhalla1.openstreetmap.de"] = valhalla([]);
    // a 150 kW charger every 5 km; the map server answers with those in the box asked for
    handlers["overpass-api.de"] = (_url, body) => {
      const boxes = [...new URLSearchParams(body).get("data")!.matchAll(/\((-?[\d.]+),(-?[\d.]+),(-?[\d.]+),(-?[\d.]+)\)/g)].map((m) => m.slice(1).map(Number));
      const out = [];
      for (let i = 0; i < 480; i++) {
        const lon = -122 + i * 0.065;
        if (!boxes.some(([s, w, n2, e]) => lon >= w && lon < e && 46.805 >= s && 46.805 < n2)) continue;
        out.push(el(20_000 + i, lon, { name: `Fast ${i}`, "socket:type1_combo": "4", "socket:type1_combo:output": "150 kW" }));
      }
      return Response.json({ elements: out });
    };
    const to = { lat: 46.8, lon: -91 };
    const r = await call("/api/maps/trip/suggest", { body: { origin: { lat: 46.8, lon: -122 }, destination: to, start_soc_pct: 80, temp_c: 15 } });
    expect(r.status).toBe(200);
    expect(r.body.stops.length).toBeGreaterThan(5);
    expect(r.body).toMatchObject({ feasible: false, too_many_stops: true, chargers_cut: true });
    expect(r.body.notes[0]).toBe(`This trip needs ${r.body.stops.length} charging stops, and a trip can hold 5. Split it into two trips.`);
    expect(r.body.chargers).toHaveLength(300);
    expect(r.body.chargers.at(-1).km_from_start).toBeGreaterThan(r.body.route.km - 50);
    const ids = new Set(r.body.chargers.map((c: any) => c.charger_id));
    for (const st of r.body.stops) expect(ids.has(st.charger_id)).toBe(true);
    expect(r.body.notes.some((x: string) => x.startsWith("There are "))).toBe(true);
  }, 30_000);

  it("checks its input and needs sign-in", async () => {
    expect((await call("/api/maps/trip/suggest", { body: { origin, destination }, token: null })).status).toBe(401);
    expect((await call("/api/maps/trip/suggest", { body: { origin } })).status).toBe(400);
    expect((await call("/api/maps/trip/suggest", { body: { origin, destination, start_soc_pct: 120 } })).status).toBe(400);
    expect((await call("/api/maps/trip/suggest", { body: { origin, destination, stops: Array(6).fill(origin) } })).status).toBe(400);
    expect((await call("/api/maps/trip/suggest", { body: { origin, destination }, env: { MAPS_SUGGEST_DAILY: "0" } })).status).toBe(429);
  });

  it("cuts a long route into ~250 km pieces for the charger search", () => {
    const pts = line({ lat: 46.8, lon: -122 }, { lat: 46.8, lon: -113 });
    const chunks = routeChunks(pts);
    expect(chunks.length).toBe(3);
    expect(chunks[0].startKm).toBe(0);
    expect(chunks[1].startKm).toBeGreaterThanOrEqual(250);
    expect(chunks[1].points[0]).toEqual(chunks[0].points.at(-1));
  });
});
