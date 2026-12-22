/**
 * The trip planner web page: GET /plan on hardware.oceanlive.org. Plan a trip on the phone (or any browser), pick
 * the charging stops, and send it to the car; Driftwood starts it by itself. The API it uses is trip.ts (sign-in,
 * the stop suggester, trips) and maps.ts (place search, map style).
 *
 * The page is made here for each request so every <script> carries a fresh nonce; the code itself is static in
 * public/plan/ (plan.js, plan.css, and the pure logic modules in public/plan/lib/, which the tests import).
 *
 * The map is MapLibre GL JS from cdnjs, pinned to one version with Subresource Integrity (MAPLIBRE below), so a
 * changed file there is refused by the browser. The page works without it (lists only). Map tiles come from our own
 * style (/api/maps/styles/...), whose fonts and icons are on protomaps.github.io (mapstyle.ts GLYPHS_URL), or from
 * the OpenFreeMap fallback (TILES_URL); those two hosts are the only other ones the page talks to.
 *
 * "Sign in with Google" needs Google's own script, frame and styles from accounts.google.com/gsi/; they are in the
 * policy only when PLAN_GOOGLE is "true" (see wrangler.jsonc for the one setting the owner must add first).
 *
 * Off (404) unless MAPS and TRIPS are both "true", and only on SITE_URL's host (the API answers nowhere else).
 */
import { base, hostOf, type Env } from "./maps";
import { GLYPHS_URL } from "./mapstyle";
import { randomToken } from "./util";

export const MAPLIBRE = {
  version: "4.7.1",
  js: "https://cdnjs.cloudflare.com/ajax/libs/maplibre-gl/4.7.1/maplibre-gl.js",
  jsIntegrity: "sha384-SYKAG6cglRMN0RVvhNeBY0r3FYKNOJtznwA0v7B5Vp9tr31xAHsZC0DqkQ/pZDmj",
  css: "https://cdnjs.cloudflare.com/ajax/libs/maplibre-gl/4.7.1/maplibre-gl.css",
  cssIntegrity: "sha384-MinO0mNliZ3vwppuPOUnGa+iq619pfMhLVUXfC4LHwSCvF9H+6P/KO4Q7qBOYV5V",
};
const GSI = "https://accounts.google.com/gsi/";

const origin = (url: string) => {
  try {
    return new URL(url).origin;
  } catch {
    return null;
  }
};

/** Pure: the page's Content-Security-Policy. */
export function planCsp(nonce: string, opts: { google: boolean; tilesUrl?: string }): string {
  const mapHosts = [...new Set([origin(GLYPHS_URL.replace(/\{.*$/, "")), origin(opts.tilesUrl || "https://tiles.openfreemap.org")].filter((x): x is string => !!x))];
  const g = opts.google;
  return [
    "default-src 'none'",
    `script-src 'self' 'nonce-${nonce}'${g ? ` ${GSI}client` : ""}`,
    `style-src 'self' ${MAPLIBRE.css}${g ? ` ${GSI}style` : ""}`,
    `img-src 'self' data: blob: ${mapHosts.join(" ")}`,
    "font-src 'self'",
    `connect-src 'self' ${mapHosts.join(" ")}${g ? ` ${GSI}` : ""}`,
    // MapLibre runs its tile work in a Worker made from a blob: URL
    "worker-src blob:",
    "child-src blob:",
    ...(g ? [`frame-src ${GSI}`] : []),
    "object-src 'none'",
    "base-uri 'none'",
    "form-action 'self'",
    "frame-ancestors 'none'",
    "upgrade-insecure-requests",
  ].join("; ");
}

/** Pure: the page. Nothing from the request is written into it; plan.js fills everything in with textContent. */
export function planHtml(nonce: string): string {
  return `<!doctype html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1, viewport-fit=cover">
<meta name="robots" content="noindex">
<meta name="color-scheme" content="light dark">
<meta name="theme-color" content="#0b4f6c">
<title>Plan a trip</title>
<link rel="icon" href="/icons/favicon-32.png" sizes="32x32">
<link rel="apple-touch-icon" href="/icons/apple-touch-icon.png">
<link rel="stylesheet" href="${MAPLIBRE.css}" integrity="${MAPLIBRE.cssIntegrity}" crossorigin="anonymous">
<link rel="stylesheet" href="/plan/plan.css">
<script nonce="${nonce}" src="${MAPLIBRE.js}" integrity="${MAPLIBRE.jsIntegrity}" crossorigin="anonymous" defer></script>
<script nonce="${nonce}" type="module" src="/plan/plan.js"></script>
</head>
<body>
<header class="bar">
  <a class="brand" href="/"><img src="/icons/driftwood.svg" alt="" width="28" height="28"><span>Driftwood</span></a>
  <span class="who" id="who"></span>
  <button type="button" class="link" id="signout" hidden>Sign out</button>
</header>
<main>
  <h1>Plan a trip</h1>
  <p class="lead">Choose where you're going and where to charge. Your car starts the trip by itself.</p>
  <p class="msg" id="msg" role="alert" hidden></p>
  <noscript><p class="msg">This page needs JavaScript.</p></noscript>

  <section class="card" id="loading"><p class="muted">Loading…</p></section>

  <section class="card" id="signin" hidden>
    <h2>Sign in</h2>
    <p class="muted">Use the same Ocean Live account as your car.</p>
    <div id="google" hidden><div id="googleButton"></div><p class="or"><span>or</span></p></div>
    <form id="emailForm" autocomplete="on">
      <label for="email">Email</label>
      <input id="email" type="email" inputmode="email" autocomplete="email" required maxlength="254">
      <button type="submit" class="primary" id="emailGo">Email me a code</button>
    </form>
    <form id="codeForm" hidden>
      <p id="codeSent"></p>
      <label for="code">6-digit code</label>
      <input id="code" inputmode="numeric" autocomplete="one-time-code" pattern="[0-9 ]*" maxlength="7" required>
      <button type="submit" class="primary" id="codeGo">Sign in</button>
      <button type="button" class="link" id="codeBack">Use a different email</button>
    </form>
  </section>

  <section class="card" id="off" hidden>
    <h2>Not turned on yet</h2>
    <p>Trip planning isn't turned on for this account yet.</p>
  </section>

  <div id="planner" hidden>
    <section class="card">
      <h2 id="plannerTitle">New trip</h2>
      <div class="field">
        <span class="label">From</span>
        <div class="seg" role="radiogroup" aria-label="Start">
          <button type="button" role="radio" id="fromMine" aria-checked="true">My location</button>
          <button type="button" role="radio" id="fromOther" aria-checked="false">Somewhere else</button>
        </div>
        <p class="muted small" id="fromNow"></p>
        <form class="search" id="fromForm" hidden>
          <input id="fromQ" type="search" enterkeyhint="search" placeholder="Search a start" aria-label="Search a start" maxlength="200">
          <button type="submit">Search</button>
        </form>
        <ul class="results" id="fromResults"></ul>
      </div>
      <div class="field">
        <span class="label">To</span>
        <p class="picked" id="toNow" hidden></p>
        <form class="search" id="toForm">
          <input id="toQ" type="search" enterkeyhint="search" placeholder="Search a place or address" aria-label="Search a destination" maxlength="200">
          <button type="submit">Search</button>
        </form>
        <ul class="results" id="toResults"></ul>
      </div>
      <div class="field">
        <span class="label">Route</span>
        <div class="seg" role="radiogroup" aria-label="Route">
          <button type="button" role="radio" id="pFast" aria-checked="true">Fastest</button>
          <button type="button" role="radio" id="pEco" aria-checked="false">Eco</button>
        </div>
      </div>
      <div class="row2">
        <div class="field">
          <label class="label" for="soc">Battery at start</label>
          <select id="soc"></select>
        </div>
        <div class="field">
          <label class="label" for="reserve">Arrive with at least</label>
          <select id="reserve"></select>
        </div>
      </div>
      <button type="button" class="primary" id="go" disabled>Find route and chargers</button>
    </section>

    <section class="card" id="result" hidden>
      <div class="map" id="map" role="img" aria-label="Map of the route"></div>
      <div class="picked-charger" id="mapPick" hidden></div>
      <div class="summary" id="summary" aria-live="polite"></div>
      <ul class="notes" id="notes"></ul>

      <h2>Charging stops</h2>
      <p class="muted small">Suggested by the same planner your car uses. Swap, add or remove any (up to 5). Your car works out how much to charge at each one.</p>
      <ol class="stops" id="stops"></ol>
      <p class="muted" id="noStops" hidden>No charging stops. Add one from the list below if you want.</p>
      <div class="actions">
        <button type="button" class="ghost" id="resuggest">Suggest again</button>
      </div>

      <h2>Chargers along the route</h2>
      <label class="check"><input type="checkbox" id="fastOnly" checked> Only fast chargers</label>
      <p class="swap-hint" id="swapHint" hidden><span id="swapText"></span> <button type="button" class="link" id="swapCancel">Cancel</button></p>
      <ul class="chargers" id="chargers"></ul>

      <div class="send">
        <button type="button" class="primary big" id="send">Send to car</button>
        <button type="button" class="link" id="newTrip" hidden>Start a new trip instead</button>
        <div class="status" id="status" role="status" aria-live="polite" hidden>
          <p id="statusText"></p>
          <button type="button" class="ghost" id="cancelTrip" hidden>Don't start it</button>
        </div>
      </div>
    </section>

    <section class="card" id="recent" hidden>
      <h2>Recent trips</h2>
      <ul class="trips" id="trips"></ul>
    </section>
  </div>
</main>
<footer class="foot">
  <button type="button" class="link" id="units"></button>
  <a class="link" href="https://oceanlive.org/privacy#driftwood" target="_blank" rel="noopener">Privacy</a>
  <span>Map data © OpenStreetMap contributors</span>
</footer>
</body>
</html>`;
}

const notFound = () => new Response("Not found.", { status: 404, headers: { "Content-Type": "text/plain; charset=utf-8", "Cache-Control": "no-store" } });

/** GET /plan: the page with its own security headers (it is made by the Worker, so public/_headers doesn't apply). */
export function page(env: Env, req: Request): Response {
  if (env.MAPS !== "true" || env.TRIPS !== "true") return notFound();
  if (hostOf(req.url) !== hostOf(base(env.SITE_URL, "https://hardware.oceanlive.org"))) return notFound();
  if (req.method !== "GET" && req.method !== "HEAD") return new Response("Use GET.", { status: 405, headers: { Allow: "GET, HEAD" } });
  const nonce = randomToken(16);
  const google = env.PLAN_GOOGLE === "true";
  const headers = new Headers({
    "Content-Type": "text/html; charset=utf-8",
    "Content-Security-Policy": planCsp(nonce, { google, tilesUrl: env.TILES_URL }),
    // "My location" for the start; nothing else
    "Permissions-Policy": "geolocation=(self), camera=(), microphone=(), payment=(), usb=(), interest-cohort=(), browsing-topics=()",
    "X-Content-Type-Options": "nosniff",
    "X-Frame-Options": "DENY",
    "Referrer-Policy": "no-referrer",
    "Strict-Transport-Security": "max-age=31536000; includeSubDomains",
    // Google's sign-in opens a popup that reports back to this page
    "Cross-Origin-Opener-Policy": google ? "same-origin-allow-popups" : "same-origin",
    "X-Robots-Tag": "noindex",
    "Cache-Control": "no-store",
  });
  return new Response(req.method === "HEAD" ? null : planHtml(nonce), { status: 200, headers });
}
