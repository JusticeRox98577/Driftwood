/**
 * Remote diagnostics for the owner's own car: Nova on the car's ICC asks for a command every few seconds (the
 * ICC can only connect out), runs it through the car's ADB and sends the output back. Only cars whose ID was
 * approved (an object remote-allow/<id>) take part, only when the owner turned it on in Nova, and only the
 * release key can queue commands (the same key that publishes the car's updates).
 *
 *   POST /api/admin/remote/allow?id=        approve a car (release key)
 *   GET  /api/admin/remote/allow            the approved cars (release key)
 *   DELETE /api/admin/remote/allow?id=&backups=1   take an approval back, with everything queued or answered; the
 *                                           car's stored backups (backup.ts) only when asked (release key)
 *   POST /api/admin/remote?id=              body: the command; -> { n }      (release key)
 *   GET  /api/admin/remote?id=&n=           the output, 202 while waiting, or 410 when it won't come  (release key)
 *   GET  /api/remote/next?id=               (car) -> { n, command } or 204
 *   POST /api/remote/result?id=&n=          (car) body: the output
 *
 * A command is good for CMD_MS: a car that comes back online later doesn't run what was meant for another moment.
 */
import type { Env } from "./env";
import { deleteAll, oldKeys } from "./r2file";
import { json, plainHeaders, readBytes, readText } from "./util";

const ID = /^[0-9a-f]{32}$/;
const N = /^\d{13}$/;
const MAX_CMD = 16 * 1024;
const MAX_OUT = 4 * 1024 * 1024;
export const CMD_MS = 10 * 60 * 1000;
const DAY = 24 * 60 * 60 * 1000;
/** How long an output stays. */
const OUT_MS = 30 * DAY;

export async function allowed(env: Env, id: string | null): Promise<boolean> {
  return !!id && ID.test(id) && !!env.RELEASES && (await env.RELEASES.head(`remote-allow/${id}`)) !== null;
}

export async function allow(env: Env, url: URL): Promise<Response> {
  const id = url.searchParams.get("id") ?? "";
  if (!ID.test(id) || !env.RELEASES) return json({ error: "A car ID, please." }, 400);
  await env.RELEASES.put(`remote-allow/${id}`, "1");
  return json({ ok: true });
}

export async function approvals(env: Env): Promise<Response> {
  if (!env.RELEASES) return json({ cars: [] });
  const res = await env.RELEASES.list({ prefix: "remote-allow/" });
  return json({ cars: res.objects.map((o) => ({ id: o.key.slice("remote-allow/".length), approved: o.uploaded.toISOString() })) });
}

export async function revoke(env: Env, url: URL): Promise<Response> {
  const id = url.searchParams.get("id") ?? "";
  if (!ID.test(id) || !env.RELEASES) return json({ error: "A car ID, please." }, 400);
  await env.RELEASES.delete(`remote-allow/${id}`);
  await deleteAll(env.RELEASES, await oldKeys(env.RELEASES, `remote/${id}/`, Infinity));
  const backups = await oldKeys(env.RELEASES, `backups/${id}/`, Infinity);
  const drop = url.searchParams.get("backups") === "1";
  if (drop) await deleteAll(env.RELEASES, backups);
  return json({ ok: true, backupsLeft: drop ? 0 : backups.length });
}

export async function queue(env: Env, req: Request, url: URL, now: number): Promise<Response> {
  const id = url.searchParams.get("id");
  if (!(await allowed(env, id))) return json({ error: "This car isn't approved." }, 403);
  const command = (await readText(req, MAX_CMD))?.trim();
  if (!command) return json({ error: "Empty or too long." }, 400);
  const n = String(now).padStart(13, "0");
  await env.RELEASES!.put(`remote/${id}/cmd/${n}`, command);
  return json({ ok: true, n });
}

export async function output(env: Env, url: URL, now: number): Promise<Response> {
  const id = url.searchParams.get("id"); const n = url.searchParams.get("n") ?? "";
  if (!(await allowed(env, id)) || !N.test(n)) return json({ error: "No such command." }, 404);
  const out = await env.RELEASES!.get(`remote/${id}/out/${n}`);
  if (!out) {
    const taken = await env.RELEASES!.head(`remote/${id}/run/${n}`);
    if (taken) {
      return now - taken.uploaded.getTime() <= CMD_MS ? json({ waiting: true }, 202) : json({ error: "The car took this command but never answered. It may have run." }, 410);
    }
    if (now - Number(n) > CMD_MS) return json({ error: "The car didn't ask for this command in time, so it wasn't run." }, 410);
    return json({ waiting: true }, 202);
  }
  return new Response(out.body, { headers: plainHeaders({ "Content-Type": "text/plain; charset=utf-8" }) });
}

export async function next(env: Env, url: URL, now: number): Promise<Response> {
  const id = url.searchParams.get("id");
  if (!(await allowed(env, id))) return json({ error: "This car isn't approved." }, 403);
  // oldest first: the ones that waited too long are dropped, not run
  const list = await env.RELEASES!.list({ prefix: `remote/${id}/cmd/`, limit: 1000 });
  const nOf = (key: string) => key.split("/").pop()!;
  const late = list.objects.filter((o) => now - Number(nOf(o.key)) > CMD_MS).map((o) => o.key);
  if (late.length) await env.RELEASES!.delete(late);
  const obj = list.objects[late.length];
  if (!obj) return new Response(null, { status: 204 });
  const n = nOf(obj.key);
  const cmd = await env.RELEASES!.get(obj.key);
  if (!cmd) return new Response(null, { status: 204 });
  const command = await cmd.text();
  // marked as handed out before it is taken off the queue: one that gets lost on the way shows up in output()
  await env.RELEASES!.put(`remote/${id}/run/${n}`, "1");
  await env.RELEASES!.delete(obj.key);
  return json({ n, command });
}

export async function result(env: Env, req: Request, url: URL): Promise<Response> {
  const id = url.searchParams.get("id"); const n = url.searchParams.get("n") ?? "";
  if (!(await allowed(env, id)) || !N.test(n)) return json({ error: "No such command." }, 404);
  if (!(await env.RELEASES!.head(`remote/${id}/run/${n}`))) return json({ error: "Not a command this car was given." }, 404);
  const body = await readBytes(req, MAX_OUT);
  if (!body) return json({ error: "Too big." }, 413);
  await env.RELEASES!.put(`remote/${id}/out/${n}`, body, { httpMetadata: { contentType: "text/plain" } });
  await env.RELEASES!.delete(`remote/${id}/run/${n}`);
  return json({ ok: true });
}

/** Daily: commands and markers after a day, outputs after OUT_MS. */
export async function cleanup(env: Env, now: number): Promise<void> {
  if (!env.RELEASES) return;
  const isOut = (key: string) => key.split("/")[2] === "out";
  const old = [
    ...(await oldKeys(env.RELEASES, "remote/", now - DAY, (k) => !isOut(k))),
    ...(await oldKeys(env.RELEASES, "remote/", now - OUT_MS, isOut)),
  ];
  await deleteAll(env.RELEASES, old);
}
