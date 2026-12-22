// Tiny static server for previewing public/ locally, with the headers from public/_headers
// (so the Content-Security-Policy is exercised too). Usage (from site/): node tools/serve.mjs [port] [host]
// Only this computer can open it, unless a host is given (0.0.0.0 to try a page on a phone in the same network).
// `npx wrangler dev` is the real thing; this is only a dependency-free stand-in.
import { createServer } from "node:http";
import { readFileSync, existsSync, statSync } from "node:fs";
import { join, extname, normalize } from "node:path";
import { fileURLToPath } from "node:url";

const ROOT = fileURLToPath(new URL("../public/", import.meta.url));
const PORT = Number(process.argv[2] || 8787);
const HOST = process.argv[3] || "127.0.0.1";
const TYPES = { ".html": "text/html; charset=utf-8", ".css": "text/css; charset=utf-8", ".js": "text/javascript; charset=utf-8", ".svg": "image/svg+xml", ".woff2": "font/woff2", ".glb": "model/gltf-binary", ".txt": "text/plain; charset=utf-8", ".xml": "application/xml", ".json": "application/json", ".png": "image/png", ".jpg": "image/jpeg", ".webp": "image/webp", ".webmanifest": "application/manifest+json" };

// Parse _headers: "path pattern" lines followed by indented "Name: value" lines, or "! Name" to take away what
// an earlier block set.
const rules = [];
let cur = null;
for (const line of readFileSync(join(ROOT, "_headers"), "utf8").split(/\r?\n/)) {
  if (!line.trim() || line.trim().startsWith("#")) continue;
  if (!/^\s/.test(line)) { cur = { pattern: line.trim(), headers: [] }; rules.push(cur); continue; }
  if (cur && line.trim().startsWith("! ")) { cur.headers.push([line.trim().slice(2).trim(), null]); continue; }
  const i = line.indexOf(":");
  if (cur && i > 0) cur.headers.push([line.slice(0, i).trim(), line.slice(i + 1).trim()]);
}
const match = (pattern, path) => new RegExp("^" + pattern.replace(/[.+?^${}()|[\]\\]/g, "\\$&").replace(/\*/g, ".*") + "$").test(path);

createServer((req, res) => {
  let path;
  try {
    path = decodeURIComponent(new URL(req.url, "http://x").pathname);
  } catch { // "/%zz"
    res.writeHead(400, { "Content-Type": "text/plain" }).end("Bad request");
    return;
  }
  let file = normalize(join(ROOT, path));
  if (!file.startsWith(normalize(ROOT))) { res.writeHead(403).end(); return; }
  // /codes is codes.html even though codes/ (the per-code pages) exists, as on Cloudflare.
  if (existsSync(file) && statSync(file).isDirectory()) file = existsSync(join(file, "index.html")) || !existsSync(file.replace(/[\\/]$/, "") + ".html") ? join(file, "index.html") : file.replace(/[\\/]$/, "") + ".html";
  else if (!existsSync(file) && existsSync(file + ".html")) file += ".html";
  let status = 200;
  if (!existsSync(file)) { status = 404; console.log("404", path); file = join(ROOT, "404.html"); if (!existsSync(file)) { res.writeHead(404).end(); return; } }
  // Plain http on localhost: drop the https-only parts.
  const set = {};
  for (const r of rules) if (match(r.pattern, path)) for (const [k, v] of r.headers) {
    if (k === "Strict-Transport-Security") continue;
    if (v === null) delete set[k];
    else set[k] = set[k] ? `${set[k]}, ${v}` : v; // as Cloudflare joins them
  }
  for (const [k, v] of Object.entries(set)) res.setHeader(k, k === "Content-Security-Policy" ? v.replace(/;\s*upgrade-insecure-requests/, "") : v);
  res.setHeader("Content-Type", TYPES[extname(file)] || "application/octet-stream");
  if (set["Cache-Control"]) res.setHeader("X-Cache-Control", set["Cache-Control"]); // what the live site sends
  res.setHeader("Cache-Control", "no-store");
  res.writeHead(status);
  res.end(readFileSync(file));
}).listen(PORT, HOST, () => console.log(`http://${HOST === "127.0.0.1" ? "localhost" : HOST}:${PORT}/`));
