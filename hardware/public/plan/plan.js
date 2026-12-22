// The trip planner page (/plan, made by src/plan.ts). Sign in, pick a start and a destination, Fastest or Eco, get
// the charging stops the car's own planner would pick (POST /api/maps/trip/suggest), swap/add/remove them, and send
// the trip to the car. Every bit of server text goes into the page with textContent, never as HTML.
import { createApi, errorText, retryDelay } from "./lib/api.js";
import * as fmt from "./lib/format.js";
import { decode } from "./lib/polyline6.js";
import { MAX_STOPS, addStop, chargerRows, removeStop, swapStop, withListKm } from "./lib/stops.js";
import { buildTrip, etag, inputsKey, stateFromSaved, suggestBody } from "./lib/trip.js";
import { bounds, chargerPoints, endPoints, routeLine } from "./lib/geo.js";

const api = createApi((u, o) => window.fetch(u, o));
const $ = (id) => document.getElementById(id);

function el(tag, cls, text) {
  const e = document.createElement(tag);
  if (cls) e.className = cls;
  if (text !== undefined && text !== null) e.textContent = String(text);
  return e;
}
function button(text, cls, onClick) {
  const b = el("button", cls, text);
  b.type = "button";
  b.addEventListener("click", onClick);
  return b;
}
function store(key, value) {
  try {
    if (value === undefined) return window.localStorage.getItem(key);
    window.localStorage.setItem(key, value);
  } catch { /* private mode: not remembered */ }
  return null;
}

// ── State ──────────────────────────────────────────────────────

const S = {
  mine: true,          // start from "My location"
  here: null,          // the phone's position {name, lat, lon, mine}
  origin: null,
  destination: null,
  profile: "fastest",
  startSoc: 80,
  reserve: 15,
  stops: [],
  chargers: [],
  result: null,        // the last suggester answer
  planned: "",         // the inputs it was made for (inputsKey): it can only be sent while they are still the same
  custom: false,       // the owner changed the suggested stops
  swapIndex: -1,       // the stop being swapped, or -1
  editing: null,       // {id, version} of the saved trip being changed
  editingTrip: "",     // that trip as the server had it when it was opened or sent (JSON)
  sent: null,          // {id, version, status} of the trip being watched
};
let units = store("plan.units") === "mi" || store("plan.units") === "km" ? store("plan.units") : fmt.defaultUnits(navigator.language);
const dist = (km) => fmt.distance(km, units);

function say(text) {
  const m = $("msg");
  m.textContent = text || "";
  m.hidden = !text;
  if (text) m.scrollIntoView({ block: "nearest", behavior: "smooth" });
}

function show(section) {
  for (const id of ["loading", "signin", "off", "planner"]) $(id).hidden = id !== section;
}

// ── Sign-in ────────────────────────────────────────────────────

let pendingEmail = "";
/** The ID of that code request, sent back with the code. */
let pendingRequest;

async function start() {
  fillSelects();
  renderUnits();
  const me = await api.me();
  if (!me.ok) {
    show("signin");
    say(errorText(me.status, me.body));
    return setupSignin();
  }
  if (!me.body.signedIn) {
    show("signin");
    return setupSignin();
  }
  signedIn(me.body.email, me.body.enabled !== false);
}

function signedIn(email, enabled) {
  $("who").textContent = email || "";
  $("signout").hidden = false;
  if (!enabled) return show("off");
  show("planner");
  if (S.mine && !S.here) locate();
  loadTrips();
}

function signedOut(text) {
  $("who").textContent = "";
  $("signout").hidden = true;
  stopPlanning();
  S.sent = null;
  stopWatching();
  showStatus();
  show("signin");
  setupSignin();
  if (text) say(text);
}

let signinReady = false;
async function setupSignin() {
  if (signinReady) return;
  signinReady = true;
  const cfg = await api.config();
  if (cfg.ok && cfg.body.email === false) $("emailForm").hidden = true;
  if (cfg.ok && cfg.body.google && typeof cfg.body.google_client_id === "string") loadGoogle(cfg.body.google_client_id);
}

function randomNonce() {
  const b = new Uint8Array(18);
  crypto.getRandomValues(b);
  return btoa(String.fromCharCode(...b)).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/, "");
}

function loadGoogle(clientId) {
  const s = document.createElement("script");
  s.src = "https://accounts.google.com/gsi/client";
  s.async = true;
  s.onload = () => {
    const g = window.google?.accounts?.id;
    if (!g) return;
    const nonce = randomNonce();
    g.initialize({
      client_id: clientId,
      nonce,
      ux_mode: "popup",
      auto_select: false,
      callback: async (r) => {
        say("");
        const res = await api.google(r.credential, nonce);
        afterSignIn(res);
      },
    });
    const box = $("googleButton");
    g.renderButton(box, { theme: "outline", size: "large", text: "signin_with", shape: "pill", width: Math.min(360, box.clientWidth || 300) });
    $("google").hidden = false;
  };
  document.head.appendChild(s);
}

function afterSignIn(res) {
  if (res.ok) {
    $("codeForm").hidden = true;
    $("emailForm").hidden = false;
    $("code").value = "";
    return signedIn(res.body.email, true);
  }
  if (res.body?.code === "not_enabled") {
    show("off");
    return;
  }
  say(errorText(res.status, res.body));
}

$("emailForm").addEventListener("submit", async (e) => {
  e.preventDefault();
  say("");
  const email = $("email").value.trim();
  if (!email) return;
  $("emailGo").disabled = true;
  const res = await api.startEmail(email);
  $("emailGo").disabled = false;
  if (!res.ok) return say(errorText(res.status, res.body));
  pendingEmail = email;
  pendingRequest = res.body.request;
  $("codeSent").textContent = `We sent a 6-digit code to ${email}. It can take a minute to arrive.`;
  $("emailForm").hidden = true;
  $("codeForm").hidden = false;
  $("code").focus();
});

$("codeForm").addEventListener("submit", async (e) => {
  e.preventDefault();
  say("");
  const code = $("code").value.replace(/\D/g, "");
  if (code.length !== 6) return say("Enter the 6-digit code from the email.");
  $("codeGo").disabled = true;
  const res = await api.verifyEmail(pendingEmail, code, pendingRequest);
  $("codeGo").disabled = false;
  afterSignIn(res);
});

$("codeBack").addEventListener("click", () => {
  $("codeForm").hidden = true;
  $("emailForm").hidden = false;
  $("email").focus();
});

$("signout").addEventListener("click", async () => {
  await api.signOut();
  signedOut("You're signed out.");
});

/** A call that needs the session: a 401 sends the page back to the sign-in. */
function failed(res) {
  if (res.status === 401) {
    signedOut(errorText(401, res.body));
    return true;
  }
  if (res.body?.code === "not_enabled") {
    show("off");
    return true;
  }
  say(errorText(res.status, res.body));
  return true;
}

// ── Start, destination, options ─────────────────────────────────

function radio(onId, offId) {
  $(onId).setAttribute("aria-checked", "true");
  $(offId).setAttribute("aria-checked", "false");
}

function locate() {
  if (!navigator.geolocation) {
    $("fromNow").textContent = "This browser can't share your location. Search a start instead.";
    return useOther(true);
  }
  $("fromNow").textContent = "Finding your location…";
  navigator.geolocation.getCurrentPosition(
    (p) => {
      S.here = { name: "My location", lat: p.coords.latitude, lon: p.coords.longitude, mine: true };
      if (S.mine) {
        S.origin = S.here;
        $("fromNow").textContent = "Starting from where you are now.";
        // a saved trip opened before the location was known: route it now
        if (S.custom && S.destination && !S.result && !working) plan(true);
        else routeInputsChanged();
      }
      updateGo();
    },
    () => {
      $("fromNow").textContent = "Couldn't get your location. Search a start instead.";
      if (S.mine) useOther(true);
    },
    { enableHighAccuracy: false, timeout: 15000, maximumAge: 120000 },
  );
}

function useMine() {
  S.mine = true;
  radio("fromMine", "fromOther");
  $("fromForm").hidden = true;
  clearResults($("fromResults"));
  if (S.here) {
    S.origin = S.here;
    $("fromNow").textContent = "Starting from where you are now.";
  } else {
    S.origin = null;
    locate();
  }
  routeInputsChanged();
}

/** keepText: leave the line under "From" as it is (it says why the location didn't work). */
function useOther(keepText) {
  S.mine = false;
  radio("fromOther", "fromMine");
  $("fromForm").hidden = false;
  if (!S.origin || S.origin.mine) {
    S.origin = null;
    if (!keepText) $("fromNow").textContent = "";
  }
  routeInputsChanged();
}

$("fromMine").addEventListener("click", useMine);
$("fromOther").addEventListener("click", () => {
  useOther(false);
  $("fromQ").focus();
});

// the newest search per list: an older one that answers late is ignored
const searches = new Map();
function clearResults(list) {
  searches.set(list, (searches.get(list) || 0) + 1);
  list.replaceChildren();
}

async function search(input, list, onPick) {
  say("");
  const q = input.value.trim();
  if (q.length < 2) return say("Type at least 2 letters.");
  clearResults(list);
  const mine = searches.get(list);
  list.append(el("li", "muted", "Searching…"));
  const near = S.origin || S.here;
  const res = await api.search(q, near);
  if (searches.get(list) !== mine) return;
  list.replaceChildren();
  if (!res.ok) return failed(res);
  const results = Array.isArray(res.body.results) ? res.body.results : [];
  if (!results.length) return list.append(el("li", "muted", "Nothing found. Try another name or a full address."));
  if (typeof res.body.note === "string" && res.body.note) list.append(el("li", "muted small", res.body.note));
  for (const p of results) {
    const li = el("li");
    const b = el("button", "result");
    b.type = "button";
    b.append(el("span", "name", p.name || p.label || "Place"));
    const detail = [p.address || (p.label !== p.name ? p.label : ""), typeof p.km === "number" ? dist(p.km) + " away" : ""].filter(Boolean).join(" · ");
    if (detail) b.append(el("span", "detail", detail));
    b.addEventListener("click", () => {
      clearResults(list);
      onPick({ name: String(p.name || p.label || "Place"), lat: Number(p.lat), lon: Number(p.lon) });
    });
    li.append(b);
    list.append(li);
  }
}

$("fromForm").addEventListener("submit", (e) => {
  e.preventDefault();
  search($("fromQ"), $("fromResults"), (p) => {
    S.origin = p;
    $("fromQ").value = p.name;
    $("fromNow").textContent = `Starting from ${p.name}.`;
    routeInputsChanged();
  });
});

function showDestination() {
  const d = S.destination;
  const box = $("toNow");
  box.replaceChildren();
  if (!d) {
    box.hidden = true;
    $("toForm").hidden = false;
    return;
  }
  box.append(el("span", "", d.name), button("Change", "link", () => {
    $("toForm").hidden = false;
    $("toQ").focus();
  }));
  box.hidden = false;
  $("toForm").hidden = true;
}

$("toForm").addEventListener("submit", (e) => {
  e.preventDefault();
  search($("toQ"), $("toResults"), (p) => {
    S.destination = p;
    $("toQ").value = "";
    showDestination();
    // the stops of a trip that isn't planned yet were for the place before
    if (!S.result && !working) {
      forgetPlan();
      render();
    }
    routeInputsChanged();
  });
});

function setProfile(p) {
  S.profile = p;
  if (p === "eco") radio("pEco", "pFast");
  else radio("pFast", "pEco");
}
$("pFast").addEventListener("click", () => { setProfile("fastest"); routeInputsChanged(); });
$("pEco").addEventListener("click", () => { setProfile("eco"); routeInputsChanged(); });

function fillSelects() {
  const soc = $("soc");
  const res = $("reserve");
  if (soc.options.length) return;
  for (let v = 100; v >= 10; v -= 5) soc.append(new Option(`${v} %`, String(v)));
  for (const v of [5, 10, 15, 20, 25, 30]) res.append(new Option(`${v} %`, String(v)));
  soc.value = String(S.startSoc);
  res.value = String(S.reserve);
}
function setSelect(id, v) {
  const sel = $(id);
  const s = String(Math.round(v / 5) * 5);
  if ([...sel.options].some((o) => o.value === s)) sel.value = s;
}
$("soc").addEventListener("change", () => { S.startSoc = Number($("soc").value); batteryChanged(); });
$("reserve").addEventListener("change", () => { S.reserve = Number($("reserve").value); batteryChanged(); });

function updateGo() {
  $("go").disabled = working || !(S.origin && S.destination);
}

/** Start, destination or route type changed: the old stops don't fit the new route, so ask for new suggestions. */
function routeInputsChanged() {
  // an opened trip that isn't planned yet: its stops stay, but the chargers listed are for another route
  if (!S.result && !working) S.chargers = [];
  replan(false);
}

/** Battery numbers changed: keep the owner's own stops if they chose them, else suggest again. */
function batteryChanged() {
  replan(S.custom && !suggesting);
}

/** An input changed. Plans again if there is a plan on the page or one is being made; without one, the button does. */
function replan(withStops) {
  const there = S.result || working;
  if (!S.origin || !S.destination) stopPlanning();
  else if (there && !working && S.planned === inputsKey(S)) { /* back to what the plan was made for */ }
  else if (there) return planSoon(withStops);
  updateGo();
  renderSend();
}

// the stops of an opened trip stay; "Suggest again" is the button for new ones
$("go").addEventListener("click", () => plan(S.custom && S.stops.length > 0));
$("resuggest").addEventListener("click", () => plan(false));

// ── Planning ───────────────────────────────────────────────────

let working = false;   // a plan is being made, or about to be
let suggesting = false; // that plan is for new stops: the ones on the page may be for another route
let running = null;    // the AbortController of the request
let planTimer = 0;

function dropRequest() {
  clearTimeout(planTimer);
  if (running) running.abort();
  running = null;
}

/** Ends the plan being made without an answer. The one on the page, if any, stays. */
function stopPlanning() {
  dropRequest();
  if (!working) return;
  working = suggesting = false;
  render();
}

function forgetPlan() {
  S.result = null;
  S.planned = "";
  S.stops = [];
  S.chargers = [];
  S.custom = false;
  S.swapIndex = -1;
}

function showWorking(withStops) {
  working = true;
  suggesting = !withStops;
  $("result").hidden = false;
  $("summary").replaceChildren(el("p", "working", withStops ? "Working out the route through your stops…" : "Finding the route and chargers. This can take up to a minute…"));
  $("go").disabled = true;
  renderSend();
}

/** Plans in a moment: several quick changes (the battery with the arrow keys) make one request. */
function planSoon(withStops) {
  say("");
  dropRequest();
  showWorking(withStops);
  planTimer = setTimeout(() => plan(withStops), 600);
}

async function plan(throughStops) {
  if (!S.origin || !S.destination) return;
  const withStops = throughStops && S.stops.length <= MAX_STOPS;
  say("");
  dropRequest();
  showWorking(withStops);
  const mine = new AbortController();
  running = mine;
  const key = inputsKey(S);
  const res = await api.suggest(suggestBody(S, withStops, !withStops || !S.chargers.length), mine.signal);
  if (running !== mine) return;
  running = null;
  working = suggesting = false;
  updateGo();
  if (!res.ok) {
    // what's on the page is for the inputs before: it must not go to the car. The owner's own stops stay for another try.
    S.result = null;
    if (!withStops) forgetPlan();
    render();
    return failed(res);
  }
  const r = res.body;
  S.result = r;
  S.planned = key;
  const fresh = Array.isArray(r.chargers) && (r.chargers.length > 0 || !withStops);
  if (fresh) S.chargers = r.chargers;
  if (!withStops) S.custom = false;
  if (Array.isArray(r.stops)) S.stops = withListKm(r.stops, S.chargers, fresh ? null : S.stops);
  else if (!withStops) S.stops = [];
  S.swapIndex = -1;
  render();
}

/** The owner changed the stops: show them at once, then re-route through them. */
function stopsChanged(next) {
  if (next.error) return say(next.error);
  if (suggesting) return say("Wait for the new route first.");
  say("");
  S.stops = next.stops;
  S.custom = true;
  S.planned = ""; // the result is for the stops before
  S.swapIndex = -1;
  render();
  const over = S.stops.length - MAX_STOPS;
  if (over > 0) {
    // a long trip's suggestion has more stops than a trip holds: nothing to route until enough are gone
    stopPlanning();
    return say(`A trip can have up to ${MAX_STOPS} charging stops. Remove ${over} more, or split it into two trips.`);
  }
  plan(true);
}

/** The plan on the page is for what the page says, and fits in a trip. */
const canSend = () => !working && !!S.result && S.planned === inputsKey(S) && S.stops.length <= MAX_STOPS;

function render() {
  $("result").hidden = !(S.result || working || S.stops.length || S.sent);
  renderSummary();
  renderStops();
  renderChargers();
  renderMap();
  renderSend();
}

function renderSummary() {
  const r = S.result;
  const box = $("summary");
  box.replaceChildren();
  $("notes").replaceChildren();
  if (!r) return;
  const route = r.route || {};
  const top = el("p", "big");
  top.append(el("strong", "", fmt.duration(route.min)), document.createTextNode(` driving · ${dist(route.km)}`));
  box.append(top);
  const facts = el("ul", "facts");
  if (r.est_charge_min > 0) facts.append(el("li", "", `Charging about ${fmt.duration(r.est_charge_min)}`));
  if (r.est_total_min) facts.append(el("li", "", `About ${fmt.duration(r.est_total_min)} in all`));
  if (typeof r.est_arrival_pct === "number") facts.append(el("li", r.feasible ? "" : "warn", `Arrive with about ${fmt.pct(r.est_arrival_pct)}`));
  facts.append(el("li", "", r.profile_used === "eco" ? "Eco route" : "Fastest route"));
  box.append(facts);
  if (r.too_many_stops) box.append(el("p", "warn", "This trip needs more charging stops than one trip can hold. See the note below."));
  else if (!r.feasible) box.append(el("p", "warn", "This plan doesn't have enough charging. See the note below."));
  for (const n of Array.isArray(r.notes) ? r.notes : []) $("notes").append(el("li", "", n));
}

function stopDetail(s) {
  return [typeof s.km_from_start === "number" ? `${dist(s.km_from_start)} from start` : "", fmt.power(s.kw)].filter(Boolean).join(" · ");
}

function renderStops() {
  const list = $("stops");
  list.replaceChildren();
  $("noStops").hidden = S.stops.length > 0 || !S.result;
  S.stops.forEach((s, i) => {
    const li = el("li", S.swapIndex === i ? "swapping" : "");
    li.append(el("span", "num", i + 1));
    const body = el("div", "body");
    body.append(el("span", "name", s.name || "Charger"), el("span", "detail", stopDetail(s)));
    const est = [
      typeof s.est_arrive_pct === "number" ? `Arrive about ${fmt.pct(s.est_arrive_pct)}` : "",
      typeof s.est_charge_min === "number" && s.est_charge_min > 0 ? `charge about ${fmt.duration(s.est_charge_min)}` : "",
    ].filter(Boolean).join(", ");
    if (est) body.append(el("span", "est", est));
    li.append(body);
    const acts = el("div", "acts");
    acts.append(
      button(S.swapIndex === i ? "Swapping…" : "Swap", "ghost small", () => startSwap(i)),
      button("Remove", "ghost small", () => stopsChanged({ stops: removeStop(S.stops, i) })),
    );
    li.append(acts);
    list.append(li);
  });
}

function startSwap(i) {
  S.swapIndex = S.swapIndex === i ? -1 : i;
  render();
  if (S.swapIndex >= 0) $("chargers").scrollIntoView({ block: "start", behavior: "smooth" });
}
$("swapCancel").addEventListener("click", () => { S.swapIndex = -1; render(); });

/** The button(s) for one charger, in the list and on the map card. */
function chargerActions(c, stop) {
  if (stop) return [el("span", "tag stop", `Stop ${stop}`), button("Remove", "ghost small", () => stopsChanged({ stops: removeStop(S.stops, stop - 1) }))];
  if (S.swapIndex >= 0) return [button("Use instead", "small", () => stopsChanged(swapStop(S.stops, S.swapIndex, c)))];
  const add = button("Add stop", "small", () => stopsChanged(addStop(S.stops, c)));
  if (S.stops.length >= MAX_STOPS) {
    add.disabled = true;
    add.title = `Up to ${MAX_STOPS} stops`;
  }
  return [add];
}

function chargerDetail(c) {
  return [
    typeof c.km_from_start === "number" ? `${dist(c.km_from_start)} from start` : "",
    typeof c.off_route_km === "number" && c.off_route_km >= 0.1 ? `${dist(c.off_route_km)} off route` : "",
    fmt.power(c.kw),
  ].filter(Boolean).join(" · ");
}

function renderChargers() {
  const swapping = S.swapIndex >= 0 && S.stops[S.swapIndex];
  $("swapHint").hidden = !swapping;
  if (swapping) $("swapText").textContent = `Pick a charger to use instead of stop ${S.swapIndex + 1} (${swapping.name || "Charger"}).`;
  const list = $("chargers");
  list.replaceChildren();
  if (!S.result && !S.chargers.length) return;
  const rows = chargerRows(S.chargers, S.stops, { fastOnly: $("fastOnly").checked });
  if (!rows.length) {
    list.append(el("li", "muted", S.chargers.length ? "No fast chargers listed. Untick “Only fast chargers” to see all." : "No chargers listed along this route."));
    return;
  }
  for (const { charger: c, stop } of rows) {
    const li = el("li", stop ? "picked" : c.usable === false ? "slow" : "");
    const body = el("div", "body");
    body.append(el("span", "name", c.name || "Charger"));
    if (c.operator && c.operator !== c.name) body.append(el("span", "detail", c.operator));
    body.append(el("span", "detail", chargerDetail(c)));
    if (c.usable === false) body.append(el("span", "detail", "Slow or power unknown"));
    li.append(body);
    const acts = el("div", "acts");
    acts.append(...chargerActions(c, stop));
    li.append(acts);
    list.append(li);
  }
}
$("fastOnly").addEventListener("change", renderChargers);

// ── Map ────────────────────────────────────────────────────────

let map = null;
let mapReady = false;
let mapFailed = false;    // no map library, or it can't start here
let mapLoading = false;
let mapFallback = null;   // the style to use when our own tiles don't answer (or don't cover the place)

async function ensureMap() {
  if (map || mapFailed || mapLoading) return;
  if (!window.maplibregl) {
    mapFailed = true;
    $("map").hidden = true;
    return;
  }
  mapLoading = true;
  const t = await api.tiles(S.destination);
  mapLoading = false;
  const styles = t.ok && t.body.styles ? t.body.styles : {};
  const dark = window.matchMedia("(prefers-color-scheme: dark)").matches;
  const style = styles[dark ? "oceanlive-dark" : "oceanlive-light"] || styles["oceanlive-dark"] || (t.ok && t.body.style_url) || null;
  // no answer: hidden for now, tried again with the next plan
  $("map").hidden = !style;
  if (!style) return;
  if (typeof t.body.fallback_style_url === "string" && t.body.fallback_style_url !== style) mapFallback = t.body.fallback_style_url;
  try {
    map = new window.maplibregl.Map({ container: "map", style, center: [-98, 39], zoom: 3, attributionControl: { compact: true }, cooperativeGestures: true, dragRotate: false, pitchWithRotate: false });
  } catch {
    mapFailed = true;
    $("map").hidden = true;
    return;
  }
  map.touchZoomRotate.disableRotation();
  map.addControl(new window.maplibregl.NavigationControl({ showCompass: false }), "top-right");
  map.on("error", (e) => {
    const err = e && e.error;
    if (!mapFallback || !err || !(err.status >= 400) || !String(err.url || "").includes("/api/maps/")) return;
    const next = mapFallback;
    mapFallback = null;
    mapReady = false;
    map.setStyle(next, { diff: false });
  });
  for (const layer of ["chargers", "stops"]) {
    map.on("click", layer, (e) => {
      const f = e.features && e.features[0];
      if (f) pickOnMap(Number(f.properties.i), Number(f.properties.stop));
    });
  }
  // at the start, and again after a change of style (which drops every source and layer)
  map.on("style.load", () => {
    map.addSource("route", { type: "geojson", data: routeLine([]) });
    map.addSource("chargers", { type: "geojson", data: chargerPoints([], []) });
    map.addSource("ends", { type: "geojson", data: endPoints(null, null) });
    map.addLayer({ id: "route-edge", type: "line", source: "route", layout: { "line-join": "round", "line-cap": "round" }, paint: { "line-color": "#0b4f6c", "line-width": 8, "line-opacity": 0.5 } });
    map.addLayer({ id: "route", type: "line", source: "route", layout: { "line-join": "round", "line-cap": "round" }, paint: { "line-color": "#2c8fa6", "line-width": 5 } });
    map.addLayer({ id: "chargers", type: "circle", source: "chargers", filter: ["==", ["get", "stop"], 0],
      paint: { "circle-radius": 6, "circle-color": ["case", ["==", ["get", "fast"], 1], "#7fd6cb", "#9aa9ae"], "circle-stroke-color": "#0e2a36", "circle-stroke-width": 1.5 } });
    map.addLayer({ id: "stops", type: "circle", source: "chargers", filter: [">", ["get", "stop"], 0],
      paint: { "circle-radius": 11, "circle-color": "#ff7a59", "circle-stroke-color": "#ffffff", "circle-stroke-width": 2 } });
    // stop numbers need the style's fonts; without them the coloured dots still show
    if (map.getStyle().glyphs) try {
      map.addLayer({ id: "stop-num", type: "symbol", source: "chargers", filter: [">", ["get", "stop"], 0],
        layout: { "text-field": ["to-string", ["get", "stop"]], "text-font": ["Noto Sans Regular"], "text-size": 13, "text-allow-overlap": true, "text-ignore-placement": true },
        paint: { "text-color": "#071f2a" } });
    } catch { /* no numbers */ }
    map.addLayer({ id: "ends", type: "circle", source: "ends",
      paint: { "circle-radius": 8, "circle-color": ["case", ["==", ["get", "kind"], "start"], "#ffffff", "#0b4f6c"], "circle-stroke-color": ["case", ["==", ["get", "kind"], "start"], "#0b4f6c", "#ffffff"], "circle-stroke-width": 3 } });
    mapReady = true;
    renderMap();
  });
}

function pickOnMap(i, stop) {
  const card = $("mapPick");
  card.replaceChildren();
  const c = i >= 0 ? S.chargers[i] : S.stops[stop - 1];
  if (!c) { card.hidden = true; return; }
  const body = el("div", "body");
  body.append(el("span", "name", c.name || "Charger"), el("span", "detail", chargerDetail(c)));
  const acts = el("div", "acts");
  acts.append(...chargerActions(c, stop), button("Close", "link", () => { card.hidden = true; }));
  card.append(body, acts);
  card.hidden = false;
}

let lastFit = "";
function renderMap() {
  if (S.result) ensureMap();
  $("mapPick").hidden = true;
  if (!map || !mapReady) return;
  const points = decode(String(S.result?.route?.polyline || ""));
  map.getSource("route").setData(routeLine(points));
  map.getSource("chargers").setData(chargerPoints(S.chargers, S.stops));
  map.getSource("ends").setData(endPoints(S.origin, S.destination));
  const b = bounds(points.length ? points : [S.origin, S.destination].filter(Boolean));
  const key = JSON.stringify(b);
  if (b && key !== lastFit) {
    lastFit = key;
    map.fitBounds(b, { padding: 36, maxZoom: 13, duration: 0 });
  }
}

// ── Send, live status, recent trips ─────────────────────────────

let sending = false;

function renderSend() {
  $("send").disabled = sending || !canSend();
  $("send").textContent = S.editing ? "Send changes to car" : "Send to car";
  $("newTrip").hidden = !S.editing;
  $("plannerTitle").textContent = S.editing ? "Change trip" : "New trip";
}

/** The trip being changed, as the server has it now: a new version of the same trip (the car took it) is taken over. */
function refreshEditing(saved) {
  if (S.editing && S.editing.id === saved.id && JSON.stringify(saved.trip) === S.editingTrip) S.editing.version = saved.version;
}

$("send").addEventListener("click", async () => {
  if (sending || !canSend()) return;
  say("");
  const trip = buildTrip(S, S.result);
  sending = true;
  renderSend();
  const res = S.editing ? await api.update(S.editing.id, etag(S.editing.id, S.editing.version), trip) : await api.send(trip);
  sending = false;
  renderSend();
  if (!res.ok) {
    if (res.body?.code === "version_conflict" && res.body.trip) {
      // the owner's changes stay on the page; sending again replaces the copy they were just told about
      if (S.editing && S.editing.id === res.body.trip.id) {
        S.editing.version = res.body.trip.version;
        S.editingTrip = JSON.stringify(res.body.trip.trip);
      }
      loadTrips();
      return say(errorText(409, res.body));
    }
    if (res.status === 404 && S.editing) {
      S.editing = null;
      renderSend();
      return say("That trip isn't there any more. Press Send to car to send it as a new trip.");
    }
    return failed(res);
  }
  const t = res.body.trip;
  S.editing = { id: t.id, version: t.version };
  S.editingTrip = JSON.stringify(t.trip);
  renderSend();
  watch(t);
  loadTrips();
});

$("newTrip").addEventListener("click", () => {
  S.editing = null;
  renderSend();
});

let watchTimer = 0;
let watchUntil = 0;
let watchFails = 0;   // checks in a row without an answer

function showStatus() {
  const t = S.sent;
  $("status").hidden = !t;
  if (!t) return;
  let text = fmt.statusText(t.status);
  if (t.status === "ready") text = "Sent. Your car starts it by itself as soon as it's on. You can undo it on the car.";
  if (t.status === "picked_up") text = "Your car has it and is starting it. To stop it, stop it on the car.";
  if (t.status === "started") text = "Your car started this trip. To stop it, stop it on the car.";
  if (t.status === "gone") text = "This trip was deleted.";
  if (watchFails) text = `Can't check on this trip right now. Last known: ${text}`;
  $("statusText").textContent = text;
  // only while no car has it: once the car has the trip, it is stopped on the car
  $("cancelTrip").hidden = t.status !== "ready";
}

function watch(t) {
  S.sent = { id: t.id, version: t.version, status: t.status };
  watchUntil = Date.now() + 20 * 60 * 1000;
  watchFails = 0;
  showStatus();
  schedule(4000);
}

function stopWatching() {
  clearTimeout(watchTimer);
  watchTimer = 0;
}

function schedule(ms) {
  stopWatching();
  if (!S.sent || fmt.settled(S.sent.status) || S.sent.status === "gone" || Date.now() > watchUntil) return;
  watchTimer = setTimeout(poll, ms);
}

async function poll() {
  const t = S.sent;
  if (!t) return;
  if (document.hidden) return; // resumed by visibilitychange
  const res = await api.trip(t.id, etag(t.id, t.version));
  if (S.sent !== t) return;
  // signed out, or trips turned off for the account: nothing to watch any more
  if (res.status === 401 || res.body?.code === "not_enabled") {
    S.sent = null;
    showStatus();
    return failed(res);
  }
  const unsure = watchFails > 0;
  const answered = (res.status === 200 && res.body?.trip) || res.status === 304 || res.status === 404;
  watchFails = answered ? 0 : watchFails + 1;
  if (res.status === 200 && res.body?.trip) {
    const v = res.body.trip;
    t.version = v.version;
    t.status = v.status;
    refreshEditing(v);
    loadTrips();
  } else if (res.status === 404) {
    t.status = "gone";
  }
  // the line is read out when it changes, so only then
  if (res.status !== 304 || unsure) showStatus();
  schedule(answered ? 5000 : retryDelay(watchFails, res.retryAfter));
}

document.addEventListener("visibilitychange", () => {
  if (document.hidden) return;
  if (S.sent) schedule(0);
  if (S.editing) loadTrips();
});

$("cancelTrip").addEventListener("click", async () => {
  const t = S.sent;
  if (!t) return;
  const res = await api.setState(t.id, etag(t.id, t.version), "dismissed");
  if (res.ok) {
    t.version = res.body.trip.version;
    t.status = res.body.trip.status;
    refreshEditing(res.body.trip);
    showStatus();
    loadTrips();
  } else if (res.status === 409 && res.body?.trip) {
    t.version = res.body.trip.version;
    t.status = res.body.trip.status;
    showStatus();
    say("Your car already has this trip. You can stop it on the car.");
  } else failed(res);
});

async function loadTrips() {
  const res = await api.trips();
  if (!res.ok) return;
  const trips = Array.isArray(res.body.trips) ? res.body.trips : [];
  $("recent").hidden = !trips.length;
  const list = $("trips");
  list.replaceChildren();
  const now = Date.now();
  for (const saved of trips) {
    refreshEditing(saved);
    const t = saved.trip || {};
    const li = el("li", S.editing && S.editing.id === saved.id ? "current" : "");
    const body = el("div", "body");
    body.append(el("span", "name", t.name || "Trip"));
    body.append(el("span", "detail", `${fmt.statusText(saved.status)} · ${fmt.ago(saved.updated, now)}`));
    const n = Array.isArray(t.stops) ? t.stops.length : 0;
    const facts = [n === 1 ? "1 charging stop" : `${n} charging stops`];
    if (t.planned) facts.push(dist(t.planned.km), fmt.duration(t.planned.min));
    body.append(el("span", "detail", facts.join(" · ")));
    li.append(body);
    const acts = el("div", "acts");
    acts.append(
      button("Open", "ghost small", () => { openSaved(saved); window.scrollTo({ top: 0, behavior: "smooth" }); }),
      button("Delete", "ghost small danger", () => deleteSaved(saved)),
    );
    li.append(acts);
    list.append(li);
  }
}

/** A saved trip into the planner, to change and send again. */
function openSaved(saved) {
  stopPlanning();
  forgetPlan();
  Object.assign(S, stateFromSaved(saved));
  S.editingTrip = JSON.stringify(saved.trip);
  S.custom = true;
  if (S.origin) {
    S.mine = false;
    radio("fromOther", "fromMine");
    $("fromForm").hidden = false;
    $("fromQ").value = S.origin.name;
    $("fromNow").textContent = `Starting from ${S.origin.name}.`;
  } else {
    S.here = null; // where the phone is now, not when the page was loaded
    useMine();
  }
  showDestination();
  setProfile(S.profile);
  setSelect("soc", S.startSoc);
  setSelect("reserve", S.reserve);
  render();
  updateGo();
  // keep showing the live status only when this is the trip being watched
  if (!S.sent || S.sent.id !== saved.id) {
    S.sent = null;
    stopWatching();
    showStatus();
  }
  plan(true);
}

async function deleteSaved(saved) {
  if (!window.confirm(`Delete “${saved.trip?.name || "this trip"}”?`)) return;
  const res = await api.remove(saved.id);
  if (!res.ok && res.status !== 404) return failed(res);
  if (S.editing && S.editing.id === saved.id) {
    S.editing = null;
    renderSend();
  }
  if (S.sent && S.sent.id === saved.id) {
    S.sent = null;
    stopWatching();
    showStatus();
  }
  loadTrips();
}

// ── Units ──────────────────────────────────────────────────────

function renderUnits() {
  $("units").textContent = units === "mi" ? "Show kilometres" : "Show miles";
}
$("units").addEventListener("click", () => {
  units = units === "mi" ? "km" : "mi";
  store("plan.units", units);
  renderUnits();
  if (S.result) render();
  loadTrips();
});

start();
