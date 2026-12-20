// Map shapes for the trip planner page (GeoJSON, [lon, lat] order). Pure, so the tests can import it.
import { stopNumber } from "./stops.js";

/** [[west, south], [east, north]] around the points, or null when there are none. */
export function bounds(points) {
  const ok = points.filter((p) => p && Number.isFinite(p.lat) && Number.isFinite(p.lon));
  if (!ok.length) return null;
  let w = Infinity, s = Infinity, e = -Infinity, n = -Infinity;
  for (const p of ok) {
    w = Math.min(w, p.lon); e = Math.max(e, p.lon);
    s = Math.min(s, p.lat); n = Math.max(n, p.lat);
  }
  return [[w, s], [e, n]];
}

/** The route as a GeoJSON line. */
export function routeLine(points) {
  return { type: "FeatureCollection", features: points.length > 1 ? [{ type: "Feature", properties: {}, geometry: { type: "LineString", coordinates: points.map((p) => [p.lon, p.lat]) } }] : [] };
}

/** Chargers as points: i (index in the list), stop (1..5, or 0), fast (usable for the planner). Stops that aren't
 *  in the list (a saved trip's stops) are added too, with i = -1. */
export function chargerPoints(chargers, stops) {
  const features = chargers.map((c, i) => ({
    type: "Feature",
    properties: { i, stop: stopNumber(stops, c), fast: c.usable !== false ? 1 : 0 },
    geometry: { type: "Point", coordinates: [c.lon, c.lat] },
  }));
  stops.forEach((s, j) => {
    if (!chargers.some((c) => stopNumber([s], c))) {
      features.push({ type: "Feature", properties: { i: -1, stop: j + 1, fast: 1 }, geometry: { type: "Point", coordinates: [s.lon, s.lat] } });
    }
  });
  return { type: "FeatureCollection", features };
}

/** Start and destination as points (kind "start" / "end"). */
export function endPoints(origin, destination) {
  const f = [];
  if (origin) f.push({ type: "Feature", properties: { kind: "start" }, geometry: { type: "Point", coordinates: [origin.lon, origin.lat] } });
  if (destination) f.push({ type: "Feature", properties: { kind: "end" }, geometry: { type: "Point", coordinates: [destination.lon, destination.lat] } });
  return { type: "FeatureCollection", features: f };
}
