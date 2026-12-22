/**
 * Backups of the owner's car's own apps (Fisker's app and its OTA installer), uploaded by Nova in parts, since a
 * Worker takes at most 100 MB per request and the app is ~300 MB. Only an approved car (remote-allow/<id>, the
 * same approval as remote diagnostics) can upload; the files are downloaded with the same car ID, which only the
 * owner sees (Nova's settings). Stored privately in the release bucket under backups/<id>/.
 *
 * No released app uses this at the moment. A stored file is never replaced: the car ID is all it takes to upload, so
 * whoever learns one must not be able to swap a backup for something else. (Taking a backup away: remote.ts, revoke.)
 *
 *   POST /api/backup/start?id=&name=                    -> { upload }
 *   PUT  /api/backup/part?id=&name=&upload=&part=N      body: one part (5..95 MB, last may be smaller) -> { etag }
 *   POST /api/backup/finish?id=&name=&upload=           body: [{ part, etag }] -> { ok, size }
 *   GET  /api/backup/list?id=                           -> { files: [{ name, size, uploaded }] }
 *   GET  /api/backup/file?id=&name=                     the file
 */
import type { Env } from "./env";
import { json, plainHeaders, readJsonArray } from "./util";

const ID = /^[0-9a-f]{32}$/;
const NAME = /^[A-Za-z0-9._-]{1,120}\.apk$/;
const MAX_PART = 95 * 1024 * 1024;
/** Parts per file (about 1.1 GB; Fisker's app is about 300 MB) and bytes per car. */
const MAX_PARTS = 12;
const MAX_CAR = 4 * 1024 * 1024 * 1024;

async function car(env: Env, url: URL): Promise<{ id: string; name: string } | Response> {
  const id = url.searchParams.get("id") ?? ""; const name = url.searchParams.get("name") ?? "";
  if (!ID.test(id) || !env.RELEASES || !(await env.RELEASES.head(`remote-allow/${id}`))) return json({ error: "This car isn't approved." }, 403);
  if (url.pathname !== "/api/backup/list" && !NAME.test(name)) return json({ error: "A file name ending in .apk, please." }, 400);
  return { id, name };
}

export async function handle(env: Env, req: Request, url: URL): Promise<Response> {
  const c = await car(env, url);
  if (c instanceof Response) return c;
  const key = `backups/${c.id}/${c.name}`;
  const R = env.RELEASES!;
  switch (url.pathname) {
    case "/api/backup/start": {
      if (req.method !== "POST") return json({ error: "POST" }, 405);
      const stored = (await R.list({ prefix: `backups/${c.id}/` })).objects;
      if (stored.some((o) => o.key === key)) return json({ error: "There is a backup with that name already." }, 409);
      if (stored.reduce((sum, o) => sum + o.size, 0) >= MAX_CAR) return json({ error: "This car's backup space is full." }, 413);
      const up = await R.createMultipartUpload(key, { httpMetadata: { contentType: "application/vnd.android.package-archive" } });
      return json({ upload: up.uploadId });
    }
    case "/api/backup/part": {
      if (req.method !== "PUT") return json({ error: "PUT" }, 405);
      const n = Number(url.searchParams.get("part")); const upload = url.searchParams.get("upload") ?? "";
      if (!Number.isInteger(n) || n < 1 || n > MAX_PARTS || !upload) return json({ error: "part and upload, please." }, 400);
      if (Number(req.headers.get("Content-Length") ?? "0") > MAX_PART) return json({ error: "Part too big." }, 413);
      const part = await R.resumeMultipartUpload(key, upload).uploadPart(n, req.body!);
      return json({ etag: part.etag });
    }
    case "/api/backup/finish": {
      if (req.method !== "POST") return json({ error: "POST" }, 405);
      const upload = url.searchParams.get("upload") ?? "";
      const parts = (await readJsonArray(req)) as { part: number; etag: string }[] | null;
      if (!upload || !parts?.length) return json({ error: "parts, please." }, 400);
      if (await R.head(key)) return json({ error: "There is a backup with that name already." }, 409);
      const obj = await R.resumeMultipartUpload(key, upload).complete(parts.map((p) => ({ partNumber: p.part, etag: p.etag })));
      return json({ ok: true, size: obj.size });
    }
    case "/api/backup/list": {
      const res = await R.list({ prefix: `backups/${c.id}/` });
      return json({ files: res.objects.map((o) => ({ name: o.key.split("/").pop(), size: o.size, uploaded: o.uploaded })) });
    }
    case "/api/backup/file": {
      const obj = await R.get(key);
      if (!obj) return json({ error: "No such file." }, 404);
      return new Response(obj.body, { headers: plainHeaders({
        "Content-Type": "application/vnd.android.package-archive", "Content-Length": String(obj.size),
        "Content-Disposition": `attachment; filename="${c.name}"`,
      }) });
    }
  }
  return json({ error: "Not found." }, 404);
}
