import { createExecutionContext, createScheduledController, env, waitOnExecutionContext } from "cloudflare:test";
import { describe, expect, it, vi } from "vitest";
import { balanceOf } from "../src/balance";
import { countAll, countWithin } from "../src/counters";
import { cut } from "../src/http";
import worker, { ASK_MAX_BODY, type Env } from "../src/index";

// "Any questions?": what a question counts and costs, and what happens when something fails on the way.

const API = "https://api.oceanlive.org";
const db = () => env.LOG_DB!;
const day = () => new Date().toISOString().slice(0, 10);
const month = () => new Date().toISOString().slice(0, 7);
const later = () => new Date(Date.now() + 86_400_000).toISOString();
const counter = async (key: string) => (await db().prepare("SELECT n FROM copilot_counters WHERE key = ?").bind(key).first<{ n: number }>())?.n ?? 0;
const count = async (sql: string, ...args: unknown[]) => (await db().prepare(`SELECT COUNT(*) AS n FROM ${sql}`).bind(...args).first<{ n: number }>())!.n;

let n = 0;
const uniq = () => `${Date.now().toString(36)}${++n}`;
const ip = () => `192.0.2.${(++n % 250) + 1}-${uniq()}`;
const device = () => `lim-${uniq()}`;

async function sha256Hex(s: string) {
  const d = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(s));
  return [...new Uint8Array(d)].map((b) => b.toString(16).padStart(2, "0")).join("");
}
const ipKey = async (address: string) => `k:ip:${(await sha256Hex(`${env.IP_SALT ?? ""}|${address}`)).slice(0, 24)}:${day()}`;

type Reply = { content?: unknown[]; stop_reason?: string; container?: string; fail?: number };
const text = (t: string): Reply => ({ content: [{ type: "text", text: t, citations: null }], stop_reason: "end_turn" });
const lookup = (): Reply => ({ content: [{ type: "tool_use", id: `toolu_${uniq()}`, name: "lookup_fault_codes", input: { codes: ["B208896"] } }], stop_reason: "tool_use" });
const webSearch = (id: string) => [
  { type: "server_tool_use", id, name: "web_search", input: { query: "x" } },
  { type: "web_search_tool_result", tool_use_id: id, content: [{ type: "web_search_result", url: "https://www.nhtsa.gov/r", title: "R", encrypted_content: "e", page_age: null }] },
];

function claude(...replies: Reply[]) {
  const requests: Record<string, any>[] = [];
  const fn = vi.fn(async (_url: unknown, init?: RequestInit) => {
    requests.push(JSON.parse(String(init?.body)));
    const r = replies[Math.min(requests.length - 1, replies.length - 1)];
    if (r.fail) return Response.json({ type: "error", error: { type: "invalid_request_error", message: "no" } }, { status: r.fail });
    return Response.json({
      id: `msg_${uniq()}`, type: "message", role: "assistant", model: "claude-opus-5-5", content: r.content, stop_reason: r.stop_reason, stop_sequence: null,
      ...(r.container ? { container: { id: r.container, expires_at: later() } } : {}),
      usage: { cache_creation_input_tokens: 0, cache_read_input_tokens: 0, input_tokens: 1000, output_tokens: 1000 },
    });
  });
  return { fetch: fn as unknown as typeof fetch, requests };
}

function server(vars: Partial<Env> = {}) {
  const e: Env = { ...env, ANTHROPIC_API_KEY: "test", ALLOW_ANONYMOUS: "true", IP_DAILY_LIMIT: "1000", DEVICE_DAILY_LIMIT: "1000", ...vars };
  return async (url: string, init: RequestInit = {}) => {
    const ctx = createExecutionContext();
    const res = await worker.fetch(new Request(url, init), e, ctx);
    await waitOnExecutionContext(ctx);
    return res;
  };
}

async function account(cents = 0) {
  const id = crypto.randomUUID();
  const token = `tok_${crypto.randomUUID().replace(/-/g, "")}`;
  const now = new Date().toISOString();
  await db().batch([
    db().prepare("INSERT INTO accounts (id, email, name, created, last_seen) VALUES (?, ?, NULL, ?, ?)").bind(id, `${id}@example.com`, now, now),
    db().prepare("INSERT INTO sessions (token_hash, account_id, created, last_used, expires) VALUES (?, ?, ?, ?, ?)").bind(await sha256Hex(token), id, now, now, later()),
  ]);
  if (cents) await db().prepare("INSERT INTO balances (account_id, cents, updated) VALUES (?, ?, ?)").bind(id, cents, now).run();
  return { id, auth: { Authorization: `Bearer ${token}` } as Record<string, string> };
}

const ask = (call: ReturnType<typeof server>, o: { auth?: Record<string, string>; device?: string; ip?: string; text?: string } = {}) =>
  call(`${API}/ask`, {
    method: "POST",
    headers: { "Content-Type": "application/json", "CF-Connecting-IP": o.ip ?? ip(), ...(o.auth ?? {}) },
    body: JSON.stringify({ device: o.device ?? device(), messages: [{ role: "user", text: o.text ?? "What does B208896 mean?" }] }),
  });

describe("question limits", () => {
  it("hold for questions sent at the same moment", async () => {
    const a = await account();
    const c = claude(text("ok"));
    const call = server({ ANTHROPIC_FETCH: c.fetch, DEVICE_DAILY_LIMIT: "3" });
    const all = await Promise.all(Array.from({ length: 8 }, () => ask(call, { auth: a.auth })));
    expect(all.filter((r) => r.status === 200)).toHaveLength(3);
    expect(all.filter((r) => r.status === 429)).toHaveLength(5);
    expect(c.requests).toHaveLength(3);
    // The refused ones count nowhere.
    expect(await counter(`k:a:${a.id}:${day()}`)).toBe(3);
  });

  it("the month's cap also holds for questions sent at the same moment", async () => {
    const before = await counter(`k:m:${month()}`);
    // Room for one question's reservation (20 cents) after what the other tests spent.
    const c = claude(text("ok"));
    const call = server({ ANTHROPIC_FETCH: c.fetch, MONTHLY_CAP_USD: String(before / 1_000_000 + 0.15) });
    const all = await Promise.all(Array.from({ length: 4 }, async () => ask(call, { auth: (await account()).auth })));
    expect(all.filter((r) => r.status === 200)).toHaveLength(1);
    expect(all.filter((r) => r.status === 503)).toHaveLength(3);
    expect((await counter(`k:m:${month()}`)) - before).toBe(24_000);
  });

  it("questions without an account have their own, smaller part of the month's cap", async () => {
    const c = claude(text("ok"));
    const spent = await counter(`k:mn:${month()}`);
    const call = server({ ANTHROPIC_FETCH: c.fetch, ANON_MONTHLY_CAP_USD: String(spent / 1_000_000 + 0.01) });
    expect((await ask(call)).status).toBe(200);
    expect((await counter(`k:mn:${month()}`)) - spent).toBe(24_000);
    const over = await ask(call);
    expect(over.status).toBe(503);
    expect(await over.json()).toEqual({ error: "budget" });
    // Accounts go on, and don't use up that part.
    expect((await ask(call, { auth: (await account()).auth })).status).toBe(200);
    expect((await counter(`k:mn:${month()}`)) - spent).toBe(24_000);
  });

  it("a limit set by hand lifts the network's limit for an account, never for an install ID", async () => {
    const call = server({ ANTHROPIC_FETCH: claude(text("ok")).fetch, IP_DAILY_LIMIT: "1" });
    const [net, dev, a] = [ip(), device(), await account()];
    await env.ASK_KV.put(`limit:${dev}`, "50");
    await env.ASK_KV.put(`limit:${a.id}`, "50");
    expect((await ask(call, { device: dev, ip: net })).status).toBe(200);
    expect(await (await ask(call, { device: dev, ip: net })).json()).toMatchObject({ error: "rate_limited", reason: "network" });
    expect((await ask(call, { auth: a.auth, ip: net })).status).toBe(200);
  });

  it("a question that fails gives back its free question, its network's count and its reservation", async () => {
    const a = await account();
    const net = ip();
    const before = await counter(`k:m:${month()}`);
    const res = await ask(server({ ANTHROPIC_FETCH: claude({ fail: 400 }).fetch }), { auth: a.auth, ip: net });
    expect(res.status).toBe(502);
    expect(await counter(`k:a:${a.id}:${day()}`)).toBe(0);
    expect(await counter(await ipKey(net))).toBe(0);
    expect(await counter(`k:m:${month()}`)).toBe(before);
    // One that cost something before it ended without an answer still counts for its network.
    expect((await ask(server({ ANTHROPIC_FETCH: claude({ content: [], stop_reason: "refusal" }).fetch }), { auth: a.auth, ip: net })).status).toBe(422);
    expect(await counter(`k:a:${a.id}:${day()}`)).toBe(0);
    expect(await counter(await ipKey(net))).toBe(1);
    expect((await counter(`k:m:${month()}`)) - before).toBe(24_000);
  });

  it("counts what the month had cost in KV before the counters moved to D1", async () => {
    await env.ASK_KV.put(`spend:${month()}`, "99000000");
    expect((await ask(server({ ANTHROPIC_FETCH: claude(text("ok")).fetch, MONTHLY_CAP_USD: "90" }))).status).toBe(503);
    await env.ASK_KV.delete(`spend:${month()}`);
  });

  it("refuses a body over the limit without reading it all, and answers JSON when the database can't be reached", async () => {
    const call = server({ ANTHROPIC_FETCH: claude(text("ok")).fetch });
    const big = await call(`${API}/ask`, { method: "POST", body: "x".repeat(ASK_MAX_BODY + 1) });
    expect(big.status).toBe(413);
    const broken = { prepare: () => { throw new Error("D1 is down"); }, batch: async () => { throw new Error("D1 is down"); } } as unknown as D1Database;
    const quiet = vi.spyOn(console, "error").mockImplementation(() => undefined);
    const down = await ask(server({ ANTHROPIC_FETCH: claude(text("ok")).fetch, LOG_DB: broken }), { auth: { Authorization: "Bearer x" } });
    quiet.mockRestore();
    expect(down.status).toBe(503);
    expect(await down.json()).toEqual({ error: "unavailable" });
  });
});

describe("the calls to Claude", () => {
  it("the call after the last tool round has no tools, so the owner gets an answer", async () => {
    const c = claude(lookup(), lookup(), text("It's the 12 V battery."));
    const res = await ask(server({ ANTHROPIC_FETCH: c.fetch }), { auth: (await account()).auth });
    expect(((await res.json()) as { answer: string }).answer).toBe("It's the 12 V battery.");
    expect(c.requests.map((r) => r.tool_choice)).toEqual([undefined, undefined, { type: "none" }]);
  });

  it("later calls run in the container the first one started", async () => {
    const c = claude({ ...lookup(), container: "container_1" }, text("ok"));
    expect((await ask(server({ ANTHROPIC_FETCH: c.fetch }), { auth: (await account()).auth })).status).toBe(200);
    expect(c.requests.map((r) => r.container)).toEqual([undefined, "container_1"]);
  });

  it("what a paused turn said before its search isn't an answer", async () => {
    const paused: Reply = { content: [{ type: "text", text: "Let me look that up.", citations: null }, ...webSearch("srvtoolu_1")], stop_reason: "pause_turn" };
    const c = claude(paused, paused, paused);
    expect((await ask(server({ ANTHROPIC_FETCH: c.fetch }), { auth: (await account()).auth })).status).toBe(422);
  });

  it("a fault code table that can't be read doesn't fail the question", async () => {
    const kv = { ...env.ASK_KV, get: async (key: string) => { if (key.startsWith("dtc")) throw new Error("KV is down"); return null; }, put: async () => undefined } as unknown as KVNamespace;
    const c = claude(lookup(), text("I can't look it up right now."));
    expect((await ask(server({ ANTHROPIC_FETCH: c.fetch, ASK_KV: kv }), { auth: (await account()).auth })).status).toBe(200);
    expect(c.requests[1].messages.at(-1).content[0]).toMatchObject({ type: "tool_result" });
  });

  it("nothing is logged for an account deleted while its question was being answered", async () => {
    const a = await account();
    const c = claude(text("ok"));
    const slow = (async (url: unknown, init?: RequestInit) => {
      await db().batch([db().prepare("DELETE FROM sessions WHERE account_id = ?").bind(a.id), db().prepare("DELETE FROM accounts WHERE id = ?").bind(a.id)]);
      return c.fetch(url as RequestInfo, init);
    }) as unknown as typeof fetch;
    const res = await ask(server({ ANTHROPIC_FETCH: slow }), { auth: a.auth });
    expect(res.status).toBe(200);
    expect(await res.json()).not.toHaveProperty("questionId");
    expect(await count("questions WHERE account_id = ?", a.id)).toBe(0);
  });
});

describe("the daily cleanup", () => {
  const run = (e: Partial<Env> = {}) => worker.scheduled!(createScheduledController(), { ...env, ...e } as Env);

  it("deletes expired sessions, codes and counters, and gives back holds that never finished", async () => {
    const a = await account(97);
    const old = "2026-01-01T00:00:00.000Z";
    const hash = await sha256Hex(uniq());
    const stuck = `hold:${crypto.randomUUID()}`;
    const fresh = `hold:${crypto.randomUUID()}`;
    await db().batch([
      db().prepare("INSERT INTO sessions (token_hash, account_id, created, last_used, expires) VALUES (?, ?, ?, ?, ?)").bind(hash, a.id, old, old, old),
      db().prepare("INSERT INTO email_codes (email, code_hash, expires, attempts) VALUES (?, 'x', ?, 0)").bind(`${hash}@example.com`, old),
      db().prepare("INSERT INTO copilot_counters (key, n, expires) VALUES (?, 1, ?)").bind(`k:d:${hash}`, old),
      db().prepare("INSERT INTO ledger (account_id, delta_cents, kind, ref, note, created) VALUES (?, -3, 'question', ?, 'hold', ?)").bind(a.id, stuck, old),
      db().prepare("INSERT INTO ledger (account_id, delta_cents, kind, ref, note, created) VALUES (?, -3, 'question', ?, 'hold', ?)").bind(a.id, fresh, new Date().toISOString()),
    ]);
    await run();
    expect(await count("sessions WHERE token_hash = ?", hash)).toBe(0);
    expect(await count("sessions WHERE account_id = ?", a.id)).toBe(1);
    expect(await count("email_codes WHERE email = ?", `${hash}@example.com`)).toBe(0);
    expect(await count("copilot_counters WHERE key = ?", `k:d:${hash}`)).toBe(0);
    expect(await count("ledger WHERE ref = ?", stuck)).toBe(0);
    expect(await count("ledger WHERE ref = ?", fresh)).toBe(1);
    expect(await balanceOf(db(), a.id)).toBe(100);
  });

  it("one step that fails doesn't stop the others, and the run counts as failed", async () => {
    const key = `k:d:${uniq()}`;
    await db().prepare("INSERT INTO copilot_counters (key, n, expires) VALUES (?, 1, '2026-01-01T00:00:00.000Z')").bind(key).run();
    const flaky = new Proxy(db(), {
      get(target, name) {
        if (name === "prepare") {
          return (sql: string) => {
            if (/^DELETE FROM (reports|sessions)/.test(sql)) throw new Error("too slow");
            return target.prepare(sql);
          };
        }
        const v = Reflect.get(target, name);
        return typeof v === "function" ? v.bind(target) : v;
      },
    });
    const quiet = vi.spyOn(console, "error").mockImplementation(() => undefined);
    await expect(run({ LOG_DB: flaky })).rejects.toThrow(/questions, reports, sessions/);
    quiet.mockRestore();
    expect(await count("copilot_counters WHERE key = ?", key)).toBe(0);
  });
});

describe("helpers", () => {
  it("countWithin counts atomically and gives back what it refuses", async () => {
    const key = `test:${uniq()}`;
    const one = { key, n: 1, expires: later(), limit: 4 };
    const all = await Promise.all(Array.from({ length: 10 }, () => countWithin(db(), [one])));
    expect(all.filter(Boolean)).toHaveLength(4);
    expect(await counter(key)).toBe(4);
    expect(await countAll(db(), [{ key, n: 5, expires: later() }])).toEqual([9]);
  });

  it("cut never leaves half an emoji", () => {
    expect(cut("ab\u{1F697}", 3)).toBe("ab");
    expect(cut("ab\u{1F697}", 4)).toBe("ab\u{1F697}");
    expect(cut("abcd", 3)).toBe("abc");
  });

  it("a balance that can't be read is an error, not 0", async () => {
    const broken = { prepare: () => ({ bind: () => ({ first: async () => { throw new Error("D1 is down"); } }) }) } as unknown as D1Database;
    await expect(balanceOf(broken, "x")).rejects.toThrow("D1 is down");
  });
});
