// Calls from the trip planner page to the gateway (same origin; the session is the page's HttpOnly cookie, never
// readable here). Pure apart from the fetch it is given, so the tests can pass a fake one.

/** Plain words for a failed call. status 0: no connection. */
export function errorText(status, body) {
  const code = body && typeof body === "object" ? body.code : undefined;
  const msg = body && typeof body === "object" && typeof body.error === "string" ? body.error : "";
  if (status === 0) return "No connection. Check your signal and try again.";
  if (code === "not_enabled") return "Trip planning isn't turned on for this account yet.";
  if (status === 401) return msg && code !== "signin_required" ? msg : "Please sign in again.";
  if (code === "version_conflict") return "This trip was changed somewhere else. The latest copy is loaded.";
  if (status === 429) return msg || "Too many tries for today. Try again later.";
  if (msg) return msg;
  return `Something went wrong (${status}). Try again.`;
}

/**
 * The page's API. Every method resolves to { ok, status, body, etag } and never throws: a network failure is
 * status 0. fetchFn is window.fetch in the page.
 */
export function createApi(fetchFn) {
  async function call(method, path, { body, headers = {} } = {}) {
    // X-Plan-Page: lets browsers without Sec-Fetch-Site (older Safari) use the page's cookie (maps.ts cookieRequestOk)
    const h = { Accept: "application/json", "X-Plan-Page": "1", ...headers };
    if (body !== undefined) h["Content-Type"] = "application/json";
    let res;
    try {
      res = await fetchFn(path, { method, headers: h, body: body !== undefined ? JSON.stringify(body) : undefined, credentials: "same-origin", cache: "no-store" });
    } catch {
      return { ok: false, status: 0, body: null, etag: null };
    }
    let data = null;
    if (res.status !== 204 && res.status !== 304) {
      try { data = await res.json(); } catch { data = null; }
    }
    return { ok: res.ok, status: res.status, body: data, etag: res.headers.get("ETag") };
  }
  const q = encodeURIComponent;
  return {
    call,
    config: () => call("GET", "/api/maps/signin/config"),
    me: () => call("GET", "/api/maps/me"),
    startEmail: (email) => call("POST", "/api/maps/signin/start", { body: { email } }),
    verifyEmail: (email, code) => call("POST", "/api/maps/signin/verify", { body: { email, code } }),
    google: (credential, nonce) => call("POST", "/api/maps/signin/google", { body: { credential, nonce } }),
    signOut: () => call("POST", "/api/maps/signout", { body: {} }),
    tiles: () => call("GET", "/api/maps/tiles"),
    search: (text, near) => call("GET", `/api/maps/geocode?q=${q(text)}&limit=5${near ? `&near=${near.lat.toFixed(4)},${near.lon.toFixed(4)}` : ""}`),
    suggest: (body) => call("POST", "/api/maps/trip/suggest", { body }),
    trips: () => call("GET", "/api/maps/trips"),
    trip: (id, tag) => call("GET", `/api/maps/trip/${q(id)}`, { headers: tag ? { "If-None-Match": tag } : {} }),
    send: (trip) => call("POST", "/api/maps/trip", { body: trip }),
    update: (id, tag, trip) => call("PUT", `/api/maps/trip/${q(id)}`, { body: trip, headers: { "If-Match": tag } }),
    setState: (id, tag, state) => call("POST", `/api/maps/trip/${q(id)}/state`, { body: { state, device: "phone" }, headers: { "If-Match": tag } }),
    remove: (id, tag) => call("DELETE", `/api/maps/trip/${q(id)}`, { headers: tag ? { "If-Match": tag } : {} }),
  };
}
