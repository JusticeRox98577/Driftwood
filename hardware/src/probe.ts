/**
 * Car probe reports from the Nova app (Oceanlive-nova android icc/CarProbe.kt): on a head unit the owner
 * can't copy files off (the Fisker Ocean's ICC), the app posts its report here over the car's own
 * internet, and the owner reads it in /admin.
 *
 *   POST /api/box/probe    text/plain body starting "Nova Car Probe report", up to 4 MB -> 200 { ok, id }
 *   GET  /api/admin/probe                    the stored reports: { reports: [{ id, size, uploaded }] }
 *   GET  /api/admin/probe/download?id=<id>   one report as a text file
 *   POST /api/admin/probe/delete { id }      deletes one
 *
 * Uploads carry no secret (the app has none to carry). What keeps this from being abused: the body must
 * look like a probe report, sizes are capped, each network may post 40 an hour and everyone together
 * 200 a day, and nothing can be read back without the admin session. Reports live in the release bucket
 * under probe/ (never served by /api/updates, which only serves registered releases), for 180 days.
 */
import type { Env } from "./env";
import { bump, json, netKey, plainHeaders, readBytes } from "./util";

const MAX_BYTES = 4 * 1024 * 1024;
const MAGIC = "Nova Car Probe report";
const HOUR = 60 * 60 * 1000;
const DAY = 24 * HOUR;
/** Reports name what is installed on a car, so they don't stay for good. */
const KEPT_MS = 180 * DAY;
const ID = /^[0-9]{8}T[0-9]{6}Z-[0-9a-f]{8}$/;

export async function upload(env: Env, req: Request, now: number): Promise<Response> {
  if (!env.RELEASES) return json({ error: "Storage is not set up." }, 503);
  if ((await bump(env.DB, `probe:${(await netKey(req)) || "unknown"}`, HOUR, now)) > 40) {
    return json({ error: "Too many reports. Try again later." }, 429);
  }
  const body = await readBytes(req, MAX_BYTES);
  if (!body) return json({ error: "Too big." }, 413);
  if (body.length === 0) return json({ error: "Empty." }, 400);
  if (new TextDecoder().decode(body.subarray(0, MAGIC.length)) !== MAGIC) return json({ error: "Not a probe report." }, 400);
  // the shared daily budget counts only reports, so junk can't use it up
  if ((await bump(env.DB, "probe:all", DAY, now)) > 200) return json({ error: "Too many reports today." }, 429);
  const stamp = new Date(now).toISOString().replace(/[-:]/g, "").replace(/\.\d+Z$/, "Z");
  const rand = [...crypto.getRandomValues(new Uint8Array(4))].map((b) => b.toString(16).padStart(2, "0")).join("");
  const id = `${stamp}-${rand}`;
  await env.RELEASES.put(`probe/${id}.txt`, body, { httpMetadata: { contentType: "text/plain; charset=utf-8" } });
  return json({ ok: true, id });
}

/** How many reports the admin list shows: the newest. */
const LIST_MAX = 1000;

export async function list(env: Env): Promise<Response> {
  if (!env.RELEASES) return json({ reports: [] });
  // R2 lists keys oldest first (ids start with the time), so page through all of them and keep the newest
  let reports: { id: string; size: number; uploaded: string }[] = [];
  let cursor: string | undefined;
  do {
    const res = await env.RELEASES.list({ prefix: "probe/", limit: 1000, ...(cursor ? { cursor } : {}) });
    reports.push(...res.objects.map((o) => ({ id: o.key.slice("probe/".length).replace(/\.txt$/, ""), size: o.size, uploaded: o.uploaded.toISOString() })));
    if (reports.length > LIST_MAX) reports = reports.slice(-LIST_MAX);
    cursor = res.truncated ? res.cursor : undefined;
  } while (cursor);
  reports.sort((a, b) => (a.id < b.id ? 1 : -1));
  return json({ reports });
}

export async function download(env: Env, url: URL): Promise<Response> {
  const id = url.searchParams.get("id") ?? "";
  if (!ID.test(id) || !env.RELEASES) return json({ error: "No such report." }, 404);
  const obj = await env.RELEASES.get(`probe/${id}.txt`);
  if (!obj) return json({ error: "No such report." }, 404);
  return new Response(obj.body, {
    headers: plainHeaders({ "Content-Type": "text/plain; charset=utf-8", "Content-Disposition": `attachment; filename="nova-carprobe-${id}.txt"` }),
  });
}

export async function remove(env: Env, b: Record<string, unknown>): Promise<Response> {
  if (typeof b.id !== "string" || !ID.test(b.id) || !env.RELEASES) return json({ error: "No such report." }, 404);
  await env.RELEASES.delete(`probe/${b.id}.txt`);
  return json({ ok: true });
}

/** Daily: reports older than KEPT_MS. Oldest first, so it can stop at the first one to keep. */
export async function cleanup(env: Env, now: number): Promise<void> {
  if (!env.RELEASES) return;
  for (let i = 0; i < 20; i++) {
    const res = await env.RELEASES.list({ prefix: "probe/", limit: 1000 });
    const old = res.objects.filter((o) => o.uploaded.getTime() < now - KEPT_MS).map((o) => o.key);
    if (old.length) await env.RELEASES.delete(old);
    if (!old.length || old.length < res.objects.length || !res.truncated) return;
  }
}
