import { createExecutionContext, env, waitOnExecutionContext } from "cloudflare:test";
import { describe, expect, it } from "vitest";
import { allow, list } from "../src/apps";
import { hex } from "../src/dev";
import worker from "../src/index";

const ORIGIN = "https://hardware.oceanlive.org";
const KEY = "k".repeat(40);
const ID = "0123456789abcdef0123456789abcdef";

async function call(path: string, init: RequestInit = {}, extra: Record<string, string> = {}) {
  const ctx = createExecutionContext();
  // the platform sets Content-Length for real uploads; a Request made in a test doesn't
  const size = init.body instanceof Uint8Array ? init.body.length : typeof init.body === "string" ? init.body.length : 0;
  if (size) init = { ...init, headers: { ...(init.headers as Record<string, string>), "Content-Length": String(size) } };
  const sha = [...new Uint8Array(await crypto.subtle.digest("SHA-256", new TextEncoder().encode(KEY)))].map((b) => b.toString(16).padStart(2, "0")).join("");
  const res = await worker.fetch(new Request(`${ORIGIN}${path}`, init), { ...env, RELEASE_KEY_SHA256: sha, ...extra } as any, ctx);
  await waitOnExecutionContext(ctx);
  return res;
}

describe("app library", () => {
  it("lists and serves apps only to an approved library ID", async () => {
    const apk = Uint8Array.from([0x50, 0x4b, 3, 4, 9, 9]);
    const up = await call("/api/admin/apps?package=org.mozilla.firefox&label=Firefox&version=42", { method: "POST", body: apk, headers: { Authorization: `Bearer ${KEY}` } });
    expect(up.status).toBe(200);
    // a stored copy is hidden from an unapproved ID (the list is still answered) and its file refused
    const hidden = (await (await call(`/api/apps?id=${ID}`)).json()) as any;
    expect(hidden.apps).toEqual([]);
    expect((await call(`/api/apps/file?id=${ID}&package=org.mozilla.firefox`)).status).toBe(403);
    expect((await call(`/api/apps?id=nope`)).status).toBe(400);
    await env.RELEASES!.put(`apps-allow/${ID}`, "1");
    const list = (await (await call(`/api/apps?id=${ID}`)).json()) as any;
    expect(list.apps.map((a: any) => [a.package, a.version])).toEqual([["org.mozilla.firefox", 42]]);
    expect(list.apps[0]).toMatchObject({ size: 6, sha256: hex(new Uint8Array(await crypto.subtle.digest("SHA-256", apk))) });
    expect((await env.RELEASES!.list({ prefix: "upload-tmp/" })).objects).toHaveLength(0);
    const f = await call(`/api/apps/file?id=${ID}&package=org.mozilla.firefox`);
    expect(new Uint8Array(await f.arrayBuffer())).toEqual(apk);
    expect((await call(`/api/apps/file?id=${"f".repeat(32)}&package=org.mozilla.firefox`)).status).toBe(403);
    const part = await call(`/api/apps/file?id=${ID}&package=org.mozilla.firefox`, { headers: { Range: "bytes=4-" } });
    expect([part.status, [...new Uint8Array(await part.arrayBuffer())]]).toEqual([206, [9, 9]]);
    // the approval taken back
    await allow({ ...env } as any, { id: ID, allow: false });
    expect((await call(`/api/apps/file?id=${ID}&package=org.mozilla.firefox`)).status).toBe(403);
    // a file that isn't an APK doesn't replace the stored one
    expect((await call("/api/admin/apps?package=org.mozilla.firefox&version=43", { method: "POST", body: "nope", headers: { Authorization: `Bearer ${KEY}` } })).status).toBe(400);
    expect((await env.RELEASES!.head("apps/org.mozilla.firefox.apk"))!.size).toBe(6);
  });

  it("lists more than one page of apps", async () => {
    const keys = Array.from({ length: 1500 }, (_, i) => `a.p${i}`);
    const RELEASES = { head: async () => null, list: async (o: { cursor?: string }) => {
      const from = Number(o.cursor ?? 0);
      const page = keys.slice(from, from + 1000);
      return { objects: page.map((p) => ({ key: `apps/${p}.apk`, size: 1, customMetadata: { package: p, label: p, version: "1", link: "https://x.example/a" } })),
        truncated: from + 1000 < keys.length, cursor: String(from + 1000) };
    } };
    const res = await list({ ...env, RELEASES } as any, new URL(`${ORIGIN}/api/apps?id=${ID}`));
    expect(((await res.json()) as any).apps).toHaveLength(1500);
  });

  it("lists link entries that point to the maker's download to every library ID", async () => {
    const up = await call("/api/admin/apps?package=org.mozilla.firefox&label=Firefox&version=7&url=https%3A%2F%2Farchive.mozilla.org%2Ff.apk", { method: "POST", headers: { Authorization: `Bearer ${KEY}` } });
    expect(up.status).toBe(200);
    const list = (await (await call(`/api/apps?id=${ID}`)).json()) as any;
    expect(list.apps[0].url).toBe("https://archive.mozilla.org/f.apk");
    expect((await call("/api/admin/apps?package=a.b&version=1&url=http%3A%2F%2Fx", { method: "POST", headers: { Authorization: `Bearer ${KEY}` } })).status).toBe(400);
  });

  it("refuses uploads without the key and files that aren't APKs", async () => {
    expect((await call("/api/admin/apps?package=a.b&version=1", { method: "POST", body: "x", headers: { Authorization: "Bearer " + "x".repeat(40) } })).status).toBe(401);
    expect((await call("/api/admin/apps?package=a.b&version=1", { method: "POST", body: "nope", headers: { Authorization: `Bearer ${KEY}` } })).status).toBe(400);
  });
});
