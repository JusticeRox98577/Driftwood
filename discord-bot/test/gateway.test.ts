import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { Gateway, INTENTS, type Socket } from "../src/gateway";

class Fake implements Socket {
  sent: { op: number; d: any }[] = [];
  closedWith?: number;
  on: Record<string, (e: any) => void> = {};
  constructor(readonly url: string) {}
  send(data: string) { this.sent.push(JSON.parse(data)); }
  close(code?: number) { this.closedWith = code; }
  addEventListener(type: string, fn: (e: any) => void) { this.on[type] = fn; }
  get(op: number, d: unknown = null, t: string | null = null, s: number | null = null) { this.on.message({ data: JSON.stringify({ op, d, t, s }) }); }
  hello() { this.get(10, { heartbeat_interval: 40_000 }); }
  ready() { this.hello(); this.get(0, { session_id: "S", resume_gateway_url: "wss://resume", user: { id: "bot" } }, "READY", 1); }
}

let sockets: Fake[], got: string[], allowed: boolean, g: Gateway;
const flush = () => vi.advanceTimersByTimeAsync(0);
beforeEach(() => {
  vi.useFakeTimers();
  vi.spyOn(console, "error").mockImplementation(() => {});
  vi.spyOn(console, "warn").mockImplementation(() => {});
  sockets = []; got = []; allowed = true;
  g = new Gateway("T", { open: async (u) => { const s = new Fake(u); sockets.push(s); return s; }, mayIdentify: async () => allowed, onMessage: (m) => got.push(m.content) }, () => 0.5);
});
afterEach(() => { vi.useRealTimers(); vi.restoreAllMocks(); });

describe("the connection to Discord", () => {
  it("identifies, gets ready and passes messages on", async () => {
    g.start(); g.start(); await flush();
    expect(sockets).toHaveLength(1);
    expect(sockets[0].url).toBe("wss://gateway.discord.gg/?v=10&encoding=json");
    sockets[0].ready();
    expect(sockets[0].sent[0]).toMatchObject({ op: 2, d: { token: "T", intents: INTENTS } });
    expect(INTENTS).toBe(33281);
    expect(g.state).toBe("ready");
    sockets[0].get(0, { content: "hi" }, "MESSAGE_CREATE", 2);
    expect(got).toEqual(["hi"]);
  });
  it("sends heartbeats, and drops a connection that stops answering them", async () => {
    g.start(); await flush(); sockets[0].ready();
    await vi.advanceTimersByTimeAsync(20_000);
    expect(sockets[0].sent.at(-1)).toEqual({ op: 1, d: 1 });
    sockets[0].get(11);
    await vi.advanceTimersByTimeAsync(40_000);
    expect(sockets[0].sent.filter((p) => p.op === 1)).toHaveLength(2);
    await vi.advanceTimersByTimeAsync(40_000);
    expect(sockets[0].closedWith).toBe(4000);
    await vi.advanceTimersByTimeAsync(2_000);
    sockets[1].hello();
    expect(sockets[1].url).toBe("wss://resume/?v=10&encoding=json");
    expect(sockets[1].sent[0]).toEqual({ op: 6, d: { token: "T", session_id: "S", seq: 1 } });
  });
  it("starts a new session when Discord says the old one is gone", async () => {
    g.start(); await flush(); sockets[0].ready(); sockets[0].get(9, false);
    await vi.advanceTimersByTimeAsync(2_000);
    sockets[1].hello();
    expect(sockets[1].sent[0].op).toBe(2);
    expect(sockets[1].url).toContain("gateway.discord.gg");
  });
  it("stops, and says why, when the settings are wrong", async () => {
    g.start(); await flush(); sockets[0].hello(); sockets[0].on.close({ code: 4014 });
    await vi.advanceTimersByTimeAsync(600_000); g.start(); await flush();
    expect(sockets).toHaveLength(1);
    expect(g.state).toBe("fatal");
    expect(g.problem).toContain("Message Content Intent");
  });
  it("waits longer each time and never identifies past the day's limit", async () => {
    g.start(); await flush();
    for (let i = 0; i < 3; i++) { sockets.at(-1)!.on.close({ code: 1006 }); await vi.advanceTimersByTimeAsync(1000 * 2 ** i + 500); }
    expect(sockets).toHaveLength(4);
    allowed = false; sockets.at(-1)!.on.close({ code: 1006 }); await vi.advanceTimersByTimeAsync(600_000);
    expect(sockets).toHaveLength(4);
    expect(g.problem).toContain("tomorrow");
    allowed = true; g.start(); await flush();
    expect(sockets).toHaveLength(5);
  });
  it("gives up on a connection that never gets ready", async () => {
    g.start(); await flush();
    g.start(Date.now() + 30_000); expect(sockets[0].closedWith).toBeUndefined();
    g.start(Date.now() + 61_000); expect(sockets[0].closedWith).toBe(4000);
    await vi.advanceTimersByTimeAsync(2_000);
    expect(sockets).toHaveLength(2);
  });
});
