// oceanlive.org: the static site plus tiny proxies for the mailing list and the public roadmap, the
// community notes pages and the APK downloads.
//
// wrangler.jsonc runs this script first only for /api/*, /community*, /downloads/* and the old Nova page paths; every other path is served straight from
// public/ by the assets binding. The mailing list itself lives in the mail Worker (ocean-live-mail,
// bound as MAIL): this script only forwards its three public endpoints to it, so the pages can call
// them same-origin and the site's CSP (connect-src 'self') stays as it is.
//
//   POST /api/list/subscribe     {email, lang, website}  -> {ok:true} or {error:"..."}
//   POST /api/list/confirm       {token}
//   POST /api/list/unsubscribe   {token}, or RFC 8058 one-click (?t=<token>, List-Unsubscribe=One-Click)
//   GET  /api/list/unsubscribe?t=<token>  -> 303 to the unsubscribe page (a GET never unsubscribes)
//   GET  /api/roadmap            -> the public roadmap, from the Ocean Live server (ocean-live-ask,
//                                   bound as ASK, path /roadmap): {items:[{id,title,description,status,votes}]}
//   anything else under /api/    -> 404 JSON
//   GET  /community              -> public/community.html with the approved owner notes listed (from the
//                                   Ocean Live server, ASK binding, path /knowledge); the page's own
//                                   fallback text when the server can't be reached
//   GET  /community/<id>         -> public/community/note.html filled in for that note; 404 page if none
//   GET  /downloads/OceanLive-Android.apk, /downloads/OceanLive-Wear.apk, /downloads/latest.json
//                                -> the APK downloads, from R2 (bucket ocean-live-downloads, bound as DOWNLOADS);
//                                   the same under /downloads/preview/ (unlisted); anything else there is a 404
//   GET  /downloads/nova/OceanLive-Nova.apk, /downloads/nova/latest.json
//                                -> the Driftwood launcher for AI boxes and Pulse units, the same way (channel
//                                   nova; the channel, path and file name keep their old names on purpose)
//   POST /api/nova/report        -> the Driftwood report form (src/report.js): stored privately in R2 under
//                                   private/ (never served), emailed to the secret REPORT_TO. The path keeps
//                                   its old name on purpose: the form and any app that posts to it use it.
//   GET  /latest                 -> 302 to the newest public Driftwood APK for the car (latestApk)
//   GET  /nova-launcher, /nova-guide, /nova/report (and /nova, .html and trailing-slash forms)
//                                -> 301 to the renamed pages /driftwood, /driftwood-guide, /driftwood/report
//                                   (Nova is now Driftwood; brand/driftwood.md). The query string is kept.
//   (no cron)                    -> Driftwood reports are deleted after a year, and ended rate-limit counters,
//                                   by the ReportLimits Durable Object's daily alarm (src/report-limits.js).
//                                   The first request an isolate handles wakes that object once, so its
//                                   alarm is set after a deploy even before anyone sends a report.
//
// Plain JS, no dependencies. Tested by tools/worker.test.mjs and tools/report.test.mjs (node --test).

import { REPORT_PATH, PRIVATE_PREFIX, handleReport, readCapped, wakeReportLimits } from "./report.js";
// The Driftwood report form's rate limits (a Durable Object, binding REPORT_LIMITS in wrangler.jsonc).
export { ReportLimits } from "./report-limits.js";

const PUBLIC = new Set(["/api/list/subscribe", "/api/list/confirm", "/api/list/unsubscribe"]);
const MAX_BODY = 16 * 1024;
const UNAVAILABLE = "The mailing list isn't available right now. Try again later."; // the requests are a few hundred bytes

const API_HEADERS = {
  "Cache-Control": "no-store",
  "X-Content-Type-Options": "nosniff",
  "X-Robots-Tag": "noindex, nofollow",
  "Referrer-Policy": "no-referrer",
};

function json(data, status, extra = {}) {
  return new Response(JSON.stringify(data), {
    status,
    headers: { ...API_HEADERS, "Content-Type": "application/json; charset=utf-8", ...extra },
  });
}

// How long another server may take: these pages and forms have an answer for when it can't be reached.
const ASK_MS = 5000;
const MAIL_MS = 15000;
// Runs one call to another server, and gives up (throws) after `ms`. `run` gets a signal that ends the call.
async function within(ms, run) {
  const stop = new AbortController();
  let timer;
  const late = new Promise((_, no) => {
    timer = setTimeout(() => {
      no(new Error(`no answer in ${ms} ms`));
      stop.abort();
    }, ms);
  });
  try {
    return await Promise.race([run(stop.signal), late]);
  } finally {
    clearTimeout(timer);
  }
}

// An answer kept in Cloudflare's cache: fresh for `freshMs`, then fetched again, and for up to a day the last
// good one is used when that fails. load() returns the data, or null when it can't be had. Pages stay up through
// a short outage, and a burst of visitors is one call to the server, not one each.
const KEEP_S = 24 * 3600;
async function kept(ctx, name, freshMs, load) {
  const cache = typeof caches === "undefined" ? null : caches.default;
  const key = `https://oceanlive.org/__kept/${name}`;
  let old = null;
  if (cache) {
    try {
      const hit = await cache.match(key);
      if (hit) old = await hit.json();
    } catch { /* as if nothing was kept */ }
    if (old && Date.now() - old.at < freshMs) return old.data;
  }
  const data = await load();
  if (data === null) return old ? old.data : null;
  if (cache) {
    const put = cache
      .put(key, new Response(JSON.stringify({ at: Date.now(), data }), { headers: { "Content-Type": "application/json", "Cache-Control": `public, max-age=${KEEP_S}` } }))
      .catch(() => {});
    if (ctx && typeof ctx.waitUntil === "function") ctx.waitUntil(put);
    else await put;
  }
  return data;
}

async function proxy(request, env, url) {
  if (request.method === "GET" && url.pathname === "/api/list/unsubscribe") {
    // Someone opened the List-Unsubscribe link in a browser: show the page with the button. The
    // token moves to the fragment, so it stays out of the page's logs and referrers.
    const t = url.searchParams.get("t") || "";
    const to = new URL("/list/unsubscribe", url.origin);
    if (/^[A-Za-z0-9_-]{1,200}$/.test(t)) to.hash = "t=" + t;
    return new Response(null, { status: 303, headers: { ...API_HEADERS, Location: to.toString() } });
  }
  if (request.method !== "POST") return json({ error: "Method not allowed." }, 405, { Allow: "POST" });
  const length = Number(request.headers.get("Content-Length") || 0);
  if (length > MAX_BODY) return json({ error: "Request too large." }, 413);
  if (!env.MAIL) return json({ error: UNAVAILABLE }, 503);

  // Forward as is (method, query, body and headers, including CF-Connecting-IP for the mail
  // Worker's rate limits), minus the visitor's cookies and credentials: the list needs none.
  // Read only up to the limit: without a Content-Length the size isn't known before.
  const body = await readCapped(request, MAX_BODY);
  if (!body) return json({ error: "Request too large." }, 413);
  const headers = new Headers(request.headers);
  headers.delete("Cookie");
  headers.delete("Authorization");
  headers.delete("Content-Length");
  let res;
  try {
    res = await within(MAIL_MS, (signal) => env.MAIL.fetch(new Request(url.toString(), { method: "POST", headers, body, signal })));
  } catch {
    return json({ error: UNAVAILABLE }, 503);
  }
  // The list's public endpoints never answer 401 or 404. Those come from a mail Worker without the list
  // code (the old one answers "Signed out."), so visitors get the plain "not available" message instead.
  if (res.status === 401 || res.status === 404) return json({ error: UNAVAILABLE }, 503);
  const out = new Response(res.body, res);
  for (const [k, v] of Object.entries(API_HEADERS)) if (!out.headers.has(k)) out.headers.set(k, v);
  out.headers.delete("Set-Cookie");
  return out;
}

// The roadmap: read-only. Only the fields the page shows are passed on, so nothing else the
// server might add reaches the page. Voting is on account.oceanlive.org, never here.
const ROADMAP = "/api/roadmap";
const ROADMAP_UNAVAILABLE = "The roadmap isn't available right now. Try again later.";
const ROADMAP_STATUSES = new Set(["planned", "in_progress", "done"]);
const MAX_ROADMAP = 512 * 1024;
const text = (v, max) => (typeof v === "string" ? v.slice(0, max) : "");

// A fresh request: no cookies, credentials, query or body from the visitor, only their IP for rate limits.
function askHeaders(request) {
  const headers = new Headers({ Accept: "application/json" });
  const ip = request.headers.get("CF-Connecting-IP");
  if (ip) headers.set("CF-Connecting-IP", ip);
  return headers;
}

async function fetchRoadmap(env, headers) {
  let data;
  try {
    data = await within(ASK_MS, async (signal) => {
      const res = await env.ASK.fetch(new Request("https://api.oceanlive.org/roadmap", { method: "GET", headers, signal }));
      if (!res.ok) return null;
      const raw = await res.text();
      return raw.length > MAX_ROADMAP ? null : JSON.parse(raw);
    });
  } catch {
    return null;
  }
  if (!data || !Array.isArray(data.items)) return null;
  return data.items
    .filter((i) => i && typeof i === "object" && ROADMAP_STATUSES.has(i.status) && typeof i.title === "string" && i.title.trim())
    .slice(0, 500)
    .map((i) => ({
      id: typeof i.id === "number" || typeof i.id === "string" ? i.id : null,
      title: text(i.title, 200),
      description: text(i.description, 2000),
      status: i.status,
      votes: Number.isFinite(Number(i.votes)) ? Math.max(0, Math.floor(Number(i.votes))) : 0,
    }));
}

async function roadmap(request, env, ctx) {
  if (request.method !== "GET" && request.method !== "HEAD") return json({ error: "Method not allowed." }, 405, { Allow: "GET, HEAD" });
  if (!env.ASK) return json({ error: ROADMAP_UNAVAILABLE }, 503);
  const items = await kept(ctx, "roadmap", 60 * 1000, () => fetchRoadmap(env, askHeaders(request)));
  if (!items) return json({ error: ROADMAP_UNAVAILABLE }, 503);
  const res = json({ items }, 200, { "Cache-Control": "public, max-age=60" });
  return request.method === "HEAD" ? new Response(null, { status: 200, headers: res.headers }) : res;
}

// ── Community notes: approved on admin.oceanlive.org, read-only here ──
const NOTE_KINDS = { fault_code: "Fault code", fix_tip: "Fix or tip", car_fact: "Car fact" };
// Characters. The server's own most is 500 notes of 4,200 each (ask-proxy/src/knowledge.ts), a bit more as JSON.
const MAX_NOTES = 8 * 1024 * 1024;
const esc = (s) => String(s).replace(/&/g, "&amp;").replace(/</g, "&lt;").replace(/>/g, "&gt;").replace(/"/g, "&quot;");
const day = (v) => (typeof v === "string" && /^\d{4}-\d{2}-\d{2}/.test(v) ? v.slice(0, 10) : "");

/** The approved notes from the Ocean Live server, cleaned to the fields the pages show; null when unavailable. */
async function fetchNotes(request, env, ctx) {
  if (!env.ASK) return null;
  return kept(ctx, "notes", 300 * 1000, async () => {
    let data;
    try {
      data = await within(ASK_MS, async (signal) => {
        const res = await env.ASK.fetch(new Request("https://api.oceanlive.org/knowledge", { method: "GET", headers: askHeaders(request), signal }));
        if (!res.ok) return null;
        const raw = await res.text();
        if (raw.length > MAX_NOTES) {
          console.error(`community notes: the server's answer is ${raw.length} characters, over MAX_NOTES`);
          return null;
        }
        return JSON.parse(raw);
      });
    } catch {
      return null;
    }
    if (!data || !Array.isArray(data.items)) return null;
    return data.items
      .filter((i) => i && typeof i === "object" && Number.isSafeInteger(i.id) && i.id > 0 && NOTE_KINDS[i.kind] && typeof i.title === "string" && i.title.trim())
      .slice(0, 500)
      .map((i) => ({
        id: i.id,
        kind: i.kind,
        title: text(i.title, 200).trim(),
        body: text(i.body, 4000),
        code: typeof i.code === "string" && /^[PCBU][0-9A-F]{4}([0-9A-F]{2})?$/.test(i.code) ? i.code : "",
        created: day(i.created),
        updated: day(i.updated),
      }));
  });
}

const label = (n) => `${NOTE_KINDS[n.kind]}${n.code ? ` ${n.code}` : ""}`;
const paragraphs = (body) =>
  body
    .split(/\n{2,}/)
    .map((p) => p.trim())
    .filter(Boolean)
    .map((p) => `<p>${esc(p).replace(/\n/g, "<br>")}</p>`)
    .join("\n");
// Replaces the text between <!--name--> and <!--/name--> (markers kept out of the result).
const fill = (html, name, inner) => {
  const a = html.indexOf(`<!--${name}-->`), b = html.indexOf(`<!--/${name}-->`);
  return a < 0 || b < a ? html : html.slice(0, a) + inner + html.slice(b + `<!--/${name}-->`.length);
};
const tokens = (html, map) => html.replace(/__NOTE_([A-Z]+)__/g, (m, k) => (k in map ? map[k] : m));

// public/_headers isn't applied to what this script returns, so the pages it fills carry the "/*" block's
// headers themselves. tools/worker.test.mjs checks they match _headers.
const PAGE_HEADERS = {
  "Content-Security-Policy":
    "default-src 'self'; script-src 'self' 'wasm-unsafe-eval' 'sha256-pwxGLHz2ww9Fb1OMpo72qpIrr+gd9A5qJ4erId6yMj8='; style-src 'self'; font-src 'self'; img-src 'self'; manifest-src 'self'; connect-src 'self'; worker-src 'none'; frame-ancestors 'none'; base-uri 'self'; form-action 'none'; object-src 'none'; upgrade-insecure-requests",
  "X-Content-Type-Options": "nosniff",
  "Referrer-Policy": "strict-origin-when-cross-origin",
  "Permissions-Policy":
    "accelerometer=(self), camera=(), geolocation=(), gyroscope=(self), magnetometer=(), microphone=(), payment=(), usb=(), interest-cohort=(), browsing-topics=()",
  "Strict-Transport-Security": "max-age=31536000; includeSubDomains",
  "X-Frame-Options": "DENY",
  "Cross-Origin-Opener-Policy": "same-origin",
};

function htmlResponse(body, status, cache) {
  return new Response(body, {
    status,
    headers: { ...PAGE_HEADERS, "Content-Type": "text/html; charset=utf-8", "Cache-Control": cache },
  });
}

async function asset(env, url, path) {
  return env.ASSETS.fetch(new Request(new URL(path, url.origin).toString(), { method: "GET" }));
}

async function notFound(env, url) {
  const res = await asset(env, url, "/404");
  return htmlResponse(await res.text(), 404, "no-store");
}

async function community(request, env, url, ctx) {
  if (request.method !== "GET" && request.method !== "HEAD") {
    return new Response("Method not allowed.", { status: 405, headers: { Allow: "GET, HEAD" } });
  }
  const head = request.method === "HEAD";
  const p = url.pathname.replace(/\/+$/, "") || "/";
  if (p === "/community.html") return new Response(null, { status: 301, headers: { Location: "/community", "Cache-Control": "public, max-age=3600" } });
  if (p === "/community") {
    const shell = await (await asset(env, url, "/community")).text();
    const notes = await fetchNotes(request, env, ctx);
    if (!notes) return htmlResponse(head ? null : shell, 200, "no-store");
    const list = notes.length
      ? `<ul class="index-list">\n${notes.map((n) => `      <li><a href="/community/${n.id}"><strong>${esc(label(n))}</strong>: ${esc(n.title)}</a></li>`).join("\n")}\n    </ul>`
      : `<p>No notes yet. The first ones appear here once they're approved.</p>`;
    const html = fill(shell, "notes", `<p>${notes.length} note${notes.length === 1 ? "" : "s"}, newest first.</p>\n    ${list}`);
    return htmlResponse(head ? null : html, 200, "public, max-age=300");
  }
  const m = p.match(/^\/community\/([1-9]\d{0,14})$/);
  if (!m) return notFound(env, url);
  const notes = await fetchNotes(request, env, ctx);
  if (!notes) {
    // The list page's own text says the notes aren't available right now; the note may well exist.
    const res = htmlResponse(head ? null : await (await asset(env, url, "/community")).text(), 503, "no-store");
    res.headers.set("Retry-After", "60");
    return res;
  }
  const note = notes.find((n) => n.id === Number(m[1]));
  if (!note) return notFound(env, url);
  const shell = await (await asset(env, url, "/community/note")).text();
  const description = note.body.replace(/\s+/g, " ").trim();
  const dates = note.updated && note.updated !== note.created ? `Added ${note.created}, updated ${note.updated}.` : note.created ? `Added ${note.created}.` : "";
  // Tokens first, so text inside the note is never read as a token.
  let html = tokens(shell, {
    TITLE: esc(note.title),
    KIND: esc(label(note)),
    ID: String(note.id),
    DESCRIPTION: esc(description.length > 155 ? `${description.slice(0, 154).trimEnd()}…` : description || note.title),
  });
  html = fill(html, "note", `${paragraphs(note.body)}\n    ${dates ? `<p class="file-meta">${esc(dates)}</p>` : ""}`);
  return htmlResponse(head ? null : html, 200, "public, max-age=300");
}

// ── APK downloads: /downloads/ (stable, the one the pages use) and /downloads/preview/ (unlisted) ──
// The files are in R2. tools/downloads.mjs uploads every build to its own objects, then writes
// <channel>/latest.json last: the public latest.json plus, per file, "object", the R2 key its fixed URL
// serves. So one write switches both files and the version and SHA-256 the pages show, all at once.
// A channel with no latest.json in R2 yet is served from public/ (env.ASSETS), as before R2.
const DOWNLOAD = /^\/downloads\/(?:(preview|nova)\/)?(OceanLive-Android\.apk|OceanLive-Wear\.apk|OceanLive-Nova\.apk|latest\.json)$/;
const DOWNLOAD_KEYS = { "OceanLive-Android.apk": "android", "OceanLive-Wear.apk": "wear", "OceanLive-Nova.apk": "nova" };
// Which APKs each channel has: the phone and watch apps in stable and preview, the launcher in nova.
const CHANNEL_APKS = {
  stable: ["OceanLive-Android.apk", "OceanLive-Wear.apk"],
  preview: ["OceanLive-Android.apk", "OceanLive-Wear.apk"],
  nova: ["OceanLive-Nova.apk"],
};
// The only objects ever served: one build's folder in the same channel, and the requested file.
// tools/downloads-lib.mjs writes keys of exactly this form.
const DOWNLOAD_OBJECT = /^(stable|preview|nova)\/b\d{1,9}-[0-9a-f]{7,8}\/(OceanLive-(?:Android|Wear|Nova)\.apk)$/;
// The same bucket holds private data under private/ (the Nova reports, src/report.js). The patterns above
// can't name such a key; this is the second lock: every key read for a download passes through it.
export const servableDownloadKey = (key) =>
  typeof key === "string" && !key.startsWith(PRIVATE_PREFIX) && (DOWNLOAD_OBJECT.test(key) || /^(stable|preview|nova)\/latest\.json$/.test(key));
const APK_TYPE = "application/vnd.android.package-archive";
const MAX_LATEST = 64 * 1024;
const DOWNLOAD_UNAVAILABLE = "This download isn't available right now. Try again later.";

// No-cache everywhere: the APK names never change, so a cached copy could be an older build than the
// version and SHA-256 that latest.json and the pages show. Revalidating by ETag is cheap.
function downloadHeaders(channel, extra) {
  const headers = new Headers({ ...PAGE_HEADERS, "Cache-Control": "no-cache", ...extra });
  if (channel === "preview") headers.set("X-Robots-Tag", "noindex");
  return headers;
}

function downloadUnavailable(channel) {
  return new Response(DOWNLOAD_UNAVAILABLE, {
    status: 503,
    headers: downloadHeaders(channel, { "Content-Type": "text/plain; charset=utf-8", "Cache-Control": "no-store", "Retry-After": "60" }),
  });
}

// If-None-Match compares weakly (W/"x" matches "x"), If-Match strongly. Both take a list, or "*".
function etagListHas(header, etag, weak) {
  return header.split(",").some((t) => {
    t = t.trim();
    return t === "*" || t === etag || (weak && t.replace(/^W\//, "") === etag);
  });
}

// One "bytes=" range: {offset, length}, "unsatisfiable", or null to send the whole file (no Range, several
// ranges or a malformed one, which a server may ignore).
function parseRange(header, size) {
  const m = header ? /^bytes=(\d*)-(\d*)$/.exec(header.trim()) : null;
  if (!m || (m[1] === "" && m[2] === "")) return null;
  if (m[1] === "") {
    const n = Number(m[2]);
    if (n === 0) return "unsatisfiable";
    const length = Math.min(n, size);
    return { offset: size - length, length };
  }
  const start = Number(m[1]);
  const end = m[2] === "" ? Infinity : Number(m[2]);
  if (end < start) return null;
  if (start >= size) return "unsatisfiable";
  return { offset: start, length: Math.min(end, size - 1) - start + 1 };
}

// A channel R2 doesn't have yet: whatever public/downloads/ was deployed with, given the headers
// public/_headers used to give it. Anything else from the assets (their 404 page) passes through.
async function downloadFromAssets(request, env, channel, file) {
  const res = await env.ASSETS.fetch(request);
  if (res.status !== 200 && res.status !== 304) return res;
  const out = new Response(res.body, res);
  const set = file === "latest.json"
    ? { "Content-Type": "application/json", "Cache-Control": "no-cache" }
    : { "Content-Type": APK_TYPE, "Content-Disposition": "attachment", "Cache-Control": "no-cache" };
  for (const [k, v] of Object.entries(set)) out.headers.set(k, v);
  out.headers.set("X-Content-Type-Options", "nosniff");
  if (channel === "preview") out.headers.set("X-Robots-Tag", "noindex");
  return out;
}

async function download(request, env, url) {
  const m = DOWNLOAD.exec(url.pathname);
  if (!m) return notFound(env, url);
  const head = request.method === "HEAD";
  if (!head && request.method !== "GET") return new Response("Method not allowed.", { status: 405, headers: { Allow: "GET, HEAD" } });
  const channel = m[1] || "stable";
  const file = m[2];
  if (file !== "latest.json" && !CHANNEL_APKS[channel].includes(file)) return notFound(env, url);
  if (!env.DOWNLOADS) return downloadFromAssets(request, env, channel, file);
  let latest, raw;
  if (!servableDownloadKey(`${channel}/latest.json`)) return notFound(env, url);
  try {
    latest = await env.DOWNLOADS.get(`${channel}/latest.json`);
    if (latest && latest.size <= MAX_LATEST) raw = await latest.text();
    else if (latest && latest.body) await latest.body.cancel();
  } catch {
    return downloadUnavailable(channel);
  }
  if (!latest) return downloadFromAssets(request, env, channel, file);
  if (raw === undefined) return downloadUnavailable(channel);

  if (file === "latest.json") {
    const headers = downloadHeaders(channel, { "Content-Type": "application/json; charset=utf-8", ETag: latest.httpEtag });
    const inm = request.headers.get("If-None-Match");
    if (inm && etagListHas(inm, latest.httpEtag, true)) return new Response(null, { status: 304, headers });
    return new Response(head ? null : raw, { status: 200, headers });
  }

  // The APK: only the object latest.json names for this file, and only one of the expected form.
  let info;
  try {
    info = JSON.parse(raw);
  } catch {
    return downloadUnavailable(channel);
  }
  const f = info && typeof info.files === "object" && info.files ? info.files[DOWNLOAD_KEYS[file]] : null;
  const o = f && typeof f.object === "string" ? DOWNLOAD_OBJECT.exec(f.object) : null;
  if (!o || o[1] !== channel || o[2] !== file || !Number.isSafeInteger(f.size) || f.size <= 0) return downloadUnavailable(channel);
  const name = typeof f.name === "string" && /^[\w.-]{1,100}\.apk$/.test(f.name) ? f.name : file;
  return downloadApk(request, env.DOWNLOADS, channel, f.object, f.size, name, head);
}

async function downloadApk(request, bucket, channel, key, size, name, head) {
  if (!servableDownloadKey(key)) return downloadUnavailable(channel);
  const fixed = { "Content-Type": APK_TYPE, "Content-Disposition": `attachment; filename="${name}"`, "Accept-Ranges": "bytes" };
  const ifMatch = request.headers.get("If-Match");
  const ifNoneMatch = request.headers.get("If-None-Match");
  let range = head ? null : parseRange(request.headers.get("Range"), size);
  try {
    // HEAD, conditional and range requests look at the object first; a plain GET streams it straight away.
    let meta = null;
    if (head || ifMatch || ifNoneMatch || range) {
      meta = await bucket.head(key);
      // The size latest.json gives must be the object's: a mismatch is never served.
      if (!meta || meta.size !== size) return downloadUnavailable(channel);
      const headers = downloadHeaders(channel, { ...fixed, ETag: meta.httpEtag });
      if (ifMatch && !etagListHas(ifMatch, meta.httpEtag, false)) return new Response(null, { status: 412, headers });
      if (ifNoneMatch && etagListHas(ifNoneMatch, meta.httpEtag, true)) return new Response(null, { status: 304, headers });
      // Resuming a download of another build gets the whole new file, never a mix of two builds.
      const ifRange = request.headers.get("If-Range");
      if (range && ifRange && ifRange.trim() !== meta.httpEtag) range = null;
      if (range === "unsatisfiable") {
        headers.set("Content-Range", `bytes */${size}`);
        return new Response(null, { status: 416, headers });
      }
      if (head) {
        headers.set("Content-Length", String(size));
        return new Response(null, { status: 200, headers });
      }
    }
    const obj = await bucket.get(key, range ? { range: { offset: range.offset, length: range.length } } : {});
    if (!obj || !obj.body || obj.size !== size || (meta && obj.etag !== meta.etag)) {
      if (obj && obj.body) await obj.body.cancel();
      return downloadUnavailable(channel);
    }
    const headers = downloadHeaders(channel, { ...fixed, ETag: obj.httpEtag });
    if (!range) {
      headers.set("Content-Length", String(size));
      return new Response(obj.body, { status: 200, headers });
    }
    headers.set("Content-Range", `bytes ${range.offset}-${range.offset + range.length - 1}/${size}`);
    headers.set("Content-Length", String(range.length));
    return new Response(obj.body, { status: 206, headers });
  } catch {
    return downloadUnavailable(channel);
  }
}

// Nova is now Driftwood: the renamed pages' old paths, each with the new one it moved to. Old links, bookmarks
// and the QR codes printed before the rename keep working. wrangler.jsonc sends these paths to this script.
export const RENAMED = new Map([
  ["/nova", "/driftwood"],
  ["/nova-launcher", "/driftwood"],
  ["/nova-guide", "/driftwood-guide"],
  ["/nova/report", "/driftwood/report"],
]);

// The page an old path moved to (with .html, index.html or a trailing slash too), or null.
export function renamedPage(pathname) {
  const p = pathname.replace(/(?:\/index)?\.html$/, "").replace(/\/+$/, "") || "/";
  return RENAMED.get(p) || null;
}

function redirectRenamed(url, to) {
  // Browsers keep the #fragment across a redirect by themselves.
  const target = new URL(to + url.search, url.origin);
  return new Response(null, { status: 301, headers: { Location: target.toString(), "Cache-Control": "public, max-age=86400" } });
}

// Private preview (only the preview Worker in wrangler.preview.jsonc has the PREVIEW var and the PREVIEW_KEY
// secret; the live site has neither, so this does nothing there). Opening any page with ?key=<PREVIEW_KEY>
// once sets a cookie holding the key's SHA-256; without that cookie every request gets a plain "private
// preview" page. A preview whose key was never set, or was removed, stays locked for everyone.
async function sha256Hex(text) {
  const d = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(text));
  return [...new Uint8Array(d)].map((b) => b.toString(16).padStart(2, "0")).join("");
}
export async function previewGate(request, env) {
  const key = env.PREVIEW_KEY;
  if (!key && env.PREVIEW !== "true") return null;
  const noindex = { "X-Robots-Tag": "noindex, nofollow", "Cache-Control": "no-store" };
  const locked = () => new Response("Private preview.", { status: 401, headers: { ...noindex, "Content-Type": "text/plain; charset=utf-8" } });
  if (!key) return locked();
  const url = new URL(request.url);
  const want = await sha256Hex(key);
  const cookies = (request.headers.get("Cookie") || "").split(/;\s*/);
  if (cookies.includes(`dw_preview=${want}`)) return null;
  const given = url.searchParams.get("key");
  if (given && (await sha256Hex(given)) === want) {
    url.searchParams.delete("key");
    return new Response(null, { status: 302, headers: { ...noindex, Location: url.toString(),
      "Set-Cookie": `dw_preview=${want}; Path=/; Max-Age=2592000; HttpOnly; Secure; SameSite=Lax` } });
  }
  return locked();
}

// The live Worker's workers.dev address is outside oceanlive.org's bot protection. It is only there for scripts
// that fetch the downloads (tools/downloads.mjs), so that is all it answers: no forms, no pages from this script.
const onlyDownloads = (request, env, url) =>
  url.hostname.endsWith(".workers.dev") && !env.PREVIEW_KEY &&
  !((request.method === "GET" || request.method === "HEAD") && url.pathname.startsWith("/downloads/"));

// oceanlive.org/latest: the newest public Driftwood APK for the car (target app-icc-public), always the current one.
export const LATEST_PATHS = new Set(["/latest", "/latest.apk", "/driftwood/latest"]);
const UPDATES = "https://hardware.oceanlive.org/api/updates?target=app-icc-public";
export async function latestApk(fetcher = fetch, ctx = undefined) {
  const fail = (msg) => new Response(msg, { status: 503, headers: { "Content-Type": "text/plain; charset=utf-8", "Cache-Control": "no-store" } });
  // The last good answer is used while the update server can't be reached or read: this address is what Driftwood
  // Setup falls back to when it can't. "" means the server answered that no build is out.
  const file = await kept(ctx, "latest-icc-public", 60 * 1000, async () => {
    try {
      const info = await within(ASK_MS, async (signal) => {
        const r = await fetcher(UPDATES, { headers: { Accept: "application/json" }, cf: { cacheTtl: 60 }, signal });
        return r.ok ? r.json() : null;
      });
      if (!info || typeof info !== "object") return null;
      const url = info.update && info.update.url;
      return typeof url === "string" && /^\/api\/updates\/file\/\d+$/.test(url) ? url : "";
    } catch {
      return null;
    }
  });
  if (file === null) return fail("The download server didn't answer. Try again in a minute.");
  if (!file) return fail("No public build is out right now.");
  return new Response(null, { status: 302, headers: { Location: "https://hardware.oceanlive.org" + file, "Cache-Control": "public, max-age=60" } });
}

// Whether this isolate has woken the ReportLimits object yet (see wakeReportLimits in src/report.js).
let limitsWoken = false;

export default {
  async fetch(request, env, ctx) {
    const locked = await previewGate(request, env);
    if (locked) return locked;
    const url = new URL(request.url);
    if (onlyDownloads(request, env, url)) return new Response("Not found. This is on https://oceanlive.org", { status: 404, headers: { ...API_HEADERS, "Content-Type": "text/plain; charset=utf-8" } });
    if (!limitsWoken && env && env.REPORT_LIMITS && ctx && typeof ctx.waitUntil === "function") {
      limitsWoken = true;
      ctx.waitUntil(wakeReportLimits(env));
    }
    const moved = renamedPage(url.pathname);
    if (moved && (request.method === "GET" || request.method === "HEAD")) return redirectRenamed(url, moved);
    if (LATEST_PATHS.has(url.pathname) && (request.method === "GET" || request.method === "HEAD")) return latestApk(fetch, ctx);
    if (url.pathname.startsWith("/downloads/")) return download(request, env, url);
    if (url.pathname === "/community" || url.pathname.startsWith("/community/") || url.pathname === "/community.html") return community(request, env, url, ctx);
    if (url.pathname === ROADMAP) return roadmap(request, env, ctx);
    if (url.pathname === REPORT_PATH) {
      // A visitor whose connection drops must not stop a report half-way: it is finished either way.
      const report = handleReport(request, env);
      if (ctx && typeof ctx.waitUntil === "function") ctx.waitUntil(report.catch(() => {}));
      return report;
    }
    if (PUBLIC.has(url.pathname)) return proxy(request, env, url);
    if (url.pathname === "/api" || url.pathname.startsWith("/api/")) return json({ error: "Not found." }, 404);
    return env.ASSETS.fetch(request);
  },

};
