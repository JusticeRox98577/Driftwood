import { createExecutionContext, env, waitOnExecutionContext } from "cloudflare:test";
import { describe, expect, it } from "vitest";
import worker from "../src/index";
import { cleanup, CMD_MS } from "../src/remote";

const ORIGIN = "https://hardware.oceanlive.org";
const KEY = "k".repeat(40);
const CAR = "0123456789abcdef0123456789abcdef";

async function call(path: string, init: RequestInit = {}, extra: Record<string, string> = {}) {
  const ctx = createExecutionContext();
  const sha = [...new Uint8Array(await crypto.subtle.digest("SHA-256", new TextEncoder().encode(KEY)))].map((b) => b.toString(16).padStart(2, "0")).join("");
  const res = await worker.fetch(new Request(`${ORIGIN}${path}`, init), { ...env, RELEASE_KEY_SHA256: sha, ...extra } as any, ctx);
  await waitOnExecutionContext(ctx);
  return res;
}
const key = { Authorization: `Bearer ${KEY}` };

describe("remote diagnostics", () => {
  it("runs a command on an approved car and returns the output", async () => {
    expect((await call(`/api/admin/remote?id=${CAR}`, { method: "POST", body: "uptime", headers: key })).status).toBe(403);
    expect((await call(`/api/admin/remote/allow?id=${CAR}`, { method: "POST" })).status).toBe(401);
    expect((await call(`/api/admin/remote/allow?id=${CAR}`, { method: "POST", headers: key })).status).toBe(200);
    const q = (await (await call(`/api/admin/remote?id=${CAR}`, { method: "POST", body: "uptime", headers: key })).json()) as any;
    expect((await call(`/api/admin/remote?id=${CAR}&n=${q.n}`, { headers: key })).status).toBe(202);
    const job = (await (await call(`/api/remote/next?id=${CAR}`)).json()) as any;
    expect(job).toEqual({ n: q.n, command: "uptime" });
    expect((await call(`/api/remote/next?id=${CAR}`)).status).toBe(204);
    expect((await call(`/api/remote/result?id=${CAR}&n=${q.n}`, { method: "POST", body: "up 3 days" })).status).toBe(200);
    expect(await (await call(`/api/admin/remote?id=${CAR}&n=${q.n}`, { headers: key })).text()).toBe("up 3 days");
  });

  it("doesn't run a command that waited too long, and says so", async () => {
    await call(`/api/admin/remote/allow?id=${CAR}`, { method: "POST", headers: key });
    const old = String(Date.now() - CMD_MS - 1000);
    await env.RELEASES!.put(`remote/${CAR}/cmd/${old}`, "reboot");
    expect((await call(`/api/admin/remote?id=${CAR}&n=${old}`, { headers: key })).status).toBe(410);
    const q = (await (await call(`/api/admin/remote?id=${CAR}`, { method: "POST", body: "uptime", headers: key })).json()) as any;
    expect(await (await call(`/api/remote/next?id=${CAR}`)).json()).toEqual({ n: q.n, command: "uptime" });
    expect(await env.RELEASES!.head(`remote/${CAR}/cmd/${old}`)).toBeNull();
    expect((await call(`/api/remote/result?id=${CAR}&n=${q.n}`, { method: "POST", body: "x" })).status).toBe(200);
    // outputs stay a month
    await cleanup(env as any, Date.now() + 29 * 86400000);
    expect(await env.RELEASES!.head(`remote/${CAR}/out/${q.n}`)).not.toBeNull();
    await cleanup(env as any, Date.now() + 31 * 86400000);
    expect(await env.RELEASES!.head(`remote/${CAR}/out/${q.n}`)).toBeNull();
  });

  it("takes only its own key once it has one", async () => {
    const own = "r".repeat(40);
    const sha = [...new Uint8Array(await crypto.subtle.digest("SHA-256", new TextEncoder().encode(own)))].map((b) => b.toString(16).padStart(2, "0")).join("");
    const ask = (k: string, path = "/api/admin/remote/allow") => call(path, { headers: { Authorization: `Bearer ${k}` } }, { REMOTE_KEY_SHA256: sha });
    expect((await ask(KEY)).status).toBe(401);
    expect((await ask(own)).status).toBe(200);
    // the other uses keep the release key until they have theirs
    expect((await ask(own, "/api/admin/signing?name=x")).status).toBe(401);
    expect((await ask(KEY, "/api/admin/signing?name=x")).status).toBe(404);
  });

  it("lists approvals and takes one back with everything queued for it", async () => {
    await call(`/api/admin/remote/allow?id=${CAR}`, { method: "POST", headers: key });
    await call(`/api/admin/remote?id=${CAR}`, { method: "POST", body: "uptime", headers: key });
    await env.RELEASES!.put(`backups/${CAR}/a.apk`, "x");
    expect((await call("/api/admin/remote/allow")).status).toBe(401);
    expect(((await (await call("/api/admin/remote/allow", { headers: key })).json()) as any).cars.map((c: any) => c.id)).toEqual([CAR]);
    expect(((await (await call(`/api/admin/remote/allow?id=${CAR}`, { method: "DELETE", headers: key })).json()) as any).backupsLeft).toBe(1);
    expect((await call(`/api/remote/next?id=${CAR}`)).status).toBe(403);
    expect((await env.RELEASES!.list({ prefix: `remote/${CAR}/` })).objects).toHaveLength(0);
    await call(`/api/admin/remote/allow?id=${CAR}&backups=1`, { method: "DELETE", headers: key });
    expect(await env.RELEASES!.head(`backups/${CAR}/a.apk`)).toBeNull();
  });

  it("refuses cars that aren't approved, outputs for commands never given, and queuing without the key", async () => {
    const other = "f".repeat(32);
    expect((await call(`/api/remote/next?id=${other}`)).status).toBe(403);
    await call(`/api/admin/remote/allow?id=${CAR}`, { method: "POST", headers: key });
    expect((await call(`/api/remote/result?id=${CAR}&n=1700000000000`, { method: "POST", body: "x" })).status).toBe(404);
    expect((await call(`/api/admin/remote?id=${CAR}`, { method: "POST", body: "id" })).status).toBe(401);
  });
});
