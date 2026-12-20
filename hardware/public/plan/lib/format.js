// Plain-words formatting for the trip planner page. Pure, so the tests can import it.

const KM_PER_MI = 1.609344;

/** "mi" for places that drive in miles (US, UK, Liberia, Myanmar), else "km". */
export function defaultUnits(lang) {
  const region = String(lang || "").split(/[-_]/)[1]?.toUpperCase() ?? "";
  return ["US", "GB", "LR", "MM"].includes(region) ? "mi" : "km";
}

/** "45 min", "2 h", "2 h 32 min". */
export function duration(min) {
  const m = Math.max(0, Math.round(Number(min) || 0));
  if (m < 60) return `${m} min`;
  const h = Math.floor(m / 60);
  const r = m % 60;
  return r ? `${h} h ${r} min` : `${h} h`;
}

/** "177 mi" / "8.4 km": one decimal under 10, whole numbers above. */
export function distance(km, units = "km") {
  const v = units === "mi" ? (Number(km) || 0) / KM_PER_MI : Number(km) || 0;
  const s = v < 10 ? (Math.round(v * 10) / 10).toString() : Math.round(v).toString();
  return `${s} ${units}`;
}

/** "34 %", or "" when there is no number. */
export function pct(v) {
  return typeof v === "number" && Number.isFinite(v) ? `${Math.round(v)} %` : "";
}

/** "150 kW", or "power not listed". */
export function power(kw) {
  return typeof kw === "number" && kw > 0 ? `${Math.round(kw)} kW` : "power not listed";
}

/** What a trip's server status means, for the owner. */
export function statusText(status) {
  switch (status) {
    case "ready": return "Waiting for your car";
    case "picked_up": return "Your car has it";
    case "started": return "Your car started this trip";
    case "done": return "Trip finished";
    case "dismissed": return "Stopped";
    case "replaced": return "Replaced by a newer trip";
    default: return "";
  }
}

/** True when nothing more will happen to a trip by itself (the page stops checking on it). */
export function settled(status) {
  return status === "started" || status === "done" || status === "dismissed" || status === "replaced";
}

/** "just now", "5 min ago", "3 h ago", "yesterday", "4 days ago". */
export function ago(ms, now) {
  const s = Math.max(0, (now - ms) / 1000);
  if (s < 60) return "just now";
  if (s < 3600) return `${Math.floor(s / 60)} min ago`;
  if (s < 86400) return `${Math.floor(s / 3600)} h ago`;
  const d = Math.floor(s / 86400);
  return d === 1 ? "yesterday" : `${d} days ago`;
}
