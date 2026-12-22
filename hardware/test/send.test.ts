import { createExecutionContext, env, waitOnExecutionContext } from "cloudflare:test";
import { beforeEach, describe, expect, it } from "vitest";
import type { Env, MailService } from "../src/env";
import worker from "../src/index";
import { ALL_PER_DAY, cleanup, MAX_FILE, PART, safeName } from "../src/send";

describe("send: file names", () => {
  it("keeps ordinary names", () => {
    expect(safeName("car log 2026-12-09 (1).zip")).toBe("car log 2026-12-09 (1).zip");
  });
  it("drops folders and odd characters", () => {
    expect(safeName("C:\\Users\\me\\dump<1>.bin")).toBe("dump_1_.bin");
    expect(safeName("../../etc/passwd")).toBe("passwd");
    expect(safeName("..")).toBe("file");
    expect(safeName("")).toBe("file");
  });
  it("is short enough for the key pattern", () => {
    expect(safeName("a".repeat(400)).length).toBe(150);
  });
  it("fits 50 GB in R2's 10,000-part limit", () => {
    expect(Math.ceil(MAX_FILE / PART)).toBeLessThanOrEqual(10000);
  });
});

describe("send: uploads", () => {
  const ORIGIN = "https://hardware.oceanlive.org";
  let sent: { subject: string }[] = [];
  const mail: MailService = { send: async (n) => { sent.push(n); return { ok: true }; } };
  const testEnv = (): Env => ({ ...env, MAIL: mail });
  async function call(path: string, method: string, body?: string, ip = "192.0.2.1", headers: Record<string, string> = {}) {
    const ctx = createExecutionContext();
    const h = { "CF-Connecting-IP": ip, Origin: ORIGIN, "Content-Type": "application/json",
      ...(body === undefined ? {} : { "Content-Length": String(body.length) }), ...headers };
    const res = await worker.fetch(new Request(`${ORIGIN}${path}`, { method, body, headers: h }), testEnv(), ctx);
    await waitOnExecutionContext(ctx);
    return { status: res.status, body: (await res.json()) as any };
  }
  const start = (size: number, ip?: string, headers?: Record<string, string>) =>
    call("/api/send/start", "POST", JSON.stringify({ name: "log.bin", size, from: "Sam", note: "" }), ip, headers);

  beforeEach(async () => {
    sent = [];
    await env.DB.prepare("DELETE FROM counters").run();
  });

  it("takes exactly the bytes it was told about, and answers a repeated finish", async () => {
    const { body: s } = await start(5);
    const q = `key=${encodeURIComponent(s.key)}&upload=${encodeURIComponent(s.upload)}`;
    expect((await call(`/api/send/part?${q}&part=1`, "PUT", "too long")).status).toBe(400);
    expect((await call(`/api/send/part?${q}&part=2`, "PUT", "hello")).status).toBe(400);
    expect((await call(`/api/send/part?key=${encodeURIComponent(s.key)}&upload=other&part=1`, "PUT", "hello")).status).toBe(404);
    const part = await call(`/api/send/part?${q}&part=1`, "PUT", "hello");
    expect(part.status).toBe(200);
    const finish = () => call(`/api/send/finish?${q}`, "POST", JSON.stringify([{ part: 1, etag: part.body.etag }]));
    expect(await finish()).toEqual({ status: 200, body: { ok: true, size: 5 } });
    expect(await finish()).toEqual({ status: 200, body: { ok: true, size: 5 } }); // the first answer got lost
    expect((await env.RELEASES!.list({ prefix: "inbox-up/" })).objects).toHaveLength(0);
    expect(await (await env.RELEASES!.get(s.key))!.text()).toBe("hello");
  });

  it("limits what a network and everyone together may send in a day, by size", async () => {
    const gb = 1024 ** 3;
    expect((await start(1, "192.0.2.1", { Origin: "https://evil.example" })).status).toBe(403);
    expect((await start(40 * gb, "192.0.2.1")).status).toBe(200);
    expect((await start(30 * gb, "192.0.2.1")).body.error).toContain("tomorrow");
    expect((await start(20 * gb, "192.0.2.1")).status).toBe(200); // a refused one uses nothing up
    expect(sent).toHaveLength(0);
    expect((await start(50 * gb, "192.0.2.2")).status).toBe(200); // past 100 GB: the owner hears about it, once
    expect((await start(50 * gb, "192.0.2.3")).status).toBe(200);
    expect(sent.map((m) => m.subject)).toEqual(["A lot of files are coming in"]);
    expect((await start(50 * gb, "192.0.2.4")).status).toBe(429);
    const row = await env.DB.prepare("SELECT count FROM counters WHERE key = 'send-mb'").first<{ count: number }>();
    expect(row!.count).toBeLessThanOrEqual(ALL_PER_DAY);
    // no address in the counters
    const { results } = await env.DB.prepare("SELECT key FROM counters").all<{ key: string }>();
    expect(results.some((r) => r.key.includes("192.0.2"))).toBe(false);
  });

  it("doesn't count uploads that were given up towards the day, and takes each back only once", async () => {
    const gb = 1024 ** 3;
    const used = async () => (await env.DB.prepare("SELECT count FROM counters WHERE key = 'send-mb'").first<{ count: number }>())!.count / 1024;
    const give = (s: { key: string; upload: string }) => call(`/api/send/abort?key=${encodeURIComponent(s.key)}&upload=${encodeURIComponent(s.upload)}`, "POST");
    const { body: first } = await start(40 * gb);
    expect((await start(40 * gb)).status).toBe(429);
    await Promise.all([give(first), give(first)]);
    await give(first);
    expect(await used()).toBe(0);
    expect((await start(40 * gb)).status).toBe(200); // the same file again
    // one that arrived counts, also when the browser gives it up because the last answer got lost
    const { body: s } = await start(5);
    const q = `key=${encodeURIComponent(s.key)}&upload=${encodeURIComponent(s.upload)}`;
    const part = await call(`/api/send/part?${q}&part=1`, "PUT", "hello");
    await call(`/api/send/finish?${q}`, "POST", JSON.stringify([{ part: 1, etag: part.body.etag }]));
    const before = await used();
    await give(s);
    expect(await used()).toBe(before);
    expect(await env.RELEASES!.head(s.key)).not.toBeNull();
    // what was counted on a day that is over isn't taken off today's
    const { body: old } = await start(10 * gb);
    await env.DB.prepare("UPDATE counters SET reset_at = reset_at + 86400000 WHERE key = 'send-mb'").run();
    const today = await used();
    await give(old);
    expect(await used()).toBe(today);
  });

  it("runs the daily clean-up only once a day, though the clean-up itself runs every hour", async () => {
    const at = async (hour: number) => {
      await worker.scheduled!({ scheduledTime: Date.UTC(2026, 0, 1, hour, 41) } as ScheduledController, testEnv());
      return env.DB.prepare("SELECT count FROM counters WHERE key = 'old'").first();
    };
    await env.DB.prepare("INSERT INTO counters (key, count, reset_at) VALUES ('old', 1, 1)").run();
    expect(await at(4)).not.toBeNull();
    expect(await at(3)).toBeNull();
  });

  it("drops uploads nobody finished after a week", async () => {
    await start(5);
    await cleanup(testEnv(), Date.now() + 6 * 86400000);
    expect((await env.RELEASES!.list({ prefix: "inbox-up/" })).objects.length).toBeGreaterThan(0);
    await cleanup(testEnv(), Date.now() + 8 * 86400000);
    expect((await env.RELEASES!.list({ prefix: "inbox-up/" })).objects).toHaveLength(0);
  });
});
