import { describe, expect, it } from "vitest";
import {
  buildProfile,
  cruiseKmh,
  ecoAllowanceMin,
  ecoAllowed,
  maybeDc,
  minutesTable,
  minutesToCharge,
  plan,
  plannedKw,
  prune,
  seasonalC,
  segmentWh,
  suggest,
  usable,
  type AlongCharger,
  type Candidate,
} from "../src/stopplan";

const flat = (km: number, pctPerKm: number) => {
  const bound: number[] = [];
  const cum: number[] = [];
  for (let k = 0; k <= km; k++) {
    bound.push(k);
    cum.push(k * pctPerKm);
  }
  return { bound, cum };
};
const cand = (kmAlong: number, kw = 150, detourPct = 0, detourMin = 0): Candidate => ({ kmAlong, detourPct, detourMin, minutesFrom0: minutesTable(kw, 20) });
const ch = (id: string, km: number, extra: Partial<AlongCharger> = {}): AlongCharger => ({
  id, name: `C${id}`, operator: null, lat: 46.8, lon: -117, kw: 150, plugs: [{ type: "type1_combo" }], km_from_start: km, off_route_km: 0.5, ...extra,
});

describe("stop planner port (StopPlanner.kt)", () => {
  it("needs no stop when the battery reaches the destination with the reserve", () => {
    const { bound, cum } = flat(100, 0.2); // 20 % for the trip
    const out = plan({ boundKm: bound, cumPct: cum, startSoc: 80, reservePct: 15, stopMinPct: 10, candidates: [cand(50)] });
    expect(out).toMatchObject({ feasible: true, stops: [], arrivalPct: 60 });
  });

  it("picks one stop and charges just enough, with the 4 min overhead", () => {
    const { bound, cum } = flat(400, 0.2); // 80 % for the trip
    const out = plan({ boundKm: bound, cumPct: cum, startSoc: 80, reservePct: 15, stopMinPct: 10, candidates: [cand(100), cand(200), cand(300)] });
    expect(out.feasible).toBe(true);
    expect(out.stops).toHaveLength(1);
    const s = out.stops[0];
    // from the stop to the end it needs (400 - km) x 0.2 + 15 %
    const km = [100, 200, 300][s.candidate];
    expect(s.departPct).toBe(Math.ceil((400 - km) * 0.2 + 15));
    expect(out.arrivalPct).toBeGreaterThanOrEqual(15);
    expect(s.minutes).toBeCloseTo(minutesToCharge(s.arrivePct, s.departPct, 150, 20), 6);
  });

  it("says where the battery runs out when no plan reaches", () => {
    const { bound, cum } = flat(600, 0.3);
    const out = plan({ boundKm: bound, cumPct: cum, startSoc: 50, reservePct: 15, stopMinPct: 10, candidates: [] });
    expect(out.feasible).toBe(false);
    expect(out.gapAtKm).toBeCloseTo((50 - 15) / 0.3, 0);
  });

  it("charge curve: about 33 min from 10 to 80 % on a 350 kW charger, slower in the cold and on 50 kW", () => {
    const warm = minutesToCharge(10, 80, 350, 20);
    expect(warm).toBeGreaterThan(28);
    expect(warm).toBeLessThan(38);
    expect(minutesToCharge(10, 80, 350, -10)).toBeGreaterThan(warm);
    expect(minutesToCharge(10, 80, 50, 20)).toBeGreaterThan(warm * 2);
    const t = minutesTable(150, 20);
    expect(t).toHaveLength(101);
    expect(t[0]).toBe(0);
    for (let i = 1; i < 101; i++) expect(t[i]).toBeGreaterThan(t[i - 1]);
  });
});

describe("energy and profile port", () => {
  it("uses the Ocean's prior model: about 230 Wh/km at 108 km/h, more in the cold, less downhill", () => {
    const wh = segmentWh(1, 108, 0, 15, 100);
    expect(wh).toBeGreaterThan(220);
    expect(wh).toBeLessThan(245);
    expect(segmentWh(1, 108, 0, -5, 100)).toBeGreaterThan(wh);
    expect(segmentWh(1, 108, -30, 15, 100)).toBeLessThan(wh);
  });

  it("cruise speed follows the car's rule", () => {
    expect(cruiseKmh(74, 105)).toBe(110);
    expect(cruiseKmh(70, 70)).toBe(70);
    expect(cruiseKmh(100, null)).toBe(108);
    expect(cruiseKmh(80, null)).toBe(97);
    expect(cruiseKmh(40, null)).toBe(40);
  });

  it("builds 1 km segments whose time matches the router's, capped at 105 on the Eco route", () => {
    const segs = buildProfile({ km: 10.5, min: 6.3, speeds: [{ km_from_start: 0, kmh: 120 }], speed_limits: [{ km_from_start: 0, kmh: 130 }] });
    expect(segs).toHaveLength(11);
    const hours = segs.reduce((t, s) => t + s.lenKm / s.speedKmh, 0);
    expect(hours * 60).toBeCloseTo(6.3, 1);
    expect(segs[0].cruiseKmh).toBe(135);
    expect(buildProfile({ km: 3, min: 2, speeds: [{ km_from_start: 0, kmh: 120 }] }, 105)[0].cruiseKmh).toBeLessThanOrEqual(120);
    expect(seasonalC(1, 46.7)).toBe(0);
    expect(seasonalC(7, 46.7)).toBe(20);
    expect(seasonalC(7, -33)).toBe(0);
  });

  it("uses the maneuver speeds where the edge speeds are missing (a failed piece of the trace)", () => {
    const speeds = [{ km_from_start: 0, kmh: 125 }];
    const r = { km: 250, min: 120, speeds };
    const all = buildProfile({ ...r, edge_speeds: speeds });
    const gap = buildProfile({ ...r, edge_speeds: [{ km_from_start: 0, kmh: null }, { km_from_start: 190, kmh: 125 }] });
    expect(gap.map((s) => s.speedKmh)).toEqual(all.map((s) => s.speedKmh));
    expect(gap.map((s) => s.cruiseKmh)).toEqual(all.map((s) => s.cruiseKmh));
  });

  it("takes a road without a limit as 130, like the car, and an unknown limit from the speed", () => {
    const at = (kmh: number | null | "none") =>
      buildProfile({ km: 10, min: 6, speeds: [{ km_from_start: 0, kmh: 100 }], speed_limits: [{ km_from_start: 0, kmh }] })[0].cruiseKmh;
    expect(at("none")).toBe(135);
    expect(at(null)).toBeCloseTo(108, 6);
  });

  it("fills unknown heights from the ones around them instead of sea level", () => {
    const r = { km: 40, min: 24, speeds: [{ km_from_start: 0, kmh: 100 }] };
    const flatHigh = (m: (number | null)[]) => buildProfile({ ...r, elevation: { step_km: 5, m } }).map((s) => s.dElevM);
    expect(flatHigh([1600, 1600, null, null, null, 1600, 1600, 1600, null]).every((d) => d === 0)).toBe(true);
    expect(flatHigh([null, null, 900, 900, 900, 900, 900, 900, 900]).every((d) => d === 0)).toBe(true);
    expect(flatHigh(Array(9).fill(null)).every((d) => d === 0)).toBe(true);
    const climb = flatHigh([100, null, null, 400, 400, 400, 400, 400, 400]);
    expect(climb.reduce((t, d) => t + d, 0)).toBeCloseTo(300, 6);
    expect(Math.min(...climb)).toBeGreaterThanOrEqual(0);
  });
});

describe("chargers (CorridorChargers.kt)", () => {
  it("keeps DC chargers with CCS, drops NACS-only and slow ones, knows the DC networks", () => {
    expect(usable(ch("1", 10), 50)).toBe(true);
    expect(usable(ch("2", 10, { plugs: [{ type: "nacs" }], kw: 250 }), 50)).toBe(false);
    expect(usable(ch("3", 10, { kw: 22, plugs: [{ type: "type2" }] }), 50)).toBe(false);
    const ea = ch("4", 10, { name: "Electrify America Walmart", kw: null, plugs: [] });
    expect(maybeDc(ea)).toBe(true);
    expect(usable(ea, 50)).toBe(true);
    expect(plannedKw(ea)).toBe(50);
    expect(maybeDc(ch("5", 10, { name: "Tesla Supercharger", kw: null, plugs: [] }))).toBe(false);
  });

  it("knows European DC networks by name, and Superchargers in Europe (mostly open to CCS2 cars)", () => {
    const eu = (name: string) => ch("eu", 10, { name, kw: null, plugs: [], lat: 48.1, lon: 11.6 });
    for (const n of ["IONITY Holzkirchen", "Fastned", "Allego", "EnBW HyperNetz", "Aral pulse", "InstaVolt", "GRIDSERVE Electric Hub", "Electra", "Atlante", "Zunder", "Powerdot", "E.ON Drive", "Clever"]) {
      expect(maybeDc(eu(n))).toBe(true);
    }
    expect(maybeDc(eu("Tesla Supercharger München"))).toBe(true);
    expect(maybeDc(eu("Stadtwerke Ladesäule"))).toBe(false);
    // whole words only: "electra" is not "Electrify"; "pilot" is not "autopilot"
    expect(maybeDc(ch("w", 10, { name: "Autopilot Parking", kw: null, plugs: [] }))).toBe(false);
    expect(maybeDc(ch("x", 10, { name: "Electrify America", kw: null, plugs: [] }))).toBe(true);
  });

  it("prunes to 3 per 25 km, fastest first, and drops a maybe-DC next to a known one", () => {
    const list = [ch("a", 1, { kw: 50 }), ch("b", 2, { kw: 350 }), ch("c", 3, { kw: 150 }), ch("d", 4, { kw: 62.5 }),
      ch("e", 5, { name: "EVgo", kw: null, plugs: [] }), ch("f", 30, { name: "EVgo", kw: null, plugs: [] })];
    expect(prune(list, 50).map((c) => c.id)).toEqual(["b", "c", "d", "f"]);
  });
});

describe("suggest (PlanBuilder.build)", () => {
  const segs = buildProfile({ km: 300, min: 180, speeds: [{ km_from_start: 0, kmh: 100 }] });
  const opts = { startSocPct: 80, reservePct: 15, stopMinPct: 10, minKw: 50, cautiousZ: 0.5, tempC: 15, topSpeedKmh: 0 };

  it("suggests a stop on a trip that needs one, with the expected charge-to %", () => {
    const s = suggest(segs, [ch("x", 150), ch("y", 220, { kw: 50 })], opts);
    expect(s.feasible).toBe(true);
    expect(s.stops.length).toBeGreaterThanOrEqual(1);
    const st = s.stops[0];
    expect(st.chargeToPct).toBeGreaterThan(st.arrivePct);
    expect(s.arrivalPct).toBeGreaterThan(10);
    expect(s.chargeMin).toBeGreaterThan(0);
  });

  it("uses fixed picks without a detour, and says when they aren't enough", () => {
    const fixed = suggest(segs, [ch("p", 140, { off_route_km: 3 })], opts, true);
    expect(fixed.feasible).toBe(true);
    expect(fixed.detourMin).toBe(0);
    const none = suggest(segs, [], { ...opts, startSocPct: 40 });
    expect(none.feasible).toBe(false);
    expect(none.gapAtKm).toBeGreaterThan(0);
  });
});

describe("the fixed Eco rule (commit d55d83c)", () => {
  it("never takes an eco route over 20 % (at least 10 min) slower than the fastest", () => {
    // Pullman to Othello: fastest 144 min, Valhalla's slow alternate 188 min
    expect(ecoAllowanceMin(144)).toBeCloseTo(28.8, 6);
    expect(ecoAllowed(144, 188)).toBe(false);
    expect(ecoAllowed(144, 144.1)).toBe(true);
    expect(ecoAllowed(20, 29)).toBe(true);
    expect(ecoAllowed(20, 31)).toBe(false);
  });
});
