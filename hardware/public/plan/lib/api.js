// Calls from the trip planner page to the gateway (same origin; the session is the page's HttpOnly cookie, never
// readable here). Pure apart from the fetch it is given, so the tests can pass a fake one.

/** Plain words for a failed call. status 0: no connection. */
export function errorText(status, body) {
  const code = body && typeof body === "object" ? body.code : undefined;
  const msg = body && typeof body === "object" && typeof body.error === "string" ? body.error : "";
  if (status === 0) return "No connection. Check your signal and try again.";
  if (code === "not_enabled") return "Trip planning isn't turned on for this account yet.";
  if (status === 401) return msg && code !== "signin_required" ? msg : "Please sign in again.";
  if (code === "version_conflict") return "This trip changed since you opened it: your car took it, or it was edited somewhere else. Your changes are still here; send them again to use them. To see the other copy, open it under Recent trips.";
  if (status === 429) return msg || "Too many tries for today. Try again later.";
  if (msg) return msg;
  if (status >= 200 && status < 300) return "Couldn't read the answer. If this Wi-Fi has its own sign-in page, open that first, then try again.";
  return `Something went wrong (${status}). Try again.`;
}

/** How long to wait before asking again after a failed check: the server's Retry-After (seconds), or 10 s, 30 s, 60 s. */
export function retryDelay(fails, retryAfter) {
  if (Number.isFinite(retryAfter) && retryAfter > 0) return Math.min(3600, Math.max(10, retryAfter)) * 1000;
  return [10_000, 30_000, 60_000][Math.min(Math.max(1, fails), 3) - 1];
}

/** Longest wait for an answer, in ms: planning and place search work for up to about 45 s on the server. */
const SLOW_MS = 60_000;
const QUICK_MS = 15_000;

/**
 * The page's API. Every method resolves to { ok, status, body, etag, retryAfter? } and never throws: a network
 * failure, a timeout or an aborted call is status 0. ok is false as well when an answer isn't JSON (a Wi-Fi sign-in
 * page, for example). fetchFn is window.fetch in the page.
 */
export function createApi(fetchFn) {
  async function call(method, path, { body, headers = {}, timeout = QUICK_MS, signal } = {}) {
    // X-Plan-Page: lets browsers without Sec-Fetch-Site (older Safari) use the page's cookie (maps.ts cookieRequestOk)
    const h = { Accept: "application/json", "X-Plan-Page": "1", ...headers };
    if (body !== undefined) h["Content-Type"] = "application/json";
    const stop = new AbortController();
    const abort = () => stop.abort();
    const timer = setTimeout(abort, timeout);
    if (signal?.aborted) abort();
    signal?.addEventListener("abort", abort);
    try {
      const res = await fetchFn(path, { method, headers: h, body: body !== undefined ? JSON.stringify(body) : undefined, credentials: "same-origin", cache: "no-store", signal: stop.signal });
      const empty = res.status === 204 || res.status === 304;
      let data = null;
      if (!empty) {
        try { data = await res.json(); } catch (e) { if (stop.signal.aborted) throw e; }
      }
      const after = Number(res.headers.get("Retry-After"));
      return { ok: res.ok && (empty || (data !== null && typeof data === "object")), status: res.status, body: data, etag: res.headers.get("ETag"), ...(after > 0 ? { retryAfter: after } : {}) };
    } catch {
      return { ok: false, status: 0, body: null, etag: null };
    } finally {
      clearTimeout(timer);
      signal?.removeEventListener("abort", abort);
    }
  }
  const q = encodeURIComponent;
  return {
    call,
    config: () => call("GET", "/api/maps/signin/config"),
    me: () => call("GET", "/api/maps/me"),
    startEmail: (email) => call("POST", "/api/maps/signin/start", { body: { email } }),
    /** request: the ID startEmail answered with, so the code's tries are this device's own. */
    verifyEmail: (email, code, request) => call("POST", "/api/maps/signin/verify", { body: { email, code, request } }),
    google: (credential, nonce) => call("POST", "/api/maps/signin/google", { body: { credential, nonce } }),
    signOut: () => call("POST", "/api/maps/signout", { body: {} }),
    /** near: about where the map will be (rounded to a degree), as our own tiles don't cover the whole world. */
    tiles: (near) => call("GET", `/api/maps/tiles${near ? `?near=${Math.round(near.lat)},${Math.round(near.lon)}` : ""}`),
    search: (text, near) => call("GET", `/api/maps/geocode?q=${q(text)}&limit=5${near ? `&near=${near.lat.toFixed(4)},${near.lon.toFixed(4)}` : ""}`, { timeout: SLOW_MS }),
    suggest: (body, signal) => call("POST", "/api/maps/trip/suggest", { body, signal, timeout: SLOW_MS }),
    trips: () => call("GET", "/api/maps/trips"),
    trip: (id, tag) => call("GET", `/api/maps/trip/${q(id)}`, { headers: tag ? { "If-None-Match": tag } : {} }),
    send: (trip) => call("POST", "/api/maps/trip", { body: trip }),
    update: (id, tag, trip) => call("PUT", `/api/maps/trip/${q(id)}`, { body: trip, headers: { "If-Match": tag } }),
    setState: (id, tag, state) => call("POST", `/api/maps/trip/${q(id)}/state`, { body: { state, device: "phone" }, headers: { "If-Match": tag } }),
    remove: (id, tag) => call("DELETE", `/api/maps/trip/${q(id)}`, { headers: tag ? { "If-Match": tag } : {} }),
  };
}
