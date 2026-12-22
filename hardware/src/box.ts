/**
 * SuperNova boxes (Oceanlive-nova docs/nrf.md).
 *
 * Device signatures: a SuperNova has a device key (Ed25519), registered in /admin when the box is made. A
 * request signed with it carries "X-Nova-Sig: <hex>", the signature over "nova-box:<path>\n<raw JSON body>",
 * and the body has t (Unix seconds, within 5 minutes, newer than the last signed one for that endpoint).
 *
 * The car (nRF9151, either build of the Nova firmware):
 *   POST /api/box/checkin { uid, fw, lat, lon, fix, rsrp, gear, speed, ignition, v12, phones, counter, cmd: [action, result], t }
 *        -> { commands: [hex] }   signed commands for this car that are still valid and not used yet
 *   Once the box has a device key its check-ins must be signed; without one, a check-in can't report a
 *   command's result (anyone who knows the uid could send it).
 *   A signed SuperNova check-in's phones (how many the car knows) also ends the access of the phones that were
 *   unpaired in the car.
 *   A Nova Light (kind "light") adds { state, budget, alerts, rn: [first, last], r: [[t, mV, flags], ...] }:
 *   its stored 12 V readings, kept as telemetry; the answer adds { ack: last, t: server time } and its
 *   commands list is always empty (the customer Light build is listen-only). When a newer Light build is
 *   published (release target nrf-light) it adds { update: { id, v, size } }: the Light downloads
 *   /api/updates/file/<id> with Range while the car is awake and its bootloader installs it. Boxes get the
 *   stable channel; a box the admin marked "dev TX" gets the dev channel only, so neither reaches the other.
 *   A Light the admin marked "research" also gets { research: { capture, rates } } (research.ts).
 *   A Light the admin marked "dev TX" (the owner's own test board, devtx.ts) may add { txb, tx } and gets
 *   { tx: { ack, live, poll, cmds } }: owner-signed transmit commands for CAN channels 1-3.
 * The Nova screen (compute module), to pair a phone:
 *   POST /api/box/pair/start { uid, t }     -> { code, secret, expiresIn }   the code is shown on screen;
 *                                              the secret never leaves the car screen. Signed with the
 *                                              box's device key (knowing the uid isn't enough); never for a Light
 *   GET  /api/box/pair/poll?code=&secret=   -> { status, phoneName, phonePub }
 *   POST /api/box/pair/finish { code, secret, slot } (slot from the nRF9151, or refused: true)
 * The phone (Ocean Live app):
 *   POST /api/box/pair/request { code, phonePub, phoneName } -> { uid }
 *   GET  /api/box/pair/status?code=         -> { status, slot, uid }
 *   POST /api/box/command { uid, cmd }       a command signed on the phone (standard Ed25519)
 *   POST /api/box/unpair { uid, slot, t, sig }   "Forget this car": ends this phone's access and frees its slot;
 *                                           sig = Ed25519 over "nova-unpair:<uid>:<t>"
 *   GET  /api/box/status?uid&slot&t&sig     the car's last check-in; sig = Ed25519 over "nova-status:<uid>:<t>"
 *   POST /api/box/claim { code, phonePub, phoneName } -> { uid, slot }
 *        a Nova Light (no screen): the code printed inside its box pairs the phone at once
 * Admin:
 *   POST /api/admin/boxes/code { uid } -> { code }   a new box code for that device ID (the old one stops
 *        working); shown once, to print
 *   POST /api/admin/boxes/key { uid, pub, force? }   a SuperNova's device key (32-byte Ed25519 public key, hex).
 *        Nothing on the box signs with one yet (see setBoxKey), so pairing a phone with a SuperNova isn't
 *        possible until its firmware does.
 *   POST /api/admin/boxes/forget { uid, what: "phones" | "all" }   removes the box's phones and their commands
 *        from this server (a Nova Light has no screen to do that on: for a new owner, or when its four slots hold
 *        phones that are gone), or everything it has reported as well
 *
 * What is kept: check-ins only of boxes this server knows (a code, a key, or marked in /admin). A device ID nobody
 * registered shows up in /admin so it can be registered, without its position, a few a day at most.
 *
 * The cloud carries commands; it can't make one (only the phone's key can), and the car checks every
 * command again. Pairing needs the code on the car screen and a tap on Approve in the car. The phone's key does
 * pass through here while pairing, so the phone and the car screen each show a check code they work out from that
 * key: the owner approves only when both are the same. That comparison is what keeps a swapped key out.
 */
import { ed25519 } from "@noble/curves/ed25519";
import { hex, unhex } from "./dev";
import type { Env } from "./env";
import * as devtx from "./devtx";
import { checkinBlock } from "./research";
import { bump, bumpCapped, json, randomToken, sha256 } from "./util";

const HOUR = 60 * 60 * 1000;
const DAY = 24 * HOUR;
const PAIR_MS = 10 * 60 * 1000;
/** Check-ins an hour from one box on one network (a board in a live session polls every 10 s). */
const CHECKINS_PER_HOUR = 900;
/** Device IDs nobody registered that may show up in /admin: a day per network and in all, and how long they stay. */
const NEW_PER_NET = 5, NEW_PER_DAY = 50, NEW_KEPT_MS = 7 * DAY;
/** A box's last position is dropped after this long without a check-in. */
const POSITION_KEPT_MS = 30 * DAY;
/** What the car accepts (fw/lib/novacmd novacmd.h: NC_MAX_AGE_S, NC_CLOCK_SLACK_S, NC_COUNTER_T0, NC_COUNTER_STEP). */
const CMD_MAX_S = 300, CMD_SLACK_S = 60, CMD_T0 = 1_700_000_000, CMD_STEP = 1000;
/** Commands waiting per phone: the newest ones. */
const CMD_WAITING = 4;
const CODE_CHARS = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"; // no 0/O, 1/I
const uidOk = (u: unknown): u is string => typeof u === "string" && /^[0-9a-f]{24}$/.test(u);
const u32 = (b: Uint8Array, o: number) => (b[o] | (b[o + 1] << 8) | (b[o + 2] << 16) | (b[o + 3] << 24)) >>> 0;
const num = (v: unknown) => (Number.isFinite(Number(v)) ? Math.trunc(Number(v)) : 0);

/** How a request to /api/box/* arrived: for device signatures. */
export interface Signed { path: string; raw: string; sig: string }

/**
 * Whether the request is signed by the box's device key: "none" when the box has no key registered.
 * The signed t must be newer than the last one for this endpoint, so a captured request can't be sent again. When it
 * is, `used` records the new t: the caller writes it together with what the request does, so one that fails half way
 * can be sent again.
 */
async function deviceSigned(env: Env, uid: string, b: Record<string, unknown>, s: Signed | undefined, now: number,
  col: "checkin_t" | "pair_t"): Promise<"none" | "bad" | { used: D1PreparedStatement }> {
  const k = await env.DB.prepare(`SELECT pub, ${col} AS last FROM box_keys WHERE uid = ?1`).bind(uid).first<{ pub: string; last: number }>();
  if (!k) return "none";
  const sig = unhex(s?.sig);
  const t = b.t;
  if (!s || !sig || sig.length !== 64 || typeof t !== "number" || !Number.isInteger(t) || Math.abs(now / 1000 - t) > 300) return "bad";
  let ok = false;
  try {
    ok = ed25519.verify(sig, new TextEncoder().encode(`nova-box:${s.path}\n${s.raw}`), unhex(k.pub)!);
  } catch { /* malformed */ }
  if (!ok || t <= k.last) return "bad";
  return { used: env.DB.prepare(`UPDATE box_keys SET ${col} = MAX(${col}, ?2) WHERE uid = ?1`).bind(uid, t) };
}

/** Whether this server knows the box: a code, a device key, or marked in /admin. */
async function registered(env: Env, uid: string): Promise<boolean> {
  return !!(await env.DB.prepare(
    `SELECT 1 FROM box_codes WHERE uid = ?1 UNION ALL SELECT 1 FROM box_keys WHERE uid = ?1
     UNION ALL SELECT 1 FROM dev_tx_boxes WHERE uid = ?1 UNION ALL SELECT 1 FROM research_boxes WHERE uid = ?1 LIMIT 1`,
  ).bind(uid).first());
}

function code(): string {
  const r = crypto.getRandomValues(new Uint8Array(8));
  return [...r].map((x) => CODE_CHARS[x & 31]).join("");
}

/* ---- the car ---- */

/** `net`: the network it came from, hashed (util.netKey), "" when unknown. */
export async function checkin(env: Env, b: Record<string, unknown>, now: number, signed?: Signed, net = ""): Promise<Response> {
  if (!uidOk(b.uid)) return json({ error: "uid" }, 400);
  const uid = b.uid;
  // counted per box and network: someone who knows the uid can't use up the box's own check-ins
  if (net && (await bump(env.DB, `boxu:${uid}:${net}`, HOUR, now)) > CHECKINS_PER_HOUR) return json({ error: "Too many requests. Try again later." }, 429);
  // a box with a device key must sign; an unsigned check-in (a box without one) can't settle commands
  const auth = await deviceSigned(env, uid, b, signed, now, "checkin_t");
  if (auth === "bad") return json({ error: "Not signed by this box." }, 401);
  const known = auth !== "none" || await registered(env, uid);
  // a device ID nobody registered: listed in /admin (a few a day), nothing more kept
  const listed = known || !!(await env.DB.prepare("SELECT 1 FROM boxes WHERE uid = ?1").bind(uid).first()) ||
    (await bumpCapped(env.DB, [
      ...(net ? [{ key: `box-new:${net}`, windowMs: DAY, cap: NEW_PER_NET }] : []),
      { key: "box-new", windowMs: DAY, cap: NEW_PER_DAY },
    ], now)) < 0;
  const fix = !!b.fix && known;
  const lat = fix ? num(b.lat) / 1e7 : null;
  const lon = fix ? num(b.lon) / 1e7 : null;
  const cmd = Array.isArray(b.cmd) ? b.cmd.map(num) : [0, 0];
  const counter = num(b.counter);
  const light = b.kind === "light";
  const readings = light ? lightReadings(b, now) : null;
  if (readings === "bad") return json({ error: "readings" }, 400);
  const phonesInCar = num(b.phones);
  if (listed) await env.DB.batch([
    ...(auth === "none" ? [] : [auth.used]),
    env.DB.prepare(
      `INSERT INTO boxes (uid, first_seen, last_seen, fw, lat, lon, fix, rsrp, gear, speed, ignition, v12, phones, counter,
         last_cmd_action, last_cmd_result, kind, state, budget_kb, alerts)
       VALUES (?1, ?2, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, ?12, ?13, ?14, ?15, ?16, ?17, ?18, ?19)
       ON CONFLICT(uid) DO UPDATE SET last_seen = ?2, fw = ?3, lat = COALESCE(?4, lat), lon = COALESCE(?5, lon), fix = ?6,
         rsrp = ?7, gear = ?8, speed = ?9, ignition = ?10, v12 = ?11, phones = ?12, counter = ?13,
         last_cmd_action = ?14, last_cmd_result = ?15, kind = ?16, state = ?17, budget_kb = ?18, alerts = ?19`,
    ).bind(uid, now, num(b.fw), lat, lon, fix ? 1 : 0, num(b.rsrp), num(b.gear), num(b.speed), b.ignition ? 1 : 0,
      num(b.v12), phonesInCar, counter, cmd[0] ?? 0, cmd[1] ?? 0, light ? "light" : "supernova",
      light ? num(b.state) : 0, light ? num(b.budget) : 0, light ? num(b.alerts) : 0),
    // a Light's stored readings: one row each (sent again after a lost answer: kept once)
    ...(known ? readings?.rows ?? [] : []).map(([at, mv, awake]) =>
      env.DB.prepare("INSERT OR IGNORE INTO box_telemetry (uid, at, v12, ignition) VALUES (?1, ?2, ?3, ?4)").bind(uid, at, mv, awake)),
    ...(known ? [env.DB.prepare(
      `INSERT OR IGNORE INTO box_telemetry (uid, at, lat, lon, v12, gear, speed, ignition, rsrp)
       SELECT ?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9
       WHERE NOT EXISTS (SELECT 1 FROM box_telemetry WHERE uid = ?1 AND at > ?2 - 55000)`,
    ).bind(uid, now, lat, lon, num(b.v12), num(b.gear), num(b.speed), b.ignition ? 1 : 0, num(b.rsrp))] : []),
    // the result of the last command the car acted on (only from the box itself)
    ...(auth !== "none" ? [env.DB.prepare("UPDATE commands SET result = ?3 WHERE uid = ?1 AND counter = ?2 AND result IS NULL")
      .bind(uid, counter, cmd[1] ?? 0)] : []),
    // Phones unpaired in the car lose their access here too. The car fills its slots from 0 up and only ever empties
    // all of them ("Unpair all phones"), so the slots it still uses are 0 to phones - 1. A phone paired after this
    // check-in was made isn't in its count yet: left alone. A Light has no slots of its own (its phones is always 0).
    ...(auth !== "none" && !light && Number.isInteger(b.phones) ? [
      env.DB.prepare("DELETE FROM phones WHERE uid = ?1 AND slot >= ?2 AND paired_at < ?3").bind(uid, b.phones, Math.min(num(b.t) * 1000, now))] : []),
  ]);
  if (light) {
    // a dev TX board (devtx.ts) follows the dev channel only; every other box the stable channel only
    const devTx = await devtx.isDevTx(env, uid);
    const rel = await env.DB.prepare(
      `SELECT COALESCE(file_id, id) AS id, version, size FROM releases WHERE target = 'nrf-light' AND retired = 0 AND channel = ?3
         AND version > ?1 AND size <= ?2 ORDER BY version DESC LIMIT 1`,
    ).bind(num(b.fw), LIGHT_STAGING, devTx ? "dev" : "stable").first<{ id: number; version: number; size: number }>();
    // only a board the admin marked "research" (research.ts): bit rates and the capture to send
    const research = await checkinBlock(env, uid);
    // only a board the admin marked "dev TX": its results stored, the next signed command, the live session
    const tx = devTx ? await devtx.checkinBlock(env, uid, b, Math.floor(now / 1000)) : null;
    return json({
      commands: [], t: Math.floor(now / 1000),
      ...(readings?.ack !== undefined ? { ack: readings.ack } : {}),
      ...(rel ? { update: { id: rel.id, v: rel.version, size: rel.size } } : {}),
      ...(research ? { research } : {}),
      ...(tx ? { tx } : {}),
    });
  }
  // commands still valid, above the car's counter (it ignores the rest anyway) and from a phone that is still paired
  const { results } = await env.DB.prepare(
    `SELECT cmd FROM commands c WHERE uid = ?1 AND expires_at > ?2 AND counter > ?3
       AND EXISTS (SELECT 1 FROM phones p WHERE p.uid = c.uid AND p.slot = ${CMD_SLOT}) ORDER BY counter LIMIT 4`,
  ).bind(uid, now, counter).all<{ cmd: string }>();
  return json({ commands: results.map((r) => r.cmd) });
}

/** SQL: the phone slot in a stored command (byte 32 of the hex; command() lets only 0 to 3 in). */
const CMD_SLOT = "CAST(substr(cmd, 66, 1) AS INTEGER)";
const NOCLOCK = 0x20; // reading flag: t is seconds since the Light's boot, not Unix time
const AWAKE = 0x01;
const MAX_READINGS = 200;
/** The Light's staging area (Oceanlive-nova fw/nrf/pm_static_light.yml): bigger images can't be offered. */
const LIGHT_STAGING = 0x58000;

/** A Light's readings as telemetry rows [ms, mV, awake]; ack = the last record number sent. */
export function lightReadings(b: Record<string, unknown>, now: number): { rows: [number, number, number][]; ack?: number } | "bad" {
  if (b.r === undefined) return { rows: [] };
  const r = b.r, rn = b.rn;
  if (!Array.isArray(r) || r.length > MAX_READINGS || !Array.isArray(rn) || rn.length !== 2) return "bad";
  const [first, last] = rn.map(Number);
  if (!Number.isInteger(first) || !Number.isInteger(last) || first < 1 || last < first || last > 0xffffffff) return "bad";
  const rows: [number, number, number][] = [];
  for (const x of r) {
    if (!Array.isArray(x) || x.length !== 3 || !x.every((v) => Number.isInteger(v) && v >= 0)) return "bad";
    const [t, mv, fl] = x as number[];
    // readings from before the Light knew the time can't be placed; ones from the future are wrong
    if (fl & NOCLOCK || t < 1_600_000_000 || t * 1000 > now + 300_000 || mv > 65535) continue;
    rows.push([t * 1000, mv, fl & AWAKE ? 1 : 0]);
  }
  return { rows, ack: last };
}

/* ---- box codes (Nova Light) ---- */

const BOX_CODE_LEN = 12; // 60 bits from CODE_CHARS, shown as XXXX-XXXX-XXXX
const MAX_PHONES = 4;
const cleanCode = (c: unknown) => String(c ?? "").toUpperCase().replace(/[^A-Z0-9]/g, "");

/** A new code (the box was sold, or its card is lost): the old one stops working and so do the phones paired with it. */
export async function makeBoxCode(env: Env, b: Record<string, unknown>, now: number): Promise<Response> {
  if (!uidOk(b.uid)) return json({ error: "The device ID is 24 hex digits (nova id on the board)." }, 400);
  const r = crypto.getRandomValues(new Uint8Array(BOX_CODE_LEN));
  const c = [...r].map((x) => CODE_CHARS[x & 31]).join("");
  await env.DB.batch([
    env.DB.prepare(
      `INSERT INTO box_codes (uid, code_hash, created_at) VALUES (?1, ?2, ?3)
       ON CONFLICT(uid) DO UPDATE SET code_hash = ?2, created_at = ?3`,
    ).bind(b.uid, await sha256(`box-code:${c}`), now),
    env.DB.prepare("DELETE FROM phones WHERE uid = ?1").bind(b.uid),
    env.DB.prepare("DELETE FROM commands WHERE uid = ?1").bind(b.uid),
  ]);
  return json({ uid: b.uid, code: `${c.slice(0, 4)}-${c.slice(4, 8)}-${c.slice(8)}` });
}

/** POST /api/admin/boxes/forget { uid, what }: "phones" takes the box's phones off this server (they can't see it or
 * send to it any more; in a SuperNova, "Unpair all" on the car screen does it for the car), "all" also removes its
 * position, readings and check-in. Its code and key stay: they belong to the hardware. */
export async function forget(env: Env, b: Record<string, unknown>): Promise<Response> {
  if (!uidOk(b.uid)) return json({ error: "The device ID is 24 hex digits (nova id on the board)." }, 400);
  if (b.what !== "phones" && b.what !== "all") return json({ error: "what: phones or all" }, 400);
  const tables = ["phones", "commands", "pairings", ...(b.what === "all" ? ["box_telemetry", "boxes"] : [])];
  const r = await env.DB.batch(tables.map((t) => env.DB.prepare(`DELETE FROM ${t} WHERE uid = ?1`).bind(b.uid as string)));
  return json({ ok: true, uid: b.uid, phones: r[0].meta?.changes ?? 0 });
}

/**
 * POST /api/admin/boxes/key { uid, pub, force? }: a SuperNova's device key, from when the box was made. From then on
 * every check-in must be signed with it. No released firmware signs yet, so a box that has checked in without a
 * signature needs force: with the key it would be refused every time.
 */
export async function setBoxKey(env: Env, b: Record<string, unknown>, now: number): Promise<Response> {
  if (!uidOk(b.uid)) return json({ error: "The device ID is 24 hex digits (nova id on the board)." }, 400);
  const pub = unhex(b.pub);
  let ok = !!pub && pub.length === 32;
  try {
    if (ok) ed25519.ExtendedPoint.fromHex(pub!);
  } catch {
    ok = false;
  }
  if (!ok) return json({ error: "The device key is a 32-byte Ed25519 public key (64 hex digits)." }, 400);
  if (b.force !== true) {
    const unsigned = await env.DB.prepare("SELECT 1 FROM boxes WHERE uid = ?1 AND NOT EXISTS (SELECT 1 FROM box_keys WHERE uid = ?1)").bind(b.uid).first();
    if (unsigned) return json({ error: "This box checks in without a signature. With a key registered, every check-in would be refused until its firmware signs them.", unsigned: true }, 409);
  }
  await env.DB.prepare(
    `INSERT INTO box_keys (uid, pub, created_at) VALUES (?1, ?2, ?3)
     ON CONFLICT(uid) DO UPDATE SET pub = ?2, created_at = ?3, checkin_t = 0, pair_t = 0`,
  ).bind(b.uid, hex(pub!), now).run();
  return json({ ok: true, uid: b.uid });
}

export async function claim(env: Env, b: Record<string, unknown>, now: number): Promise<Response> {
  const c = cleanCode(b.code);
  const pub = unhex(b.phonePub);
  if (c.length !== BOX_CODE_LEN || !/^[A-Z2-9]+$/.test(c)) return json({ error: "That code isn't right. It's the 12-letter code inside the box." }, 404);
  if (!pub || pub.length !== 32) return json({ error: "phonePub" }, 400);
  const row = await env.DB.prepare("SELECT uid FROM box_codes WHERE code_hash = ?1").bind(await sha256(`box-code:${c}`))
    .first<{ uid: string }>();
  if (!row) return json({ error: "That code isn't right. It's the 12-letter code inside the box." }, 404);
  const { results } = await env.DB.prepare("SELECT slot, pub FROM phones WHERE uid = ?1").bind(row.uid).all<{ slot: number; pub: string }>();
  const mine = results.find((p) => p.pub === hex(pub));
  if (mine) return json({ uid: row.uid, slot: mine.slot }); // this phone again: the same answer
  let slot = 0;
  while (slot < MAX_PHONES && results.some((p) => p.slot === slot)) slot++;
  if (slot >= MAX_PHONES) return json({ error: "Four phones are paired with this Driftwood box already." }, 409);
  await env.DB.prepare("INSERT INTO phones (uid, slot, pub, name, paired_at) VALUES (?1, ?2, ?3, ?4, ?5)")
    .bind(row.uid, slot, hex(pub), String(b.phoneName ?? "Phone").slice(0, 40), now).run();
  return json({ uid: row.uid, slot });
}

/* ---- pairing ---- */

export async function pairStart(env: Env, b: Record<string, unknown>, now: number, signed?: Signed): Promise<Response> {
  if (!uidOk(b.uid)) return json({ error: "uid" }, 400);
  // a Nova Light has no screen: its phones pair with the code inside the box (claim), never here
  const light = await env.DB.prepare(
    "SELECT 1 FROM boxes WHERE uid = ?1 AND kind = 'light' UNION ALL SELECT 1 FROM box_codes WHERE uid = ?1",
  ).bind(b.uid).first();
  if (light) return json({ error: "A Driftwood Buoy pairs with the code inside its box." }, 403);
  // only the car itself may start a pairing: the uid alone is printed on the board and sent in every check-in
  const auth = await deviceSigned(env, b.uid, b, signed, now, "pair_t");
  if (auth === "none" || auth === "bad") return json({ error: auth === "none" ? "This Driftwood box's device key isn't registered." : "Not signed by this Driftwood box." }, 403);
  const c = code();
  const secret = randomToken();
  await env.DB.batch([
    auth.used,
    env.DB.prepare("INSERT INTO pairings (code, uid, created_at, expires_at, secret_hash) VALUES (?1, ?2, ?3, ?4, ?5)")
      .bind(c, b.uid, now, now + PAIR_MS, await sha256(secret)),
  ]);
  return json({ code: c, secret, expiresIn: PAIR_MS / 1000 });
}

/** Whether the caller is the car screen that started this pairing. */
async function fromCarScreen(p: { secret_hash: string | null }, secret: unknown): Promise<boolean> {
  return typeof secret === "string" && secret.length > 0 && p.secret_hash !== null && (await sha256(secret)) === p.secret_hash;
}

async function pairing(env: Env, c: unknown, now: number) {
  if (typeof c !== "string" || !/^[A-Z2-9]{8}$/.test(c)) return null;
  return env.DB.prepare("SELECT * FROM pairings WHERE code = ?1 AND expires_at > ?2").bind(c, now)
    .first<{ code: string; uid: string; status: string; phone_pub: string | null; phone_name: string | null; slot: number | null; secret_hash: string | null }>();
}

export async function pairRequest(env: Env, b: Record<string, unknown>, now: number): Promise<Response> {
  const p = await pairing(env, String(b.code ?? "").toUpperCase().replace(/[^A-Z0-9]/g, ""), now);
  if (!p) return json({ error: "That code isn't valid or has expired. Start again on the car screen." }, 404);
  const pub = unhex(b.phonePub);
  if (!pub || pub.length !== 32) return json({ error: "phonePub" }, 400);
  if (p.status === "waiting") {
    const name = String(b.phoneName ?? "Phone").slice(0, 40);
    const r = await env.DB.prepare("UPDATE pairings SET status = 'requested', phone_pub = ?2, phone_name = ?3 WHERE code = ?1 AND status = 'waiting'")
      .bind(p.code, hex(pub), name).run();
    if (r.meta.changes) return json({ ok: true, uid: p.uid });
  }
  // the same phone asking again (it lost track, or was reinstalled mid-pairing) just gets the answer again
  const taken = await pairing(env, p.code, now); // read again: another phone may have been first just now
  if (taken?.phone_pub === hex(pub)) return json({ ok: true, uid: p.uid });
  return json({ error: "That code has been used. Start again on the car screen." }, 404);
}

/** The car screen: who is asking to pair (needs the secret from pair/start). */
export async function pairPoll(env: Env, c: string, secret: string, now: number): Promise<Response> {
  const p = await pairing(env, c, now);
  if (!p) return json({ error: "expired" }, 404);
  if (!(await fromCarScreen(p, secret))) return json({ error: "Not the car screen that started this pairing." }, 403);
  return json({ status: p.status, phoneName: p.phone_name, phonePub: p.phone_pub, slot: p.slot, uid: p.uid });
}

/** The phone: whether the car approved it. Says nothing about the phone. */
export async function pairStatus(env: Env, c: string, now: number): Promise<Response> {
  const p = await pairing(env, c, now);
  if (!p) return json({ error: "That code has expired. Start again on the car screen." }, 404);
  return json(p.status === "paired" ? { status: p.status, slot: p.slot, uid: p.uid } : { status: p.status });
}

export async function pairFinish(env: Env, b: Record<string, unknown>, now: number): Promise<Response> {
  const p = await pairing(env, b.code, now);
  if (!p || p.status !== "requested" || !p.phone_pub) return json({ error: "Nothing to finish." }, 404);
  if (!(await fromCarScreen(p, b.secret))) return json({ error: "Not the car screen that started this pairing." }, 403);
  if (b.refused === true || !Number.isInteger(b.slot) || (b.slot as number) < 0 || (b.slot as number) > 3) {
    await env.DB.prepare("UPDATE pairings SET status = 'refused' WHERE code = ?1").bind(p.code).run();
    return json({ ok: true, status: "refused" });
  }
  // The slot comes from the nRF9151, which hands out only free ones (after "unpair all" in the car, slots are
  // reused): the car screen is the authority here, and only it can get this far (pair/start is device-signed).
  await env.DB.batch([
    env.DB.prepare("UPDATE pairings SET status = 'paired', slot = ?2 WHERE code = ?1").bind(p.code, b.slot),
    env.DB.prepare(
      `INSERT INTO phones (uid, slot, pub, name, paired_at) VALUES (?1, ?2, ?3, ?4, ?5)
       ON CONFLICT(uid, slot) DO UPDATE SET pub = ?3, name = ?4, paired_at = ?5`,
    ).bind(p.uid, b.slot, p.phone_pub, p.phone_name ?? "", now),
    // whatever the phone that had this slot before still had waiting
    env.DB.prepare(`DELETE FROM commands WHERE uid = ?1 AND ${CMD_SLOT} = ?2 AND result IS NULL`).bind(p.uid, b.slot),
  ]);
  return json({ ok: true, status: "paired" });
}

/* ---- commands and status, from a paired phone ---- */

async function phoneKey(env: Env, uid: string, slot: number): Promise<Uint8Array | null> {
  const r = await env.DB.prepare("SELECT pub FROM phones WHERE uid = ?1 AND slot = ?2").bind(uid, slot).first<{ pub: string }>();
  return r ? unhex(r.pub) : null;
}

export async function command(env: Env, b: Record<string, unknown>, now: number): Promise<Response> {
  if (!uidOk(b.uid)) return json({ error: "uid" }, 400);
  const c = unhex(b.cmd);
  if (!c || c.length !== 104 || u32(c, 0) !== 0x4d43564e || c[4] !== 1) return json({ error: "That isn't a Driftwood box command." }, 400);
  if (hex(c.slice(8, 20)) !== b.uid) return json({ error: "The command is for another car." }, 400);
  const key = await phoneKey(env, b.uid, c[32]);
  if (!key || !ed25519.verify(c.slice(40), c.slice(0, 40), key)) return json({ error: "Not signed by a phone paired with this car." }, 403);
  const counter = u32(c, 20), issued = u32(c, 24), expires = u32(c, 28), nowS = Math.floor(now / 1000);
  if (expires <= nowS) return json({ error: "The command has expired." }, 400);
  // The car's own rules: it would refuse these after the phone was told "sent", and after they had held up the others.
  // One case is stricter here: the car also takes a counter up to CMD_STEP above the last one it used.
  // It keeps one counter for all its phones (they count 4 a second), so one from a clock that is ahead would also
  // shut the other phones out.
  if (issued > nowS + CMD_SLACK_S || counter > (nowS + CMD_SLACK_S - CMD_T0) * 4 + CMD_STEP) {
    return json({ error: "Check the phone's clock." }, 400);
  }
  if (expires < issued || expires - issued > CMD_MAX_S) return json({ error: "A command is valid for at most 5 minutes." }, 400);
  await env.DB.batch([
    env.DB.prepare("INSERT INTO commands (uid, cmd, action, counter, created_at, expires_at) VALUES (?1, ?2, ?3, ?4, ?5, ?6)")
      .bind(b.uid, hex(c), c[5], counter, now, expires * 1000),
    env.DB.prepare(
      `DELETE FROM commands WHERE uid = ?1 AND result IS NULL AND expires_at > ?2 AND ${CMD_SLOT} = ?3 AND id NOT IN
         (SELECT id FROM commands WHERE uid = ?1 AND result IS NULL AND expires_at > ?2 AND ${CMD_SLOT} = ?3 ORDER BY id DESC LIMIT ${CMD_WAITING})`,
    ).bind(b.uid, now, c[32]),
  ]);
  return json({ ok: true });
}

/** The phone's "Forget this car": deletes its row, so its slot is free again and it can't read the car any more. */
export async function unpair(env: Env, b: Record<string, unknown>, now: number): Promise<Response> {
  const sig = unhex(b.sig);
  if (!uidOk(b.uid) || !Number.isInteger(b.slot) || !Number.isInteger(b.t) || !sig || sig.length !== 64) return json({ error: "uid, slot, t, sig" }, 400);
  if (Math.abs(now / 1000 - (b.t as number)) > 300) return json({ error: "Check the phone's clock." }, 401);
  const key = await phoneKey(env, b.uid, b.slot as number);
  if (!key || !ed25519.verify(sig, new TextEncoder().encode(`nova-unpair:${b.uid}:${b.t}`), key)) return json({ error: "Not a paired phone." }, 403);
  await env.DB.prepare("DELETE FROM phones WHERE uid = ?1 AND slot = ?2 AND pub = ?3").bind(b.uid, b.slot, hex(key)).run();
  return json({ ok: true });
}

export async function status(env: Env, url: URL, now: number): Promise<Response> {
  const uid = url.searchParams.get("uid");
  const slot = Number(url.searchParams.get("slot"));
  const t = Number(url.searchParams.get("t"));
  const sig = unhex(url.searchParams.get("sig"));
  if (!uidOk(uid) || !Number.isInteger(slot) || !sig || sig.length !== 64) return json({ error: "uid, slot, t, sig" }, 400);
  if (Math.abs(now / 1000 - t) > 300) return json({ error: "Check the phone's clock." }, 401);
  const key = await phoneKey(env, uid, slot);
  if (!key || !ed25519.verify(sig, new TextEncoder().encode(`nova-status:${uid}:${t}`), key)) return json({ error: "Not a paired phone." }, 403);
  const box = await env.DB.prepare(
    `SELECT last_seen, fw, lat, lon, fix, rsrp, gear, speed, ignition, v12, phones, counter, kind, state, budget_kb, alerts
     FROM boxes WHERE uid = ?1`,
  ).bind(uid).first();
  const { results: cmds } = await env.DB.prepare(
    "SELECT action, counter, created_at, result FROM commands WHERE uid = ?1 ORDER BY id DESC LIMIT 10",
  ).bind(uid).all();
  return json({ box, commands: cmds });
}

/* ---- admin ---- */

export async function listBoxes(env: Env): Promise<Response> {
  const { results } = await env.DB.prepare(
    `SELECT b.uid, b.kind, b.last_seen, b.fw, b.v12, b.rsrp, b.phones, b.ignition, b.state, b.budget_kb, b.alerts,
       b.last_cmd_action, b.last_cmd_result,
       EXISTS(SELECT 1 FROM box_keys k WHERE k.uid = b.uid) AS keyed,
       (SELECT COUNT(*) FROM phones p WHERE p.uid = b.uid) AS linked,
       (SELECT COUNT(*) FROM commands c WHERE c.uid = b.uid) AS commands,
       COALESCE((SELECT r.research FROM research_boxes r WHERE r.uid = b.uid), 0) AS research,
       COALESCE((SELECT d.dev_tx FROM dev_tx_boxes d WHERE d.uid = b.uid), 0) AS dev_tx
     FROM boxes b ORDER BY b.last_seen DESC LIMIT 200`,
  ).all();
  return json({ boxes: results });
}

/** Daily: old telemetry, old positions, expired pairing codes and commands, device IDs nobody registered. */
export async function cleanup(env: Env, now: number): Promise<void> {
  await env.DB.batch([
    env.DB.prepare("DELETE FROM box_telemetry WHERE at < ?1").bind(now - 30 * 86400000),
    env.DB.prepare("UPDATE boxes SET lat = NULL, lon = NULL, fix = 0 WHERE last_seen < ?1 AND lat IS NOT NULL").bind(now - POSITION_KEPT_MS),
    env.DB.prepare(
      `DELETE FROM boxes WHERE last_seen < ?1 AND uid NOT IN (SELECT uid FROM box_codes) AND uid NOT IN (SELECT uid FROM box_keys)
         AND uid NOT IN (SELECT uid FROM dev_tx_boxes) AND uid NOT IN (SELECT uid FROM research_boxes) AND uid NOT IN (SELECT uid FROM phones)`,
    ).bind(now - NEW_KEPT_MS),
    env.DB.prepare("DELETE FROM pairings WHERE expires_at < ?1").bind(now - 86400000),
    env.DB.prepare("DELETE FROM commands WHERE expires_at < ?1").bind(now - 30 * 86400000),
  ]);
  await devtx.cleanup(env, Math.floor(now / 1000));
}
