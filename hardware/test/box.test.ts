import { createExecutionContext, env, waitOnExecutionContext } from "cloudflare:test";
import { ed25519 } from "@noble/curves/ed25519";
import { beforeEach, describe, expect, it } from "vitest";
import { hex } from "../src/dev";
import { cleanup } from "../src/box";
import worker from "../src/index";

const ORIGIN = "https://hardware.oceanlive.org";
const UID = "0102030405060708090a0b0c";
const phone = new Uint8Array(32).fill(7);
const stranger = new Uint8Array(32).fill(8);
/** The box's device key (registered when the box is made). */
const device = new Uint8Array(32).fill(9);

async function call(path: string, body?: unknown, key?: Uint8Array, ip?: string) {
  const ctx = createExecutionContext();
  const raw = JSON.stringify(body);
  const headers: Record<string, string> = { "Content-Type": "application/json", ...(ip ? { "CF-Connecting-IP": ip } : {}) };
  // a request signed by the box: over the path and the exact body it sends
  if (key) headers["X-Nova-Sig"] = hex(ed25519.sign(new TextEncoder().encode(`nova-box:${path}\n${raw}`), key));
  const init: RequestInit = body === undefined ? {} : { method: "POST", body: raw, headers };
  const res = await worker.fetch(new Request(`${ORIGIN}${path}`, init), env, ctx);
  await waitOnExecutionContext(ctx);
  return { status: res.status, body: (await res.json()) as any };
}

/** A command as the phone makes it (fw/lib/novacmd layout), signed with standard Ed25519. */
function command(key: Uint8Array, action: number, counter: number, issued: number, slot = 0, uid = UID, life = 120): string {
  const b = new Uint8Array(40);
  const dv = new DataView(b.buffer);
  dv.setUint32(0, 0x4d43564e, true); b[4] = 1; b[5] = action;
  b.set(Uint8Array.from(uid.match(/../g)!.map((x) => parseInt(x, 16))), 8);
  dv.setUint32(20, counter, true); dv.setUint32(24, issued, true); dv.setUint32(28, issued + life, true); b[32] = slot;
  return hex(b) + hex(ed25519.sign(b, key));
}

let clock = Math.floor(Date.now() / 1000) - 200;
/** Each signed request carries a newer t. */
const tick = () => ++clock;

beforeEach(async () => {
  await env.DB.batch(["boxes", "box_telemetry", "pairings", "phones", "commands", "counters", "box_keys", "box_codes"].map((t) => env.DB.prepare(`DELETE FROM ${t}`)));
  await env.DB.prepare("INSERT INTO box_keys (uid, pub, created_at) VALUES (?1, ?2, 0)").bind(UID, hex(ed25519.getPublicKey(device))).run();
});

/** pair/start as the car screen sends it: signed with the box's device key. */
const start = () => call("/api/box/pair/start", { uid: UID, t: tick() }, device);

async function pair(): Promise<void> {
  const start = await call("/api/box/pair/start", { uid: UID, t: tick() }, device);
  const { code, secret } = start.body;
  expect(code).toMatch(/^[A-Z2-9]{8}$/);
  expect((await call(`/api/box/pair/poll?code=${code}&secret=${secret}`)).body.status).toBe("waiting");
  const req = await call("/api/box/pair/request", { code: code.toLowerCase().replace(/(....)/, "$1-"), phonePub: hex(ed25519.getPublicKey(phone)), phoneName: "Pixel" });
  expect(req.body.uid).toBe(UID);
  const poll = (await call(`/api/box/pair/poll?code=${code}&secret=${secret}`)).body;
  expect(poll).toMatchObject({ status: "requested", phoneName: "Pixel" });
  // the car screen: approved, the nRF9151 put the phone in slot 0
  expect((await call("/api/box/pair/finish", { code, secret, slot: 0 })).body.status).toBe("paired");
  expect((await call(`/api/box/pair/status?code=${code}`)).body).toMatchObject({ status: "paired", slot: 0, uid: UID });
}

describe("SuperNova boxes", () => {
  it("lets only the car screen that started a pairing see the request and approve it", async () => {
    const { code, secret } = (await start()).body;
    const pub = hex(ed25519.getPublicKey(phone));
    await call("/api/box/pair/request", { code, phonePub: pub, phoneName: "Pixel" });
    // someone who only saw the code on screen
    expect((await call(`/api/box/pair/poll?code=${code}`)).status).toBe(403);
    expect((await call(`/api/box/pair/poll?code=${code}&secret=x${secret}`)).status).toBe(403);
    expect((await call("/api/box/pair/finish", { code, slot: 0 })).status).toBe(403);
    expect((await call("/api/box/pair/finish", { code, secret: "nope", slot: 0 })).status).toBe(403);
    expect((await call(`/api/box/pair/status?code=${code}`)).body).toEqual({ status: "requested" });
    // another phone can't take over the code; the same phone asking again is fine
    expect((await call("/api/box/pair/request", { code, phonePub: hex(ed25519.getPublicKey(stranger)) })).status).toBe(404);
    expect((await call("/api/box/pair/request", { code, phonePub: pub })).body.uid).toBe(UID);
    expect((await call("/api/box/pair/finish", { code, secret, slot: 1 })).body.status).toBe("paired");
    expect((await call("/api/box/pair/request", { code, phonePub: pub })).body.uid).toBe(UID);
    expect((await call(`/api/box/pair/status?code=${code}`)).body).toEqual({ status: "paired", slot: 1, uid: UID });
  });

  it("pairs a phone only through a code from the car screen", async () => {
    expect((await call("/api/box/pair/request", { code: "AAAAAAAA", phonePub: hex(ed25519.getPublicKey(phone)) })).status).toBe(404);
    await pair();
  });

  it("ends a phone's access once the car says it was unpaired", async () => {
    const car = { uid: UID, fw: 65536, fix: 1, lat: 512345678, lon: -1141234567, counter: 0, cmd: [0, 0] };
    const see = async (key: Uint8Array, slot: number) => {
      const t = Math.floor(Date.now() / 1000);
      const sig = hex(ed25519.sign(new TextEncoder().encode(`nova-status:${UID}:${t}`), key));
      return (await call(`/api/box/status?uid=${UID}&slot=${slot}&t=${t}&sig=${sig}`)).status;
    };
    const paired = (slot: number, key: Uint8Array, at: number) =>
      env.DB.prepare("INSERT OR REPLACE INTO phones (uid, slot, pub, name, paired_at) VALUES (?1, ?2, ?3, 'x', ?4)")
        .bind(UID, slot, hex(ed25519.getPublicKey(key)), at).run();
    await paired(0, phone, 0);
    await paired(1, stranger, 0);
    // both still paired, or a check-in that doesn't say: nothing changes
    expect((await call("/api/box/checkin", { ...car, phones: 2, t: tick() }, device)).status).toBe(200);
    expect((await call("/api/box/checkin", { ...car, t: tick() }, device)).status).toBe(200);
    // someone else can't unpair them
    expect((await call("/api/box/checkin", { ...car, phones: 0 })).status).toBe(401);
    expect([await see(phone, 0), await see(stranger, 1)]).toEqual([200, 200]);
    // "Unpair all" in the car, then one new phone, in slot 0: the old phone in slot 1 is out
    const fresh = new Uint8Array(32).fill(10);
    await paired(0, fresh, 0);
    await call("/api/box/checkin", { ...car, phones: 1, t: tick() }, device);
    expect([await see(fresh, 0), await see(phone, 0), await see(stranger, 1)]).toEqual([200, 403, 403]);
    // paired after the check-in was made: it isn't in the count yet
    const t = tick();
    await paired(1, phone, t * 1000 + 500);
    await call("/api/box/checkin", { ...car, phones: 1, t }, device);
    expect(await see(phone, 1)).toBe(200);
    // all of them unpaired
    await call("/api/box/checkin", { ...car, phones: 0, t: tick() }, device);
    expect([await see(fresh, 0), await see(phone, 1)]).toEqual([403, 403]);
  });

  it("keeps a Nova Light's phones: its check-ins always say 0", async () => {
    await env.DB.prepare("INSERT INTO phones (uid, slot, pub, name, paired_at) VALUES (?1, 0, 'aa', 'x', 0)").bind(UID).run();
    expect((await call("/api/box/checkin", { uid: UID, kind: "light", fw: 1, phones: 0, t: tick() }, device)).status).toBe(200);
    expect((await env.DB.prepare("SELECT COUNT(*) AS n FROM phones WHERE uid = ?1").bind(UID).first<{ n: number }>())!.n).toBe(1);
  });

  it("starts a pairing only for the car itself: knowing the uid isn't enough", async () => {
    // someone who read the uid off the board or a check-in
    expect((await call("/api/box/pair/start", { uid: UID })).status).toBe(403);
    expect((await call("/api/box/pair/start", { uid: UID, t: tick() }, stranger)).status).toBe(403);
    // a signed request sent again
    const body = { uid: UID, t: tick() };
    expect((await call("/api/box/pair/start", body, device)).status).toBe(200);
    expect((await call("/api/box/pair/start", body, device)).status).toBe(403);
    // t too far from now
    expect((await call("/api/box/pair/start", { uid: UID, t: Math.floor(Date.now() / 1000) + 1000 }, device)).status).toBe(403);
    // a box without a registered device key can't start one at all
    const other = "aa".repeat(12);
    expect((await call("/api/box/pair/start", { uid: other, t: tick() }, device)).body.error).toContain("isn't registered");
    // a Nova Light never pairs this way (its phones use the code inside the box)
    await call("/api/box/checkin", { uid: other, kind: "light", fw: 1 });
    await env.DB.prepare("INSERT INTO box_keys (uid, pub, created_at) VALUES (?1, ?2, 0)").bind(other, hex(ed25519.getPublicKey(device))).run();
    expect((await call("/api/box/pair/start", { uid: other, t: tick() }, device)).status).toBe(403);
    expect((await env.DB.prepare("SELECT COUNT(*) AS n FROM pairings WHERE uid = ?1").bind(other).first<{ n: number }>())!.n).toBe(0);
  });

  it("relays only commands signed by a paired phone, until the car has used them", async () => {
    await pair();
    const now = Math.floor(Date.now() / 1000);
    expect((await call("/api/box/command", { uid: UID, cmd: command(stranger, 1, 10, now) })).status).toBe(403);
    expect((await call("/api/box/command", { uid: UID, cmd: command(phone, 1, 10, now, 0, "ff".repeat(12)) })).status).toBe(400);
    expect((await call("/api/box/command", { uid: UID, cmd: command(phone, 1, 10, now) })).status).toBe(200);

    let r = await call("/api/box/checkin", { uid: UID, fw: 65536, fix: 1, lat: 512345678, lon: -1141234567, v12: 12600, counter: 0, cmd: [0, 0], t: tick() }, device);
    expect(r.body.commands).toHaveLength(1);
    // a box with a device key must sign its check-ins: someone else's can't move it or settle its commands
    expect((await call("/api/box/checkin", { uid: UID, fix: 1, lat: 1, lon: 1, counter: 10, cmd: [1, 1] })).status).toBe(401);
    expect((await call("/api/box/checkin", { uid: UID, fix: 1, lat: 1, lon: 1, counter: 10, cmd: [1, 1], t: tick() }, stranger)).status).toBe(401);
    // the car used it (counter 10) and reports the gate's answer (3 = not configured)
    r = await call("/api/box/checkin", { uid: UID, fw: 65536, v12: 12600, counter: 10, cmd: [1, 3], t: tick() }, device);
    expect(r.body.commands).toHaveLength(0);

    const t = Math.floor(Date.now() / 1000);
    const sig = hex(ed25519.sign(new TextEncoder().encode(`nova-status:${UID}:${t}`), phone));
    const st = await call(`/api/box/status?uid=${UID}&slot=0&t=${t}&sig=${sig}`);
    expect(st.status).toBe(200);
    expect(st.body.box).toMatchObject({ v12: 12600, lat: 51.2345678, counter: 10 });
    expect(st.body.commands[0]).toMatchObject({ action: 1, result: 3 });
    const bad = hex(ed25519.sign(new TextEncoder().encode(`nova-status:${UID}:${t}`), stranger));
    expect((await call(`/api/box/status?uid=${UID}&slot=0&t=${t}&sig=${bad}`)).status).toBe(403);
  });

  it("refuses a command from a phone whose clock is ahead", async () => {
    await pair();
    const now = Math.floor(Date.now() / 1000);
    const byTime = (now - 1_700_000_000) * 4;
    const year = 365 * 86400;
    for (const cmd of [command(phone, 1, byTime + 4 * year, now + year), command(phone, 1, byTime + 4 * year, now), command(phone, 1, byTime, now + year),
      command(phone, 1, byTime + 4 * 120, now + 120)]) { // the car refuses one dated 2 minutes ahead
      const r = await call("/api/box/command", { uid: UID, cmd });
      expect([r.status, r.body.error]).toEqual([400, "Check the phone's clock."]);
    }
    expect((await env.DB.prepare("SELECT COUNT(*) AS n FROM commands").first<{ n: number }>())!.n).toBe(0);
    // a minute ahead is fine, and so is a counter a little ahead (several commands in a row)
    expect((await call("/api/box/command", { uid: UID, cmd: command(phone, 1, byTime + 300, now + 60) })).status).toBe(200);
  });

  it("lets a phone unpair itself, and only itself", async () => {
    await pair();
    const unpair = (key: Uint8Array, slot = 0, t = Math.floor(Date.now() / 1000), text = "nova-unpair") =>
      call("/api/box/unpair", { uid: UID, slot, t, sig: hex(ed25519.sign(new TextEncoder().encode(`${text}:${UID}:${t}`), key)) });
    expect((await unpair(stranger)).status).toBe(403);
    expect((await unpair(phone, 1)).status).toBe(403);
    expect((await unpair(phone, 0, undefined, "nova-status")).status).toBe(403); // a status signature isn't enough
    expect((await unpair(phone, 0, Math.floor(Date.now() / 1000) - 1000)).status).toBe(401);
    expect((await call("/api/box/unpair", { uid: UID, slot: 0 })).status).toBe(400);
    expect((await call("/api/box/unpair")).status).toBe(405);
    const phones = async () => (await env.DB.prepare("SELECT COUNT(*) AS n FROM phones WHERE uid = ?1").bind(UID).first<{ n: number }>())!.n;
    expect(await phones()).toBe(1);
    expect((await unpair(phone)).status).toBe(200);
    expect(await phones()).toBe(0);
    // it can't read or command the car any more
    expect((await call("/api/box/command", { uid: UID, cmd: command(phone, 1, 10, Math.floor(Date.now() / 1000)) })).status).toBe(403);
    expect((await unpair(phone)).status).toBe(403);
  });

  it("keeps a Nova Light's 12 V readings, acknowledges them and never sends it commands", async () => {
    await env.DB.prepare("DELETE FROM box_keys").run(); // a Light has no device key (yet): unsigned check-ins
    await env.DB.prepare("INSERT INTO box_codes (uid, code_hash, created_at) VALUES (?1, 'h', 0)").bind(UID).run();
    const t0 = 1_795_000_000;
    const light = { uid: UID, kind: "light", fw: 65536, v12: 12600, ignition: 0, state: 1, rsrp: -97, budget: 41, alerts: 0,
      gear: 0, speed: 0, fix: 0, lat: 0, lon: 0, phones: 0, counter: 0, cmd: [0, 0] };
    const r1 = await call("/api/box/checkin", { ...light, rn: [41, 43],
      r: [[t0, 12610, 2], [t0 + 300, 12600, 3], [120, 12590, 0x20]] }); // the last one has no clock: skipped
    expect(r1.status).toBe(200);
    expect(r1.body).toMatchObject({ commands: [], ack: 43 });
    expect(r1.body.t).toBeGreaterThan(1_700_000_000);
    // sent again (its answer was lost): stored once
    expect((await call("/api/box/checkin", { ...light, rn: [41, 42], r: [[t0, 12610, 2], [t0 + 300, 12600, 3]] })).body.ack).toBe(42);
    const rows = (await env.DB.prepare("SELECT at, v12, ignition FROM box_telemetry WHERE uid = ?1 AND at < ?2 ORDER BY at")
      .bind(UID, (t0 + 1000) * 1000).all()).results;
    expect(rows).toEqual([{ at: t0 * 1000, v12: 12610, ignition: 0 }, { at: (t0 + 300) * 1000, v12: 12600, ignition: 1 }]);
    const box = await env.DB.prepare("SELECT kind, state, budget_kb FROM boxes WHERE uid = ?1").bind(UID).first();
    expect(box).toEqual({ kind: "light", state: 1, budget_kb: 41 });
    // status only: no readings, no ack
    const r3 = await call("/api/box/checkin", light);
    expect(r3.body.ack).toBeUndefined();
    // malformed batches are refused, so the Light keeps them for the next try
    for (const bad of [{ rn: [5], r: [] }, { rn: [5, 4], r: [] }, { rn: [1, 2], r: [[t0, -1, 0]] }, { rn: [1, 2], r: "x" },
      { rn: [1, 300], r: Array.from({ length: 201 }, () => [t0, 12000, 0]) }]) {
      expect((await call("/api/box/checkin", { ...light, ...bad })).status).toBe(400);
    }
  });

  it("offers a Nova Light the newest stable Light build it can hold", async () => {
    await env.DB.prepare("DELETE FROM box_keys WHERE uid = ?1").bind(UID).run();
    await env.DB.prepare("DELETE FROM releases").run();
    const light = { uid: UID, kind: "light", fw: 0x00010000, v12: 13600, ignition: 1, state: 2 };
    const add = (target: string, version: number, size: number, channel = "stable", retired = 0) =>
      env.DB.prepare(`INSERT INTO releases (target, version, label, channel, r2_key, size, sha256, notes, created_at, retired)
        VALUES (?1, ?2, 'x', ?3, 'k', ?4, 's', '', 0, ?5)`).bind(target, version, channel, size, retired).run();
    expect((await call("/api/box/checkin", light)).body.update).toBeUndefined();
    await add("nrf-nova", 0x00020000, 180000);              // the SuperNova build: never for a Light
    await add("nrf-light", 0x00010000, 180000);             // the same version
    await add("nrf-light", 0x00030000, 180000, "beta");     // beta
    await add("nrf-light", 0x00040000, 180000, "stable", 1); // retired
    await add("nrf-light", 0x00050000, 0x58001);            // too big for the staging area
    expect((await call("/api/box/checkin", light)).body.update).toBeUndefined();
    await add("nrf-light", 0x00010002, 181000);
    await add("nrf-light", 0x00010001, 180500);
    const r = (await call("/api/box/checkin", light)).body;
    expect(r.update).toMatchObject({ v: 0x00010002, size: 181000 });
    expect(Number.isInteger(r.update.id)).toBe(true);
    // a SuperNova check-in never gets one
    expect((await call("/api/box/checkin", { uid: UID, fw: 0x00010000 })).body.update).toBeUndefined();
  });

  it("settles a command only from a check-in signed by the box", async () => {
    // a box without a device key: its unsigned check-ins are kept, but can't mark a command done
    await env.DB.prepare("DELETE FROM box_keys").run();
    await env.DB.prepare("INSERT INTO commands (uid, cmd, action, counter, created_at, expires_at) VALUES (?1, 'x', 1, 10, 0, ?2)")
      .bind(UID, Date.now() + 60_000).run();
    expect((await call("/api/box/checkin", { uid: UID, counter: 10, cmd: [1, 1] })).status).toBe(200);
    expect((await env.DB.prepare("SELECT result FROM commands WHERE uid = ?1").bind(UID).first<{ result: number | null }>())!.result).toBeNull();
  });

  it("keeps nothing but a line in /admin for a device ID nobody registered", async () => {
    const made = (i: number) => i.toString(16).padStart(24, "0");
    const gps = { kind: "light", fw: 1, fix: 1, lat: 512345678, lon: -1141234567, v12: 12600, rn: [1, 1], r: [[1_795_000_000, 12600, 0]] };
    for (let i = 0; i < 8; i++) {
      const r = await call("/api/box/checkin", { uid: made(i), ...gps }, undefined, "203.0.113.9");
      expect(r.status).toBe(200);
      expect(r.body.ack).toBe(1); // answered like any other
    }
    // five new ones a day from one network, without a position or readings
    const { results } = await env.DB.prepare("SELECT uid, lat FROM boxes").all();
    expect(results).toHaveLength(5);
    expect(results.every((b) => b.lat === null)).toBe(true);
    expect((await env.DB.prepare("SELECT COUNT(*) AS n FROM box_telemetry").first<{ n: number }>())!.n).toBe(0);
    // gone after a week without a check-in; a registered box stays
    await call("/api/box/checkin", { uid: UID, fix: 1, lat: 512345678, lon: 1, v12: 12600, t: tick() }, device);
    await cleanup(env, Date.now() + 8 * 86400000);
    expect((await env.DB.prepare("SELECT uid, lat FROM boxes").all()).results).toEqual([{ uid: UID, lat: 51.2345678 }]);
    // and its position goes after a month
    await cleanup(env, Date.now() + 31 * 86400000);
    expect((await env.DB.prepare("SELECT uid, lat, lon FROM boxes").all()).results).toEqual([{ uid: UID, lat: null, lon: null }]);
  });

  it("limits check-ins per box, not per network", async () => {
    await env.DB.prepare("DELETE FROM box_keys").run();
    const other = "bb".repeat(12), ip = "198.51.100.7";
    await call("/api/box/checkin", { uid: UID }, undefined, ip);
    await env.DB.prepare("UPDATE counters SET count = 900 WHERE key LIKE ?1").bind(`boxu:${UID}:%`).run();
    expect((await call("/api/box/checkin", { uid: UID }, undefined, ip)).status).toBe(429);
    expect((await call("/api/box/checkin", { uid: other }, undefined, ip)).status).toBe(200);
    // someone elsewhere using up "its" check-ins doesn't stop the box
    expect((await call("/api/box/checkin", { uid: UID }, undefined, "198.51.100.8")).status).toBe(200);
  });

  it("refuses commands the car would refuse, and keeps only a phone's newest four", async () => {
    await pair();
    const now = Math.floor(Date.now() / 1000);
    const send = (cmd: string) => call("/api/box/command", { uid: UID, cmd });
    expect((await send(command(phone, 1, 10, now, 0, UID, 301))).body.error).toContain("5 minutes");
    expect((await send(command(phone, 1, 10, now + 90))).body.error).toBe("Check the phone's clock.");
    expect((await send(command(phone, 1, 0xffffffff, now))).body.error).toBe("Check the phone's clock.");
    // the car takes the phones' numbers (4 a second) up to a minute and 1000 ahead: neither more nor less here
    const byTime = (now - 1_700_000_000) * 4;
    expect((await send(command(phone, 1, byTime + 1300, now))).status).toBe(400);
    expect((await send(command(phone, 1, byTime + 1100, now))).status).toBe(200);
    await env.DB.prepare("DELETE FROM commands").run();
    for (let c = 1; c <= 6; c++) expect((await send(command(phone, 1, (now - 1_700_000_000) * 4 + c, now))).status).toBe(200);
    const waiting = async () => (await call("/api/box/checkin", { uid: UID, counter: 0, phones: 1, t: tick() }, device)).body.commands as string[];
    const got = await waiting();
    expect(got).toHaveLength(4);
    expect(got[0]).toBe(command(phone, 1, (now - 1_700_000_000) * 4 + 3, now));
    // the phone is no longer paired: nothing of its goes to the car
    await env.DB.prepare("DELETE FROM phones").run();
    expect(await waiting()).toHaveLength(0);
  });

  it("drops the phones once the box itself says none is paired in the car", async () => {
    await pair();
    const phones = async () => (await env.DB.prepare("SELECT COUNT(*) AS n FROM phones").first<{ n: number }>())!.n;
    await call("/api/box/checkin", { uid: UID, phones: 0, t: tick() }, device);
    expect(await phones()).toBe(1); // just paired: that check-in may have left the car before
    await env.DB.prepare("UPDATE phones SET paired_at = 0").run();
    await call("/api/box/checkin", { uid: UID, phones: 1, t: tick() }, device);
    expect(await phones()).toBe(1);
    await call("/api/box/checkin", { uid: UID, phones: 0, t: tick() }, device);
    expect(await phones()).toBe(0);
  });

  it("gives a pairing code to one phone when two ask at the same time", async () => {
    const { code } = (await start()).body;
    const ask = (k: Uint8Array) => call("/api/box/pair/request", { code, phonePub: hex(ed25519.getPublicKey(k)), phoneName: "P" });
    const both = await Promise.all([ask(phone), ask(stranger)]);
    expect(both.map((r) => r.status).sort()).toEqual([200, 404]);
  });
});
