import { createExecutionContext, env, waitOnExecutionContext } from "cloudflare:test";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type { Env } from "../src/env";
import worker from "../src/index";
import { decodePolyline, encodePolyline, haversineKm, type LatLon } from "../src/maps";
import { MAPLIBRE, planCsp, planHtml } from "../src/plan";
import { validateTrip } from "../src/trip";
import { decode, encode } from "../public/plan/lib/polyline6.js";
import * as fmt from "../public/plan/lib/format.js";
import { MAX_STOPS, addStop, chargerRows, inOrder, keyOf, removeStop, sameStops, stopNumber, swapStop, withListKm } from "../public/plan/lib/stops.js";
import { buildTrip, etag, inputsKey, stateFromSaved, suggestBody, tripName } from "../public/plan/lib/trip.js";
import { createApi, errorText, retryDelay } from "../public/plan/lib/api.js";
import { bounds, chargerPoints, endPoints, routeLine } from "../public/plan/lib/geo.js";
import planJs from "../public/plan/plan.js?raw";
import apiJs from "../public/plan/lib/api.js?raw";
import stopsJs from "../public/plan/lib/stops.js?raw";
import tripJs from "../public/plan/lib/trip.js?raw";

const SITE = "https://hardware.oceanlive.org";
const WEB = "web-session-token-abcdefghijklmnop";

const accounts = {
  fetch: async (input: RequestInfo | URL) => {
    const req = input as Request;
    const path = new URL(req.url).pathname;
    const token = (req.headers.get("Authorization") ?? "").replace("Bearer ", "");
    if (path === "/account" && token === WEB) return Response.json({ id: "acct-1", email: "owner@example.com" });
    return Response.json({ error: "signin_required" }, { status: 401 });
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

async function get(path: string, o: { env?: Partial<Env>; site?: string; method?: string } = {}) {
  const ctx = createExecutionContext();
  const res = await worker.fetch(new Request(`${o.site ?? SITE}${path}`, { method: o.method ?? "GET" }), testEnv(o.env), ctx);
  await waitOnExecutionContext(ctx);
  return { status: res.status, headers: res.headers, text: await res.text() };
}

/** A call from the planner page itself: its cookie, same-origin, Origin = the site. */
async function fromPage(path: string, method: string, body?: unknown, headers: Record<string, string> = {}) {
  const h = new Headers({ "CF-Connecting-IP": "198.51.100.9", Cookie: `__Host-olplan=${WEB}`, "Sec-Fetch-Site": "same-origin", Origin: SITE, ...headers });
  if (body !== undefined) h.set("Content-Type", "application/json");
  const ctx = createExecutionContext();
  const res = await worker.fetch(new Request(`${SITE}${path}`, { method, headers: h, body: body !== undefined ? JSON.stringify(body) : undefined }), testEnv(), ctx);
  await waitOnExecutionContext(ctx);
  const type = res.headers.get("Content-Type") ?? "";
  return { status: res.status, headers: res.headers, body: type.includes("json") ? ((await res.json()) as any) : null };
}

let handlers: Record<string, (url: URL, body: string) => Response | Promise<Response>> = {};

beforeEach(async () => {
  handlers = {};
  await env.DB.prepare("DELETE FROM counters").run();
  await env.DB.prepare("DELETE FROM trips").run();
  vi.spyOn(globalThis, "fetch").mockImplementation(async (input, init) => {
    const req = input instanceof Request ? input : new Request(String(input), init);
    const url = new URL(req.url);
    const body = init?.body !== undefined ? String(init.body) : await req.text();
    const h = handlers[url.hostname];
    if (!h) throw new Error(`unexpected fetch ${url}`);
    return h(url, body);
  });
});
afterEach(() => vi.restoreAllMocks());

// ── The page and its security headers ────────────────────────────

describe("GET /plan", () => {
  it("serves the page with a fresh nonce on every script and a strict policy", async () => {
    const r = await get("/plan");
    expect(r.status).toBe(200);
    expect(r.headers.get("Content-Type")).toBe("text/html; charset=utf-8");
    const csp = r.headers.get("Content-Security-Policy")!;
    const nonce = /'nonce-([A-Za-z0-9_-]{20,})'/.exec(csp)![1];
    expect(csp).toBe(
      `default-src 'none'; script-src 'self' 'nonce-${nonce}'; style-src 'self' ${MAPLIBRE.css}; ` +
        "img-src 'self' data: blob: https://protomaps.github.io https://tiles.openfreemap.org; font-src 'self'; " +
        "connect-src 'self' https://protomaps.github.io https://tiles.openfreemap.org; worker-src blob:; child-src blob:; " +
        "object-src 'none'; base-uri 'none'; form-action 'self'; frame-ancestors 'none'; upgrade-insecure-requests",
    );
    expect(csp).not.toContain("unsafe-inline");
    expect(csp).not.toContain("unsafe-eval");
    expect(csp).not.toContain("accounts.google.com");
    const scripts = r.text.match(/<script\b[^>]*>/g)!;
    expect(scripts.length).toBe(2);
    for (const s of scripts) expect(s).toContain(`nonce="${nonce}"`);
    // the map library is pinned with Subresource Integrity
    expect(r.text).toContain(`src="${MAPLIBRE.js}" integrity="${MAPLIBRE.jsIntegrity}" crossorigin="anonymous"`);
    expect(r.text).toContain(`href="${MAPLIBRE.css}" integrity="${MAPLIBRE.cssIntegrity}" crossorigin="anonymous"`);
    expect(MAPLIBRE.js).toContain(`/${MAPLIBRE.version}/`);
    // no inline code or styles anywhere
    expect(r.text).not.toMatch(/<script\b[^>]*>[^<]+<\/script>/);
    expect(r.text).not.toMatch(/\sstyle=/);
    expect(r.text).not.toMatch(/\son[a-z]+=/i);
    expect(r.text).not.toContain("<style");
    expect(r.headers.get("Permissions-Policy")).toContain("geolocation=(self)");
    expect(r.headers.get("Permissions-Policy")).toContain("camera=()");
    expect(r.headers.get("X-Frame-Options")).toBe("DENY");
    expect(r.headers.get("Cache-Control")).toBe("no-store");
    expect(r.headers.get("Cross-Origin-Opener-Policy")).toBe("same-origin");
    // a new nonce each time
    const again = await get("/plan");
    expect(again.headers.get("Content-Security-Policy")).not.toContain(nonce);
  });

  it("allows Google's sign-in only when PLAN_GOOGLE is on", async () => {
    const r = await get("/plan", { env: { PLAN_GOOGLE: "true" } });
    const csp = r.headers.get("Content-Security-Policy")!;
    expect(csp).toContain("script-src 'self' 'nonce-");
    expect(csp).toContain(" https://accounts.google.com/gsi/client;");
    expect(csp).toContain("style-src 'self' " + MAPLIBRE.css + " https://accounts.google.com/gsi/style;");
    expect(csp).toContain("connect-src 'self' https://protomaps.github.io https://tiles.openfreemap.org https://accounts.google.com/gsi/;");
    expect(csp).toContain("frame-src https://accounts.google.com/gsi/;");
    expect(r.headers.get("Cross-Origin-Opener-Policy")).toBe("same-origin-allow-popups");
  });

  it("follows TILES_URL for the fallback map host", () => {
    expect(planCsp("n", { google: false, tilesUrl: "https://tiles.example.org/x" })).toContain("connect-src 'self' https://protomaps.github.io https://tiles.example.org;");
  });

  it("is 404 when trips are off or on another host, and only answers GET/HEAD", async () => {
    expect((await get("/plan", { env: { TRIPS: "false" } })).status).toBe(404);
    expect((await get("/plan", { env: { MAPS: "false" } })).status).toBe(404);
    expect((await get("/plan", { site: "https://ocean-live-hardware.example.workers.dev" })).status).toBe(404);
    expect((await get("/plan", { method: "POST" })).status).toBe(405);
    const head = await get("/plan", { method: "HEAD" });
    expect(head.status).toBe(200);
    expect(head.text).toBe("");
    expect((await get("/plan/")).status).toBe(200);
  });

  it("has every element plan.js looks up", () => {
    const html = planHtml("n");
    const ids = new Set([...planJs.matchAll(/\$\("([A-Za-z]+)"\)/g)].map((m) => m[1]));
    expect(ids.size).toBeGreaterThan(40);
    for (const id of ids) expect(html, id).toContain(`id="${id}"`);
  });

  it("never puts server text into the page as HTML", () => {
    for (const src of [planJs, apiJs, stopsJs, tripJs]) {
      expect(src).not.toMatch(/innerHTML|outerHTML|insertAdjacentHTML|document\.write|\beval\(|new Function/);
    }
  });
});

// ── Pure logic (public/plan/lib) ─────────────────────────────────

describe("polyline6", () => {
  const pts: LatLon[] = [{ lat: 46.73, lon: -117.18 }, { lat: 46.735123, lon: -117.3 }, { lat: 46.83, lon: -119.17 }];
  it("matches the gateway's own encoder and decoder", () => {
    expect(encode(pts)).toBe(encodePolyline(pts));
    expect(decode(encodePolyline(pts))).toEqual(decodePolyline(encodePolyline(pts)));
    expect(decode(encode(pts))).toEqual(pts);
  });
  it("gives [] for a broken string", () => {
    expect(decode("")).toEqual([]);
    expect(decode("\u0001\u0002")).toEqual([]);
    expect(decode(encode(pts).slice(0, -1))).toEqual([]);
  });
});

describe("format", () => {
  it("speaks plainly", () => {
    expect(fmt.duration(45)).toBe("45 min");
    expect(fmt.duration(120)).toBe("2 h");
    expect(fmt.duration(152.4)).toBe("2 h 32 min");
    expect(fmt.distance(177.4, "km")).toBe("177 km");
    expect(fmt.distance(8.44, "km")).toBe("8.4 km");
    expect(fmt.distance(285.5, "mi")).toBe("177 mi");
    expect(fmt.defaultUnits("en-US")).toBe("mi");
    expect(fmt.defaultUnits("de-DE")).toBe("km");
    expect(fmt.defaultUnits("en")).toBe("km");
    expect(fmt.pct(33.6)).toBe("34 %");
    expect(fmt.pct(null)).toBe("");
    expect(fmt.power(150)).toBe("150 kW");
    expect(fmt.power(null)).toBe("power not listed");
    expect(fmt.statusText("started")).toBe("Your car started this trip");
    expect(fmt.settled("ready")).toBe(false);
    expect(fmt.settled("dismissed")).toBe(true);
    const now = 1_000_000_000;
    expect(fmt.ago(now - 10_000, now)).toBe("just now");
    expect(fmt.ago(now - 5 * 60_000, now)).toBe("5 min ago");
    expect(fmt.ago(now - 3 * 3600_000, now)).toBe("3 h ago");
    expect(fmt.ago(now - 30 * 3600_000, now)).toBe("yesterday");
    expect(fmt.ago(now - 4 * 86400_000, now)).toBe("4 days ago");
  });
});

describe("stops", () => {
  const ch = (id: number, km: number) => ({ charger_id: `node/${id}`, name: `C${id}`, lat: 46 + id / 1000, lon: -117, kw: 150, km_from_start: km, usable: true });
  it("adds in driving order, at most 5, never twice", () => {
    let s: any[] = [];
    for (const [id, km] of [[3, 300], [1, 100], [2, 200]]) s = addStop(s, ch(id, km)).stops;
    expect(s.map((x) => x.charger_id)).toEqual(["node/1", "node/2", "node/3"]);
    expect(addStop(s, ch(2, 200)).error).toContain("already");
    s = addStop(s, ch(4, 50)).stops;
    s = addStop(s, ch(5, 500)).stops;
    expect(s).toHaveLength(MAX_STOPS);
    const sixth = addStop(s, ch(6, 600));
    expect(sixth.error).toContain("up to 5");
    expect(sixth.stops).toBe(s);
    expect(stopNumber(s, ch(1, 100))).toBe(2);
    expect(stopNumber(s, ch(9, 1))).toBe(0);
  });
  it("swaps and removes", () => {
    let s = [ch(1, 100), ch(2, 200)].map((c) => addStop([], c).stops[0]);
    s = swapStop(s, 0, ch(7, 250)).stops;
    expect(s.map((x) => x.charger_id)).toEqual(["node/2", "node/7"]);
    expect(swapStop(s, 0, ch(7, 250)).error).toContain("already");
    expect(swapStop(s, 9, ch(8, 1)).error).toBeTruthy();
    // a stop's estimates are cleared when it changes: the server works them out again
    expect(s[1].est_arrive_pct).toBeNull();
    expect(removeStop(s, 0).map((x: any) => x.charger_id)).toEqual(["node/7"]);
    expect(sameStops(s, [...s])).toBe(true);
    expect(sameStops(s, removeStop(s, 0))).toBe(false);
  });
  it("keeps the driving order after the route went through the owner's stops (their km is then another route's)", () => {
    const list = [ch(1, 100), ch(2, 103), ch(3, 250)];
    const first = addStop([], list[0]).stops;
    // the re-plan measures the same stop at km 108, the charger list keeps the first route's km
    const again = withListKm([{ ...first[0], km_from_start: 108 }], list, first);
    expect(again[0]).toMatchObject({ km_from_start: 108, list_km: 100 });
    expect(addStop(again, list[1]).stops.map((x: any) => x.charger_id)).toEqual(["node/1", "node/2"]);
    // not in the list (thinned out): the km it had there before; no list yet: the answer's own
    expect(withListKm([{ ...first[0], km_from_start: 108 }], [list[2]], first)[0].list_km).toBe(100);
    expect(withListKm([{ ...first[0], km_from_start: 108 }], [])[0].list_km).toBe(108);
  });
  it("keys chargers without an id by position, and keeps km-less ones last", () => {
    expect(keyOf({ lat: 46.1, lon: -117.2 })).toBe("46.10000,-117.20000");
    expect(inOrder([{ name: "a" }, ch(1, 10), { name: "b" }] as any[]).map((x: any) => x.name)).toEqual(["C1", "a", "b"]);
    const rows = chargerRows([ch(1, 1), { ...ch(2, 2), usable: false }], [], { fastOnly: true });
    expect(rows.map((r: any) => r.charger.charger_id)).toEqual(["node/1"]);
    // a picked slow charger still shows
    const picked = addStop([], { ...ch(2, 2), usable: false }).stops;
    expect(chargerRows([ch(1, 1), { ...ch(2, 2), usable: false }], picked, { fastOnly: true })).toHaveLength(2);
  });
});

describe("geo", () => {
  it("builds map shapes", () => {
    expect(bounds([])).toBeNull();
    expect(bounds([{ lat: 1, lon: 2 }, { lat: -1, lon: 5 }])).toEqual([[2, -1], [5, 1]]);
    expect(routeLine([{ lat: 1, lon: 2 }, { lat: 3, lon: 4 }]).features[0].geometry.coordinates).toEqual([[2, 1], [4, 3]]);
    const chargers = [{ charger_id: "node/1", lat: 1, lon: 1, usable: false }];
    const stops = [{ charger_id: "node/1", lat: 1, lon: 1 }, { charger_id: "ocm/2", lat: 2, lon: 2 }];
    const pts = chargerPoints(chargers, stops).features.map((f: any) => f.properties);
    expect(pts).toEqual([{ i: 0, stop: 1, fast: 0 }, { i: -1, stop: 2, fast: 1 }]);
    expect(endPoints({ lat: 1, lon: 2 }, null).features).toHaveLength(1);
  });
});

describe("api", () => {
  it("turns failures into plain words", () => {
    expect(errorText(0, null)).toContain("No connection");
    expect(errorText(403, { code: "not_enabled", error: "Maps aren't…" })).toBe("Trip planning isn't turned on for this account yet.");
    expect(errorText(401, { code: "signin_required", error: "x" })).toBe("Please sign in again.");
    expect(errorText(401, { code: "wrong_code", error: "That code isn't right." })).toBe("That code isn't right.");
    expect(errorText(429, { error: "Daily limit reached." })).toBe("Daily limit reached.");
    expect(errorText(500, null)).toBe("Something went wrong (500). Try again.");
  });
  it("sends If-Match / If-None-Match and never throws", async () => {
    const seen: { url: string; init: any }[] = [];
    const api = createApi(async (url: string, init: any) => {
      seen.push({ url, init });
      if (url.endsWith("/boom")) throw new Error("offline");
      return new Response(init.method === "GET" && init.headers["If-None-Match"] ? null : JSON.stringify({ ok: true }), {
        status: init.headers["If-None-Match"] ? 304 : 200,
        headers: { ETag: '"x.1"', "Content-Type": "application/json" },
      });
    });
    expect(await api.update("abc", '"abc.2"', { v: 1 })).toEqual({ ok: true, status: 200, body: { ok: true }, etag: '"x.1"' });
    expect(seen[0].init.headers["If-Match"]).toBe('"abc.2"');
    expect(seen[0].init.method).toBe("PUT");
    expect(seen[0].init.credentials).toBe("same-origin");
    expect((await api.trip("abc", '"abc.2"')).status).toBe(304);
    expect((await api.call("GET", "/boom")).status).toBe(0);
    await api.search("Othello WA", { lat: 46.733333, lon: -117.18 });
    expect(seen.at(-1)!.url).toBe("/api/maps/geocode?q=Othello%20WA&limit=5&near=46.7333,-117.1800");
    await api.setState("abc", '"abc.3"', "dismissed");
    expect(JSON.parse(seen.at(-1)!.init.body)).toEqual({ state: "dismissed", device: "phone" });
    await api.verifyEmail("owner@example.com", "123456", "request-id-0123456789ab");
    expect(JSON.parse(seen.at(-1)!.init.body)).toEqual({ email: "owner@example.com", code: "123456", request: "request-id-0123456789ab" });
  });
});

describe("api timeouts and odd answers", () => {
  const hang = (_url: string, init: any) => new Promise<Response>((_ok, no) => init.signal.addEventListener("abort", () => no(new Error("aborted"))));

  it("gives up on a call that never answers, or that the page dropped", async () => {
    const api = createApi(hang);
    expect(await api.call("GET", "/x", { timeout: 20 })).toMatchObject({ ok: false, status: 0 });
    const stop = new AbortController();
    const asked = api.suggest({}, stop.signal);
    stop.abort();
    expect(await asked).toMatchObject({ ok: false, status: 0 });
  });

  it("isn't ok when a 200 has no JSON (a Wi-Fi sign-in page)", async () => {
    const api = createApi(async () => new Response("<html>Sign in</html>", { headers: { "Content-Type": "text/html" } }));
    const r = await api.search("Othello", null);
    expect(r).toMatchObject({ ok: false, status: 200, body: null });
    expect(errorText(r.status, r.body)).toContain("Wi-Fi");
    expect((await createApi(async () => new Response(null, { status: 204 })).trips()).ok).toBe(true);
  });

  it("asks for the map near the destination, to a degree, and backs off when a check fails", async () => {
    const urls: string[] = [];
    const api = createApi(async (u: string) => { urls.push(u); return new Response("{}", { status: 503, headers: { "Retry-After": "90" } }); });
    expect((await api.tiles({ lat: 46.83, lon: -119.17 })).retryAfter).toBe(90);
    await api.tiles(null);
    expect(urls).toEqual(["/api/maps/tiles?near=47,-119", "/api/maps/tiles"]);
    expect([1, 2, 3, 9].map((n) => retryDelay(n))).toEqual([10_000, 30_000, 60_000, 60_000]);
    expect(retryDelay(1, 90)).toBe(90_000);
  });
});

describe("trip builder", () => {
  const state = {
    origin: { name: "Pullman, Whitman County, WA", lat: 46.73, lon: -117.18 },
    destination: { name: "Othello, Adams County, WA", lat: 46.83, lon: -119.17 },
    profile: "eco",
    startSoc: 72,
    reserve: 15,
    stops: [
      { charger_id: "node/2", name: "Second", lat: 47, lon: -118.5, kw: 150.4, km_from_start: 120.04, est_arrive_pct: 30.2, est_charge_to_pct: 61.7 },
      { charger_id: "osm:evil", name: "First\u202e", lat: 46.9, lon: -117.9, kw: null, km_from_start: 60, est_arrive_pct: null, est_charge_to_pct: 5 },
    ],
  };
  const result = { profile_used: "fastest", route: { km: 177.44, min: 143.6 } };

  it("builds trip JSON v1 that the server accepts unchanged", () => {
    const t = buildTrip(state, result);
    expect(t).toMatchObject({ v: 1, name: "Pullman to Othello", profile: "fastest", start_soc_pct: 72, reserve_pct: 15, planned: { km: 177.4, min: 144 } });
    expect(t.stops.map((s: any) => s.name)).toEqual(["First", "Second"]);
    expect(t.stops[0]).toMatchObject({ charger_id: null, kw: null, est_charge_to_pct: 10 });
    expect(t.stops[1]).toMatchObject({ charger_id: "node/2", kw: 150, km_from_start: 120, est_arrive_pct: 30, est_charge_to_pct: 62 });
    const v = validateTrip(t);
    expect(v).toEqual({ trip: t });
  });

  it("names trips and reads saved ones back", () => {
    expect(tripName({ name: "My location", lat: 1, lon: 1, mine: true }, { name: "Othello, WA" })).toBe("To Othello");
    const back = stateFromSaved({ id: "AAAAAAAAAAAAAAAAAAAAAA", version: 3, trip: buildTrip(state, result) });
    expect(back.editing).toEqual({ id: "AAAAAAAAAAAAAAAAAAAAAA", version: 3 });
    expect(back.profile).toBe("fastest");
    expect(back.stops).toHaveLength(2);
    expect(etag("AAAAAAAAAAAAAAAAAAAAAA", 3)).toBe('"AAAAAAAAAAAAAAAAAAAAAA.3"');
  });

  it("saves a start from the phone's own location as no fixed start", () => {
    const mine = { ...state, origin: { name: "My location", lat: 46.73, lon: -117.18, mine: true } };
    const t = buildTrip(mine, result);
    expect(t).toMatchObject({ origin: null, name: "To Othello" });
    expect(stateFromSaved({ id: "AAAAAAAAAAAAAAAAAAAAAA", version: 1, trip: t }).origin).toBeNull();
  });

  it("never drops stops: more than a trip holds are refused by the server instead", () => {
    const many = { ...state, stops: Array.from({ length: 7 }, (_, i) => ({ ...state.stops[0], charger_id: `node/${i}`, km_from_start: i })) };
    const t = buildTrip(many, result);
    expect(t.stops).toHaveLength(7);
    expect(validateTrip(t)).toEqual({ error: "A trip has at most 5 charging stops." });
  });

  it("knows what a plan was made for", () => {
    const key = inputsKey(state);
    expect(inputsKey({ ...state, stops: [] })).toBe(key);
    for (const change of [{ startSoc: 60 }, { reserve: 20 }, { profile: "fastest" }, { origin: null }, { destination: { ...state.destination, lat: 47 } }]) {
      expect(inputsKey({ ...state, ...change })).not.toBe(key);
    }
  });

  it("asks the suggester for suggestions or for a route through the owner's stops", () => {
    expect(suggestBody(state, false)).toEqual({
      origin: { lat: 46.73, lon: -117.18 }, destination: { lat: 46.83, lon: -119.17 }, profile: "eco", start_soc_pct: 72, reserve_pct: 15, include_chargers: true,
    });
    const b = suggestBody(state, true);
    expect(b.include_chargers).toBe(false);
    expect(b.stops.map((s: any) => s.name)).toEqual(["First\u202e", "Second"]);
    expect(b.stops[0]).not.toHaveProperty("kw");
    expect(suggestBody(state, true, true).include_chargers).toBe(true);
  });
});

// ── The whole flow, as the page does it, against the real server code ───────────────────────────

/** A straight line between two points, a point about every 1 km. */
function line(a: LatLon, b: LatLon): LatLon[] {
  const km = haversineKm(a, b);
  const n = Math.max(2, Math.ceil(km));
  return Array.from({ length: n + 1 }, (_, i) => ({ lat: +(a.lat + ((b.lat - a.lat) * i) / n).toFixed(6), lon: +(a.lon + ((b.lon - a.lon) * i) / n).toFixed(6) }));
}

function valhalla(reqs: any[]) {
  return async (url: URL, body: string) => {
    const req = JSON.parse(body);
    reqs.push(req);
    const locs = req.locations as LatLon[];
    let total = 0;
    const legs = [];
    for (let i = 0; i < locs.length - 1; i++) {
      const pts = line(locs[i], locs[i + 1]);
      const km = haversineKm(locs[i], locs[i + 1]);
      total += km;
      legs.push({
        shape: encodePolyline(pts),
        summary: { length: km, time: (km / 100) * 3600 },
        maneuvers: [
          { type: 1, instruction: "Drive east.", length: km, time: (km / 100) * 3600, begin_shape_index: 0 },
          { type: 4, instruction: "You have arrived.", length: 0, time: 0, begin_shape_index: pts.length - 1 },
        ],
      });
    }
    return Response.json({ trip: { summary: { length: total, time: (total / 100) * 3600 }, legs } });
  };
}

describe("planning on the page, end to end", () => {
  it("suggest, swap, re-route, send, watch and edit", async () => {
    const node = (id: number, lon: number, name: string) => ({
      type: "node", id, lat: 46.805, lon, tags: { amenity: "charging_station", name, "socket:type1_combo": "4", "socket:type1_combo:output": "150 kW" },
    });
    handlers["valhalla1.openstreetmap.de"] = valhalla([]);
    handlers["overpass-api.de"] = () => Response.json({ elements: [node(9001, -115.2, "Halfway Fast"), node(9004, -115.5, "Earlier Fast")] });
    const state: any = {
      origin: { name: "Start town", lat: 46.8, lon: -117.2 },
      destination: { name: "End town", lat: 46.8, lon: -113.2 },
      profile: "fastest", startSoc: 80, reserve: 15, stops: [],
    };

    // 1. suggestions from the car's planner, with the chargers to swap them for
    const s1 = await fromPage("/api/maps/trip/suggest", "POST", suggestBody(state, false));
    expect(s1.status).toBe(200);
    state.stops = s1.body.stops;
    expect(state.stops.map((s: any) => s.charger_id)).toEqual(["node/9001"]);
    const other = s1.body.chargers.find((c: any) => c.charger_id === "node/9004");
    expect(other).toBeTruthy();

    // 2. the owner swaps it, then the route goes through their pick
    state.stops = swapStop(state.stops, 0, other).stops;
    const s2 = await fromPage("/api/maps/trip/suggest", "POST", suggestBody(state, true));
    expect(s2.status).toBe(200);
    expect(s2.body.stops[0]).toMatchObject({ charger_id: "node/9004", name: "Earlier Fast" });
    expect(s2.body.stops[0].est_arrive_pct).toBeGreaterThan(0);
    state.stops = s2.body.stops;

    // 3. send it: the trip the page builds passes the server's checks as it is
    const trip = buildTrip(state, s2.body);
    const sent = await fromPage("/api/maps/trip", "POST", trip);
    expect(sent.status).toBe(201);
    expect(sent.body.trip.trip).toEqual(trip);
    const { id, version } = sent.body.trip;

    // 4. live status: nothing new is a 304, the car's pick-up shows
    expect((await fromPage(`/api/maps/trip/${id}`, "GET", undefined, { "If-None-Match": etag(id, version) })).status).toBe(304);

    // 5. edit from the recent list and send the changes (If-Match), then delete it
    const list = await fromPage("/api/maps/trips", "GET");
    const back = stateFromSaved(list.body.trips[0]);
    back.stops = removeStop(back.stops, 0);
    const changed = await fromPage(`/api/maps/trip/${id}`, "PUT", buildTrip(back, null), { "If-Match": etag(back.editing.id, back.editing.version) });
    expect(changed.status).toBe(200);
    expect(changed.body.trip).toMatchObject({ version: version + 1, status: "ready" });
    expect(changed.body.trip.trip.stops).toEqual([]);
    const stale = await fromPage(`/api/maps/trip/${id}`, "PUT", buildTrip(back, null), { "If-Match": etag(id, version) });
    expect(stale.status).toBe(409);
    expect(errorText(409, stale.body)).toContain("edited somewhere else");
    expect((await fromPage(`/api/maps/trip/${id}`, "DELETE")).status).toBe(200);
  });
});
