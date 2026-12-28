import { createExecutionContext, env, waitOnExecutionContext } from "cloudflare:test";
import { beforeEach, describe, expect, it } from "vitest";
import worker from "../src/index";
import { cleanup, summarize } from "../src/network";

const A = "a".repeat(32), B = "b".repeat(32), C = "c".repeat(32);
const today = () => Math.floor(Date.now() / 86400_000);

async function post(path: string, body: unknown, on = "true", ip = "203.0.113.7") {
  const ctx = createExecutionContext();
  const res = await worker.fetch(new Request(`https://hardware.oceanlive.org${path}`, {
    method: "POST", headers: { "Content-Type": "application/json", "CF-Connecting-IP": ip }, body: JSON.stringify(body),
  }), { ...env, NETWORK: on } as any, ctx);
  await waitOnExecutionContext(ctx);
  return res;
}
const visit = (who: string, extra = {}) => post("/api/net/charge", { charger: "node/1", who, worked: true, peakKw: 120, kwh: 40, minutes: 30, ...extra });
const look = async (...ids: string[]) => ((await (await post("/api/net/chargers", { chargers: ids })).json()) as any).chargers;

describe("the Ocean network", () => {
  beforeEach(async () => { await env.DB.prepare("DELETE FROM net_charges").run(); });

  it("is on as shipped, and off with anything but \"true\"", async () => {
    expect((env as any).NETWORK).toBe("true");
    for (const v of ["false", "", "1"]) expect((await post("/api/net/chargers", { chargers: [] }, v)).status).toBe(404);
  });

  it("counts cars and visits, and gives the middle speed", async () => {
    expect((await visit(A, { peakKw: 60 })).status).toBe(201);
    await visit(B, { peakKw: 150 });
    await visit(C, { peakKw: 130 });
    expect(await look("node/1", "node/2")).toEqual({ "node/1": { cars: 3, visits: 3, worked: 3, kw: 130, daysAgo: 0, lastWorked: true } });
  });

  it("a car counts once a day, and a second try that worked counts as worked", async () => {
    await visit(A, { worked: false, peakKw: undefined, kwh: undefined, minutes: undefined });
    expect((await look("node/1"))["node/1"]).toMatchObject({ cars: 1, visits: 1, worked: 0, kw: null, lastWorked: false });
    await visit(A, { peakKw: 90 });
    await visit(A, { peakKw: 70 });
    expect((await look("node/1"))["node/1"]).toMatchObject({ cars: 1, visits: 1, worked: 1, kw: 90 });
  });

  it("refuses what no Ocean can do, and anything malformed", async () => {
    for (const bad of [{ peakKw: 400 }, { peakKw: -1 }, { kwh: 500 }, { minutes: "30" }, { worked: 1 }, { who: "me" }, { charger: "home" }, { charger: "node/1' OR 1" }]) {
      expect((await visit(A, bad)).status).toBe(400);
    }
    expect((await post("/api/net/chargers", { chargers: Array(201).fill("node/1") })).status).toBe(400);
    expect(await look("node/1")).toEqual({});
  });

  it("takes 200 chargers in one question", async () => {
    await visit(A);
    const got = await look("node/1", ...Array.from({ length: 199 }, (_, i) => `way/${i + 1}`));
    expect(Object.keys(got)).toEqual(["node/1"]);
  });

  it("forgets only what the car asks for with its own name there", async () => {
    await visit(A); await visit(B);
    const res = await post("/api/net/forget", { items: [{ charger: "node/1", who: A }, { charger: "node/2", who: B }] });
    expect(await res.json()).toEqual({ removed: 1 });
    expect((await look("node/1"))["node/1"].cars).toBe(1);
  });

  it("keeps no time, address or car", async () => {
    await visit(A);
    const row = await env.DB.prepare("SELECT * FROM net_charges").first<Record<string, unknown>>();
    expect(Object.keys(row!).sort()).toEqual(["charger", "day", "kwh", "minutes", "peak_kw", "who", "worked"]);
  });

  it("old visits stop counting, then go", async () => {
    const put = (day: number) => env.DB.prepare("INSERT INTO net_charges (charger, who, day, worked) VALUES ('node/1', ?, ?, 1)").bind(A, day).run();
    await put(today() - 200); await put(today() - 400);
    expect(await look("node/1")).toEqual({});
    await cleanup(env as any, Date.now());
    expect((await env.DB.prepare("SELECT COUNT(*) n FROM net_charges").first<{ n: number }>())!.n).toBe(1);
  });

  it("limits how much one network can write", async () => {
    let last = 0;
    for (let i = 0; i < 61; i++) last = (await post("/api/net/charge", { charger: `node/${i + 10}`, who: A, worked: true }, "true", "198.51.100.9")).status;
    expect(last).toBe(429);
  });

  it("says nothing about a charger nobody used", () => expect(summarize([], 1)).toBeNull());
});
