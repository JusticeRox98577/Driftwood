import { createExecutionContext, env, waitOnExecutionContext } from "cloudflare:test";
import { beforeEach, describe, expect, it } from "vitest";
import type { Env } from "../src/env";
import worker from "../src/index";
import { carOf, cleanup, FINISH_GRACE_MS, KEEP_MS, isStale, MAX_FILE, PART, SINGLE_MAX, SLOT_MS, newToken, ownsKey, partsFor, slotAllows, uploadPage } from "../src/carsend";

const ORIGIN = "https://hardware.oceanlive.org";
// Two cars' Send to car secrets, and what the server calls those cars: the SHA-256 of the secret (SendRulesTest.kt has the
// same pair for the first one).
const SECRET = "0123456789abcdef".repeat(4);
const OTHER_SECRET = "fedcba9876543210".repeat(4);
const CAR = "a8ae6e6ee929abea3afcfc5258c8ccd6f85273e0d4626d26c7279f3250f77c8e";
const OTHER = "7b9d07f2404b102b3c62fede026097c5ab81668f18414abd8ea560cecb008006";
// A library ID, as the car shows it on its screen: it opens nothing here.
const LIBRARY_ID = "0123456789abcdef0123456789abcdef";
const as = (secret: string) => ({ Authorization: `Bearer ${secret}` });

async function call(path: string, init: RequestInit = {}) {
  const ctx = createExecutionContext();
  // the platform sets Content-Length for real uploads; a Request made in a test doesn't
  if (typeof init.body === "string") {
    init = { ...init, headers: { ...(init.headers as Record<string, string>), "Content-Length": String(new TextEncoder().encode(init.body).length) } };
  }
  const res = await worker.fetch(new Request(`${ORIGIN}${path}`, init), env as any, ctx);
  await waitOnExecutionContext(ctx);
  return res;
}
const pending = async (secret = SECRET) =>
  ((await (await call("/api/car/send/pending", { headers: as(secret) })).json()) as { files: { key: string; name: string; size: number }[] }).files;
const file = (secret: string, key: string, method = "GET") =>
  call(`/api/car/send/file?key=${encodeURIComponent(key)}`, { method, headers: as(secret) });
async function slot(secret = SECRET) {
  const res = await call("/api/car/send/slot", { method: "POST", headers: as(secret) });
  expect(res.status).toBe(200);
  return (await res.json()) as { token: string; url: string; expires: string };
}
const send = (token: string, body: string, name = "photo.jpg") =>
  call(`/api/car/send/up/${token}`, { method: "POST", body, headers: { "X-File-Name": encodeURIComponent(name), "Content-Type": "text/html" } });

describe("car send: pure rules", () => {
  it("makes 128-bit tokens", () => {
    const a = newToken(), b = newToken();
    expect(a).toMatch(/^[0-9a-f]{32}$/);
    expect(a).not.toBe(b);
  });
  it("lets a car reach only its own files", () => {
    const t = "a".repeat(32);
    expect(ownsKey(CAR, `car-send/${CAR}/${t}/x.apk`)).toBe(true);
    expect(ownsKey(CAR, `car-send/${OTHER}/${t}/x.apk`)).toBe(false);
    expect(ownsKey(CAR, `car-send/${CAR}/${t}/../x`)).toBe(false);
    expect(ownsKey(CAR, `car-send/${CAR}/${t}/..`)).toBe(false);
    expect(ownsKey(CAR, `car-send-slot/${t}`)).toBe(false);
    expect(ownsKey(CAR, `remote-allow/${CAR}`)).toBe(false);
    expect(ownsKey(CAR, `car-send/${CAR}/${t}/a/b`)).toBe(false);
  });
  it("knows a car only by its secret, as a hash", async () => {
    const from = (h: Record<string, string>) => carOf(new Request(`${ORIGIN}/api/car/send/pending`, { headers: h }));
    expect(await from(as(SECRET))).toBe(CAR);
    expect(await from(as(OTHER_SECRET))).toBe(OTHER);
    for (const bad of ["", LIBRARY_ID, SECRET.toUpperCase(), `${SECRET}0`, `${SECRET} x`]) expect(await from(as(bad))).toBeNull();
    expect(await from({})).toBeNull();
    expect(await from({ Authorization: SECRET })).toBeNull();
  });
  it("opens a slot once, until it expires", () => {
    const s = { car: CAR, exp: 1000, state: "open" as const };
    expect(slotAllows(s, "start", 999)).toBe(true);
    expect(slotAllows(s, "start", 1000)).toBe(false);
    expect(slotAllows({ ...s, state: "done" }, "start", 0)).toBe(false);
    expect(slotAllows({ ...s, state: "uploading" }, "start", 0)).toBe(false);
    expect(slotAllows({ ...s, state: "uploading" }, "part", 1500)).toBe(true);
    expect(slotAllows(s, "part", 0)).toBe(false);
    expect(slotAllows(null, "start", 0)).toBe(false);
  });
  it("keeps files for a day at most", () => {
    expect(isStale(0, KEEP_MS)).toBe(false);
    expect(isStale(0, KEEP_MS + 1)).toBe(true);
    expect(isStale(NaN, 0)).toBe(true);
  });
  it("sizes parts for 200 MB at most", () => {
    expect(partsFor(1)).toBe(1);
    expect(partsFor(MAX_FILE)).toBe(Math.ceil(MAX_FILE / PART));
    expect(partsFor(MAX_FILE + 1)).toBe(0);
    expect(partsFor(0)).toBe(0);
    expect(SINGLE_MAX).toBeLessThan(100 * 1024 * 1024);
  });
  it("writes nothing from the request into the page", () => {
    const p = uploadPage(true, "n0nce");
    expect(p).toContain("nonce=\"n0nce\"");
    expect(p).not.toContain("innerHTML");
    expect(uploadPage(false, "x")).not.toContain("<script");
  });
});

describe("car send: endpoints", () => {
  // the limits count over the whole file otherwise: 12 links an hour for one car are soon used up here
  beforeEach(async () => { await env.DB.prepare("DELETE FROM counters").run(); });

  it("takes any car with its own secret, no approval needed, and refuses anything else", async () => {
    expect((await call("/api/car/send/slot", { method: "POST", headers: as(OTHER_SECRET) })).status).toBe(200);
    expect((await call("/api/car/send/pending", { headers: as(OTHER_SECRET) })).status).toBe(200);
    expect((await call("/api/car/send/slot", { method: "POST" })).status).toBe(401);
    expect((await call("/api/car/send/slot", { method: "POST", headers: as("../../x") })).status).toBe(401);
    expect((await call("/api/car/send/pending", { headers: as(OTHER_SECRET.toUpperCase()) })).status).toBe(401);
  });

  it("refuses a library ID, and a secret or its hash in the URL", async () => {
    const s = await slot();
    expect((await send(s.token, "private")).status).toBe(200);
    const [f] = await pending();
    for (const id of [LIBRARY_ID, SECRET, CAR]) {
      expect((await call(`/api/car/send/slot?id=${id}`, { method: "POST" })).status).toBe(401);
      expect((await call(`/api/car/send/pending?id=${id}`)).status).toBe(401);
      expect((await call(`/api/car/send/file?id=${id}&key=${encodeURIComponent(f.key)}`)).status).toBe(401);
      expect((await call(`/api/car/send/file?id=${id}&key=${encodeURIComponent(f.key)}`, { method: "DELETE" })).status).toBe(401);
    }
    // the hash isn't the secret either
    expect(await pending(CAR)).toHaveLength(0);
    expect((await file(CAR, f.key)).status).toBe(404);
    expect((await file(SECRET, f.key)).status).toBe(200);
    expect((await file(SECRET, f.key, "DELETE")).status).toBe(200);
  });

  it("takes one file per slot and hands it to that car only", async () => {
    const s = await slot();
    expect(s.token).toMatch(/^[0-9a-f]{32}$/);
    expect(s.url).toBe(`${ORIGIN}/send-to-car/${s.token}`);
    const page = await call(`/send-to-car/${s.token}`);
    expect(page.status).toBe(200);
    expect(page.headers.get("Content-Security-Policy")).toContain("default-src 'none'");
    expect(await page.text()).toContain("Send to car");

    const up = await send(s.token, "hello car", "../../evil<script>.jpg");
    expect(up.status).toBe(200);
    // one file per slot
    expect((await send(s.token, "again")).status).toBe(410);
    expect((await call(`/send-to-car/${s.token}`)).status).toBe(410);

    const list = await pending();
    expect(list).toHaveLength(1);
    const f = list[0];
    expect(f.name).toBe("evil_script_.jpg");
    expect(f.key).toBe(`car-send/${CAR}/${s.token}/evil_script_.jpg`);
    expect(f.size).toBe(9);
    // the other car sees nothing and can't fetch or delete it
    expect(await pending(OTHER_SECRET)).toHaveLength(0);
    expect((await file(OTHER_SECRET, f.key)).status).toBe(404);
    expect((await file(OTHER_SECRET, f.key, "DELETE")).status).toBe(404);

    const dl = await file(SECRET, f.key);
    expect(dl.status).toBe(200);
    expect(dl.headers.get("Content-Type")).toBe("application/octet-stream");   // what the phone said is ignored
    expect(await dl.text()).toBe("hello car");
    expect((await file(SECRET, f.key, "DELETE")).status).toBe(200);
    expect(await pending()).toHaveLength(0);
  });

  it("refuses unknown tokens, bad tokens and slot keys", async () => {
    expect((await send("0".repeat(32), "x")).status).toBe(404);
    expect((await send("nope", "x")).status).toBe(404);
    expect((await call(`/send-to-car/${"0".repeat(32)}`)).status).toBe(404);
    expect((await call(`/send-to-car/../api`)).status).not.toBe(200);
    const s = await slot();
    expect((await file(SECRET, `car-send-slot/${s.token}`)).status).toBe(404);
  });

  it("refuses empty files and too-big declarations", async () => {
    const s = await slot();
    expect((await send(s.token, "")).status).toBe(400);
    const start = await call(`/api/car/send/up/${s.token}/start`, { method: "POST", headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ name: "big.bin", size: MAX_FILE + 1 }) });
    expect(start.status).toBe(413);
    // still usable after refusals
    expect((await send(s.token, "ok")).status).toBe(200);
  });

  it("uploads in parts: exact part sizes, then finish", async () => {
    const s = await slot();
    const body = "x".repeat(1000);
    const start = await call(`/api/car/send/up/${s.token}/start`, { method: "POST", headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ name: "app.apk", size: body.length }) });
    expect(start.status).toBe(200);
    expect(((await start.json()) as any).parts).toBe(1);
    // a second start on the same slot is refused
    expect((await call(`/api/car/send/up/${s.token}/start`, { method: "POST", headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ name: "b.apk", size: 5 }) })).status).toBe(410);
    expect((await call(`/api/car/send/up/${s.token}/part?n=1`, { method: "PUT", body: "short" })).status).toBe(400);
    expect((await call(`/api/car/send/up/${s.token}/part?n=2`, { method: "PUT", body })).status).toBe(400);
    const part = await call(`/api/car/send/up/${s.token}/part?n=1`, { method: "PUT", body });
    expect(part.status).toBe(200);
    const { etag } = (await part.json()) as any;
    const fin = await call(`/api/car/send/up/${s.token}/finish`, { method: "POST", headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ parts: [{ part: 1, etag }] }) });
    expect(fin.status).toBe(200);
    expect((await pending()).map((f) => f.name)).toContain("app.apk");
  });

  it("expires slots after 30 minutes and deletes files older than a day", async () => {
    const s = await slot();
    // age the slot
    const rec = (await (await env.RELEASES!.get(`car-send-slot/${s.token}`))!.json()) as any;
    await env.RELEASES!.put(`car-send-slot/${s.token}`, JSON.stringify({ ...rec, exp: Date.now() - 1 }), { customMetadata: { car: CAR, exp: String(Date.now() - 1) } });
    expect((await send(s.token, "late")).status).toBe(410);
    expect(SLOT_MS).toBe(30 * 60 * 1000);
    // an old file: R2 sets "uploaded" itself, so check the sweep with a key from long ago through the pure rule instead
    const old = `car-send/${CAR}/${"b".repeat(32)}/old.txt`;
    await env.RELEASES!.put(old, "old");
    expect((await pending()).map((f) => f.key)).toContain(old);   // fresh: kept
  });

  it("deletes old files, slots and unfinished uploads by itself, without the car asking", async () => {
    const R = env.RELEASES!;
    const s = await slot(OTHER_SECRET);
    expect((await send(s.token, "private")).status).toBe(200);
    const key = `car-send/${OTHER}/${s.token}/photo.jpg`;
    // a second upload, in parts, that never finishes
    const u = await slot(OTHER_SECRET);
    expect((await call(`/api/car/send/up/${u.token}/start`, { method: "POST", headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ name: "big.bin", size: 9 }) })).status).toBe(200);
    const open = (await (await R.get(`car-send-slot/${u.token}`))!.json()) as { key: string; uploadId: string };
    await R.put("apps/keep.apk", "not Send to car's");
    const now = Date.now();
    await cleanup(env as unknown as Env, now);
    expect(await R.head(key)).not.toBeNull();   // fresh: kept
    await cleanup(env as unknown as Env, now + SLOT_MS + FINISH_GRACE_MS + 2 * 60 * 60 * 1000);
    expect(await R.head(`car-send-slot/${u.token}`)).toBeNull();
    await expect(R.resumeMultipartUpload(open.key, open.uploadId).uploadPart(1, "too late!")).rejects.toThrow();
    expect(await R.head(key)).not.toBeNull();   // the file itself still has time
    // the clean-up runs every hour: gone before a day is over
    expect(KEEP_MS + 60 * 60 * 1000).toBeLessThan(24 * 60 * 60 * 1000);
    await cleanup(env as unknown as Env, now + KEEP_MS + 60 * 1000);
    expect(await R.head(key)).toBeNull();
    expect(await R.head("apps/keep.apk")).not.toBeNull();
  });

  it("runs that clean-up every hour, and the rest once a day", async () => {
    const at = async (iso: string) => {
      const seen = { r2: 0, db: 0 };
      const watch = <T extends object>(o: T, k: keyof typeof seen): T =>
        new Proxy(o, { get: (t, p) => { seen[k]++; const v = (t as any)[p]; return typeof v === "function" ? v.bind(t) : v; } });
      await worker.scheduled!({ scheduledTime: Date.parse(iso), cron: "41 * * * *" } as ScheduledController,
        { ...(env as unknown as Env), RELEASES: watch(env.RELEASES!, "r2"), DB: watch(env.DB, "db") } as Env);
      return seen;
    };
    const hourly = await at("2026-12-22T14:41:00Z");
    expect(hourly.r2).toBeGreaterThan(0);
    expect(hourly.db).toBe(0);
    const daily = await at("2026-12-22T03:41:00Z");
    expect(daily.r2).toBeGreaterThan(0);
    expect(daily.db).toBeGreaterThan(0);
  });

  it("takes an unused link back, for the car that made it only", async () => {
    const s = await slot();
    const cancel = (secret: string, token = s.token) => call(`/api/car/send/slot?token=${token}`, { method: "DELETE", headers: as(secret) });
    expect((await call(`/api/car/send/slot?token=${s.token}`, { method: "DELETE" })).status).toBe(401);
    expect((await cancel(OTHER_SECRET)).status).toBe(404);
    expect((await cancel(SECRET, "../x")).status).toBe(404);
    expect((await cancel(SECRET)).status).toBe(200);
    expect((await send(s.token, "late")).status).toBe(410);
    // a link a file came through stays as it is: the car still gets the file
    const used = await slot();
    expect((await send(used.token, "hello")).status).toBe(200);
    expect((await cancel(SECRET, used.token)).status).toBe(409);
    expect((await pending()).map((f) => f.key)).toContain(`car-send/${CAR}/${used.token}/photo.jpg`);
  });

  it("a link taken back during an upload lets that one finish, but never opens again", async () => {
    const json = { "Content-Type": "application/json" };
    const up = (token: string, step: string, body: unknown) => call(`/api/car/send/up/${token}/${step}`, { method: "POST", headers: json, body: JSON.stringify(body) });
    const cancel = (token: string) => call(`/api/car/send/slot?token=${token}`, { method: "DELETE", headers: as(SECRET) });
    const part = async (token: string) => (await (await call(`/api/car/send/up/${token}/part?n=1`, { method: "PUT", body: "hello" })).json()) as { etag: string };
    const a = await slot();
    expect((await up(a.token, "start", { name: "a.apk", size: 5 })).status).toBe(200);
    expect((await cancel(a.token)).status).toBe(200);
    expect((await up(a.token, "finish", { parts: [{ part: 1, etag: (await part(a.token)).etag }] })).status).toBe(200);
    expect((await pending()).map((f) => f.key)).toContain(`car-send/${CAR}/${a.token}/a.apk`);
    // the upload broke off instead: whoever has the old link can't start over with it
    const b = await slot();
    expect((await up(b.token, "start", { name: "b.apk", size: 5 })).status).toBe(200);
    expect((await cancel(b.token)).status).toBe(200);
    expect((await call(`/send-to-car/${b.token}`)).status).toBe(410);
    expect((await up(b.token, "abort", {})).status).toBe(200);
    expect((await up(b.token, "start", { name: "b.apk", size: 5 })).status).toBe(410);
    expect((await send(b.token, "again")).status).toBe(410);
  });

  it("lets the phone give up an upload and send again with the same link", async () => {
    const s = await slot();
    const json = { "Content-Type": "application/json" };
    const start = () => call(`/api/car/send/up/${s.token}/start`, { method: "POST", headers: json, body: JSON.stringify({ name: "a.apk", size: 5 }) });
    expect((await start()).status).toBe(200);
    const page = await call(`/send-to-car/${s.token}`);
    expect(page.status).toBe(200);
    expect(await page.text()).toContain("didn't finish");
    expect((await call(`/api/car/send/up/${s.token}/finish`, { method: "POST", headers: json, body: JSON.stringify({ parts: [{ part: 1, etag: "x" }] }) })).status).toBe(409);
    expect((await call(`/api/car/send/up/${s.token}/abort`, { method: "POST", headers: json, body: "{}" })).status).toBe(200);
    // also one whose single-request upload never got to its end
    const rec = (await (await env.RELEASES!.get(`car-send-slot/${s.token}`))!.json()) as any;
    expect(rec.state).toBe("open");
    await env.RELEASES!.put(`car-send-slot/${s.token}`, JSON.stringify({ ...rec, state: "uploading", attempt: "x", key: `car-send/${CAR}/${s.token}/b.jpg` }));
    expect((await send(s.token, "x")).status).toBe(410);
    await call(`/api/car/send/up/${s.token}/abort`, { method: "POST", headers: json, body: "{}" });
    expect((await start()).status).toBe(200);
    const part = (await (await call(`/api/car/send/up/${s.token}/part?n=1`, { method: "PUT", body: "hello" })).json()) as any;
    const finish = () => call(`/api/car/send/up/${s.token}/finish`, { method: "POST", headers: json, body: JSON.stringify({ parts: [{ part: 1, etag: part.etag }] }) });
    expect((await finish()).status).toBe(200);
    expect((await finish()).status).toBe(200); // the answer got lost: the same one again
    // giving up afterwards changes nothing
    await call(`/api/car/send/up/${s.token}/abort`, { method: "POST", headers: json, body: "{}" });
    expect((await call(`/send-to-car/${s.token}`)).status).toBe(410);
  });

  it("resumes a car's download", async () => {
    const s = await slot();
    await send(s.token, "hello car", "r.txt");
    const key = `car-send/${CAR}/${s.token}/r.txt`;
    const part = (headers: Record<string, string>, secret = SECRET) =>
      call(`/api/car/send/file?key=${encodeURIComponent(key)}`, { headers: { ...as(secret), ...headers } });
    const whole = await file(SECRET, key);
    const etag = whole.headers.get("ETag")!;
    expect(await whole.text()).toBe("hello car");
    const rest = await part({ Range: "bytes=6-", "If-Range": etag });
    expect(rest.status).toBe(206);
    expect(rest.headers.get("Content-Range")).toBe("bytes 6-8/9");
    expect(await rest.text()).toBe("car");
    // a file that changed since starts over
    expect((await part({ Range: "bytes=6-", "If-Range": '"other"' })).status).toBe(200);
    expect((await part({ Range: "bytes=9-" })).status).toBe(416);
    // a part of a file is only for its own car too
    expect((await part({ Range: "bytes=6-" }, OTHER_SECRET)).status).toBe(404);
  });

  it("deletes every car's old files and slots, one after the other", async () => {
    const s = await slot(OTHER_SECRET);
    await call(`/api/car/send/up/${s.token}/start`, { method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify({ name: "a.apk", size: 5 }) });
    const t = await slot(SECRET);
    await send(t.token, "hello");
    const left = async (prefix: string) => (await env.RELEASES!.list({ prefix })).objects.length;
    await cleanup(env as any, Date.now() + 60 * 60 * 1000);
    expect(await left(`car-send-slot/${s.token}`)).toBe(1);
    await cleanup(env as any, Date.now() + 3 * 60 * 60 * 1000);
    expect([await left("car-send-slot/"), await left(`car-send/${CAR}/${t.token}/`)]).toEqual([0, 1]);
    await cleanup(env as any, Date.now() + KEEP_MS + 60_000);
    expect(await left("car-send/")).toBe(0);
  });

  it("limits slots and requests per network", async () => {
    // a new secret for every request: made up on the spot, so the limit per car alone wouldn't stop it
    const from = (path: string, secret: string, method = "GET") => call(path, { method, headers: { ...as(secret), "CF-Connecting-IP": "203.0.113.44" } });
    const secret = (i: number) => String(i).padStart(64, "a");
    for (let i = 0; i < 20; i++) expect((await from("/api/car/send/slot", secret(i), "POST")).status).toBe(200);
    expect((await from("/api/car/send/slot", secret(20), "POST")).status).toBe(429);
    expect((await call("/api/car/send/slot", { method: "POST", headers: as(secret(20)) })).status).toBe(200);
    await from("/api/car/send/pending", SECRET);
    await env.DB.prepare("UPDATE counters SET count = 240 WHERE key LIKE 'carsend-req:%'").run();
    expect((await from("/api/car/send/pending", SECRET)).status).toBe(429);
    expect((await from(`/api/car/send/slot?token=${newToken()}`, SECRET, "DELETE")).status).toBe(429);
  });

  it("rate-limits slots per car", async () => {
    const headers = as("1".repeat(64));
    let last = 0;
    for (let i = 0; i < 13; i++) last = (await call("/api/car/send/slot", { method: "POST", headers })).status;
    expect(last).toBe(429);
  });
});
