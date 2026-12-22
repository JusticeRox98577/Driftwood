/**
 * Charging stop suggestions for "Trip from your phone" (POST /api/maps/trip/suggest, trip.ts): a TypeScript port of
 * the car's own planner, so the phone is offered the stops Driftwood itself would pick. Pure (no I/O), so unit-tested.
 *
 * Ported from driftwood/android/app/src/main/java/org/oceanlive/nova/route/:
 *   StopPlanner.kt     plan(), pctAt(), kmAtPct(), minutesTable(): line for line (the same dynamic programme over
 *                      (candidate, whole battery %), the same 4 min overhead per stop, arrivals rounded down).
 *   ChargeCurve.kt     OCEAN_DEFAULT, tempFactor(), kwAt(), minutesToCharge(): the same numbers.
 *   EnergyModel.kt     segmentWh() and predict() with the prior fit (EnergyParams defaults, PRIOR_SD, SIGMA0,
 *                      FLOOR_FRACTION), cautious = mean + z sd; seasonalC() for the temperature.
 *   Polyline.kt        ProfileBuilder.cruiseKmh() and build(): 1 km segments, the router's time scaled to its total
 *                      (0.7..1.5), cruise speed from the posted limit, capped at 140 (105 on the Eco route).
 *   CorridorChargers   usable(), maybeDc() (the DC_NETWORKS list), prune() (3 per 25 km), MAYBE_DC_KW.
 *   PlanBuilder.kt     candidates (detour = off-route km x 1.3 at 40 km/h and 190 Wh/km), the plan, and the expected
 *                      (mean) arrival and charge-to % per stop.
 *   RouteModels.kt     RouteCharger.kw (listed power, else 50 kW for a DC plug or DC network, else 11 kW).
 *
 * Differences from the car, on purpose (the server doesn't have the car's data):
 *   - Energy: the Ocean's prior model, not the car's own fit learnt from its trips (the car's fit stays within
 *     0.85..1.40 of the prior anyway). Usable pack 106.5 kWh.
 *   - Charging: the default Ocean DC curve, not the curve learnt from the car's own sessions.
 *   - Weather: no forecast and no wind. The temperature is the phone's temp_c if given, else the car's seasonal
 *     default (EnergyModel.seasonalC) for the start's latitude and month.
 *   - Chargers: the gateway's chargers-along (OSM + OCM) is used for the whole route; OSM access/operational tags
 *     aren't in its answer, so private or broken sites are not filtered out here (the car does filter them).
 *   - Charger km along the route is measured on the full polyline (the car uses its 1 km segment starts).
 * The car always re-plans the charge-to % itself when the trip starts (owner decision: the car computes it); the
 * phone shows these numbers as an estimate only.
 */

export const LEVELS = 101;
const INF = Number.MAX_VALUE / 4;
export const STOP_OVERHEAD_MIN = 4.0;
export const USABLE_KWH = 106.5;

// ── Charge curve (ChargeCurve.kt) ─────────────────────────────────

export const CURVE = {
  socPts: [0, 5, 10, 20, 30, 40, 50, 60, 70, 80, 90, 95, 100],
  kw: [120, 150, 175, 182, 175, 160, 145, 125, 105, 80, 45, 28, 8],
};
const STEP_PCT = 0.5;
const AC_MAX_KW = 22.0;
const ONBOARD_AC_KW = 11.0;
const AC_EFF = 0.9;
const CHARGER_EFFECTIVE = 0.92;
const PEAK_KW = Math.max(...CURVE.kw);

export function tempFactor(tempC: number | null): number {
  if (tempC === null || tempC >= 20) return 1.0;
  return Math.min(1.0, Math.max(0.35, 1.0 - (20 - tempC) * 0.016));
}

function carKwAt(socPct: number): number {
  const p = CURVE.socPts;
  const s = Math.min(p[p.length - 1], Math.max(p[0], socPct));
  let i = 1;
  while (i < p.length - 1 && p[i] < s) i++;
  const f = (s - p[i - 1]) / (p[i] - p[i - 1]);
  return CURVE.kw[i - 1] + (CURVE.kw[i] - CURVE.kw[i - 1]) * f;
}

export function kwAt(socPct: number, chargerKw: number, tempC: number | null): number {
  const car = Math.min(carKwAt(socPct), PEAK_KW * tempFactor(tempC));
  const station = chargerKw <= AC_MAX_KW ? Math.min(chargerKw, ONBOARD_AC_KW) * AC_EFF : chargerKw * CHARGER_EFFECTIVE;
  return Math.max(0.5, Math.min(car, station));
}

export function minutesToCharge(fromPct: number, toPct: number, chargerKw: number, tempC: number | null, usableKwh = USABLE_KWH): number {
  const a = Math.min(100, Math.max(0, fromPct));
  const b = Math.min(100, Math.max(0, toPct));
  if (b <= a) return 0;
  let s = a;
  let hours = 0;
  while (s < b - 1e-9) {
    const step = Math.min(STEP_PCT, b - s);
    hours += (usableKwh * step) / 100 / kwAt(s + step / 2, chargerKw, tempC);
    s += step;
  }
  return hours * 60;
}

/** StopPlanner.minutesTable: cumulative minutes from 0 %, 101 entries. */
export function minutesTable(chargerKw: number, tempC: number | null, usableKwh = USABLE_KWH): number[] {
  const m = new Array<number>(LEVELS).fill(0);
  for (let x = 1; x < LEVELS; x++) m[x] = m[x - 1] + minutesToCharge(x - 1, x, chargerKw, tempC, usableKwh);
  return m;
}

// ── Stop planner (StopPlanner.kt) ─────────────────────────────────

export interface Candidate {
  kmAlong: number;
  /** One way, route to charger. */
  detourPct: number;
  detourMin: number;
  /** 101 entries. */
  minutesFrom0: number[];
}

export interface PlanInput {
  boundKm: number[];
  cumPct: number[];
  startSoc: number;
  reservePct: number;
  stopMinPct: number;
  candidates: Candidate[];
  maxChargePct?: number;
}

export interface PlannedStop {
  candidate: number;
  arrivePct: number;
  departPct: number;
  minutes: number;
}

export interface PlanOutput {
  feasible: boolean;
  stops: PlannedStop[];
  arrivalPct: number;
  chargeMinutes: number;
  detourMinutes: number;
  gapAtKm: number | null;
}

const cmin = (c: Candidate, from: number, to: number) => (to <= from ? 0 : c.minutesFrom0[to] - c.minutesFrom0[from]);

export function pctAt(boundKm: number[], cumPct: number[], km: number): number {
  if (km <= boundKm[0]) return cumPct[0];
  if (km >= boundKm[boundKm.length - 1]) return cumPct[cumPct.length - 1];
  let lo = 0;
  let hi = boundKm.length - 1;
  while (hi - lo > 1) {
    const mid = (lo + hi) >>> 1;
    if (boundKm[mid] <= km) lo = mid;
    else hi = mid;
  }
  const f = (km - boundKm[lo]) / Math.max(1e-9, boundKm[hi] - boundKm[lo]);
  return cumPct[lo] + (cumPct[hi] - cumPct[lo]) * f;
}

export function kmAtPct(boundKm: number[], cumPct: number[], pct: number): number {
  if (pct <= cumPct[0]) return boundKm[0];
  for (let k = 1; k < cumPct.length; k++) {
    if (cumPct[k] >= pct) {
      const f = (pct - cumPct[k - 1]) / Math.max(1e-9, cumPct[k] - cumPct[k - 1]);
      return boundKm[k - 1] + (boundKm[k] - boundKm[k - 1]) * f;
    }
  }
  return boundKm[boundKm.length - 1];
}

export function plan(input: PlanInput): PlanOutput {
  const b = input.boundKm;
  const u = input.cumPct;
  const total = u[u.length - 1];
  const direct = input.startSoc - total;
  if (direct >= input.reservePct) return { feasible: true, stops: [], arrivalPct: direct, chargeMinutes: 0, detourMinutes: 0, gapAtKm: null };

  const cs = input.candidates;
  const c = cs.length;
  const at = cs.map((x) => pctAt(b, u, x.kmAlong));
  const maxS = Math.min(100, Math.max(1, input.maxChargePct ?? 100));
  const arr = Array.from({ length: c }, () => new Array<number>(LEVELS).fill(INF));
  const arrFrom = Array.from({ length: c }, () => new Array<number>(LEVELS).fill(-2));
  const dep = Array.from({ length: c }, () => new Array<number>(LEVELS).fill(INF));
  const depFrom = Array.from({ length: c }, () => new Array<number>(LEVELS).fill(-1));
  const minArrive = input.stopMinPct;

  for (let i = 0; i < c; i++) {
    const a = Math.floor(input.startSoc - at[i] - cs[i].detourPct);
    if (a >= minArrive && a >= 0) {
      const ai = Math.min(a, 100);
      arr[i][ai] = cs[i].detourMin;
      arrFrom[i][ai] = -1;
    }
  }
  for (let i = 0; i < c; i++) {
    for (let j = 0; j < i; j++) {
      if (cs[j].kmAlong > cs[i].kmAlong) continue;
      const used = at[i] - at[j] + cs[j].detourPct + cs[i].detourPct;
      if (used > 100) continue;
      const dj = dep[j];
      for (let s = 0; s <= 100; s++) {
        const t = dj[s];
        if (t >= INF) continue;
        const a = Math.floor(s - used);
        if (a < minArrive || a < 0) continue;
        const tt = t + cs[j].detourMin + cs[i].detourMin;
        if (tt < arr[i][a]) {
          arr[i][a] = tt;
          arrFrom[i][a] = j * LEVELS + s;
        }
      }
    }
    const m = cs[i].minutesFrom0;
    let best = INF;
    let bestA = -1;
    for (let s = 0; s <= maxS; s++) {
      if (arr[i][s] < INF && arr[i][s] - m[s] < best) {
        best = arr[i][s] - m[s];
        bestA = s;
      }
      if (bestA >= 0) {
        dep[i][s] = best + m[s] + STOP_OVERHEAD_MIN;
        depFrom[i][s] = bestA;
      }
    }
  }
  let bestT = INF;
  let bestI = -1;
  let bestS = -1;
  let bestArr = 0;
  for (let i = 0; i < c; i++) {
    const rest = total - at[i] + cs[i].detourPct;
    for (let s = 0; s <= maxS; s++) {
      const t = dep[i][s];
      if (t >= INF) continue;
      const fin = s - rest;
      if (fin < input.reservePct) continue;
      const tt = t + cs[i].detourMin;
      if (tt < bestT - 1e-9) {
        bestT = tt;
        bestI = i;
        bestS = s;
        bestArr = fin;
      }
    }
  }
  if (bestI < 0) {
    let reachKm = kmAtPct(b, u, input.startSoc - input.reservePct);
    for (let i = 0; i < c; i++) {
      let s = -1;
      for (let x = maxS; x >= 0; x--) if (dep[i][x] < INF) { s = x; break; }
      if (s < 0) continue;
      reachKm = Math.max(reachKm, kmAtPct(b, u, at[i] + s - cs[i].detourPct - input.reservePct));
    }
    return { feasible: false, stops: [], arrivalPct: direct, chargeMinutes: 0, detourMinutes: 0, gapAtKm: reachKm };
  }
  const stops: PlannedStop[] = [];
  let i = bestI;
  let s = bestS;
  for (;;) {
    const a = depFrom[i][s];
    stops.push({ candidate: i, arrivePct: a, departPct: s, minutes: cmin(cs[i], a, s) });
    const from = arrFrom[i][a];
    if (from < 0) break;
    i = Math.floor(from / LEVELS);
    s = from % LEVELS;
  }
  stops.reverse();
  const detourMinutes = stops.reduce((t, x) => t + 2 * cs[x.candidate].detourMin, 0);
  return { feasible: true, stops, arrivalPct: bestArr, chargeMinutes: stops.reduce((t, x) => t + x.minutes, 0), detourMinutes, gapAtKm: null };
}

// ── Energy (EnergyModel.kt, prior fit) ────────────────────────────

export const PRIOR = { rollWhKm: 80, aeroWhKm100: 127, auxKw: 0.35, heatKwPerC: 0.15, coolKwPerC: 0.08, massKg: 2434 + 90, etaDrive: 0.88, etaRegen: 0.65 };
const PRIOR_SD = [12, 12, 0.25, 0.08, 0.06];
const HEAT_BASE_C = 16;
const COOL_BASE_C = 24;
const NEUTRAL_C = 18;
const REF_KM = 30;
const G = 9.81;
const SIGMA0 = 25;
const FLOOR_FRACTION = 0.04;
const MIN_PRIOR_FRACTION = 0.85;
const MAX_WH_KM = 450;

const coldRollFactor = (t: number | null) => 1 + 0.004 * Math.max(0, 15 - (t ?? NEUTRAL_C));
const airDensityRatio = (t: number | null) => 288.15 / Math.min(333.15, Math.max(223.15, 273.15 + (t ?? 15)));
const priorFlatWhKm = (v: number) => PRIOR.rollWhKm + (PRIOR.aeroWhKm100 * v * v) / 10_000;
function saneFactor(stillWhKm: number, v: number): number {
  if (!(stillWhKm > 0)) return 1;
  const lo = MIN_PRIOR_FRACTION * priorFlatWhKm(v);
  return Math.min(MAX_WH_KM, Math.max(Math.min(lo, MAX_WH_KM), stillWhKm)) / stillWhKm;
}
const climateKw = (t: number | null) => {
  const x = t ?? NEUTRAL_C;
  return PRIOR.heatKwPerC * Math.max(0, HEAT_BASE_C - x) + PRIOR.coolKwPerC * Math.max(0, x - COOL_BASE_C);
};

/** EnergyModel.segmentWh (primitives), prior parameters, no wind. */
export function segmentWh(lenKm: number, speedKmh: number, dElevM: number, tempC: number | null, timeKmh = speedKmh): number {
  const v = Math.min(200, Math.max(5, speedKmh));
  const hours = lenKm / Math.min(200, Math.max(3, timeKmh));
  const roll = PRIOR.rollWhKm * coldRollFactor(tempC);
  const aero100 = PRIOR.aeroWhKm100 * airDensityRatio(tempC);
  const k = saneFactor(roll + (aero100 * v * v) / 10_000, v);
  const resistPack = (roll + (aero100 * v * Math.abs(v)) / 10_000) * k * lenKm;
  const wheel = resistPack * PRIOR.etaDrive + (PRIOR.massKg * G * dElevM) / 3600;
  const drive = wheel >= 0 ? wheel / PRIOR.etaDrive : wheel * PRIOR.etaRegen;
  return drive + (PRIOR.auxKw + climateKw(tempC)) * hours * 1000;
}

/** EnergyModel.seasonalC: a cautious temperature for the month (1..12) without a forecast or sensor. */
export function seasonalC(month: number, lat: number | null): number {
  const m = (lat ?? 45) < 0 ? ((month - 1 + 6) % 12) + 1 : month;
  if (m === 12 || m === 1 || m === 2) return 0;
  if (m === 3 || m === 11) return 5;
  if (m === 4 || m === 10) return 10;
  if (m === 5 || m === 9) return 15;
  return 20;
}

// ── Route profile (Polyline.kt ProfileBuilder) ────────────────────

export const MAX_CRUISE_KMH = 140;
/** A road without a speed limit ("none"): the car's own figure (GatewayParse.kt NO_LIMIT_CRUISE_KMH). */
export const NO_LIMIT_CRUISE_KMH = 130;
export const ECO_TOP_SPEED_KMH = 105;

export function cruiseKmh(vT: number, limit: number | null): number {
  if (limit !== null && limit >= 88) return Math.max(vT, limit + 5);
  if (limit !== null && limit >= 60) return Math.max(vT, limit);
  if (limit !== null) return vT;
  if (vT >= 95) return vT + 8;
  if (vT >= 65) return Math.max(vT, 97);
  return vT;
}

export interface Segment {
  startKm: number;
  lenKm: number;
  /** The router's speed (time). */
  speedKmh: number;
  /** The drag speed. */
  cruiseKmh: number;
  dElevM: number;
}

type Step = { km_from_start: number; kmh: number | null | "none" };
/** The value of a step list ({km_from_start, kmh}) at km, null where it isn't known. noLimit: what "none" stands for. */
function stepAt(list: Step[] | null | undefined, km: number, noLimit: number | null = null): number | null {
  if (!list?.length) return null;
  let v: number | null = null;
  for (const s of list) {
    if (s.km_from_start > km) break;
    v = s.kmh === "none" ? noLimit : typeof s.kmh === "number" && s.kmh > 0 ? s.kmh : null;
  }
  return v;
}

export interface RouteForProfile {
  km: number;
  min: number;
  speeds?: Step[] | null;
  edge_speeds?: Step[] | null;
  speed_limits?: Step[] | null;
  elevation?: { step_km: number; m: (number | null)[] } | null;
}

/** The heights, unknown ones filled from the one before (at the start: the first known one), as in RouteParse.fillGaps;
 *  null when none is known. */
function knownHeights(e: RouteForProfile["elevation"]): { step_km: number; m: number[] } | null {
  if (!e || !(e.step_km > 0)) return null;
  let last = e.m.find((x) => x !== null) ?? null;
  if (last === null) return null;
  return { step_km: e.step_km, m: e.m.map((x) => (last = x ?? last!)) };
}

function elevAt(e: { step_km: number; m: number[] } | null, km: number): number {
  if (!e) return 0;
  const x = Math.min(e.m.length - 1, Math.max(0, km / e.step_km));
  const i = Math.min(e.m.length - 1, Math.floor(x));
  const j = Math.min(e.m.length - 1, i + 1);
  return e.m[i] + (e.m[j] - e.m[i]) * (x - i);
}

/** ~1 km segments with the router's speed scaled to its total time, the drag speed and the climb. */
export function buildProfile(r: RouteForProfile, topSpeedKmh = 0): Segment[] {
  const total = r.km;
  if (!(total > 0)) return [];
  const n = Math.max(1, Math.ceil(total - 0.05));
  const heights = knownHeights(r.elevation);
  const segs: Segment[] = [];
  let timeH = 0;
  for (let i = 0; i < n; i++) {
    const a = i;
    const b = i === n - 1 ? total : Math.min(total, i + 1);
    const mid = (a + b) / 2;
    // the edge speeds are missing where a piece of the trace failed: the maneuver's speed there (GatewayParse.route)
    const v = stepAt(r.edge_speeds, mid) ?? stepAt(r.speeds, mid) ?? 50;
    const len = b - a;
    timeH += len / Math.min(200, Math.max(3, v));
    segs.push({ startKm: a, lenKm: len, speedKmh: v, cruiseKmh: 0, dElevM: elevAt(heights, b) - elevAt(heights, a) });
  }
  const tScale = r.min > 0 && timeH > 0 ? Math.min(1.5, Math.max(0.7, r.min / 60 / timeH)) : 1;
  for (const s of segs) {
    const vT = Math.min(160, Math.max(5, s.speedKmh / tScale));
    s.speedKmh = vT;
    const limit = stepAt(r.speed_limits, s.startKm + s.lenKm / 2, NO_LIMIT_CRUISE_KMH);
    let vE = Math.min(MAX_CRUISE_KMH, Math.max(5, cruiseKmh(vT, limit)));
    if (topSpeedKmh > 0) vE = Math.min(vE, topSpeedKmh);
    s.cruiseKmh = Math.max(vE, Math.min(vT, MAX_CRUISE_KMH));
  }
  return segs;
}

// ── Chargers (CorridorChargers.kt) ────────────────────────────────

export const MAYBE_DC_KW = 50;
const MAYBE_NEAR_KM = 10;
const BUCKET_KM = 25;
const PER_BUCKET = 3;
export const DETOUR_FACTOR = 1.3;
const DETOUR_KMH = 40;
const DETOUR_WH_PER_KM = 190;
export const DC_NETWORKS = [
  "electrify america", "electrify canada", "evgo", "ionna", "francis energy", "rivian adventure", "rivian charging",
  "mercedes-benz high-power", "mercedes-benz hpc", "mercedes benz high power", "pilot", "flying j", "love's", "loves travel",
  "bp pulse", "circle k", "walmart", "sam's club", "ev connect fast", "shell recharge fast", "petro-canada", "flo fast",
  // Europe
  "ionity", "fastned", "allego", "enbw", "aral pulse", "instavolt", "gridserve", "electra", "atlante", "zunder",
  "powerdot", "e.on", "clever", "ewe go", "osprey", "tesla supercharger",
];
/** Roughly Europe (south, west, north, east): there most Superchargers take CCS2 cars, so a name-only one may be DC. */
const EUROPE: [number, number, number, number] = [34, -25, 72, 45];
const inEurope = (lat: number, lon: number) => lat >= EUROPE[0] && lat <= EUROPE[2] && lon >= EUROPE[1] && lon <= EUROPE[3];
/** A network name as a whole word or phrase ("electra" isn't in "electrify"; "pilot" isn't in "autopilot"). */
const hasName = (text: string, name: string) => {
  const i = text.indexOf(name);
  if (i < 0) return false;
  const word = (c: string | undefined) => c !== undefined && /[a-z0-9]/.test(c);
  for (let at = i; at >= 0; at = text.indexOf(name, at + 1)) {
    if (!word(text[at - 1]) && !word(text[at + name.length])) return true;
  }
  return false;
};
const CCS = new Set(["type2_combo", "type1_combo", "ccs", "tesla_supercharger_ccs"]);
const DC_PLUGS = new Set([...CCS, "chademo", "tesla_supercharger", "nacs", "j3400"]);

/** A charger from the gateway's chargers-along answer, where it meets the route. */
export interface AlongCharger {
  id: string;
  name: string | null;
  operator: string | null;
  lat: number;
  lon: number;
  kw: number | null;
  plugs: { type: string }[];
  km_from_start: number;
  off_route_km: number;
}

export function maybeDc(c: AlongCharger): boolean {
  if (c.kw !== null || c.plugs.length) return false;
  const text = [c.name, c.operator].filter(Boolean).join(" ").toLowerCase();
  // Superchargers: Tesla-only in North America (NACS), mostly open to CCS2 cars in Europe
  if ((text.includes("tesla") || text.includes("supercharger")) && !inEurope(c.lat, c.lon)) return false;
  return DC_NETWORKS.some((n) => hasName(text, n));
}

const dcFast = (c: AlongCharger) => (c.kw !== null ? c.kw >= 40 : c.plugs.some((p) => DC_PLUGS.has(p.type)));

export function usable(c: AlongCharger, minKw: number): boolean {
  if (!dcFast(c) && !maybeDc(c)) return false;
  if ((c.kw ?? 50) < minKw) return false;
  if (c.plugs.length && !c.plugs.some((p) => CCS.has(p.type))) return false;
  return true;
}

/** RouteCharger.kw */
export function plannedKw(c: AlongCharger): number {
  if (c.kw !== null) return c.kw;
  return c.plugs.some((p) => DC_PLUGS.has(p.type)) || maybeDc(c) ? MAYBE_DC_KW : 11;
}

export function prune(list: AlongCharger[], minKw: number): AlongCharger[] {
  const ok = list.filter((c) => usable(c, minKw));
  const known = ok.filter((c) => !maybeDc(c));
  const maybe = ok.filter((m) => maybeDc(m) && !known.some((k) => Math.abs(k.km_from_start - m.km_from_start) <= MAYBE_NEAR_KM));
  const buckets = new Map<number, AlongCharger[]>();
  for (const c of [...known, ...maybe]) {
    const k = Math.floor(c.km_from_start / BUCKET_KM);
    if (!buckets.has(k)) buckets.set(k, []);
    buckets.get(k)!.push(c);
  }
  const out: AlongCharger[] = [];
  for (const g of buckets.values()) {
    g.sort((a, b) => Number(maybeDc(a)) - Number(maybeDc(b)) || Math.min(plannedKw(b), 250) - Math.min(plannedKw(a), 250) || a.off_route_km - b.off_route_km);
    out.push(...g.slice(0, PER_BUCKET));
  }
  return out.sort((a, b) => a.km_from_start - b.km_from_start);
}

// ── The whole suggestion (PlanBuilder.build) ──────────────────────

export interface SuggestOptions {
  startSocPct: number;
  reservePct: number;
  stopMinPct: number;
  minKw: number;
  cautiousZ: number;
  tempC: number | null;
  /** 105 on the Eco route (its cruise is capped there), else 0. */
  topSpeedKmh: number;
}

export interface SuggestedStop {
  charger: AlongCharger;
  kw: number;
  powerUnknown: boolean;
  /** Expected (mean consumption) battery % on arrival and when leaving. */
  arrivePct: number;
  chargeToPct: number;
  chargeMin: number;
}

export interface Suggestion {
  feasible: boolean;
  stops: SuggestedStop[];
  arrivalPct: number;
  cautiousArrivalPct: number;
  chargeMin: number;
  detourMin: number;
  gapAtKm: number | null;
  energyKwh: number;
  considered: number;
}

/** Cautious factor: (mean + z sd) / mean with the prior fit's uncertainty (EnergyModel.predict). */
export function cautiousFactor(segs: Segment[], tempC: number | null, z: number): { factor: number; kwh: number } {
  let wh = 0;
  const g = [0, 0, 0, 0, 0];
  let km = 0;
  for (const s of segs) {
    wh += segmentWh(s.lenKm, s.cruiseKmh, s.dElevM, tempC, s.speedKmh);
    const v = Math.min(200, Math.max(5, s.cruiseKmh));
    const h = s.lenKm / Math.min(200, Math.max(3, s.speedKmh));
    const t = tempC ?? NEUTRAL_C;
    g[0] += s.lenKm * coldRollFactor(tempC);
    g[1] += ((v * Math.abs(v)) / 10_000) * airDensityRatio(tempC) * s.lenKm;
    g[2] += h * 1000;
    g[3] += Math.max(0, HEAT_BASE_C - t) * h * 1000;
    g[4] += Math.max(0, t - COOL_BASE_C) * h * 1000;
    km += s.lenKm;
  }
  if (!(wh > 0) || !(km > 0)) return { factor: 1, kwh: Math.max(0, wh / 1000) };
  let paramVar = 0;
  for (let i = 0; i < 5; i++) paramVar += g[i] * g[i] * PRIOR_SD[i] * PRIOR_SD[i];
  const noiseWhKm = SIGMA0 * Math.sqrt(REF_KM / (REF_KM + km));
  const noiseVar = (noiseWhKm * km) ** 2;
  const floorVar = (FLOOR_FRACTION * wh) ** 2;
  const sd = Math.sqrt(Math.max(0, paramVar) + noiseVar + floorVar);
  return { factor: Math.max(1, (wh + z * sd) / wh), kwh: wh / 1000 };
}

/**
 * The stops the car's planner would pick on [segs] from [chargers] (already projected on the route), and the
 * expected arrival and charge-to % at each. [fixed]: the chargers are the owner's own picks on a route through them
 * (no pruning; their detour is 0 because the route already goes there).
 */
export function suggest(segs: Segment[], chargers: AlongCharger[], o: SuggestOptions, fixed = false): Suggestion {
  const usableKwh = USABLE_KWH;
  const segWh = segs.map((s) => segmentWh(s.lenKm, s.cruiseKmh, s.dElevM, o.tempC, s.speedKmh));
  const { factor, kwh } = cautiousFactor(segs, o.tempC, o.cautiousZ);
  const bound = [...segs.map((s) => s.startKm), segs.length ? segs[segs.length - 1].startKm + segs[segs.length - 1].lenKm : 0];
  const cum = (f: number) => {
    const out = [0];
    for (const w of segWh) out.push(out[out.length - 1] + (w * f) / (usableKwh * 10));
    return out;
  };
  const meanCum = cum(1);
  const cautCum = cum(factor);
  const cands = fixed ? [...chargers].sort((a, b) => a.km_from_start - b.km_from_start) : prune(chargers, o.minKw);
  const pctPerKm = DETOUR_WH_PER_KM / (usableKwh * 10);
  const detourKm = (c: AlongCharger) => (fixed ? 0 : c.off_route_km * DETOUR_FACTOR);
  const inputs: Candidate[] = cands.map((c) => ({
    kmAlong: c.km_from_start,
    detourPct: detourKm(c) * pctPerKm * factor,
    detourMin: (detourKm(c) / DETOUR_KMH) * 60,
    minutesFrom0: minutesTable(plannedKw(c), o.tempC, usableKwh),
  }));
  const out = plan({ boundKm: bound, cumPct: cautCum, startSoc: o.startSocPct, reservePct: o.reservePct, stopMinPct: o.stopMinPct, candidates: inputs });
  const stops: SuggestedStop[] = [];
  let soc = o.startSocPct;
  let prevKm = 0;
  let prevDetour = 0;
  for (const s of out.stops) {
    const c = cands[s.candidate];
    const arrive = soc - (pctAt(bound, meanCum, c.km_from_start) - pctAt(bound, meanCum, prevKm)) - prevDetour - detourKm(c) * pctPerKm;
    const depart = Math.max(s.departPct, arrive);
    const kw = plannedKw(c);
    stops.push({ charger: c, kw, powerUnknown: maybeDc(c), arrivePct: arrive, chargeToPct: depart, chargeMin: minutesToCharge(arrive, depart, kw, o.tempC, usableKwh) });
    soc = depart;
    prevKm = c.km_from_start;
    prevDetour = detourKm(c) * pctPerKm;
  }
  const arrival = soc - (meanCum[meanCum.length - 1] - pctAt(bound, meanCum, prevKm)) - prevDetour;
  return {
    feasible: out.feasible,
    stops: out.feasible ? stops : [],
    arrivalPct: out.feasible ? arrival : o.startSocPct - meanCum[meanCum.length - 1],
    cautiousArrivalPct: out.arrivalPct,
    chargeMin: out.feasible ? stops.reduce((t, s) => t + s.chargeMin, 0) : 0,
    detourMin: out.feasible ? out.detourMinutes : 0,
    gapAtKm: out.gapAtKm,
    energyKwh: kwh,
    considered: cands.length,
  };
}

/**
 * The fixed Eco rule (commit d55d83c, TripEnergy.kt EcoRule.extraAllowanceMin): Eco may take at most 20 % longer than
 * Fastest (at least 10 min on short trips). A slower "eco" route is a detour, not a saving.
 */
export const ECO_MAX_EXTRA_FRACTION = 0.2;
export const ECO_MIN_EXTRA_ALLOWANCE_MIN = 10;
export const ecoAllowanceMin = (fastestMin: number) => Math.max(ECO_MIN_EXTRA_ALLOWANCE_MIN, fastestMin * ECO_MAX_EXTRA_FRACTION);
export const ecoAllowed = (fastestMin: number, ecoMin: number) =>
  Number.isFinite(fastestMin) && Number.isFinite(ecoMin) && ecoMin - fastestMin <= ecoAllowanceMin(fastestMin);
