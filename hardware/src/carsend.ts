/**
 * "Send to car" via the server: a file from the owner's phone to Driftwood on their car when the phone isn't on the car's
 * Wi-Fi (Driftwood's local mode needs no server at all: docs/send-to-car.md). The car asks for an upload slot, shows its
 * link as a QR code, the phone uploads one file to it, the car fetches the file and deletes it here.
 *
 * Any Driftwood car can ask for slots. A car proves who it is with its own Send to car secret: 256 random bits made on
 * the car (SendSecret.kt), never shown and sent nowhere else, in "Authorization: Bearer <64 hex digits>", never in the
 * URL. Here the car is only the SHA-256 of that secret, and it only ever sees files under its own prefix
 * car-send/<hash>/. The library ID (AppLibrary.id) opens nothing here: it is shown on the car's screen, and owners send
 * it to be approved. Slots are limited per car (SLOTS_PER_HOUR), per network (NET_SLOTS_PER_HOUR: anyone can make up a
 * secret) and for all cars together (ALL_SLOTS_PER_HOUR), other requests per network (NET_REQS_PER_MINUTE). The slot
 * token (128 random bits, in the link) is the phone's only key: it opens one upload of one file, for SLOT_MS. Stored in
 * the release bucket:
 *
 *   car-send-slot/<token>                  the slot: { car, exp, state, attempt?, uploadId?, key?, size? } (JSON)
 *   car-send/<car>/<token>/<safe name>     the file (always application/octet-stream; what the phone says it is is ignored)
 *
 *   POST /api/car/send/slot                       (car) -> { token, url, expires }       rate-limited per car
 *   DELETE /api/car/send/slot?token=              (car) takes its own link back (a new one replaced it): it takes no new
 *                                                 upload any more; one already on its way may still finish
 *   GET  /api/car/send/pending                    (car) -> { files: [{ key, name, size, uploaded }] }
 *   GET  /api/car/send/file?key=                  (car) the file; supports Range
 *   DELETE /api/car/send/file?key=                (car) delete it once saved
 *   GET  /send-to-car/<token>                     (phone) the upload page
 *   POST /api/car/send/up/<token>                 (phone) the whole file as the body (up to SINGLE_MAX), X-File-Name
 *   POST /api/car/send/up/<token>/start           (phone) { name, size } for bigger files, in PART-sized parts
 *   PUT  /api/car/send/up/<token>/part?n=         (phone) one part
 *   POST /api/car/send/up/<token>/finish          (phone) { parts: [{ part, etag }] }
 *   POST /api/car/send/up/<token>/abort           (phone) gives up an upload that didn't finish: the link takes a new
 *                                                 one while it hasn't expired
 *
 * Files older than KEEP_MS are no longer listed, and deleted when the car asks for a slot or by the hourly job (cleanup),
 * which also deletes old slots and ends their unfinished uploads.
 */
import type { Env } from "./env";
import { deleteAll, objectResponse, oldKeys } from "./r2file";
import { safeName } from "./send";
import { bump, bumpCapped, json, netKey, plainHeaders, readJson, sha256 } from "./util";

export const SLOT_MS = 30 * 60 * 1000;               // a slot takes an upload for 30 minutes
export const FINISH_GRACE_MS = 30 * 60 * 1000;       // an upload started in time may finish this much later
export const MAX_FILE = 200 * 1024 * 1024;           // 200 MB per file
export const PART = 50 * 1024 * 1024;                // parts for files over SINGLE_MAX (a Worker takes ~100 MB per request)
export const SINGLE_MAX = 90 * 1024 * 1024;          // one-request uploads up to this
export const KEEP_MS = 22 * 60 * 60 * 1000;          // the hourly clean-up deletes files older than this: gone within a day
export const SLOTS_PER_HOUR = 12;                    // per car
export const NET_SLOTS_PER_HOUR = 20;                // per network
export const ALL_SLOTS_PER_HOUR = 300;               // every car together
export const NET_REQS_PER_MINUTE = 240;              // per network: a car on the screen asks every 5 s
const HOUR = 60 * 60 * 1000;

const SECRET = /^Bearer ([0-9a-f]{64})$/;
const ID = /^[0-9a-f]{64}$/;                         // a car here: the SHA-256 of its secret
export const TOKEN = /^[0-9a-f]{32}$/;
const NAME = /^[A-Za-z0-9 ._()+-]{1,150}$/;

type SlotState = "open" | "uploading" | "done";
/** attempt: which upload claimed the slot (an older one that ends late must not touch what a newer one did). */
interface Slot { car: string; exp: number; state: SlotState; attempt?: string; uploadId?: string; key?: string; size?: number; etag?: string }

/** 128 random bits as 32 hex digits. */
export function newToken(): string {
  return [...crypto.getRandomValues(new Uint8Array(16))].map((b) => b.toString(16).padStart(2, "0")).join("");
}

/** The car a request comes from (the SHA-256 of the secret in its Authorization header), or null without a secret. */
export async function carOf(req: Request): Promise<string | null> {
  const m = SECRET.exec(req.headers.get("Authorization") ?? "");
  return m ? await sha256(m[1]) : null;
}

/** Pure: whether [key] is one of car [id]'s files (never another car's, never a slot, never a path trick). */
export function ownsKey(id: string, key: string): boolean {
  const p = key.split("/");
  return ID.test(id) && p.length === 4 && p[0] === "car-send" && p[1] === id && TOKEN.test(p[2]) && NAME.test(p[3])
    && p[3] !== "." && p[3] !== "..";
}

/** Pure: what a slot allows at [now]: a new upload ("start") only while open and unexpired; parts and finish while uploading. */
export function slotAllows(s: Slot | null, what: "start" | "part", now: number): boolean {
  if (!s) return false;
  if (what === "start") return s.state === "open" && now < s.exp;
  return s.state === "uploading" && now < s.exp + FINISH_GRACE_MS;
}

/** Pure: the parts a file of [size] bytes needs (0 when it can't be sent). */
export function partsFor(size: number): number {
  if (!Number.isFinite(size) || size <= 0 || size > MAX_FILE) return 0;
  return Math.ceil(size / PART);
}

/** Pure: a file uploaded at [uploadedMs] is deleted at [now] (nothing stays longer than KEEP_MS). */
export function isStale(uploadedMs: number, now: number): boolean {
  return !(now - uploadedMs <= KEEP_MS);
}

const slotKey = (token: string) => `car-send-slot/${token}`;

async function readSlot(R: R2Bucket, token: string): Promise<Slot | null> {
  if (!TOKEN.test(token)) return null;
  const o = await R.get(slotKey(token));
  if (!o) return null;
  try {
    const s = (await o.json()) as Slot;
    return ID.test(s.car) && Number.isFinite(s.exp) ? { ...s, etag: o.etag } : null;
  } catch { return null; }
}

/** Writes the slot. [claim]: only if it is still the version read as [claim] (two uploads at once: one wins). */
async function writeSlot(R: R2Bucket, token: string, s: Slot, claim?: Slot): Promise<boolean> {
  const { etag: _, ...rec } = s;
  const res = await R.put(slotKey(token), JSON.stringify(rec), {
    httpMetadata: { contentType: "application/json" },
    customMetadata: { car: s.car, exp: String(s.exp) },
    ...(claim?.etag ? { onlyIf: { etagMatches: claim.etag } } : {}),
  });
  return res !== null;
}

/** Deletes files older than KEEP_MS: one car's, or everybody's. */
async function sweep(R: R2Bucket, prefix: string, now: number): Promise<void> {
  await deleteAll(R, await oldKeys(R, prefix, now - KEEP_MS));
}

/** Every hour (the Worker's cron): every car's old files, and slots well past their time with whatever upload they still had open. */
export async function cleanup(env: Env, now: number): Promise<void> {
  const R = env.RELEASES;
  if (!R) return;
  await sweep(R, "car-send/", now);
  // a slot is written when it is made and when its state changes, so by then its times are up too
  const old = await oldKeys(R, "car-send-slot/", now - SLOT_MS - FINISH_GRACE_MS - HOUR);
  for (const key of old) {
    const s = await readSlot(R, key.slice("car-send-slot/".length));
    if (s?.state === "uploading" && s.uploadId && s.key) await R.resumeMultipartUpload(s.key, s.uploadId).abort().catch(() => {});
  }
  await deleteAll(R, old);
}

function nameFrom(raw: string | null): string {
  let s = raw ?? "";
  try { s = decodeURIComponent(s); } catch { /* keep it as it came */ }
  return safeName(s);
}

/** Every /api/car/send/* request. */
export async function handle(env: Env, req: Request, url: URL, now: number): Promise<Response> {
  const R = env.RELEASES;
  if (!R) return json({ error: "Sending isn't available right now." }, 503);
  const path = url.pathname;
  const net = await netKey(req);
  // (new links have their own limits below)
  if (net && !(path === "/api/car/send/slot" && req.method === "POST") && (await bump(env.DB, `carsend-req:${net}`, 60_000, now)) > NET_REQS_PER_MINUTE) {
    return json({ error: "Too many requests. Try again in a minute." }, 429);
  }
  const up = /^\/api\/car\/send\/up\/([^/]+)(?:\/(start|part|finish|abort))?$/.exec(path);
  if (up) return upload(env, R, req, url, up[1], up[2] ?? "", now);

  const car = await carOf(req);
  if (!car) return json({ error: "Update Driftwood to send files through the internet." }, 401);
  switch (path) {
    case "/api/car/send/slot": {
      if (req.method === "DELETE") {
        // only this car's own link, and not once its file is here: the car still gets that
        const token = url.searchParams.get("token") ?? "";
        const s = await readSlot(R, token);
        if (!s || s.car !== car) return json({ error: "No such link." }, 404);
        if (s.state === "done") return json({ error: "That link was used." }, 409);
        // The same claim an upload makes (one of the two wins), so one starting right now isn't cut off. One already on
        // its way may still finish (FINISH_GRACE_MS), but if it breaks off, the link doesn't open again.
        if (!(await writeSlot(R, token, { ...s, exp: Math.min(s.exp, now - 1) }, s))) return json({ error: "That link is in use." }, 409);
        return json({ ok: true });
      }
      if (req.method !== "POST") return json({ error: "POST, DELETE" }, 405);
      const limits = [
        { key: "carsend:all", windowMs: HOUR, cap: ALL_SLOTS_PER_HOUR },
        { key: `carsend:${car}`, windowMs: HOUR, cap: SLOTS_PER_HOUR },
        ...(net ? [{ key: `carsend-net:${net}`, windowMs: HOUR, cap: NET_SLOTS_PER_HOUR }] : []),
      ];
      const over = await bumpCapped(env.DB, limits, now);
      if (over === 0) return json({ error: "Sending through the internet is busy right now. Try again later, or use the same Wi-Fi." }, 429);
      if (over > 0) return json({ error: "Too many send links this hour. Try again later." }, 429);
      await sweep(R, `car-send/${car}/`, now);
      const token = newToken();
      const exp = now + SLOT_MS;
      await writeSlot(R, token, { car, exp, state: "open" });
      const site = (env.SITE_URL || url.origin).replace(/\/+$/, "");
      return json({ token, url: `${site}/send-to-car/${token}`, expires: new Date(exp).toISOString() });
    }
    case "/api/car/send/pending": {
      if (req.method !== "GET") return json({ error: "GET" }, 405);
      const files: { key: string; name: string; size: number; uploaded: string }[] = [];
      let cursor: string | undefined;
      do {
        const res = await R.list({ prefix: `car-send/${car}/`, cursor });
        for (const o of res.objects) {
          if (ownsKey(car, o.key) && !isStale(+new Date(o.uploaded), now)) files.push({ key: o.key, name: o.key.split("/")[3], size: o.size, uploaded: new Date(o.uploaded).toISOString() });
        }
        cursor = res.truncated ? res.cursor : undefined;
      } while (cursor);
      return json({ files });
    }
    case "/api/car/send/file": {
      const key = url.searchParams.get("key") ?? "";
      if (!ownsKey(car, key)) return json({ error: "No such file." }, 404);
      if (req.method === "DELETE") { await R.delete(key); return json({ ok: true }); }
      if (req.method !== "GET") return json({ error: "GET, DELETE" }, 405);
      return (await objectResponse(R, key, req, {
        "Content-Type": "application/octet-stream",
        "Content-Disposition": `attachment; filename="${key.split("/")[3].replace(/"/g, "_")}"`,
      })) ?? json({ error: "No such file." }, 404);
    }
  }
  return json({ error: "Not found." }, 404);
}

async function upload(env: Env, R: R2Bucket, req: Request, url: URL, token: string, step: string, now: number): Promise<Response> {
  if (!TOKEN.test(token)) return json({ error: "This link isn't valid." }, 404);
  const slot = await readSlot(R, token);
  if (!slot) return json({ error: "This link isn't valid any more. Ask the car for a new one." }, 404);
  const gone = () => json({ error: "This link has expired or was already used. Ask the car for a new one." }, 410);

  if (step === "") {
    // the whole file in one request
    if (req.method !== "POST") return json({ error: "POST" }, 405);
    if (!slotAllows(slot, "start", now)) return gone();
    const len = Number(req.headers.get("Content-Length") ?? "");
    if (!Number.isInteger(len) || len <= 0 || !req.body) return json({ error: "That file is empty." }, 400);
    if (len > SINGLE_MAX) return json({ error: "Too big for one request: send it in parts." }, 413);
    const key = `car-send/${slot.car}/${token}/${nameFrom(req.headers.get("X-File-Name") ?? url.searchParams.get("name"))}`;
    // one file per slot: claim it before the body arrives, so a second upload at the same time is refused
    const attempt = newToken();
    if (!(await writeSlot(R, token, { ...slot, state: "uploading", attempt, key }, slot))) return gone();
    let obj: R2Object | null = null;
    try {
      obj = await R.put(key, req.body, { httpMetadata: { contentType: "application/octet-stream" } });
    } catch { /* below */ }
    // the phone may have given this one up in the meantime (abort) and be sending again
    const cur = await readSlot(R, token);
    if (cur?.attempt !== attempt) {
      if (cur?.key !== key) await R.delete(key).catch(() => {});
      return gone();
    }
    if (!obj || obj.size !== len) {
      await R.delete(key).catch(() => {});
      await writeSlot(R, token, { car: slot.car, exp: cur.exp, state: "open" }, cur);   // (the car may have taken it back meanwhile)
      return json({ error: "The upload didn't arrive whole. Try again." }, 400);
    }
    await writeSlot(R, token, { car: slot.car, exp: slot.exp, state: "done", key, size: obj.size }, cur);
    return json({ ok: true, size: obj.size });
  }

  if (req.method !== (step === "part" ? "PUT" : "POST")) return json({ error: step === "part" ? "PUT" : "POST" }, 405);
  switch (step) {
    case "start": {
      if (!slotAllows(slot, "start", now)) return gone();
      const b = await readJson(req);
      if (!b || b === "too-big") return json({ error: "A file, please." }, 400);
      const size = Number(b.size);
      if (!Number.isInteger(size) || size <= 0) return json({ error: "That file is empty." }, 400);
      if (size > MAX_FILE) return json({ error: "Files can be up to 200 MB." }, 413);
      const key = `car-send/${slot.car}/${token}/${safeName(b.name)}`;
      const mp = await R.createMultipartUpload(key, { httpMetadata: { contentType: "application/octet-stream" } });
      if (!(await writeSlot(R, token, { ...slot, state: "uploading", uploadId: mp.uploadId, key, size }, slot))) {
        await mp.abort().catch(() => {});
        return gone();
      }
      return json({ ok: true, partSize: PART, parts: partsFor(size) });
    }
    case "part": {
      if (!slotAllows(slot, "part", now) || !slot.uploadId || !slot.key || !slot.size) return gone();
      const n = Number(url.searchParams.get("n"));
      if (!Number.isInteger(n) || n < 1 || n > partsFor(slot.size)) return json({ error: "Bad part number." }, 400);
      const want = n < partsFor(slot.size) ? PART : slot.size - PART * (n - 1);
      const len = Number(req.headers.get("Content-Length") ?? "");
      if (len !== want || !req.body) return json({ error: `Part ${n} must be ${want} bytes.` }, 400);
      try {
        const part = await R.resumeMultipartUpload(slot.key, slot.uploadId).uploadPart(n, req.body);
        return json({ etag: part.etag });
      } catch {
        return json({ error: "That upload isn't open any more. Start again." }, 404);
      }
    }
    case "finish": {
      if (slot.state === "done" && slot.size) return json({ ok: true, size: slot.size }); // the answer got lost: the same one again
      if (!slotAllows(slot, "part", now) || !slot.uploadId || !slot.key || !slot.size) return gone();
      const b = await readJson(req);
      const parts = b && b !== "too-big" && Array.isArray(b.parts) ? (b.parts as { part: unknown; etag: unknown }[]) : null;
      if (!parts || parts.length !== partsFor(slot.size)) return json({ error: "parts, please." }, 400);
      try {
        const obj = await R.resumeMultipartUpload(slot.key, slot.uploadId)
          .complete(parts.map((p) => ({ partNumber: Number(p.part), etag: String(p.etag) })));
        if (obj.size !== slot.size || obj.size > MAX_FILE) {
          await R.delete(slot.key);
          await writeSlot(R, token, { car: slot.car, exp: slot.exp, state: "open" }, slot);
          return json({ error: "The upload didn't arrive whole. Try again." }, 400);
        }
      } catch {
        // put together by an earlier try whose answer got lost? Otherwise the page tries again, then gives it up (abort)
        if ((await R.head(slot.key))?.size !== slot.size) return json({ error: "The upload couldn't be put together. Try again." }, 409);
      }
      await writeSlot(R, token, { car: slot.car, exp: slot.exp, state: "done", key: slot.key, size: slot.size });
      return json({ ok: true, size: slot.size });
    }
    case "abort": {
      if (slot.state === "uploading" && slot.key) {
        // the slot may be used again while it hasn't expired
        if (!(await writeSlot(R, token, { car: slot.car, exp: slot.exp, state: "open" }, slot))) return json({ ok: true });
        if (slot.uploadId) await R.resumeMultipartUpload(slot.key, slot.uploadId).abort().catch(() => {});
        await R.delete(slot.key); // one that arrived but wasn't marked done
      }
      return json({ ok: true });
    }
  }
  return json({ error: "Not found." }, 404);
}

/** GET /send-to-car/<token>: the phone's upload page. Nothing from the request is written into it. */
export async function page(env: Env, req: Request, url: URL, now: number): Promise<Response> {
  if (req.method !== "GET" && req.method !== "HEAD") return json({ error: "GET" }, 405);
  const m = /^\/send-to-car\/([^/]+)$/.exec(url.pathname);
  const token = m?.[1] ?? "";
  const slot = env.RELEASES && TOKEN.test(token) ? await readSlot(env.RELEASES, token) : null;
  // an upload that was started and never finished can be started over from the same link
  const again = slot?.state === "uploading" && now < slot.exp;
  const ok = again || slotAllows(slot, "start", now);
  const nonce = newToken();
  const headers = plainHeaders({
    "Content-Type": "text/html; charset=utf-8",
    "Content-Security-Policy": `default-src 'none'; style-src 'unsafe-inline'; script-src 'nonce-${nonce}'; connect-src 'self'; img-src 'none'; form-action 'none'; frame-ancestors 'none'; base-uri 'none'`,
    "X-Frame-Options": "DENY",
  });
  return new Response(req.method === "HEAD" ? null : uploadPage(ok, nonce, again), { status: ok ? 200 : (slot ? 410 : 404), headers });
}

/** Pure: the upload page. [open]: the link takes an upload; otherwise it only says to ask the car for a new one.
 * [again]: an earlier upload with this link didn't finish; sending replaces it. */
export function uploadPage(open: boolean, nonce: string, again = false): string {
  const body = open
    ? `<p>Pick one file (up to 200 MB). It goes to your car's Downloads, and is deleted here once the car has it (or after a day).</p>
<input id="f" type="file"><button id="go" disabled>Send</button>
<div class="bar"><i id="bar"></i></div><p id="msg" role="status">${again ? "An upload with this link was started and didn't finish. Sending a file now replaces it." : ""}</p>`
    : `<p>This link has expired or was already used. On the car, open <b>Send to car</b> again for a new one.</p>`;
  const script = open ? `<script nonce="${nonce}">
(function(){
var MAX=${MAX_FILE},SINGLE=${SINGLE_MAX},PART=${PART},again=${again};
var base='/api/car/send/up/'+location.pathname.split('/').pop();
var f=document.getElementById('f'),go=document.getElementById('go'),bar=document.getElementById('bar'),msg=document.getElementById('msg');
function say(t){msg.textContent=t;}
f.onchange=function(){var x=f.files[0];go.disabled=!x;say(x&&x.size>MAX?'That file is over 200 MB.':'');if(x&&x.size>MAX)go.disabled=true;};
function xhr(method,url,body,type,headers,done,prog){var r=new XMLHttpRequest();r.open(method,url);if(type)r.setRequestHeader('Content-Type',type);
for(var h in headers)r.setRequestHeader(h,headers[h]);r.upload.onprogress=function(e){if(prog&&e.lengthComputable)prog(e.loaded);};
var quiet;function awake(){clearTimeout(quiet);quiet=setTimeout(function(){r.abort();},60000);}
r.upload.addEventListener('progress',awake);r.onloadend=function(){clearTimeout(quiet);};awake();
r.onabort=function(){done('The connection stalled. Try again.',{});};
r.onload=function(){var j={};try{j=JSON.parse(r.responseText);}catch(e){}done(r.status>=200&&r.status<300?null:(j.error||('Failed ('+r.status+')')),j,r.status);};
r.onerror=function(){done('No connection. Try again.',{});};r.send(body);}
function show(n,total){bar.style.width=Math.round(100*n/total)+'%';say('Sending… '+Math.round(100*n/total)+' %');}
function post(step,body,done){xhr('POST',base+'/'+step,body,'application/json',{},done);}
// up to 4 tries, a little later each time; an expired link or a refused file is final
function tries(run,done){(function go(n){run(function(e,j,s){if(e&&n<4&&[400,410,413].indexOf(s)<0){setTimeout(function(){go(n+1);},2000*n);return;}done(e,j);});})(1);}
function fin(err){again=again||!!err;go.disabled=false;f.disabled=false;say(err||'Sent. It shows on the car in a moment.');if(!err){go.disabled=true;f.disabled=true;}}
go.onclick=function(){var x=f.files[0];if(!x||x.size>MAX||x.size<=0)return;go.disabled=true;f.disabled=true;
// give up what an earlier try left half done first: the link takes one file
if(again){say('Sending…');post('abort','{}',function(e){if(e)return fin(e);again=false;send(x);});}else send(x);};
function send(x){
if(x.size<=SINGLE){xhr('POST',base,x,'application/octet-stream',{'X-File-Name':encodeURIComponent(x.name)},function(e){fin(e);},function(n){show(n,x.size);});return;}
xhr('POST',base+'/start',JSON.stringify({name:x.name,size:x.size}),'application/json',{},function(e,j){if(e)return fin(e);
var parts=[],n=Math.ceil(x.size/PART);(function next(i){if(i>n){tries(function(d){post('finish',JSON.stringify({parts:parts}),d);},function(e){fin(e);});return;}
tries(function(d){xhr('PUT',base+'/part?n='+i,x.slice((i-1)*PART,Math.min(i*PART,x.size)),'application/octet-stream',{},d,function(b){show((i-1)*PART+b,x.size);});},
function(e,r){if(e)return fin(e);parts.push({part:i,etag:r.etag});next(i+1);});})(1);});}
})();
</script>` : "";
  return `<!doctype html><html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<meta name="robots" content="noindex"><title>Send to car</title><style>
body{font:17px/1.45 system-ui,sans-serif;margin:0;padding:24px 16px;background:#f4f1ea;color:#1d2b33}
@media (prefers-color-scheme:dark){body{background:#0f1a20;color:#e8eef0}.bar{background:#24343c}}
main{max-width:520px;margin:0 auto}h1{font-size:26px;margin:0 0 12px}input,button{font:inherit;display:block;width:100%;margin:12px 0;box-sizing:border-box}
button{padding:14px;border:0;border-radius:999px;background:#127c8a;color:#fff;font-weight:700}button:disabled{opacity:.45}
.bar{height:10px;border-radius:5px;background:#ddd;overflow:hidden}.bar i{display:block;height:100%;width:0;background:#127c8a}
</style></head><body><main><h1>Send to car</h1>${body}</main>${script}</body></html>`;
}
