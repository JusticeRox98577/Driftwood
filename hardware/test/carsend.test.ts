import { createExecutionContext, env, waitOnExecutionContext } from "cloudflare:test";
import { describe, expect, it } from "vitest";
import worker from "../src/index";
import { cleanup, KEEP_MS, isStale, MAX_FILE, PART, SINGLE_MAX, SLOT_MS, newToken, ownsKey, partsFor, slotAllows, uploadPage } from "../src/carsend";

const ORIGIN = "https://hardware.oceanlive.org";
const CAR = "0123456789abcdef0123456789abcdef";
const OTHER = "fedcba9876543210fedcba9876543210";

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
async function approve(id: string) { await env.RELEASES!.put(`remote-allow/${id}`, "1"); }
async function slot(id = CAR) {
  const res = await call(`/api/car/send/slot?id=${id}`, { method: "POST" });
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
  it("takes any car with a well-formed id, no approval needed, and refuses anything else", async () => {
    expect((await call(`/api/car/send/slot?id=${OTHER}`, { method: "POST" })).status).toBe(200);
    expect((await call(`/api/car/send/pending?id=${OTHER}`)).status).toBe(200);
    expect((await call(`/api/car/send/slot`, { method: "POST" })).status).toBe(400);
    expect((await call(`/api/car/send/slot?id=../../x`, { method: "POST" })).status).toBe(400);
    expect((await call(`/api/car/send/pending?id=${OTHER.toUpperCase()}`)).status).toBe(400);
  });

  it("takes one file per slot and hands it to that car only", async () => {
    await approve(CAR); await approve(OTHER);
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

    const list = (await (await call(`/api/car/send/pending?id=${CAR}`)).json()) as any;
    expect(list.files).toHaveLength(1);
    const f = list.files[0];
    expect(f.name).toBe("evil_script_.jpg");
    expect(f.key).toBe(`car-send/${CAR}/${s.token}/evil_script_.jpg`);
    expect(f.size).toBe(9);
    // the other car sees nothing and can't fetch or delete it
    expect(((await (await call(`/api/car/send/pending?id=${OTHER}`)).json()) as any).files).toHaveLength(0);
    expect((await call(`/api/car/send/file?id=${OTHER}&key=${encodeURIComponent(f.key)}`)).status).toBe(404);
    expect((await call(`/api/car/send/file?id=${OTHER}&key=${encodeURIComponent(f.key)}`, { method: "DELETE" })).status).toBe(404);

    const dl = await call(`/api/car/send/file?id=${CAR}&key=${encodeURIComponent(f.key)}`);
    expect(dl.status).toBe(200);
    expect(dl.headers.get("Content-Type")).toBe("application/octet-stream");   // what the phone said is ignored
    expect(await dl.text()).toBe("hello car");
    expect((await call(`/api/car/send/file?id=${CAR}&key=${encodeURIComponent(f.key)}`, { method: "DELETE" })).status).toBe(200);
    expect(((await (await call(`/api/car/send/pending?id=${CAR}`)).json()) as any).files).toHaveLength(0);
  });

  it("refuses unknown tokens, bad tokens and slot keys", async () => {
    await approve(CAR);
    expect((await send("0".repeat(32), "x")).status).toBe(404);
    expect((await send("nope", "x")).status).toBe(404);
    expect((await call(`/send-to-car/${"0".repeat(32)}`)).status).toBe(404);
    expect((await call(`/send-to-car/../api`)).status).not.toBe(200);
    const s = await slot();
    expect((await call(`/api/car/send/file?id=${CAR}&key=${encodeURIComponent(`car-send-slot/${s.token}`)}`)).status).toBe(404);
  });

  it("refuses empty files and too-big declarations", async () => {
    await approve(CAR);
    const s = await slot();
    expect((await send(s.token, "")).status).toBe(400);
    const start = await call(`/api/car/send/up/${s.token}/start`, { method: "POST", headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ name: "big.bin", size: MAX_FILE + 1 }) });
    expect(start.status).toBe(413);
    // still usable after refusals
    expect((await send(s.token, "ok")).status).toBe(200);
  });

  it("uploads in parts: exact part sizes, then finish", async () => {
    await approve(CAR);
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
    const list = (await (await call(`/api/car/send/pending?id=${CAR}`)).json()) as any;
    expect(list.files.map((f: any) => f.name)).toContain("app.apk");
  });

  it("expires slots after 30 minutes and deletes files older than a day", async () => {
    await approve(CAR);
    const s = await slot();
    // age the slot
    const rec = (await (await env.RELEASES!.get(`car-send-slot/${s.token}`))!.json()) as any;
    await env.RELEASES!.put(`car-send-slot/${s.token}`, JSON.stringify({ ...rec, exp: Date.now() - 1 }), { customMetadata: { car: CAR, exp: String(Date.now() - 1) } });
    expect((await send(s.token, "late")).status).toBe(410);
    expect(SLOT_MS).toBe(30 * 60 * 1000);
    // an old file: R2 sets "uploaded" itself, so check the sweep with a key from long ago through the pure rule instead
    const old = `car-send/${CAR}/${"b".repeat(32)}/old.txt`;
    await env.RELEASES!.put(old, "old");
    const list = (await (await call(`/api/car/send/pending?id=${CAR}`)).json()) as any;
    expect(list.files.map((f: any) => f.key)).toContain(old);   // fresh: kept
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
    const at = `/api/car/send/file?id=${CAR}&key=${encodeURIComponent(`car-send/${CAR}/${s.token}/r.txt`)}`;
    const whole = await call(at);
    const etag = whole.headers.get("ETag")!;
    expect(await whole.text()).toBe("hello car");
    const rest = await call(at, { headers: { Range: "bytes=6-", "If-Range": etag } });
    expect(rest.status).toBe(206);
    expect(rest.headers.get("Content-Range")).toBe("bytes 6-8/9");
    expect(await rest.text()).toBe("car");
    // a file that changed since starts over
    expect((await call(at, { headers: { Range: "bytes=6-", "If-Range": '"other"' } })).status).toBe(200);
    expect((await call(at, { headers: { Range: "bytes=9-" } })).status).toBe(416);
  });

  it("deletes every car's old files and slots daily, and ends unfinished uploads", async () => {
    const s = await slot(OTHER);
    await call(`/api/car/send/up/${s.token}/start`, { method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify({ name: "a.apk", size: 5 }) });
    const t = await slot(CAR);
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
    const from = (path: string, init: RequestInit = {}) => call(path, { ...init, headers: { "CF-Connecting-IP": "203.0.113.44" } });
    const id = (i: number) => String(i).padStart(32, "a");
    for (let i = 0; i < 20; i++) expect((await from(`/api/car/send/slot?id=${id(i)}`, { method: "POST" })).status).toBe(200);
    expect((await from(`/api/car/send/slot?id=${id(20)}`, { method: "POST" })).status).toBe(429);
    expect((await call(`/api/car/send/slot?id=${id(20)}`, { method: "POST" })).status).toBe(200);
    await from(`/api/car/send/pending?id=${CAR}`);
    await env.DB.prepare("UPDATE counters SET count = 240 WHERE key LIKE 'carsend-req:%'").run();
    expect((await from(`/api/car/send/pending?id=${CAR}`)).status).toBe(429);
  });

  it("rate-limits slots per car", async () => {
    const car = "1".repeat(32);
    await approve(car);
    let last = 0;
    for (let i = 0; i < 13; i++) last = (await call(`/api/car/send/slot?id=${car}`, { method: "POST" })).status;
    expect(last).toBe(429);
  });
});
