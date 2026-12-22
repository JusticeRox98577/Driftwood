import { createExecutionContext, env, waitOnExecutionContext } from "cloudflare:test";
import { twistedEdwards } from "@noble/curves/abstract/edwards";
import { ed25519 } from "@noble/curves/ed25519";
import { blake2b } from "@noble/hashes/blake2b";
import { beforeEach, describe, expect, it } from "vitest";
import { cleanup, hex, parseHello, unhex } from "../src/dev";
import type { Env, MailService } from "../src/env";
import worker from "../src/index";

const ORIGIN = "https://hardware.oceanlive.org";
const eddsa = twistedEdwards({ ...ed25519.CURVE, hash: (m: Uint8Array | string) => blake2b(m, { dkLen: 64 }) });
const ownerSeed = new Uint8Array(32).fill(1);
const leaseSeed = new Uint8Array(32).fill(2);
const devSeed = new Uint8Array(32).fill(3);
const UID = "0102030405060708090a0b0c";

let sent: { to: string; text: string }[] = [];
const mail: MailService = { send: async (n) => { sent.push(n); return { ok: true }; } };
const testEnv = (): Env => ({
  ...env, MAIL: mail,
  OWNER_PUB: hex(eddsa.getPublicKey(ownerSeed)),
  LEASE_KEY: hex(leaseSeed) + hex(eddsa.getPublicKey(leaseSeed)),
});

async function call(path: string, init: RequestInit & { cookie?: string } = {}) {
  const headers = new Headers(init.headers);
  if (init.body !== undefined) headers.set("Content-Type", "application/json");
  if (init.cookie) headers.set("Cookie", init.cookie);
  if (init.method === "POST") headers.set("Origin", ORIGIN);
  const ctx = createExecutionContext();
  const res = await worker.fetch(new Request(`${ORIGIN}${path}`, { ...init, headers }), testEnv(), ctx);
  await waitOnExecutionContext(ctx);
  return res;
}

async function signIn(): Promise<string> {
  sent = [];
  await call("/api/admin/login", { method: "POST", body: "{}" });
  const token = sent[0].text.match(/#login=([A-Za-z0-9_-]+)/)![1];
  const res = await call("/api/admin/session", { method: "POST", body: JSON.stringify({ token }) });
  return res.headers.get("Set-Cookie")!.split(";")[0];
}

/** A certificate as novaboot.py cert makes it. */
function cert(serial: number, lease: number, signer = ownerSeed, uid = UID): string {
  const b = new Uint8Array(96);
  const dv = new DataView(b.buffer);
  dv.setUint32(0, 0x4344564e, true);
  b[4] = 1; b[5] = 0b110; dv.setUint16(6, lease, true); dv.setUint32(8, serial, true);
  b.set(unhex(uid)!, 12);
  b.set(eddsa.getPublicKey(devSeed), 24);
  b.set(new TextEncoder().encode("Alex"), 56);
  return hex(b) + hex(eddsa.sign(b, signer));
}

/** The bootloader's HELLO. */
function hello(o: { serial: number; starts: number; until: number; lease: number; signer?: number }): string {
  const b = new Uint8Array(35);
  const dv = new DataView(b.buffer);
  b[0] = 1; b[1] = 1; b.set(unhex(UID)!, 2); b[14] = 1;
  dv.setUint32(15, o.serial, true); dv.setUint32(19, 0x00020001, true); b[23] = o.signer ?? 1;
  dv.setUint32(24, o.starts, true); dv.setUint32(28, o.until, true); dv.setUint16(32, o.lease, true);
  return hex(b);
}

const checkin = async (h: string) =>
  (await (await call("/api/dev/checkin", { method: "POST", body: JSON.stringify({ hello: h, app: "0.1.0", uptimeS: 60 }) })).json()) as { tokens: string[] };

/** Token checks as the bootloader does them (nb_token_check). */
function readToken(t: string) {
  const b = unhex(t)!;
  const dv = new DataView(b.buffer);
  return {
    ok: eddsa.verify(b.slice(32), b.slice(0, 32), eddsa.getPublicKey(leaseSeed)),
    kind: b[5], serial: dv.getUint32(8, true), uid: hex(b.slice(12, 24)), until: dv.getUint32(24, true),
  };
}

beforeEach(async () => {
  await env.DB.batch(["dev_certs", "dev_checkins", "counters", "sessions", "login_links"].map((t) => env.DB.prepare(`DELETE FROM ${t}`)));
});

describe("developer access", () => {
  it("registers only owner-signed certificates, once", async () => {
    const cookie = await signIn();
    const reg = (c: string) => call("/api/admin/dev/register", { method: "POST", body: JSON.stringify({ cert: c }), cookie });
    expect((await reg(cert(7, 20, devSeed))).status).toBe(400); // signed by the developer themselves
    const ok = await reg(cert(7, 20));
    expect(ok.status).toBe(200);
    expect(((await ok.json()) as any).cert).toMatchObject({ serial: 7, uid: UID, holder: "Alex", lease: 20, targets: 6 });
    expect((await reg(cert(7, 20))).status).toBe(409);
    expect((await call("/api/admin/dev/register", { method: "POST", body: JSON.stringify({ cert: cert(8, 1) }) })).status).toBe(401);
  });

  it("renews half-used leases and records usage", async () => {
    const cookie = await signIn();
    await call("/api/admin/dev/register", { method: "POST", body: JSON.stringify({ cert: cert(7, 20) }), cookie });

    // fresh box: no renewal yet, so the bootloader won't start developer firmware -> renew
    let r = await checkin(hello({ serial: 7, starts: 0, until: 0, lease: 20 }));
    expect(r.tokens).toHaveLength(1);
    expect(readToken(r.tokens[0])).toEqual({ ok: true, kind: 1, serial: 7, uid: UID, until: 20 });
    // plenty left: nothing
    r = await checkin(hello({ serial: 7, starts: 5, until: 20, lease: 20 }));
    expect(r.tokens).toHaveLength(0);
    // half used: renew from where it is
    r = await checkin(hello({ serial: 7, starts: 10, until: 20, lease: 20 }));
    expect(readToken(r.tokens[0]).until).toBe(30);

    const list = (await (await call("/api/admin/dev", { cookie })).json()) as any;
    expect(list.certs[0]).toMatchObject({ serial: 7, status: "active", checkins: 3, dev_starts: 10, signer: 1, app_version: "0.1.0" });
    expect(list.leaseKeySet).toBe(true);
    const log = (await (await call("/api/admin/dev/checkins?serial=7", { cookie })).json()) as any;
    expect(log.checkins.map((c: any) => c.token)).toEqual(["renew", "", "renew"]);
  });

  it("doesn't renew from a start count past the last lease it sent (a forged HELLO)", async () => {
    const cookie = await signIn();
    await call("/api/admin/dev/register", { method: "POST", body: JSON.stringify({ cert: cert(7, 50) }), cookie });
    expect(readToken((await checkin(hello({ serial: 7, starts: 0, until: 0, lease: 50 }))).tokens[0]).until).toBe(50);
    // the box can't have started developer firmware 100,000 times on a lease that ends at 50
    expect((await checkin(hello({ serial: 7, starts: 100_000, until: 0, lease: 50 }))).tokens).toHaveLength(0);
    expect((await checkin(hello({ serial: 7, starts: 51, until: 0, lease: 50 }))).tokens).toHaveLength(0);
    // a real count within that lease still renews
    expect(readToken((await checkin(hello({ serial: 7, starts: 50, until: 50, lease: 50 }))).tokens[0]).until).toBe(100);
  });

  it("adds at most a day's starts, and sends a lost lease again", async () => {
    const cookie = await signIn();
    await call("/api/admin/dev/register", { method: "POST", body: JSON.stringify({ cert: cert(7, 100) }), cookie });
    const ask = async (starts: number, until: number) => (await checkin(hello({ serial: 7, starts, until, lease: 100 }))).tokens.map((t) => readToken(t).until);
    expect(await ask(0, 0)).toEqual([100]);
    // the answer got lost: the same lease again, not a longer one
    expect(await ask(1, 0)).toEqual([100]);
    expect(await ask(100, 100)).toEqual([200]);
    expect(await ask(200, 200)).toEqual([]); // the third hundred that day
    const list = (await (await call("/api/admin/dev", { cookie })).json()) as any;
    expect(list.certs[0]).toMatchObject({ issued_until: 200, odd_30d: 1 });
    await env.DB.prepare("UPDATE counters SET reset_at = 0 WHERE key = 'dev-lease:7'").run();
    expect(await ask(200, 200)).toEqual([300]);
  });

  it("keeps a board with a short lease going through a long day of flashing", async () => {
    const cookie = await signIn();
    await call("/api/admin/dev/register", { method: "POST", body: JSON.stringify({ cert: cert(7, 20) }), cookie });
    let until = 0;
    let starts = 0;
    // every start checks in, as the bootloader does; it starts nothing once the lease is used up
    for (; starts < 150; starts++) {
      const r = await checkin(hello({ serial: 7, starts, until, lease: 20 }));
      if (r.tokens.length) until = readToken(r.tokens[0]).until;
      if (starts >= until) break;
    }
    expect(starts).toBe(150);
  });

  it("drops old check-ins, but keeps each certificate's newest", async () => {
    const cookie = await signIn();
    await call("/api/admin/dev/register", { method: "POST", body: JSON.stringify({ cert: cert(7, 20) }), cookie });
    for (const starts of [0, 1, 2]) await checkin(hello({ serial: 7, starts, until: 20, lease: 20 }));
    await checkin(hello({ serial: 99, starts: 5, until: 20, lease: 20 }));
    await cleanup(testEnv(), Date.now() + 91 * 86400000);
    expect((await env.DB.prepare("SELECT serial, dev_starts FROM dev_checkins").all()).results).toEqual([{ serial: 7, dev_starts: 2 }]);
  });

  it("sends a revocation once revoked, and never renews again", async () => {
    const cookie = await signIn();
    await call("/api/admin/dev/register", { method: "POST", body: JSON.stringify({ cert: cert(7, 20) }), cookie });
    expect((await call("/api/admin/dev/revoke", { method: "POST", body: JSON.stringify({ serial: 7, reason: "test" }), cookie })).status).toBe(200);
    const r = await checkin(hello({ serial: 7, starts: 19, until: 20, lease: 20 }));
    expect(r.tokens.map((t) => readToken(t).kind)).toEqual([2]);
    expect(readToken(r.tokens[0])).toMatchObject({ ok: true, serial: 7, uid: UID });
    // still sent after the certificate is gone from the box (the bootloader keeps it on its revoked list)
    const after = await checkin(hello({ serial: 0, starts: 19, until: 0, lease: 0, signer: 0 }));
    expect(after.tokens.map((t) => readToken(t).kind)).toEqual([2]);
    expect((await call("/api/admin/dev/revoke", { method: "POST", body: JSON.stringify({ serial: 7 }), cookie })).status).toBe(404);
  });

  it("rejects junk", async () => {
    expect((await call("/api/dev/checkin", { method: "POST", body: JSON.stringify({ hello: "zz" }) })).status).toBe(400);
    expect(parseHello(new Uint8Array(10))).toBeNull();
    expect((await call("/api/admin/dev")).status).toBe(401);
  });
});

describe("Nova Light box codes", () => {
  const LIGHT = "7e5700000000000000000009";
  const phoneKey = (n: number) => hex(ed25519.getPublicKey(new Uint8Array(32).fill(n)));
  const claim = async (code: string, pub: string) => {
    const r = await call("/api/box/claim", { method: "POST", body: JSON.stringify({ code, phonePub: pub, phoneName: "Test" }) });
    return { status: r.status, body: (await r.json()) as any };
  };

  beforeEach(async () => {
    await env.DB.batch(["box_codes", "phones"].map((t) => env.DB.prepare(`DELETE FROM ${t}`)));
  });

  it("registers a SuperNova's device key from /admin only", async () => {
    const uid = "5e0000000000000000000001";
    const body = (pub: string) => JSON.stringify({ uid, pub });
    expect((await call("/api/admin/boxes/key", { method: "POST", body: body(phoneKey(5)) })).status).toBe(401);
    const cookie = await signIn();
    expect((await call("/api/admin/boxes/key", { method: "POST", body: body("12ab"), cookie })).status).toBe(400);
    expect((await call("/api/admin/boxes/key", { method: "POST", body: body(phoneKey(5)), cookie })).status).toBe(200);
    expect((await env.DB.prepare("SELECT pub FROM box_keys WHERE uid = ?1").bind(uid).first<{ pub: string }>())!.pub).toBe(phoneKey(5));
    // a box that already checks in without signing would be locked out by a key
    const other = "5e0000000000000000000002";
    await call("/api/box/checkin", { method: "POST", body: JSON.stringify({ uid: other }) });
    const key = (force?: boolean) => call("/api/admin/boxes/key", { method: "POST", body: JSON.stringify({ uid: other, pub: phoneKey(5), force }), cookie });
    expect((await key()).status).toBe(409);
    expect((await key(true)).status).toBe(200);
    await env.DB.prepare("DELETE FROM box_keys").run();
  });

  it("pairs a phone with the code printed inside the box, made in /admin", async () => {
    // only the admin can make a code
    expect((await call("/api/admin/boxes/code", { method: "POST", body: JSON.stringify({ uid: LIGHT }) })).status).toBe(401);
    const cookie = await signIn();
    expect((await call("/api/admin/boxes/code", { method: "POST", body: JSON.stringify({ uid: "nope" }), cookie })).status).toBe(400);
    const made = (await (await call("/api/admin/boxes/code", { method: "POST", body: JSON.stringify({ uid: LIGHT }), cookie })).json()) as any;
    expect(made.code).toMatch(/^[A-Z2-9]{4}-[A-Z2-9]{4}-[A-Z2-9]{4}$/);
    const stored = await env.DB.prepare("SELECT code_hash FROM box_codes WHERE uid = ?1").bind(LIGHT).first<{ code_hash: string }>();
    expect(stored!.code_hash).not.toContain(made.code.replace(/-/g, "")); // only its hash is kept

    // typed any way: lower case, no dashes
    const a = await claim(made.code.toLowerCase().replace(/-/g, ""), phoneKey(1));
    expect(a).toEqual({ status: 200, body: { uid: LIGHT, slot: 0 } });
    expect((await claim(made.code, phoneKey(1))).body.slot).toBe(0); // the same phone again: the same slot
    expect((await claim(made.code, phoneKey(2))).body.slot).toBe(1);
    expect((await claim(made.code, phoneKey(3))).body.slot).toBe(2);
    expect((await claim(made.code, phoneKey(4))).body.slot).toBe(3);
    expect((await claim(made.code, phoneKey(5))).status).toBe(409); // four phones at most

    // wrong or malformed codes pair nothing
    expect((await claim("AAAA-AAAA-AAAA", phoneKey(6))).status).toBe(404);
    expect((await claim("SHORT", phoneKey(6))).status).toBe(404);
    expect((await claim(made.code, "zz")).status).toBe(400);

    // a new code (e.g. the box was sold): the old one stops working, and so do the phones paired with it
    const again = (await (await call("/api/admin/boxes/code", { method: "POST", body: JSON.stringify({ uid: LIGHT }), cookie })).json()) as any;
    expect(again.code).not.toBe(made.code);
    expect((await claim(made.code, phoneKey(7))).status).toBe(404);
    expect((await claim(again.code, phoneKey(7))).body.slot).toBe(0);
    // taking the phones off, or everything the box has reported
    await call("/api/box/checkin", { method: "POST", body: JSON.stringify({ uid: LIGHT, kind: "light", v12: 12600 }) });
    const forget = (what: string, c?: string) => call("/api/admin/boxes/forget", { method: "POST", body: JSON.stringify({ uid: LIGHT, what }), cookie: c });
    expect((await forget("all")).status).toBe(401);
    expect((await forget("some", cookie)).status).toBe(400);
    expect(((await (await forget("phones", cookie)).json()) as any).phones).toBe(1);
    const rows = async (t: string) => (await env.DB.prepare(`SELECT COUNT(*) AS n FROM ${t} WHERE uid = ?1`).bind(LIGHT).first<{ n: number }>())!.n;
    expect([await rows("phones"), await rows("boxes"), await rows("box_telemetry")]).toEqual([0, 1, 1]);
    await forget("all", cookie);
    expect([await rows("boxes"), await rows("box_telemetry"), await rows("box_codes")]).toEqual([0, 0, 1]);
  });
});
