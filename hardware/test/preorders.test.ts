import { createExecutionContext, env, waitOnExecutionContext } from "cloudflare:test";
import { beforeEach, describe, expect, it } from "vitest";
import type { Env, MailService } from "../src/env";
import worker from "../src/index";
import * as preorders from "../src/preorders";
import { randomToken, sha256 } from "../src/util";

const ORIGIN = "https://preorder.oceanlive.org";
const ADMIN = "https://hardware.oceanlive.org";
const SIG = "data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAACgAAAAKCAIAAABJ+IsHAAAAGElEQVR4nGP4P0CAYdTiUYtHLR61mFwAAIZRq437tEJBAAAAAElFTkSuQmCC";

let sent: { to: string; subject: string; text: string }[] = [];
const mail: MailService = { send: async (n) => {
  if (mailFails.has(n.to)) return { ok: false, error: "no" };
  sent.push(n);
  return mailUnclear.has(n.to) ? { ok: false, error: "so it may have been sent", maybeSent: true } : { ok: true };
} };
let mailFails = new Set<string>();
/** Addresses whose email goes out although nobody hears so. */
let mailUnclear = new Set<string>();
let extraEnv: Partial<Env> = {};
const testEnv = (): Env => ({ ...env, MAIL: mail, PREORDER_URL: ORIGIN, PER_IP_PER_HOUR: "1000", ...extraEnv });

async function call(path: string, body?: unknown, cookie?: string, origin = ORIGIN) {
  const headers = new Headers();
  if (body !== undefined) {
    headers.set("Content-Type", "application/json");
    headers.set("Origin", origin);
  }
  if (cookie) headers.set("Cookie", cookie);
  const ctx = createExecutionContext();
  const res = await worker.fetch(
    new Request(`${origin}${path}`, body === undefined ? { headers } : { method: "POST", headers, body: JSON.stringify(body) }),
    testEnv(), ctx,
  );
  await waitOnExecutionContext(ctx);
  const type = res.headers.get("Content-Type") ?? "";
  return {
    status: res.status, type,
    body: type.includes("json") ? ((await res.json()) as any) : type.includes("png") ? await res.arrayBuffer() : await res.text(),
  };
}

const tokenIn = (text: string) => text.match(/\/reservation#([A-Za-z0-9_-]+)/)![1];
const signed = { consent: true, signedName: "Sam Jones", signature: SIG };

async function reserve(email: string, product = "supernova", extra: Record<string, unknown> = {}): Promise<string> {
  sent = [];
  const r = await call("/api/preorder", { product, email, name: "Sam", ...signed, ...extra });
  expect(r.body).toEqual({ ok: true });
  return tokenIn(sent[0].text);
}

async function signIn(): Promise<string> {
  sent = [];
  await call("/api/admin/login", {}, undefined, ADMIN);
  const token = sent[0].text.match(/#login=([A-Za-z0-9_-]+)/)![1];
  const ctx = createExecutionContext();
  const res = await worker.fetch(new Request(`${ADMIN}/api/admin/session`, {
    method: "POST", headers: { "Content-Type": "application/json", Origin: ADMIN }, body: JSON.stringify({ token }),
  }), testEnv(), ctx);
  await waitOnExecutionContext(ctx);
  return res.headers.get("Set-Cookie")!.split(";")[0];
}

/** n confirmed reservations for a product, from p0@… up. */
async function fill(product: string, n: number, from = 0) {
  for (let i = from; i < from + n; i++) await call("/api/reservation/confirm", { token: await reserve(`p${i}@example.com`, product) });
}

/** A reservation made before its product was retired, written straight to the database (reserve() refuses
 * retired products now). A bundle 'light' also writes the Light that came with it, at the bundle price. */
async function existing(email: string, product: string, status: string, bundle = "", price = 50000): Promise<string> {
  const token = randomToken();
  const now = Date.now() - 86_400_000;
  const confirmed = status === "unconfirmed" ? null : now;
  const insert = `INSERT INTO preorders (product, email, name, status, token_hash, price_cents, deposit_cents, created_at, confirmed_at,
      bundle, sig_name, sig_at, sig_version) VALUES (?1, ?2, 'Sam', ?3, ?4, ?5, 10000, ?6, ?7, ?8, 'Sam Jones', ?6, '2026-11-28.4')`;
  const writes = [env.DB.prepare(insert).bind(product, email, status, await sha256(token), price, now, confirmed, bundle)];
  if (bundle === "light") writes.push(env.DB.prepare(insert).bind("light", email, status, null, 12900, now, confirmed, product));
  await env.DB.batch(writes);
  return token;
}

beforeEach(async () => {
  sent = [];
  mailFails = new Set();
  mailUnclear = new Set();
  extraEnv = {};
  await env.DB.batch(["preorders", "preorder_history", "spent_payments", "build_steps", "counters", "login_links", "sessions"].map((t) => env.DB.prepare(`DELETE FROM ${t}`)));
});

describe("pre-orders", () => {
  it("lists the Driftwood Buoy and Driftwood Harbor with volume prices and $100 deposits, and the Drive Assist interest list", async () => {
    const r = await call("/api/preorder/info");
    expect(r.body.open).toBe(true);
    expect(r.body.products.map((p: any) => [p.id, p.price, p.deposit, p.goal, p.needsLight, p.interest])).toEqual([
      ["light", 17900, 10000, 10, false, false],
      ["supernova", 79900, 10000, 10, false, false],
      ["assist", 0, 0, 0, false, true],
    ]);
    expect(r.body.products.find((p: any) => p.id === "supernova").tiers).toEqual([[1, 79900]]);
    expect(r.body.products.find((p: any) => p.id === "light").tiers).toEqual([[1, 17900], [25, 16900], [50, 15900], [100, 14900]]);
    expect(r.body.lightBundleOff).toBe(5000);
    expect((await call("/api/preorder", { product: "pulse", email: "a@b.co", ...signed })).status).toBe(400);
  });

  it("needs the disclosure signed: a typed name and a drawn signature", async () => {
    const base = { product: "light", email: "a@b.co", consent: true };
    expect((await call("/api/preorder", { ...base, signature: SIG })).status).toBe(400);
    expect((await call("/api/preorder", { ...base, signedName: "Sam Jones" })).status).toBe(400);
    expect((await call("/api/preorder", { ...base, signedName: "Sam Jones", signature: "data:image/png;base64,AAAA" })).status).toBe(400);
    expect(sent).toHaveLength(0);
    await reserve("sam@example.com", "light");
    expect(sent[0].text).toContain("The first-generation disclosure was signed with this reservation");
    // the address isn't proven yet: nothing typed into the form is repeated in the email
    expect(sent[0].text).not.toContain("Sam");
  });

  it("counts a reservation only once it is confirmed, and charges nothing", async () => {
    const token = await reserve("Sam@Example.com");
    expect(sent[0].to).toBe("sam@example.com");
    expect(sent[0].text).toContain("Nothing is charged now");
    expect(sent[0].text).toContain(`${ORIGIN}/reservation#`);
    expect((await call("/api/preorder/info")).body.products[1].reserved).toBe(0);
    expect((await call("/api/reservation", { token })).body).toMatchObject({ status: "unconfirmed", position: 0 });
    const ok = await call("/api/reservation/confirm", { token });
    expect(ok.body).toMatchObject({ status: "confirmed", position: 1, reserved: 1, goal: 10, price: 79900, deposit: 10000, batch: null });
    expect(ok.body.build[0]).toMatchObject({ id: "paid", doneAt: null });
  });

  it("refuses new Flare and Quasar reservations: they're retired", async () => {
    for (const [product, name] of [["flare", "Driftwood Flare"], ["quasar", "Driftwood Quasar"]]) {
      const r = await call("/api/preorder", { product, email: "sam@example.com", name: "Sam", ...signed });
      expect(r.status).toBe(400);
      expect(r.body.error).toBe(`The ${name} isn't offered any more: the Driftwood Harbor does everything it did.`);
    }
    expect(sent).toHaveLength(0);
    expect((await env.DB.prepare("SELECT COUNT(*) AS n FROM preorders").first<{ n: number }>())!.n).toBe(0);
    // someone who already has one gets refused too (no fresh link), but lookup still finds it
    await existing("sam@example.com", "flare", "confirmed", "light", 47000);
    expect((await call("/api/preorder", { product: "flare", email: "sam@example.com", ...signed })).status).toBe(400);
    await call("/api/preorder/lookup", { email: "sam@example.com" });
    expect(sent[0].text).toContain("Driftwood Flare:");
    expect(sent[0].text).toContain("Driftwood Buoy:");
  });

  it("keeps an existing Flare and its bundle Buoy: confirm, show, cancel, at the bundle price", async () => {
    const token = await existing("sam@example.com", "flare", "unconfirmed", "light", 47000);
    const view = (await call("/api/reservation/confirm", { token })).body;
    expect(view).toMatchObject({ product: "flare", productName: "Driftwood Flare", status: "confirmed", position: 1, reserved: 1, price: 47000, bundle: "light" });
    expect(view.build.length).toBeGreaterThan(0);
    const light = await env.DB.prepare("SELECT status, price_cents, bundle FROM preorders WHERE email = 'sam@example.com' AND product = 'light'").first<any>();
    expect(light).toMatchObject({ status: "confirmed", price_cents: 12900, bundle: "flare" });
    // the Light that came with it still counts, and keeps its $50 off as the Light's batch price moves
    expect((await call("/api/preorder/info")).body.products.find((p: any) => p.id === "light").reserved).toBe(1);
    await fill("light", 24, 100); // 25 Buoys in the batch: $169, so the bundle Buoy is $119
    sent = [];
    await call("/api/preorder/lookup", { email: "sam@example.com" });
    const lightToken = tokenIn(sent[0].text.split("Driftwood Buoy:")[1]);
    expect((await call("/api/reservation", { token: lightToken })).body).toMatchObject({ product: "light", price: 11900, reservedAt: 12900, bundleOff: 5000, bundle: "flare" });
    // cancelling the Flare cancels its Light
    const flareToken = tokenIn(sent[0].text.split("Driftwood Flare:")[1]);
    expect((await call("/api/reservation/cancel", { token: flareToken })).body.status).toBe("cancelled");
    expect((await env.DB.prepare("SELECT status FROM preorders WHERE email = 'sam@example.com' AND product = 'light'").first<any>()).status).toBe("cancelled");
    // and it can be confirmed again, with its Light
    expect((await call("/api/reservation/confirm", { token: flareToken })).body.status).toBe("confirmed");
    expect((await env.DB.prepare("SELECT status FROM preorders WHERE email = 'sam@example.com' AND product = 'light'").first<any>()).status).toBe("confirmed");
  });

  it("still lets the admin see and run retired products", async () => {
    await existing("ann@example.com", "quasar", "confirmed", "has-light");
    const cookie = await signIn();
    const list = (await call("/api/admin/preorders", undefined, cookie, ADMIN)).body;
    expect(list.products.find((p: any) => p.id === "quasar")).toMatchObject({ name: "Driftwood Quasar", retired: true, reserved: 1, price: 50000 });
    expect(list.products.find((p: any) => p.id === "supernova")).toMatchObject({ retired: false, price: 79900, deposit: 10000, goal: 10 });
    expect(list.preorders).toHaveLength(1);
    const build = (await call("/api/preorder/build")).body.products.map((b: any) => b.id);
    expect(build).toContain("quasar");
    expect((await call("/api/admin/preorders/step", { product: "quasar", batch: 1, step: "lte", done: true }, cookie, ADMIN)).body.ok).toBe(true);
  });

  it("sells the Driftwood Harbor at one flat $799, and says so in the email", async () => {
    const token = await reserve("sam@example.com");
    expect(sent[0].text).toContain("Your price is $799, one price with everything included");
    expect(sent[0].text).not.toContain("cheaper");
    expect(sent[0].text).toContain("3 years of hardware and support");
    await call("/api/reservation/confirm", { token });
    await fill("supernova", 99); // 100 in the batch: still $799
    expect((await call("/api/preorder/info")).body.products.find((p: any) => p.id === "supernova").price).toBe(79900);
    expect((await call("/api/reservation", { token })).body).toMatchObject({ price: 79900, reservedAt: 79900 });
  }, 30_000);

  it("keeps a Driftwood Harbor reserved at $599 at $599 through the deposit, the balance and the admin list", async () => {
    // reserved before the price became $799: written straight to the database
    const old = await existing("early@example.com", "supernova", "confirmed", "", 59900);
    await fill("supernova", 9);
    const view = (await call("/api/reservation", { token: old })).body;
    expect(view).toMatchObject({ product: "supernova", price: 59900, reservedAt: 59900, reserved: 10 });
    const cookie = await signIn();
    const list = (await call("/api/admin/preorders", undefined, cookie, ADMIN)).body;
    expect(list.preorders.find((r: any) => r.email === "early@example.com").price).toBe(59900);
    sent = [];
    const link = "https://pay.example/x";
    expect((await call("/api/admin/preorders/request", { product: "supernova", kind: "deposit", link }, cookie, ADMIN)).body.sent).toBe(10);
    const dep = sent.find((m) => m.to === "early@example.com")!;
    expect(dep.text).toContain("Your price is $599, the price you reserved at.");
    expect(dep.text).not.toContain("still drops");
    for (const r of list.preorders) await call("/api/admin/preorders/mark", { id: r.id, status: "deposit_paid" }, cookie, ADMIN);
    sent = [];
    await call("/api/admin/preorders/request", { product: "supernova", kind: "balance", link }, cookie, ADMIN);
    expect(sent.find((m) => m.to === "early@example.com")!.text).toContain("final price is $599");
    // a pasted link can't carry the 3-year add-on: the $599 reservation is told how to get it, the $799 one isn't
    expect(sent.find((m) => m.to === "early@example.com")!.text).toContain("add 3 years of hardware and support for $79");
    expect(sent.find((m) => m.to === "p0@example.com")!.text).not.toContain("for $79");
    expect(sent.find((m) => m.to === "p0@example.com")!.text).toContain("final price is $799");
    const row = await env.DB.prepare("SELECT price_cents, status FROM preorders WHERE email = 'early@example.com'").first<any>();
    expect(row).toMatchObject({ price_cents: 59900, status: "balance_requested" });
  });

  it("drops the price for everyone in the batch as it grows, never above what they reserved at", async () => {
    const first = await reserve("first@example.com", "light");
    await call("/api/reservation/confirm", { token: first });
    expect((await call("/api/reservation", { token: first })).body.price).toBe(17900);
    await fill("light", 24); // 25 in the batch
    expect((await call("/api/preorder/info")).body.products[0].price).toBe(16900);
    const view = (await call("/api/reservation", { token: first })).body;
    expect(view).toMatchObject({ price: 16900, reservedAt: 17900 });
  });

  it("answers the same for an address that already reserved, and sends a fresh link", async () => {
    const first = await reserve("sam@example.com");
    await call("/api/reservation/confirm", { token: first });
    const second = await reserve("sam@example.com");
    expect(sent[0].subject).toBe("Your Driftwood Harbor reservation");
    // the old link works until the new one is opened: someone else asking can't switch it off
    expect((await call("/api/reservation", { token: first })).body.status).toBe("confirmed");
    const third = await reserve("sam@example.com");
    expect((await call("/api/reservation", { token: first })).body.status).toBe("confirmed");
    expect((await call("/api/reservation", { token: second })).status).toBe(404);
    expect((await call("/api/reservation", { token: third })).body.status).toBe("confirmed");
    expect((await call("/api/reservation", { token: first })).status).toBe(404);
  });

  it("cancels, tells the admin, and can reserve again", async () => {
    const token = await reserve("sam@example.com", "light");
    await call("/api/reservation/confirm", { token });
    sent = [];
    expect((await call("/api/reservation/cancel", { token })).body).toMatchObject({ status: "cancelled", reserved: 0 });
    expect(sent.some((m) => m.to === env.ADMIN_EMAIL && m.subject.includes("cancelled"))).toBe(true);
    expect((await call("/api/reservation/confirm", { token })).body.status).toBe("confirmed");
  });

  it("refuses bad input and bad links", async () => {
    expect((await call("/api/preorder", { product: "light", email: "nope", ...signed })).status).toBe(400);
    expect((await call("/api/preorder", { product: "light", email: "a@b.co", signedName: "Sam Jones", signature: SIG })).status).toBe(400);
    expect((await call("/api/reservation", { token: "x".repeat(43) })).status).toBe(404);
    expect((await call("/api/preorder", { product: "light", email: "a@b.co", ...signed, website: "x" })).body).toEqual({ ok: true });
    expect(sent).toHaveLength(0);
  });

  it("emails status links on lookup, the same answer for unknown addresses", async () => {
    const token = await reserve("sam@example.com", "light");
    await call("/api/reservation/confirm", { token });
    sent = [];
    expect((await call("/api/preorder/lookup", { email: "nobody@example.com" })).body).toEqual({ ok: true });
    expect(sent).toHaveLength(0);
    expect((await call("/api/preorder/lookup", { email: "SAM@example.com" })).body).toEqual({ ok: true });
    expect(sent[0].subject).toBe("Your Driftwood order status");
    const fresh = tokenIn(sent[0].text);
    expect((await call("/api/reservation", { token: fresh })).body.status).toBe("confirmed");
    expect((await call("/api/reservation", { token })).status).toBe(404);
  });

  it("keeps the links people have when the email with new ones doesn't go out", async () => {
    await call("/api/reservation/confirm", { token: await reserve("sam@example.com", "light") });
    sent = [];
    await call("/api/preorder/lookup", { email: "sam@example.com" });
    const token = tokenIn(sent[0].text); // in their mailbox, not opened yet
    mailFails = new Set(["sam@example.com"]);
    await call("/api/preorder/lookup", { email: "sam@example.com" });
    expect((await call("/api/reservation", { token })).body.status).toBe("confirmed");
  });

  it("runs a batch: goal email, deposit, the rest at the batch price, then the build tracker", async () => {
    await fill("supernova", 10);
    expect(sent.some((m) => m.to === env.ADMIN_EMAIL && m.subject.includes("10 confirmed"))).toBe(true);

    const cookie = await signIn();
    const ask = (product: string, kind: string, link = "https://pay.example/x") =>
      call("/api/admin/preorders/request", { product, link, kind }, cookie, ADMIN);
    expect((await ask("supernova", "deposit", "http://pay")).status).toBe(400);
    expect((await ask("light", "deposit")).status).toBe(409);
    sent = [];
    expect((await ask("supernova", "deposit")).body).toMatchObject({ ok: true, sent: 10, failed: [] });
    expect(sent[0].text).toContain("$100 deposit");

    const list = (await call("/api/admin/preorders", undefined, cookie, ADMIN)).body;
    expect(list.preorders.every((p: any) => p.status === "deposit_requested" && p.signedName === "Sam Jones")).toBe(true);
    for (const p of list.preorders) await call("/api/admin/preorders/mark", { id: p.id, status: "deposit_paid" }, cookie, ADMIN);
    const sig = await call(`/api/admin/preorders/signature?id=${list.preorders[0].id}`, undefined, cookie, ADMIN);
    expect(sig.type).toBe("image/png");

    sent = [];
    const rest = await ask("supernova", "balance");
    expect(rest.body).toMatchObject({ ok: true, sent: 10, batch: 1 });
    expect(sent[0].text).toContain("final price is $799");
    expect(sent[0].text).toContain("$699");
    // the batch is closed: new reservations start the next one
    expect((await call("/api/preorder/info")).body.products[1].reserved).toBe(0);

    let build = (await call("/api/preorder/build")).body.products.find((b: any) => b.id === "supernova");
    expect(build).toMatchObject({ batch: 1, units: 10 });
    expect((await call("/api/admin/preorders/step", { product: "supernova", batch: 1, step: "pcb", done: true }, cookie, ADMIN)).body.ok).toBe(true);
    expect((await call("/api/admin/preorders/step", { product: "supernova", batch: 1, step: "nope", done: true }, cookie, ADMIN)).status).toBe(400);
    build = (await call("/api/preorder/build")).body.products.find((b: any) => b.id === "supernova");
    expect(build.steps.find((s: any) => s.id === "pcb").doneAt).toBeGreaterThan(0);

    const csv = await call("/api/admin/preorders?format=csv", undefined, cookie, ADMIN);
    expect(String(csv.body).split("\n")[0]).toContain("product,status,email");
  });

  it("takes Drive Assist interest with nothing to sign, never asks for money, and can be left", async () => {
    sent = [];
    const r = await call("/api/preorder", { product: "assist", email: "fan@example.com", name: "Fan" });
    expect(r.body).toEqual({ ok: true });
    expect(sent).toHaveLength(1);
    expect(sent[0].subject).toContain("interest list");
    expect(sent[0].text).toContain("not a pre-order");
    expect(sent[0].text).toContain("no deposit");
    expect(sent[0].text).not.toContain("$100");
    expect(sent[0].text).not.toContain("disclosure");
    const token = tokenIn(sent[0].text);
    sent = [];
    const c = await call("/api/reservation/confirm", { token });
    expect(c.body).toMatchObject({ product: "assist", status: "confirmed", interest: true, price: 0, deposit: 0, reserved: 1 });
    expect(sent).toHaveLength(0); // no goal email
    const row = await env.DB.prepare("SELECT sig_name, sig_png, sig_version, price_cents, deposit_cents FROM preorders WHERE email = 'fan@example.com'").first<any>();
    expect(row).toMatchObject({ sig_name: "", sig_png: null, sig_version: "", price_cents: 0, deposit_cents: 0 });
    expect((await call("/api/reservation/pay", { token, method: "card" })).status).toBeGreaterThanOrEqual(400);
    const cookie = await signIn();
    const ask = await call("/api/admin/preorders/request", { product: "assist", kind: "deposit", link: "https://pay.example.com/x" }, cookie, ADMIN);
    expect(ask.status).toBe(409);
    const list = await call("/api/admin/preorders", undefined, cookie, ADMIN);
    expect(list.body.products.find((p: any) => p.id === "assist")).toMatchObject({ interest: true, reserved: 1 });
    const out = await call("/api/reservation/cancel", { token });
    expect(out.body).toMatchObject({ status: "cancelled", interest: true });
    expect((await call("/api/preorder/info")).body.products.find((p: any) => p.id === "assist").reserved).toBe(0);
  });

  it("caps the emails public forms can cause: per address, and all together", async () => {
    for (let i = 0; i < 5; i++) await call("/api/preorder/lookup", { email: "sam@example.com" });
    expect((await call("/api/preorder/lookup", { email: "sam@example.com" })).status).toBe(429);
    expect((await call("/api/preorder", { product: "light", email: "sam@example.com", ...signed })).status).toBe(429);
    // another address isn't affected, until the total is used up
    await reserve("ann@example.com", "light");
    extraEnv = { PUBLIC_MAIL_PER_HOUR: "7" };
    await reserve("bob@example.com", "light");
    sent = [];
    expect((await call("/api/preorder", { product: "light", email: "cat@example.com", ...signed })).status).toBe(503);
    expect(sent).toHaveLength(0);
    // the owner's sign-in links aren't part of it
    await signIn();
  });

  it("finishes a batch whose emails partly failed: same number, same price, nobody of the next batch", async () => {
    await fill("light", 25); // $169 each
    const cookie = await signIn();
    await env.DB.prepare("UPDATE preorders SET status = 'deposit_paid', paid_at = 1").run();
    mailFails = new Set(["p3@example.com"]);
    const ask = () => call("/api/admin/preorders/request", { product: "light", kind: "balance", link: "https://pay.example/x" }, cookie, ADMIN);
    expect((await ask()).body).toMatchObject({ sent: 24, failed: ["p3@example.com"], batch: 1 });
    const one = () => env.DB.prepare("SELECT status, price_cents, batch FROM preorders WHERE email = 'p3@example.com'").first<any>();
    expect(await one()).toEqual({ status: "deposit_paid", price_cents: 16900, batch: 1 });
    // someone of the next batch paid their deposit meanwhile
    await existing("next@example.com", "light", "deposit_paid", "", 17900);
    expect((await call("/api/preorder/info")).body.products[0].reserved).toBe(1);
    mailFails = new Set();
    sent = [];
    expect((await ask()).body).toMatchObject({ sent: 1, failed: [], batch: 1, later: 1 });
    expect(sent.map((m) => m.to)).toEqual(["p3@example.com"]);
    expect(sent[0].text).toContain("final price is $169");
    expect(await one()).toEqual({ status: "balance_requested", price_cents: 16900, batch: 1 });
    expect((await ask()).body).toMatchObject({ sent: 1, batch: 2, later: 0 });
  }, 20_000);

  it("an email that only may have gone out: its link works, the person is told to look, and a payment request can be repeated", async () => {
    mailUnclear = new Set(["sam@example.com"]);
    const first = await call("/api/preorder", { product: "light", email: "sam@example.com", ...signed });
    expect(first.status).toBe(502);
    expect(first.body.error).toContain("may already be on its way");
    const confirm = tokenIn(sent[0].text);
    expect((await call("/api/reservation/confirm", { token: confirm })).body).toMatchObject({ status: "confirmed" });
    // the same for someone who has a reservation, and for the status email
    expect((await call("/api/preorder", { product: "light", email: "sam@example.com", ...signed })).status).toBe(502);
    expect((await call("/api/reservation", { token: tokenIn(sent[1].text) })).body).toMatchObject({ status: "confirmed" });
    await call("/api/preorder/lookup", { email: "sam@example.com" });
    expect((await call("/api/reservation", { token: tokenIn(sent[2].text) })).body).toMatchObject({ status: "confirmed" });

    const cookie = await signIn();
    await env.DB.prepare("UPDATE preorders SET status = 'deposit_paid', paid_at = 1").run();
    const ask = () => call("/api/admin/preorders/request", { product: "light", kind: "balance", link: "https://pay.example/x" }, cookie, ADMIN);
    sent = [];
    expect((await ask()).body).toMatchObject({ sent: 0, failed: [], unsure: ["sam@example.com"], batch: 1 });
    expect((await call("/api/reservation", { token: tokenIn(sent[0].text) })).body).toMatchObject({ status: "deposit_paid" });
    mailUnclear = new Set();
    expect((await ask()).body).toMatchObject({ sent: 1, failed: [], unsure: [], batch: 1 });
    expect((await call("/api/reservation", { token: tokenIn(sent[1].text) })).body).toMatchObject({ status: "balance_requested" });
  });

  it("deletes what nothing was paid on: cancelled ones after 90 days, or when the admin says so; never payment records", async () => {
    const old = Date.now() - 91 * 86_400_000;
    await existing("never@example.com", "light", "cancelled");
    await existing("paid@example.com", "light", "cancelled");
    await existing("recent@example.com", "light", "cancelled");
    await env.DB.batch([
      env.DB.prepare("UPDATE preorders SET cancelled_at = ?1").bind(old),
      env.DB.prepare("UPDATE preorders SET paid_at = ?1, deposit_pi = 'pi_1', refunded_cents = 10000 WHERE email = 'paid@example.com'").bind(old),
      env.DB.prepare("UPDATE preorders SET cancelled_at = ?1 WHERE email = 'recent@example.com'").bind(Date.now()),
    ]);
    await preorders.cleanup(testEnv(), Date.now());
    const left = async () => (await env.DB.prepare("SELECT email FROM preorders ORDER BY email").all<{ email: string }>()).results.map((r) => r.email);
    expect(await left()).toEqual(["paid@example.com", "recent@example.com"]);
    const cookie = await signIn();
    const id = async (e: string) => (await env.DB.prepare("SELECT id FROM preorders WHERE email = ?1").bind(e).first<{ id: number }>())!.id;
    expect((await call("/api/admin/preorders/delete", { id: await id("paid@example.com") }, cookie, ADMIN)).status).toBe(409);
    expect((await call("/api/admin/preorders/delete", { id: await id("recent@example.com") }, cookie, ADMIN)).body.ok).toBe(true);
    expect(await left()).toEqual(["paid@example.com"]);
  });

  it("cancels the Buoy reserved with it when the admin cancels, and exports the batch and the add-on", async () => {
    await existing("sam@example.com", "flare", "confirmed", "light", 47000);
    const cookie = await signIn();
    const id = (await env.DB.prepare("SELECT id FROM preorders WHERE product = 'flare'").first<{ id: number }>())!.id;
    await env.DB.prepare("UPDATE preorders SET pay_state = 'processing' WHERE id = ?1").bind(id).run();
    await call("/api/admin/preorders/mark", { id, status: "cancelled" }, cookie, ADMIN);
    expect((await env.DB.prepare("SELECT status, pay_state FROM preorders ORDER BY product").all<any>()).results)
      .toEqual([{ status: "cancelled", pay_state: "" }, { status: "cancelled", pay_state: "" }]);
    const csv = await call("/api/admin/preorders?format=csv", undefined, cookie, ADMIN);
    expect(String(csv.body).split("\n")[0]).toMatch(/,batch,warranty_cents$/);
  });

  it("keeps the admin endpoints behind sign-in", async () => {
    expect((await call("/api/admin/preorders")).status).toBe(401);
    expect((await call("/api/admin/preorders/step", { product: "light", batch: 1, step: "pcb", done: true })).status).toBe(401);
  });

  it("serves the pre-order page as the home page of preorder.oceanlive.org", async () => {
    let asked = "";
    const ctx = createExecutionContext();
    await worker.fetch(new Request(`${ORIGIN}/`), {
      ...testEnv(), ASSETS: { fetch: async (r: Request) => { asked = new URL(r.url).pathname; return new Response("ok"); } } as any,
    }, ctx);
    expect(asked).toBe("/preorder");
  });
});
