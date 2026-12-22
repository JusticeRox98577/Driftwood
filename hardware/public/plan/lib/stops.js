// Charging stop choices on the trip planner page: the suggested stops from the server's planner (the same planner
// as the car, src/stopplan.ts), and the owner's own swaps, adds and removes. Pure, so the tests can import it.
// A stop or charger is {charger_id, name, lat, lon, kw, km_from_start, ...}; stops stay in driving order.

export const MAX_STOPS = 5;
/** The gateway's charger ids (the same rule as trip.ts CHARGER_ID). */
export const CHARGER_ID = /^(?:(?:node|way|relation)\/\d{1,15}|ocm\/\d{1,12})$/;

/** One key per charger: its id, or its position when it has none. */
export function keyOf(c) {
  if (c && typeof c.charger_id === "string" && c.charger_id) return c.charger_id;
  return `${Number(c?.lat).toFixed(5)},${Number(c?.lon).toFixed(5)}`;
}

// A stop's list_km: its km on the route the charger list was made for. Once the route goes through the owner's stops
// their km_from_start grows by the detours, while the list keeps the first route's, so only list_km compares with it.
const kmOf = (c) => [c.list_km, c.km_from_start].find((x) => typeof x === "number" && Number.isFinite(x)) ?? Infinity;

/**
 * The server's stops with their list_km. chargers: the list shown. before: the stops as they were sent, when the list
 * is older than this answer (leave it out when both came together).
 */
export function withListKm(stops, chargers, before = null) {
  const at = (list, s) => list.find((c) => keyOf(c) === keyOf(s));
  return stops.map((s) => ({ ...s, list_km: at(chargers, s)?.km_from_start ?? (before ? at(before, s)?.list_km : null) ?? s.km_from_start ?? null }));
}

/** Stops sorted in driving order (km from the start; ones without a km keep their order at the end). */
export function inOrder(stops) {
  return stops.map((s, i) => [s, i]).sort((a, b) => kmOf(a[0]) - kmOf(b[0]) || a[1] - b[1]).map((x) => x[0]);
}

/** The stop number (1..5) of a charger, or 0 when it isn't a stop. */
export function stopNumber(stops, c) {
  const k = keyOf(c);
  return stops.findIndex((s) => keyOf(s) === k) + 1;
}

/** A charger as a stop: only the fields a stop keeps. The estimates are cleared, the server works them out again. */
export function asStop(c) {
  return {
    charger_id: typeof c.charger_id === "string" && CHARGER_ID.test(c.charger_id) ? c.charger_id : null,
    name: String(c.name || "Charger"),
    lat: Number(c.lat),
    lon: Number(c.lon),
    kw: typeof c.kw === "number" && c.kw > 0 ? c.kw : typeof c.planned_kw === "number" && c.planned_kw > 0 ? c.planned_kw : null,
    km_from_start: typeof c.km_from_start === "number" ? c.km_from_start : null,
    list_km: typeof c.km_from_start === "number" ? c.km_from_start : null,
    est_arrive_pct: null,
    est_charge_to_pct: null,
    est_charge_min: null,
  };
}

/** Adds a charger. { stops } on success, { stops, error } when it can't be added (unchanged list). */
export function addStop(stops, c) {
  if (stopNumber(stops, c)) return { stops, error: "That charger is already a stop." };
  if (stops.length >= MAX_STOPS) return { stops, error: `A trip can have up to ${MAX_STOPS} charging stops. Remove one first.` };
  return { stops: inOrder([...stops, asStop(c)]) };
}

/** Removes stop i (0-based). */
export function removeStop(stops, i) {
  return stops.filter((_, j) => j !== i);
}

/** Puts charger c in place of stop i. A charger that is already another stop can't be used twice. */
export function swapStop(stops, i, c) {
  if (i < 0 || i >= stops.length) return { stops, error: "That stop isn't there any more." };
  const n = stopNumber(stops, c);
  if (n && n !== i + 1) return { stops, error: "That charger is already a stop." };
  const next = stops.slice();
  next[i] = asStop(c);
  return { stops: inOrder(next) };
}

/** The same stops (same chargers, same order)? Used to skip a re-plan when nothing changed. */
export function sameStops(a, b) {
  return a.length === b.length && a.every((s, i) => keyOf(s) === keyOf(b[i]));
}

/** The chargers list for the page: picked ones marked with their stop number, usable (fast) ones first if asked. */
export function chargerRows(chargers, stops, { fastOnly = false } = {}) {
  return chargers
    .filter((c) => !fastOnly || c.usable !== false || stopNumber(stops, c))
    .map((c) => ({ charger: c, stop: stopNumber(stops, c) }));
}
