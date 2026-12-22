// The planner page's state to and from the server's shapes: the suggester's request (POST /api/maps/trip/suggest)
// and trip JSON v1 (POST/PUT /api/maps/trip; validateTrip in src/trip.ts). Pure, so the tests can import it.
import { CHARGER_ID, inOrder } from "./stops.js";

const MAX_NAME = 120;
const clamp = (v, lo, hi) => Math.min(hi, Math.max(lo, v));
const finite = (v) => typeof v === "number" && Number.isFinite(v);
const round1 = (v) => Math.round(v * 10) / 10;

function cleanName(v, fallback) {
  const s = String(v ?? "").replace(/[\u0000-\u001f\u007f-\u009f\u200b-\u200f\u202a-\u202e\u2060-\u2069\ufeff]/g, " ").replace(/\s+/g, " ").trim();
  return [...s].slice(0, MAX_NAME).join("") || fallback;
}

function place(p, fallback) {
  return { name: cleanName(p.name, fallback), lat: Number(p.lat), lon: Number(p.lon) };
}

/** A short name for a trip: "Pullman to Othello", or "To Othello". */
export function tripName(origin, destination) {
  const to = cleanName(destination?.name, "Destination").split(",")[0];
  const from = origin && !origin.mine ? cleanName(origin.name, "").split(",")[0] : "";
  return cleanName(from ? `${from} to ${to}` : `To ${to}`, "Trip");
}

/**
 * The suggester's request body. state: { origin, destination, profile, startSoc, reserve, stops }.
 * withStops: route through the owner's stops (their order) instead of asking for suggestions. includeChargers: also
 * list the chargers along the route (always for suggestions; for the owner's stops only when the list is needed again,
 * e.g. after opening a saved trip).
 */
export function suggestBody(state, withStops, includeChargers = !withStops) {
  /** @type {Record<string, any>} */
  const body = {
    origin: { lat: state.origin.lat, lon: state.origin.lon },
    destination: { lat: state.destination.lat, lon: state.destination.lon },
    profile: state.profile === "eco" ? "eco" : "fastest",
    start_soc_pct: clamp(Math.round(state.startSoc ?? 80), 1, 100),
    reserve_pct: clamp(Math.round(state.reserve ?? 15), 0, 50),
  };
  if (withStops) {
    body.stops = inOrder(state.stops).map((s) => ({
      lat: s.lat, lon: s.lon, name: s.name, ...(s.charger_id ? { charger_id: s.charger_id } : {}), ...(finite(s.kw) ? { kw: s.kw } : {}),
    }));
  }
  body.include_chargers = withStops ? includeChargers === true : true;
  return body;
}

/** The inputs a plan is made for, as one string: a result only fits the page while this is still the same. */
export function inputsKey(state) {
  const at = (p) => (p ? [p.lat, p.lon] : null);
  return JSON.stringify([at(state.origin), at(state.destination), state.profile, state.startSoc, state.reserve]);
}

/**
 * Trip JSON v1 from the page's state and the last suggester answer (result). The car works out the charge-to % on
 * its own; the est_* numbers are only the server's estimate, kept for showing. A start from the phone's own location is
 * saved as null (from wherever the car is), so it isn't an old fixed place when the trip is opened again.
 */
export function buildTrip(state, result) {
  const stops = inOrder(state.stops).map((s, i) => ({
    name: cleanName(s.name, `Stop ${i + 1}`),
    lat: Number(s.lat),
    lon: Number(s.lon),
    charger_id: typeof s.charger_id === "string" && CHARGER_ID.test(s.charger_id) ? s.charger_id : null,
    kw: finite(s.kw) && s.kw >= 1 && s.kw <= 1000 ? Math.round(s.kw) : null,
    km_from_start: finite(s.km_from_start) && s.km_from_start >= 0 ? round1(Math.min(s.km_from_start, 20000)) : null,
    est_arrive_pct: finite(s.est_arrive_pct) ? clamp(Math.round(s.est_arrive_pct), -100, 100) : null,
    est_charge_to_pct: finite(s.est_charge_to_pct) ? clamp(Math.round(s.est_charge_to_pct), 10, 100) : null,
  }));
  const route = result?.route;
  // the profile of the route the phone showed: an Eco route much slower than the fastest one falls back to fastest
  const profile = (result?.profile_used ?? state.profile) === "eco" ? "eco" : "fastest";
  return {
    v: 1,
    name: tripName(state.origin, state.destination),
    origin: state.origin && !state.origin.mine ? place(state.origin, "Start") : null,
    destination: place(state.destination, "Destination"),
    profile,
    stops,
    start_soc_pct: finite(state.startSoc) ? clamp(Math.round(state.startSoc), 1, 100) : null,
    reserve_pct: finite(state.reserve) ? clamp(Math.round(state.reserve), 0, 50) : null,
    planned: route && finite(route.km) && finite(route.min) ? { km: round1(clamp(route.km, 0, 20000)), min: Math.round(clamp(route.min, 0, 30000)) } : null,
  };
}

/** A saved trip ({ id, version, status, trip }) back into the page's state, for editing. */
export function stateFromSaved(saved) {
  const t = saved.trip;
  return {
    origin: t.origin ? { name: t.origin.name, lat: t.origin.lat, lon: t.origin.lon } : null,
    destination: { name: t.destination.name, lat: t.destination.lat, lon: t.destination.lon },
    profile: t.profile === "eco" ? "eco" : "fastest",
    startSoc: finite(t.start_soc_pct) ? t.start_soc_pct : 80,
    reserve: finite(t.reserve_pct) ? t.reserve_pct : 15,
    stops: (t.stops ?? []).map((s) => ({ ...s, est_charge_min: null })),
    editing: { id: saved.id, version: saved.version },
  };
}

/** The If-Match / ETag value of a saved trip. */
export const etag = (id, version) => `"${id}.${version}"`;
