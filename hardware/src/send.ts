/**
 * "Send files to Ocean Live" (public/send.html): anyone can send the owner large files (car logs, videos, dumps),
 * up to MAX_FILE each, in parts, since a Worker takes at most 100 MB per request. Files are private: only the
 * signed-in admin can list, download or delete them (Admin, Inbox). Stored in the release bucket under
 * inbox/<16 hex>/<name>, with who sent it and their note as custom metadata; while it is on its way, an upload has a
 * record inbox-up/<16 hex> with its id, key and size.
 *
 *   POST /api/send/start   { name, size, from, note }      -> { key, upload, partSize }
 *   PUT  /api/send/part?key=&upload=&part=N   body: one part (partSize, the last may be smaller) -> { etag }
 *   POST /api/send/finish?key=&upload=   body: [{ part, etag }] -> { ok, size }
 *   POST /api/send/abort?key=&upload=
 *   GET  /api/admin/inbox                    (signed in) -> { files: [{ key, name, size, uploaded, from, note }] }
 *   GET  /api/admin/inbox/file?key=          (signed in) the file
 *   POST /api/admin/inbox/delete { key }     (signed in)
 *   POST /api/admin/inbox/link { key, hours } (release key) -> { url, expires }: a download link for one file
 *   GET  /api/inbox/dl?key=&exp=&sig=        anyone holding that link, until it expires; supports Range
 *
 * A link is an HMAC of "dl|key|exp" under RELEASE_KEY_SHA256 (a server-only secret), so it opens one file, for at
 * most LINK_MAX_HOURS, and can't be stretched to another file or a later time.
 *
 * Limits: 20 files per network per hour; MAX_FILE per file; NET_PER_DAY per network and ALL_PER_DAY in all, counted by
 * the size each upload says it has, which its parts must then add up to (one that is given up counts no more). The owner gets an email once a day's uploads
 * pass NOTICE_AT. The upload id R2 hands out is the only way to add parts to an upload, so nobody can write into
 * someone else's. Files stay until the owner deletes them in the Inbox; uploads nobody finished go after UNFINISHED_MS.
 */
import type { Env } from "./env";
import { sendEmail } from "./mail";
import { deleteAll, objectResponse, oldKeys } from "./r2file";
import { bump, bumpCapped, json, netKey, plainHeaders, readJson, readJsonArray, sameOrigin, unbump } from "./util";

export const PART = 64 * 1024 * 1024;               // 64 MB parts
export const MAX_FILE = 50 * 1024 * 1024 * 1024;     // 50 GB per file (800 parts)
const PER_HOUR = 20;
const DAY = 24 * 3600_000;
/** Bytes a day, counted in MB. */
const GB = 1024;
export const NET_PER_DAY = 60 * GB, ALL_PER_DAY = 200 * GB, NOTICE_AT = 100 * GB;
const UNFINISHED_MS = 7 * DAY;
export const LINK_MAX_HOURS = 48;
const KEY = /^inbox\/[0-9a-f]{16}\/[A-Za-z0-9 ._()+-]{1,150}$/;

/** A safe file name: letters, digits and . _ - ( ) + and spaces; anything else becomes "_". */
export function safeName(raw: unknown): string {
  const s = String(raw ?? "").split(/[\\/]/).pop()!.normalize("NFKC")
    .replace(/[^A-Za-z0-9 ._()+-]/g, "_").replace(/^[ .]+/, "").replace(/\s+/g, " ").trim().slice(0, 150);
  return s || "file";
}

function clip(raw: unknown, n: number): string {
  return String(raw ?? "").replace(/[\u0000-\u001f\u007f]/g, " ").trim().slice(0, n);
}

function hex16(): string {
  const b = new Uint8Array(8);
  crypto.getRandomValues(b);
  return [...b].map((x) => x.toString(16).padStart(2, "0")).join("");
}

/** An upload on its way: inbox-up/<the 16 hex digits of its key>. at: when it started, and counted towards the daily limits. */
interface Upload { key: string; upload: string; size: number; at: number }
const upKey = (key: string) => `inbox-up/${key.split("/")[1]}`;
async function readUpload(R: R2Bucket, key: string, upload: string): Promise<Upload | null> {
  const u = await (await R.get(upKey(key)))?.json<Upload>().catch(() => null);
  return u && u.key === key && u.upload === upload ? u : null;
}

const megabytes = (size: number) => Math.ceil(size / 1048576);
/** What an upload uses of the daily limits. */
const daily = (net: string, size: number) => [
  { key: `send-mb:${net}`, windowMs: DAY, cap: NET_PER_DAY, by: megabytes(size) },
  { key: "send-mb", windowMs: DAY, cap: ALL_PER_DAY, by: megabytes(size) },
];
/** An upload that came to nothing doesn't use up the daily limits. Once for each, also when it is given up twice at once. */
async function uncount(env: Env, req: Request, u: Upload, now: number): Promise<void> {
  if ((await bump(env.DB, `send-undo:${u.key.split("/")[1]}`, DAY, now)) === 1) await unbump(env.DB, daily((await netKey(req)) || "unknown", u.size), u.at);
}

export async function handle(env: Env, req: Request, url: URL, now: number): Promise<Response> {
  const R = env.RELEASES;
  if (!R) return json({ error: "Uploads aren't available right now." }, 503);
  if (url.pathname === "/api/send/start") {
    if (req.method !== "POST") return json({ error: "POST" }, 405);
    if (!sameOrigin(req)) return json({ error: "Not allowed." }, 403);
    const net = (await netKey(req)) || "unknown";
    if ((await bump(env.DB, `send:${net}`, 3600_000, now)) > PER_HOUR) return json({ error: "That's a lot of files: try again in an hour." }, 429);
    const b = await readJson(req);
    if (!b || b === "too-big") return json({ error: "A file, please." }, 400);
    const size = Number(b.size);
    if (!Number.isInteger(size) || size <= 0) return json({ error: "That file is empty." }, 400);
    if (size > MAX_FILE) return json({ error: "Files can be up to 50 GB each." }, 413);
    const from = clip(b.from, 100);
    if (!from) return json({ error: "Your name or Discord name, please, so we know who sent it." }, 400);
    const over = await bumpCapped(env.DB, daily(net, size), now);
    if (over >= 0) return json({ error: over === 0 ? "That's a lot for one day: send the rest tomorrow." : "We've received a lot of files today. Please try again tomorrow." }, 429);
    await noticeTotal(env, now);
    const key = `inbox/${hex16()}/${safeName(b.name)}`;
    const up = await R.createMultipartUpload(key, {
      httpMetadata: { contentType: "application/octet-stream" },
      customMetadata: { from, note: clip(b.note, 1000), size: String(size), at: String(now) },
    });
    await R.put(upKey(key), JSON.stringify({ key, upload: up.uploadId, size, at: now } satisfies Upload));
    return json({ key, upload: up.uploadId, partSize: PART });
  }
  const key = url.searchParams.get("key") ?? "";
  const upload = url.searchParams.get("upload") ?? "";
  if (!KEY.test(key) || !upload) return json({ error: "key and upload, please." }, 400);
  switch (url.pathname) {
    case "/api/send/part": {
      if (req.method !== "PUT") return json({ error: "PUT" }, 405);
      const n = Number(url.searchParams.get("part"));
      if (!Number.isInteger(n) || n < 1 || n > Math.ceil(MAX_FILE / PART)) return json({ error: "Bad part number." }, 400);
      const u = await readUpload(R, key, upload);
      if (!u) return json({ error: "That upload isn't open any more. Start again." }, 404);
      const count = Math.ceil(u.size / PART);
      if (n > count) return json({ error: "Bad part number." }, 400);
      const want = n < count ? PART : u.size - PART * (count - 1);
      if (Number(req.headers.get("Content-Length") ?? "") !== want || !req.body) return json({ error: `Part ${n} must be ${want} bytes.` }, 400);
      try {
        const part = await R.resumeMultipartUpload(key, upload).uploadPart(n, req.body);
        return json({ etag: part.etag });
      } catch {
        return json({ error: "That upload isn't open any more. Start again." }, 404);
      }
    }
    case "/api/send/finish": {
      if (req.method !== "POST") return json({ error: "POST" }, 405);
      const parts = (await readJsonArray(req)) as { part: number; etag: string }[] | null;
      if (!parts?.length || parts.some((p) => !p || typeof p !== "object")) return json({ error: "parts, please." }, 400);
      const u = await readUpload(R, key, upload);
      let size: number | undefined;
      try {
        size = (await R.resumeMultipartUpload(key, upload)
          .complete(parts.map((p) => ({ partNumber: Number(p.part), etag: String(p.etag) })))).size;
      } catch {
        // put together by an earlier try whose answer got lost (the record is deleted last)?
        const head = await R.head(key);
        if (head && Number(head.customMetadata?.size) === head.size) size = head.size;
        else return json({ error: "The upload couldn't be put together. Try again." }, 409);
      }
      if (u && size !== u.size) {
        await deleteAll(R, [key, upKey(key)]);
        await uncount(env, req, u, now);
        return json({ error: "The upload didn't arrive whole. Try sending it again." }, 400);
      }
      await R.delete(upKey(key));
      return json({ ok: true, size });
    }
    case "/api/send/abort": {
      if (req.method !== "POST") return json({ error: "POST" }, 405);
      const u = await readUpload(R, key, upload);
      await R.resumeMultipartUpload(key, upload).abort().catch(() => {});
      if (u) {
        await R.delete(upKey(key));
        // not when it was put together after all (the last step's answer got lost): then the file is here and counts
        if (!(await R.head(key))) await uncount(env, req, u, now);
      }
      return json({ ok: true });
    }
  }
  return json({ error: "Not found." }, 404);
}

/** One email a day once a day's uploads pass NOTICE_AT: storage costs money, and this page is open to everyone. */
async function noticeTotal(env: Env, now: number): Promise<void> {
  const row = await env.DB.prepare("SELECT count FROM counters WHERE key = 'send-mb' AND reset_at > ?1").bind(now).first<{ count: number }>();
  if ((row?.count ?? 0) < NOTICE_AT || (await bump(env.DB, "send-notice", DAY, now)) > 1) return;
  const r = await sendEmail(env, { label: "Driftwood", to: env.ADMIN_EMAIL, subject: "A lot of files are coming in",
    text: `More than ${NOTICE_AT / GB} GB of uploads were started today on the send page (it stops at ${ALL_PER_DAY / GB} GB a day). They're in the Inbox:\n\n${env.SITE_URL}/admin` });
  if (!r.ok) console.error("upload notice not sent", r.error);
}

/** Daily: uploads nobody finished. The files themselves stay until the owner deletes them. */
export async function cleanup(env: Env, now: number): Promise<void> {
  const R = env.RELEASES;
  if (!R) return;
  const old = await oldKeys(R, "inbox-up/", now - UNFINISHED_MS);
  for (const k of old) {
    const u = await (await R.get(k))?.json<Upload>().catch(() => null);
    if (u) await R.resumeMultipartUpload(u.key, u.upload).abort().catch(() => {});
  }
  await deleteAll(R, [...old, ...(await oldKeys(R, "upload-tmp/", now - DAY))]); // (and what r2file.ts left behind)
}

/** The admin side (the caller has checked the session). */
export async function admin(env: Env, req: Request, url: URL, path: string): Promise<Response> {
  const R = env.RELEASES;
  if (!R) return json({ error: "No bucket." }, 503);
  if (path === "/api/admin/inbox") {
    const files: unknown[] = [];
    let cursor: string | undefined;
    do {
      const res = await R.list({ prefix: "inbox/", cursor, include: ["customMetadata"] });
      for (const o of res.objects) {
        const m = o.customMetadata ?? {};
        files.push({ key: o.key, name: o.key.split("/").pop(), size: o.size, uploaded: o.uploaded, from: m.from ?? "", note: m.note ?? "" });
      }
      cursor = res.truncated ? res.cursor : undefined;
    } while (cursor);
    files.sort((a, b) => +new Date((b as { uploaded: Date }).uploaded) - +new Date((a as { uploaded: Date }).uploaded));
    return json({ files });
  }
  if (path === "/api/admin/inbox/file") {
    const key = url.searchParams.get("key") ?? "";
    if (!KEY.test(key)) return json({ error: "Bad key." }, 400);
    const obj = await R.get(key);
    if (!obj) return json({ error: "No such file." }, 404);
    const name = key.split("/").pop()!;
    return new Response(obj.body, { headers: plainHeaders({
      "Content-Type": "application/octet-stream", "Content-Length": String(obj.size),
      "Content-Disposition": `attachment; filename="${name.replace(/"/g, "_")}"`,
    }) });
  }
  if (path === "/api/admin/inbox/delete") {
    if (req.method !== "POST") return json({ error: "POST" }, 405);
    // JSON only (readJson checks the Content-Type): a cross-site form can't send it
    const b = await readJson(req);
    if (!b || b === "too-big" || typeof b.key !== "string" || !KEY.test(b.key)) return json({ error: "Bad key." }, 400);
    await R.delete(b.key);
    return json({ ok: true });
  }
  return json({ error: "Not found." }, 404);
}

async function linkSig(env: Env, key: string, exp: number): Promise<string | null> {
  const secret = (env.RELEASE_KEY_SHA256 ?? "").toLowerCase();
  if (secret.length !== 64) return null;
  const k = await crypto.subtle.importKey("raw", new TextEncoder().encode(`inbox-link:${secret}`), { name: "HMAC", hash: "SHA-256" }, false, ["sign"]);
  const mac = await crypto.subtle.sign("HMAC", k, new TextEncoder().encode(`dl|${key}|${exp}`));
  return [...new Uint8Array(mac)].map((b) => b.toString(16).padStart(2, "0")).join("");
}

/** POST /api/admin/inbox/link (the caller has checked the release key). */
export async function makeLink(env: Env, req: Request, url: URL, now: number): Promise<Response> {
  const b = await readJson(req);
  if (!b || b === "too-big" || typeof b.key !== "string" || !KEY.test(b.key)) return json({ error: "Bad key." }, 400);
  const hours = Number(b.hours ?? 12);
  if (!Number.isFinite(hours) || hours <= 0 || hours > LINK_MAX_HOURS) return json({ error: `hours: 1 to ${LINK_MAX_HOURS}.` }, 400);
  if (!env.RELEASES || !(await env.RELEASES.head(b.key))) return json({ error: "No such file." }, 404);
  const exp = Math.floor(now / 1000) + Math.round(hours * 3600);
  const sig = await linkSig(env, b.key, exp);
  if (!sig) return json({ error: "Links aren't set up." }, 503);
  const q = new URLSearchParams({ key: b.key, exp: String(exp), sig });
  return json({ url: `${url.origin}/api/inbox/dl?${q}`, expires: new Date(exp * 1000).toISOString() });
}

/** GET /api/inbox/dl?key=&exp=&sig= : one file for whoever holds an unexpired link. Range requests work. */
export async function download(env: Env, req: Request, url: URL, now: number): Promise<Response> {
  if (req.method !== "GET" && req.method !== "HEAD") return json({ error: "GET" }, 405);
  const key = url.searchParams.get("key") ?? "";
  const exp = Number(url.searchParams.get("exp") ?? "");
  const sig = (url.searchParams.get("sig") ?? "").toLowerCase();
  const want = KEY.test(key) && Number.isInteger(exp) ? await linkSig(env, key, exp) : null;
  let diff = want && sig.length === want.length ? 0 : 1;
  if (want) for (let i = 0; i < want.length && i < sig.length; i++) diff |= want.charCodeAt(i) ^ sig.charCodeAt(i);
  if (diff !== 0) return json({ error: "Bad link." }, 403);
  if (exp * 1000 < now) return json({ error: "This link has expired." }, 410);
  const R = env.RELEASES;
  if (!R) return json({ error: "No bucket." }, 503);
  const name = key.split("/").pop()!.replace(/"/g, "_");
  return (await objectResponse(R, key, req, { "Content-Type": "application/octet-stream", "Content-Disposition": `attachment; filename="${name}"` }))
    ?? json({ error: "No such file." }, 404);
}
