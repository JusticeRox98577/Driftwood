/**
 * Pre-orders: reserve a Nova Light or a SuperNova without paying anything.
 *
 *   GET  /api/preorder/info          { open, products: [{ id, name, price, deposit, goal, reserved }] }
 *   POST /api/preorder               { product, email, name, region, car, notes, consent, website }
 *                                    -> { ok: true }; emails a link to confirm (same answer for every address)
 *   POST /api/reservation            { token } -> { product, name, status, position, reserved, goal, price, deposit }
 *   POST /api/reservation/confirm    { token }
 *   POST /api/reservation/cancel     { token }
 *
 * Admin (signed in):
 *   GET  /api/admin/preorders              ?format=json|csv
 *   POST /api/admin/preorders/request      { product, kind, link? }  asks for payment: kind "deposit" from
 *                                          everyone confirmed once the product has its goal, "balance" (the
 *                                          rest of the price, right before the parts are ordered) from everyone
 *                                          whose deposit is paid. With Stripe set up, the email sends them to
 *                                          their reservation page to pay; without, it carries the pasted link
 *   POST /api/admin/preorders/refund       { id, amount? }  refunds through Stripe (default: all that's left)
 *   POST /api/admin/preorders/mark         { id, status: confirmed | deposit_paid | paid | cancelled }
 *   POST /api/admin/preorders/delete       { id }  deletes a reservation nothing was ever paid on
 *   GET  /api/admin/preorders/signature    ?id=  the signed disclosure's drawn signature (PNG)
 *   POST /api/admin/preorders/step         { product, batch, step, done }  tick a build step on or off
 *   GET  /api/preorder/build               each product's latest batch and its build steps (public)
 *   POST /api/preorder/lookup              { email } emails links to that address's reservations
 *   POST /api/reservation/pay              { token, method: bank | card } -> { url }  a Stripe Checkout page
 *                                          for exactly what this reservation owes now
 *   POST /api/stripe/webhook               Stripe's events: marks payments paid, clearing or failed
 *
 * Nobody is charged here. Reserving needs the first-generation disclosure signed (typed name and a drawn
 * signature, kept with the reservation). A reservation only counts once its email is confirmed. When a
 * product reaches its goal (10), the admin gets an email, and from /admin sends everyone a link to pay
 * the refundable $100 deposit. The rest of the price is asked for the same way right before the parts are
 * ordered. Each person keeps the price they reserved at, or the batch's lower one.
 *
 * Payment (stripe.ts): each person pays from their own reservation page, through a Stripe Checkout page
 * for exactly what they owe (bank account offered first: 0.8% capped at $5, against 2.9% + 30¢ for a
 * card). The webhook marks it paid; a bank payment shows as clearing for a few days first. Cancelling
 * before paying in full refunds the deposit automatically. Without Stripe set up, the admin pastes a
 * payment link and marks payments by hand, as before.
 */
import type { Env } from "./env";
import { EMAIL, line, text } from "./form";
import { mayArrive, publicMail, sendEmail } from "./mail";
import * as shop from "./shop";
import * as stripe from "./stripe";
import { bump, json, plainHeaders, randomToken, readText, sha256 } from "./util";

export interface Product {
  name: string;
  /** Volume pricing, US cents: [reservations in the batch, price from then on], first step at 1. Everyone
   * in a batch pays its lowest reached price, never more than the price when they reserved. */
  tiers: [number, number][];
  /** The first step's price (set from tiers below). */
  price: number;
  deposit: number;
  /** Confirmed reservations before anyone is asked for a deposit. */
  goal: number;
  /** One line for the emails. */
  blurb: string;
  /** Works only with a Nova Light: reserving it also reserves a Light at LIGHT_BUNDLE_OFF less, unless the
   * person says they already have one. */
  needsLight?: boolean;
  /** An interest list, not a pre-order: free, no price, no deposit and no disclosure to sign. It never asks
   * anyone for money, and it has no goal or batch. */
  interest?: boolean;
  /** No longer offered: left out of /api/preorder/info and refused by reserve(). Its entry stays so existing
   * reservations still show, confirm, cancel, pay and refund, and admin and the build tracker still know it. */
  retired?: boolean;
}

// EDIT: how much less the Light costs when it's reserved together with a Flare or Quasar (US cents). Both are
// retired, so no new bundle is made, but a Light already reserved with one keeps this bundle price.
export const LIGHT_BUNDLE_OFF = 5000;

// EDIT: what can be pre-ordered, the volume prices (US cents) and the goals. Lowering a step lowers it
// for everyone in an open batch; raising one only affects new reservations. `retired: true` takes a
// product off the site without touching anyone who already reserved it.
export const PRODUCTS: Record<string, Product> = {
  light: {
    name: "Driftwood Buoy",
    tiers: [[1, 17900], [25, 16900], [50, 15900], [100, 14900]],
    price: 0,
    deposit: 10000,
    goal: 10,
    blurb: "the cellular CAN reader: charge, 12V, location and alerts in the app, from anywhere",
  },
  supernova: {
    name: "Driftwood Harbor",
    // One price, everything included (both video cards, the ICC connector board, 8 GB / 32 GB, all cables,
    // 3 years of hardware and support). It was $599 → $499; those reservations keep their price.
    tiers: [[1, 79900]],
    price: 0,
    deposit: 10000,
    goal: 10,
    blurb: "everything in one box: Driftwood on the center screen and the driver display, live data, its own LTE, and remote lock and climate once tested, with 3 years of hardware and support",
  },
  flare: {
    name: "Driftwood Flare",
    tiers: [[1, 47000], [25, 45500], [50, 43500], [100, 39900]],
    price: 0,
    deposit: 10000,
    goal: 10,
    blurb: "Android on the center screen, working with your Driftwood Buoy",
    needsLight: true,
    // Retired 2026-12: the SuperNova does everything it did.
    retired: true,
  },
  quasar: {
    name: "Driftwood Quasar",
    tiers: [[1, 50000], [25, 48500], [50, 46500], [100, 42900]],
    price: 0,
    deposit: 10000,
    goal: 10,
    blurb: "Android on the center screen with its own LTE for streaming, working with your Driftwood Buoy",
    needsLight: true,
    // Retired 2026-12: the SuperNova does everything it did.
    retired: true,
  },
  // EDIT: early research, so only an interest list to see how many people want it.
  assist: {
    name: "Driftwood Drive Assist",
    tiers: [[1, 0]],
    price: 0,
    deposit: 0,
    goal: 0,
    blurb: "driver assistance from the Ocean's own cameras, an add-on for the Driftwood Harbor. It's early research, not a product yet",
    interest: true,
  },
};

// EDIT: the 3-year hardware and support add-on (US cents). It's included in the SuperNova's flat price;
// SuperNovas reserved below that price (at $599) can add it when they pay the balance. The client only
// says yes or no: the amount is always this.
export const WARRANTY_ADDON_CENTS = 7900;
/** Products whose flat price includes the 3-year hardware and support. */
const WARRANTY_IN_PRICE = new Set(["supernova"]);

// EDIT: bump when the first-generation disclosure (public/preorder.html, #disclosure) changes, so each
// signature records which text was signed.
export const DISCLOSURE_VERSION = "2026-12-15.1";

for (const p of Object.values(PRODUCTS)) p.price = p.tiers[0][1];

// EDIT: the build tracker's steps, ticked off in /admin for each batch. Keep a step's id once it's in use.
const BUILD_COMMON_START: [string, string][] = [["paid", "Batch paid in full"]];
const BUILD_COMMON_END: [string, string][] = [
  ["assembled", "Units assembled"],
  ["flashed", "Firmware loaded"],
  ["tested", "Each unit tested"],
  ["packed", "Packed with the harness and guide"],
  ["shipped", "Shipped"],
];
export const BUILD_STEPS: Record<string, [string, string][]> = {
  light: [...BUILD_COMMON_START,
    ["pcb", "Circuit boards ordered (assembled at the factory)"], ["sim", "SIM cards ordered"],
    ["harness", "Harness parts ordered"], ["pcb-in", "Circuit boards arrived"], ["case", "Enclosures printed"],
    ["harness-made", "Harnesses made"], ...BUILD_COMMON_END],
  supernova: [...BUILD_COMMON_START,
    ["pcb", "Main boards and video cards ordered (assembled at the factory)"], ["module", "Compute modules ordered"],
    ["lte", "LTE cards and antennas ordered"], ["video-plugs", "Video plugs ordered"], ["sim", "SIM cards ordered"],
    ["pcb-in", "Boards arrived"], ["module-in", "Compute modules arrived"], ["case", "Enclosures printed"],
    ["harness-made", "Harnesses made"], ["android", "Android set up on each module"], ...BUILD_COMMON_END],
  flare: [...BUILD_COMMON_START,
    ["pcb", "Main boards and video cards ordered (assembled at the factory)"], ["module", "Compute modules ordered"],
    ["video-plugs", "Video plugs ordered"], ["pcb-in", "Boards arrived"], ["module-in", "Compute modules arrived"],
    ["case", "Enclosures printed"], ["harness-made", "Harnesses made"], ["android", "Android set up on each module"],
    ...BUILD_COMMON_END],
  quasar: [...BUILD_COMMON_START,
    ["pcb", "Main boards and video cards ordered (assembled at the factory)"], ["module", "Compute modules ordered"],
    ["lte", "LTE cards and antennas ordered"], ["video-plugs", "Video plugs ordered"], ["pcb-in", "Boards arrived"],
    ["module-in", "Compute modules arrived"], ["case", "Enclosures printed"], ["harness-made", "Harnesses made"],
    ["android", "Android set up on each module"], ...BUILD_COMMON_END],
};

async function stepsFor(db: D1Database, product: string, batch: number | null): Promise<{ id: string; label: string; doneAt: number | null }[]> {
  const done = new Map<string, number>();
  if (batch) {
    const { results } = await db.prepare("SELECT step, done_at FROM build_steps WHERE product = ?1 AND batch = ?2")
      .bind(product, batch).all<{ step: string; done_at: number }>();
    for (const r of results) done.set(r.step, r.done_at);
  }
  return (BUILD_STEPS[product] ?? []).map(([id, label]) => ({ id, label, doneAt: done.get(id) ?? null }));
}

/** GET /api/preorder/build: each product's latest batch and its steps (no personal data). */
export async function builds(env: Env): Promise<Response> {
  const out = [];
  for (const id of Object.keys(PRODUCTS)) {
    const b = await env.DB.prepare("SELECT MAX(batch) AS b FROM preorders WHERE product = ?1").bind(id).first<{ b: number | null }>();
    const batch = b?.b ?? null;
    const units = batch
      ? (await env.DB.prepare("SELECT COUNT(*) AS n FROM preorders WHERE product = ?1 AND batch = ?2 AND status != 'cancelled'")
        .bind(id, batch).first<{ n: number }>())?.n ?? 0
      : 0;
    out.push({ id, batch, units, steps: await stepsFor(env.DB, id, batch) });
  }
  return json({ products: out });
}

/** POST /api/admin/preorders/step { product, batch, step, done } */
export async function setStep(env: Env, body: Record<string, unknown>, now: number): Promise<Response> {
  const product = String(body.product ?? "");
  const batch = Number(body.batch);
  const step = String(body.step ?? "");
  if (!BUILD_STEPS[product]?.some(([id]) => id === step) || !Number.isInteger(batch) || batch < 1) return json({ error: "Bad request." }, 400);
  if (body.done === true) {
    await env.DB.prepare("INSERT OR REPLACE INTO build_steps (product, batch, step, done_at) VALUES (?1, ?2, ?3, ?4)").bind(product, batch, step, now).run();
  } else {
    await env.DB.prepare("DELETE FROM build_steps WHERE product = ?1 AND batch = ?2 AND step = ?3").bind(product, batch, step).run();
  }
  return json({ ok: true });
}

const tooManyEmails = () => json({ error: "That address was sent several emails today already. Use the newest one, or try again tomorrow." }, 429);
const mailBusy = () => json({ error: "A lot of people are using this form right now. Please try again in an hour." }, 503);

/** SET for a new link (its hash is ?token): the one that was opened last keeps working until the new one is opened, so
 * nobody can switch off the link a person uses by asking for another to their address. One that was never opened is
 * replaced at once. */
const newLink = (token: string) => `prev_token_hash = CASE WHEN token_opened = 1 THEN token_hash ELSE prev_token_hash END, token_hash = ${token}, token_opened = 0`;

// EDIT: the email with the status links.
/** POST /api/preorder/lookup { email }: emails fresh links to every reservation for that address. The answer (and
 * how long it takes: the looking up and the sending happen after it) is the same whether or not there are any, so it
 * can't be used to find out who reserved. */
export async function lookup(env: Env, ctx: ExecutionContext, body: Record<string, unknown>, now: number): Promise<Response> {
  if (String(body.website ?? "").trim()) return json({ ok: true });
  const email = line(body.email, 254).toLowerCase();
  if (!EMAIL.test(email)) return json({ error: "Enter a valid email address." }, 400);
  // counted whether or not the address has a reservation, so this answer tells nothing either
  const may = await publicMail(env, email, now);
  if (may !== "ok") return may === "address" ? tooManyEmails() : mailBusy();
  ctx.waitUntil(sendLinks(env, email).catch((e) => console.error("status links not sent", e instanceof Error ? e.message : e)));
  return json({ ok: true });
}

async function sendLinks(env: Env, email: string): Promise<void> {
  const { results } = await env.DB.prepare("SELECT id, product, bundle, status FROM preorders WHERE email = ?1 AND status != 'unconfirmed' ORDER BY id")
    .bind(email).all<{ id: number; product: string; bundle: string; status: string }>();
  if (!results.length) return;
  const lines: string[] = [];
  const updates = [];
  for (const r of results) {
    const token = randomToken();
    updates.push(env.DB.prepare(`UPDATE preorders SET ${newLink("?2")} WHERE id = ?1`).bind(r.id, await sha256(token)));
    lines.push(`${PRODUCTS[r.product]?.name ?? r.product}${r.status === "cancelled" ? " (cancelled)" : ""}:\n${link(env, token)}`);
  }
  const sent = await sendEmail(env, { label: "Driftwood pre-order",
    to: email,
    subject: "Your Driftwood order status",
    text: `Hi,\n\nHere's the status of your Driftwood ${results.length === 1 ? "reservation" : "reservations"} (use these links from now on: ones in earlier emails may stop working):\n\n${lines.join("\n\n")}\n\nJustice\nOcean Live LLC`,
  });
  // only once they are (or may be) on their way: when the email fails, the links people have go on working
  if (mayArrive(sent)) await env.DB.batch(updates);
  if (!sent.ok) console.error("status links not sent", sent.error);
}

/** The price for a batch of n reservations. */
export function tierPrice(p: Product, n: number): number {
  let price = p.tiers[0][1];
  for (const [from, cents] of p.tiers) if (n >= from) price = cents;
  return price;
}

/** What one reservation costs now: its batch's price (Light in a bundle: $50 less), never more than
 * the price when it was made. Closed batches (balance asked for) keep the price they closed at. */
function current(r: { product: string; bundle: string; price_cents: number; status: string; batch: number | null }, n: Record<string, number>): number {
  const p = PRODUCTS[r.product];
  if (!p || r.batch !== null || r.status === "balance_requested" || r.status === "paid") return r.price_cents;
  const now = tierPrice(p, Math.max(1, n[r.product] ?? 0)) - (r.product === "light" && isBundled(r.bundle) ? LIGHT_BUNDLE_OFF : 0);
  return Math.min(r.price_cents, now);
}
const isBundled = (b: string) => b !== "" && b !== "light" && b !== "has-light";

/** Statuses in a product's open batch: they count towards its goal and its volume price. A batch closes
 * when the rest of the price is asked for (each of its reservations gets its number then); later reservations start
 * the next batch. */
const COUNTED = ["confirmed", "deposit_requested", "deposit_paid"];
const COUNTED_SQL = `status IN (${COUNTED.map((s) => `'${s}'`).join(", ")}) AND batch IS NULL`;
const inOpenBatch = (r: Row) => COUNTED.includes(r.status) && r.batch === null;
const UNCONFIRMED_DAYS = 7;
/** How long a cancelled reservation nothing was ever paid on is kept (PRIVACY.md says so too). */
const CANCELLED_DAYS = 90;
/** A bank payment takes a few business days to come in or bounce. */
const CLEARING_DAYS = 14;
/** How long handled Stripe events are remembered. Stripe retries one for up to 3 days. */
const EVENT_DAYS = 90;
const DAY = 24 * 60 * 60 * 1000;

const dollars = (cents: number) => `$${(cents / 100).toFixed(cents % 100 ? 2 : 0)}`;
const open = (env: Env) => String(env.PREORDERS_CLOSED ?? "").trim().toLowerCase() !== "true";

interface Row {
  id: number;
  product: string;
  email: string;
  name: string;
  region: string;
  car: string;
  notes: string;
  status: string;
  price_cents: number;
  deposit_cents: number;
  created_at: number;
  confirmed_at: number | null;
  deposit_requested_at: number | null;
  paid_at: number | null;
  cancelled_at: number | null;
  /** Flare/Quasar: 'light' (a Light was reserved with it) or 'has-light'. Light: the product it came with. */
  bundle: string;
  sig_name: string;
  sig_at: number | null;
  sig_version: string;
  balance_requested_at: number | null;
  balance_paid_at: number | null;
  batch: number | null;
  /** '' | 'processing' (a bank payment clearing) | 'failed' */
  pay_state: string;
  deposit_pi: string | null;
  balance_pi: string | null;
  refunded_cents: number;
  /** The 3-year add-on, bought at the balance: what was paid for it (0 when not bought). */
  warranty_cents: number;
  /** The latest Stripe Checkout page made for it (expired before a new one is made). */
  checkout_session: string | null;
  /** 1 once the newest link was opened; until then the one opened before it (prev_token_hash) works too. */
  token_hash: string | null;
  token_opened: number;
  /** After a cancellation, until it's done: the deposit still to refund, and the status it was cancelled from
   * ("processing": a bank payment was clearing) while the admin hasn't been told. */
  refund_due: number;
  cancel_from: string;
  /** Refunds Stripe refused so far (stripe.ts refund). */
  refund_tries: number;
}

/** Everything about a reservation except the drawn signature, which only signatureImage() needs. */
const COLS = "id, product, email, name, region, car, notes, status, price_cents, deposit_cents, created_at, confirmed_at, deposit_requested_at, paid_at, " +
  "cancelled_at, bundle, sig_name, sig_at, sig_version, balance_requested_at, balance_paid_at, batch, pay_state, deposit_pi, balance_pi, refunded_cents, " +
  "warranty_cents, checkout_session, token_hash, token_opened, refund_due, cancel_from, refund_tries";
const byId = (db: D1Database, id: number) => db.prepare(`SELECT ${COLS} FROM preorders WHERE id = ?1`).bind(id).first<Row>();

/** A reservation starting over (reserved or confirmed again after a cancellation): no payments of its own yet. */
const FRESH_PAYMENTS = "refunded_cents = 0, deposit_pi = NULL, balance_pi = NULL, pay_state = '', warranty_cents = 0, batch = NULL, checkout_session = NULL, " +
  "refund_due = 0, cancel_from = '', refund_tries = 0";

/** What to write before a reservation starts over: its payments never count again (Stripe goes on answering "paid" for
 * their old Checkout pages), and a paid one's payment and signature record is kept (preorder_history). */
function keepOld(env: Env, where: string, args: (string | number)[], now: number): D1PreparedStatement[] {
  const at = `?${args.length + 1}`;
  const run = (sql: string) => env.DB.prepare(sql).bind(...args, now);
  return [
    run(`INSERT OR REPLACE INTO spent_payments (pi, reservation, why, at) SELECT deposit_pi, id, 'used', ${at} FROM preorders WHERE ${where} AND deposit_pi IS NOT NULL AND paid_at IS NOT NULL`),
    run(`INSERT OR REPLACE INTO spent_payments (pi, reservation, why, at) SELECT balance_pi, id, 'used', ${at} FROM preorders WHERE ${where} AND balance_pi IS NOT NULL AND balance_paid_at IS NOT NULL`),
    run(`INSERT INTO preorder_history (reservation, product, email, name, status, price_cents, deposit_cents, warranty_cents, refunded_cents, deposit_pi, balance_pi,
        paid_at, balance_paid_at, cancelled_at, sig_name, sig_png, sig_at, sig_version, archived_at)
      SELECT id, product, email, name, status, price_cents, deposit_cents, warranty_cents, refunded_cents, deposit_pi, balance_pi,
        paid_at, balance_paid_at, cancelled_at, sig_name, sig_png, sig_at, sig_version, ${at}
      FROM preorders WHERE ${where} AND (paid_at IS NOT NULL OR balance_paid_at IS NOT NULL OR deposit_pi IS NOT NULL OR balance_pi IS NOT NULL)`),
  ];
}

/** Money paid through Stripe for this reservation and not refunded yet, US cents. */
function unrefunded(r: Row): number {
  const dep = r.deposit_pi && r.paid_at !== null ? r.deposit_cents : 0;
  const bal = r.balance_pi && r.balance_paid_at !== null ? r.price_cents - r.deposit_cents + (r.warranty_cents ?? 0) : 0;
  return Math.max(0, dep + bal - (r.refunded_cents ?? 0));
}

/** Before a cancelled reservation starts over: money from its old payments still to give back goes to the admin. */
async function oldPaymentsNotice(env: Env, r: Row): Promise<void> {
  const left = unrefunded(r);
  if (!left) return;
  const who = r.name ? `${r.name} (${r.email})` : r.email;
  const x = await sendEmail(env, { label: "Driftwood pre-order", to: env.ADMIN_EMAIL,
    subject: `${PRODUCTS[r.product]?.name ?? r.product}: ${who} reserved again with a refund still due`,
    text: `${who} cancelled, then reserved again. ${dollars(left)} they paid before hasn't been refunded yet: refund it in Stripe ` +
      `(${[r.deposit_pi, r.balance_pi].filter(Boolean).join(", ")}). The new reservation starts with no payments.` });
  if (!x.ok) console.error("old payments notice not sent", x.error);
}

type Kind = "deposit" | "balance";

/** What this reservation can pay right now, if anything. */
function owed(r: Row): { kind: Kind; amount: number } | null {
  if (r.status === "deposit_requested") return { kind: "deposit", amount: r.deposit_cents };
  if (r.status === "balance_requested" && r.price_cents > r.deposit_cents) return { kind: "balance", amount: r.price_cents - r.deposit_cents };
  return null;
}

/** The 3-year hardware and support comes with the reservation: in its price, or bought as the add-on. */
function hasWarranty(r: Row): boolean {
  const p = PRODUCTS[r.product];
  return (r.warranty_cents ?? 0) > 0 || (!!p && WARRANTY_IN_PRICE.has(r.product) && r.price_cents >= p.price);
}

/** Can add the 3-year add-on: a SuperNova reserved below today's flat price, without it yet. */
function canAddWarranty(r: Row): boolean {
  return WARRANTY_IN_PRICE.has(r.product) && r.status !== "cancelled" && !hasWarranty(r);
}

async function counts(db: D1Database): Promise<Record<string, number>> {
  const { results } = await db
    .prepare(`SELECT product, COUNT(*) AS n FROM preorders WHERE ${COUNTED_SQL} GROUP BY product`)
    .all<{ product: string; n: number }>();
  const out: Record<string, number> = {};
  for (const id of Object.keys(PRODUCTS)) out[id] = 0;
  for (const r of results) out[r.product] = r.n;
  return out;
}

/** GET /api/preorder/info: prices and counts only, never who. */
export async function info(env: Env): Promise<Response> {
  const n = await counts(env.DB);
  return json({
    open: open(env),
    products: Object.entries(PRODUCTS).filter(([, p]) => !p.retired).map(([id, p]) => ({
      id, name: p.name, price: tierPrice(p, Math.max(1, n[id] ?? 0)), tiers: p.tiers, deposit: p.deposit, goal: p.goal,
      reserved: n[id] ?? 0, needsLight: !!p.needsLight, interest: !!p.interest,
    })),
    lightBundleOff: LIGHT_BUNDLE_OFF,
  });
}

function link(env: Env, token: string): string {
  return `${env.PREORDER_URL || env.SITE_URL}/reservation#${token}`;
}

// EDIT: the emails.
// These three go to an address nobody has proven is theirs, so they repeat nothing that was typed into the form (no
// name): the form can't be used to send someone else's message.
function confirmEmail(p: Product, price: number, lightPrice: number, url: string, bundle: string, site: string): { subject: string; text: string } {
  const light = PRODUCTS.light;
  const extra = bundle === "light"
    ? `It works together with a Driftwood Buoy, so a Driftwood Buoy is reserved with it at the bundle price of ${dollars(lightPrice)} ` +
      `(${dollars(price + lightPrice)} for both right now). The Buoy is built in its own batch, with its own ${dollars(light.deposit)} deposit when that batch reaches ${light.goal}. ` +
      `Confirming confirms both, and cancelling the ${p.name} cancels the Buoy that came with it.\n\n`
    : bundle === "has-light"
      ? `You said you already have a Driftwood Buoy, which the ${p.name} needs, so no Buoy was added.\n\n`
      : "";
  return {
    subject: `Confirm your ${p.name} reservation`,
    text:
      `Hi,\n\n` +
      `Thanks for reserving a ${p.name}, ${p.blurb}. Please confirm it here:\n\n${url}\n\n` + extra +
      (p.tiers.length > 1
        ? `Your price right now is ${dollars(price)}. The more people reserve, the cheaper it gets for everyone: if your batch's price drops after you reserve, you pay the lower price, and you never pay more than ${dollars(price)}.\n\n`
        : `Your price is ${dollars(price)}, one price with everything included, and it's yours to keep.\n\n`) +
      `Nothing is charged now. Once ${p.goal} people have confirmed a ${p.name} reservation, I'll email you a link to pay a refundable ${dollars(p.deposit)} deposit. ` +
      `The rest of the price is due right before I order the parts and start building your batch, and I'll email you for it then. ` +
      `You can cancel and get your deposit back at any time until you've paid in full.\n\n` +
      `The first-generation disclosure was signed with this reservation (version ${DISCLOSURE_VERSION}). You can read it again at ${site}/#disclosure.\n\n` +
      `Keep this email: the same link shows your place in line and lets you cancel at any time. ` +
      `If you didn't ask for this, ignore it and the reservation is deleted in ${UNCONFIRMED_DAYS} days.\n\n` +
      `Justice\nOcean Live LLC`,
  };
}

function interestEmail(p: Product, url: string): { subject: string; text: string } {
  return {
    subject: `Confirm: ${p.name} interest list`,
    text:
      `Hi,\n\n` +
      `Thanks for your interest in ${p.name}, ${p.blurb}. Please confirm here:\n\n${url}\n\n` +
      `This is an interest list, not a pre-order. It's very early research: nothing is designed yet, it may never become a product, ` +
      `and anything that helps steer or brake would have to be proven safe first. Joining tells me how many people want it. ` +
      `There's no price, no deposit and nothing to pay, and I'll only email you about it if it gets closer to being real.\n\n` +
      `The same link lets you leave the list at any time. ` +
      `If you didn't ask for this, ignore it and it's deleted in ${UNCONFIRMED_DAYS} days.\n\n` +
      `Justice\nOcean Live LLC`,
  };
}

function alreadyEmail(p: Product, url: string): { subject: string; text: string } {
  return {
    subject: `Your ${p.name} reservation`,
    text:
      `Hi,\n\n` +
      `You already have a ${p.name} reservation, so nothing changed. Here's a fresh link to see it or cancel it (use this one from now on: links in earlier emails may stop working):\n\n${url}\n\n` +
      `Justice\nOcean Live LLC`,
  };
}

/** The drawn signature: a PNG data URL from the page's canvas, at most 200 kB. */
export function signature(v: unknown): Uint8Array | null {
  const m = /^data:image\/png;base64,([A-Za-z0-9+/=]{100,280000})$/.exec(String(v ?? ""));
  if (!m) return null;
  try {
    const bin = atob(m[1]);
    const out = Uint8Array.from(bin, (c) => c.charCodeAt(0));
    // the PNG signature bytes
    return out.length > 8 && out[0] === 0x89 && out[1] === 0x50 && out[2] === 0x4e && out[3] === 0x47 ? out : null;
  } catch {
    return null;
  }
}

/** Shown when an email with a link may or may not have gone out. The link in it works. */
const MAYBE_SENT = "The email service didn't answer, so the email may already be on its way. Check your inbox and your spam folder. Nothing after a few minutes? Try again.";

/** POST /api/preorder. The answer is the same whether or not the address already has a reservation. */
export async function reserve(env: Env, body: Record<string, unknown>, now: number): Promise<Response> {
  if (!open(env)) return json({ error: "Pre-orders are closed for now." }, 403);
  if (String(body.website ?? "").trim()) return json({ ok: true }); // honeypot
  const id = String(body.product ?? "");
  const p = PRODUCTS[id];
  if (!p) return json({ error: "Pick a product." }, 400);
  if (p.retired) return json({ error: `The ${p.name} isn't offered any more: the Driftwood Harbor does everything it did.` }, 400);
  const email = line(body.email, 254).toLowerCase();
  if (!EMAIL.test(email)) return json({ error: "Enter a valid email address." }, 400);
  // An interest list has nothing to sign: it never asks for money.
  if (!p.interest && body.consent !== true) return json({ error: "Tick the box to agree to the pre-order terms." }, 400);
  const signed = p.interest ? "" : line(body.signedName, 100);
  if (!p.interest && signed.length < 3) return json({ error: "Type your full name to sign the disclosure." }, 400);
  const png = p.interest ? null : signature(body.signature);
  if (!p.interest && !png) return json({ error: "Draw your signature in the box to sign the disclosure." }, 400);
  const name = line(body.name, 100);
  const region = line(body.region, 100);
  const car = line(body.car, 100);
  const notes = text(body.notes, 1000);
  const bundle = p.needsLight ? (body.hasLight === true ? "has-light" : "light") : "";

  const token = randomToken();
  const hash = await sha256(token);
  const may = await publicMail(env, email, now);
  if (may !== "ok") return may === "address" ? tooManyEmails() : mailBusy();
  const old = await env.DB.prepare(`SELECT ${COLS} FROM preorders WHERE email = ?1 AND product = ?2`)
    .bind(email, id).first<Row>();
  const active = !!old && old.status !== "unconfirmed" && old.status !== "cancelled";

  if (active) {
    // Already reserved: send a fresh link, change nothing else.
    const sent = await sendEmail(env, { label: "Driftwood pre-order", to: email, ...alreadyEmail(p, link(env, token)) });
    if (!mayArrive(sent)) return json({ error: "Couldn't send the email. Please try again in a few minutes." }, 502);
    await env.DB.prepare(`UPDATE preorders SET ${newLink("?3")} WHERE email = ?1 AND product = ?2`).bind(email, id, hash).run();
    return sent.ok ? json({ ok: true }) : json({ error: MAYBE_SENT }, 502);
  }
  const site = env.PREORDER_URL || env.SITE_URL;
  const n = await counts(env.DB);
  const price = tierPrice(p, Math.max(1, n[id] ?? 0));
  const lightPrice = tierPrice(PRODUCTS.light, Math.max(1, n.light ?? 0)) - LIGHT_BUNDLE_OFF;
  const mail = p.interest ? interestEmail(p, link(env, token)) : confirmEmail(p, price, lightPrice, link(env, token), bundle, site);
  const sent = await sendEmail(env, { label: "Driftwood pre-order", to: email, ...mail });
  if (!mayArrive(sent)) return json({ error: "Couldn't send the email. Please try again in a few minutes." }, 502);
  if (old?.status === "cancelled") await oldPaymentsNotice(env, await finishCancel(env, old));
  const upsert = `INSERT INTO preorders (product, email, name, region, car, notes, status, token_hash, price_cents, deposit_cents, created_at, bundle,
       sig_name, sig_png, sig_at, sig_version, token_opened)
     VALUES (?1, ?2, ?3, ?4, ?5, ?6, 'unconfirmed', ?7, ?8, ?9, ?10, ?11, ?12, ?13, ?10, ?14, 0)
     ON CONFLICT(email, product) DO UPDATE SET
       name = excluded.name, region = excluded.region, car = excluded.car, notes = excluded.notes,
       status = 'unconfirmed', token_hash = excluded.token_hash, prev_token_hash = NULL, token_opened = 0, price_cents = excluded.price_cents,
       deposit_cents = excluded.deposit_cents, created_at = excluded.created_at, bundle = excluded.bundle,
       sig_name = excluded.sig_name, sig_png = excluded.sig_png, sig_at = excluded.sig_at, sig_version = excluded.sig_version,
       confirmed_at = NULL, deposit_requested_at = NULL, paid_at = NULL, cancelled_at = NULL,
       balance_requested_at = NULL, balance_paid_at = NULL, ${FRESH_PAYMENTS}`;
  const sig = [signed, png, p.interest ? "" : DISCLOSURE_VERSION] as const;
  const starting = "email = ?1 AND product = ?2 AND status = 'cancelled'";
  const writes = [...keepOld(env, starting, [email, id], now),
    env.DB.prepare(upsert).bind(id, email, name, region, car, notes, hash, price, p.deposit, now, bundle, ...sig)];
  if (bundle === "light") {
    const light = PRODUCTS.light;
    const own = await env.DB.prepare("SELECT status FROM preorders WHERE email = ?1 AND product = 'light'").bind(email).first<{ status: string }>();
    if (own && own.status !== "unconfirmed" && own.status !== "cancelled") {
      // They already reserved a Light on its own: it becomes the bundle's Light, at the bundle price if not paid yet.
      writes.push(env.DB.prepare(
        "UPDATE preorders SET bundle = ?2, price_cents = MIN(price_cents, ?3) WHERE email = ?1 AND product = 'light' AND status != 'deposit_paid'",
      ).bind(email, id, lightPrice));
    } else {
      // A Light that rides on this reservation: confirmed and cancelled with it, no link of its own until its batch.
      writes.push(...keepOld(env, starting, [email, "light"], now),
        env.DB.prepare(upsert).bind("light", email, name, region, car, "", null, lightPrice, light.deposit, now, id, ...sig));
    }
  }
  await env.DB.batch(writes);
  return sent.ok ? json({ ok: true }) : json({ error: MAYBE_SENT }, 502);
}

/** The Light reserved together with a Flare or Quasar follows it: confirmed or cancelled with it. */
async function followLight(db: D1Database, r: Row, status: "confirmed" | "cancelled", now: number): Promise<void> {
  if (r.bundle !== "light" || r.product === "light") return;
  if (status === "confirmed") {
    await db.prepare(
      "UPDATE preorders SET status = 'confirmed', confirmed_at = ?3, cancelled_at = NULL WHERE email = ?1 AND product = 'light' AND bundle = ?2 AND status IN ('unconfirmed', 'cancelled')",
    ).bind(r.email, r.product, now).run();
  } else {
    await db.prepare(
      "UPDATE preorders SET status = 'cancelled', cancelled_at = ?3 WHERE email = ?1 AND product = 'light' AND bundle = ?2 AND status IN ('unconfirmed', 'confirmed', 'deposit_requested')",
    ).bind(r.email, r.product, now).run();
  }
}

async function byToken(db: D1Database, token: string): Promise<Row | null> {
  if (!token) return null;
  const hash = await sha256(token);
  const r = await db.prepare(`SELECT ${COLS} FROM preorders WHERE token_hash = ?1 OR prev_token_hash = ?1`).bind(hash).first<Row>();
  // the newest link is opened: from now on it's the only one
  if (r && r.token_hash === hash && !r.token_opened) {
    await db.prepare("UPDATE preorders SET token_opened = 1, prev_token_hash = NULL WHERE id = ?1 AND token_hash = ?2").bind(r.id, hash).run();
  }
  return r;
}

const badLink = () => json({ error: "This link isn't valid any more. Use the newest email about your reservation, or reserve again." }, 404);

async function view(db: D1Database, r: Row, now: number, online = false): Promise<Record<string, unknown>> {
  const p = PRODUCTS[r.product];
  const all = await counts(db);
  const n = all[r.product] ?? 0;
  let position = 0;
  if (inOpenBatch(r) && r.confirmed_at !== null) {
    const ahead = await db
      .prepare(`SELECT COUNT(*) AS n FROM preorders WHERE product = ?1 AND ${COUNTED_SQL} AND (confirmed_at < ?2 OR (confirmed_at = ?2 AND id < ?3))`)
      .bind(r.product, r.confirmed_at, r.id)
      .first<{ n: number }>();
    position = (ahead?.n ?? 0) + 1;
  }
  // after a cancellation: payments that came in all the same, and a bank payment that may still
  const late = r.status === "cancelled"
    ? (await db.prepare("SELECT pi, amount FROM late_refunds WHERE reservation = ?1 AND at >= ?2").bind(r.id, r.cancelled_at ?? 0).all<{ pi: string; amount: number }>()).results : [];
  const started = [r.paid_at === null ? r.deposit_pi : null, r.balance_paid_at === null ? r.balance_pi : null].filter((pi) => pi !== null);
  return {
    product: r.product, productName: p?.name ?? r.product, name: r.name, status: r.status, position,
    reserved: n, goal: p?.goal ?? 10, interest: !!p?.interest, price: current(r, all), reservedAt: r.price_cents, deposit: r.deposit_cents,
    tiers: p?.tiers ?? [], bundleOff: r.product === "light" && isBundled(r.bundle) ? LIGHT_BUNDLE_OFF : 0,
    // Flare/Quasar: a Light reserved with it ('light') or already owned ('has-light'); Light: what it came with
    bundle: r.bundle,
    batch: r.batch, build: await stepsFor(db, r.product, r.batch),
    // paying from this page (Stripe): what's owed now, and a bank payment that's clearing or failed
    owed: online ? owed(r) : null, payState: r.pay_state ?? "", refunded: r.refunded_cents ?? 0,
    // everything paid on it (also after a cancellation); paidInFull: a refund can be less the parts already bought
    paid: (r.paid_at !== null ? r.deposit_cents : 0) + (r.balance_paid_at !== null ? r.price_cents - r.deposit_cents + (r.warranty_cents ?? 0) : 0) +
      late.reduce((a, l) => a + l.amount, 0),
    paidInFull: r.balance_paid_at !== null,
    // cancelled while a bank payment was on its way, and it hasn't come in or bounced yet
    clearing: r.status === "cancelled" && now - (r.cancelled_at ?? 0) < CLEARING_DAYS * DAY && started.some((pi) => !late.some((l) => l.pi === pi)),
    // the 3-year hardware and support: included or bought; or offered (its price) at the balance on this page
    warranty: hasWarranty(r),
    warrantyOffer: online && owed(r)?.kind === "balance" && canAddWarranty(r) ? WARRANTY_ADDON_CENTS : 0,
  };
}

/** Emails the admin when a confirmation brings a product to exactly its goal. */
async function goalNotice(env: Env, ctx: ExecutionContext, before: Record<string, number>): Promise<void> {
  const after = await counts(env.DB);
  for (const [id, p] of Object.entries(PRODUCTS)) {
    if (!p.interest && (before[id] ?? 0) < p.goal && (after[id] ?? 0) >= p.goal) {
      // EDIT: the email to the admin when a product reaches its goal.
      ctx.waitUntil(
        sendEmail(env, { label: "Driftwood pre-order",
          to: env.ADMIN_EMAIL,
          subject: `${p.name}: ${p.goal} confirmed reservations`,
          text:
            `${p.name} has reached ${p.goal} confirmed reservations. When you're ready to build them, make a ${dollars(p.deposit)} deposit payment link ` +
            `and send it to everyone from the Pre-orders section of ${env.SITE_URL}/admin.`,
        }).then((x) => { if (!x.ok) console.error("goal notice not sent", x.error); }),
      );
    }
  }
}

/**
 * POST /api/reservation { token, session? }. With `session` (back from Stripe's page), Stripe is asked
 * how that payment went first, so the page is right even before (or without) the webhook.
 */
export async function show(env: Env, ctx: ExecutionContext, token: string, sessionId: unknown, now: number): Promise<Response> {
  let r = await byToken(env.DB, token);
  if (!r) return badLink();
  if (typeof sessionId === "string" && sessionId && stripe.stripeOn(env)) {
    const s = await stripe.session(env, sessionId);
    // only this reservation's own payment page counts
    if (s.ok && String(s.data.metadata?.reservation) === String(r.id) && s.data.status === "complete") {
      await applySession(env, ctx, "checkout.session.completed", s.data, now);
      r = (await byId(env.DB, r.id)) ?? r;
    }
  }
  return json(await view(env.DB, r, now, stripe.stripeOn(env)));
}

/** GET /api/admin/stripe: which Stripe account and mode the site uses, and its latest payment pages. */
export async function stripeStatus(env: Env): Promise<Response> {
  return json(await stripe.status(env));
}

/** POST /api/reservation/confirm { token } */
export async function confirm(env: Env, ctx: ExecutionContext, token: string, now: number): Promise<Response> {
  const r = await byToken(env.DB, token);
  if (!r) return badLink();
  if (r.status === "unconfirmed" || r.status === "cancelled") {
    const before = await counts(env.DB);
    // back from a cancellation: it starts over, without the old payments and refunds
    if (r.status === "cancelled") await oldPaymentsNotice(env, await finishCancel(env, r));
    await env.DB.batch([...keepOld(env, "id = ?1 AND status = 'cancelled'", [r.id], now),
      env.DB.prepare(`UPDATE preorders SET status = 'confirmed', confirmed_at = ?2, cancelled_at = NULL, paid_at = NULL,
        deposit_requested_at = NULL, balance_requested_at = NULL, balance_paid_at = NULL, ${FRESH_PAYMENTS}
        WHERE id = ?1 AND status IN ('unconfirmed', 'cancelled')`).bind(r.id, now)]);
    await followLight(env.DB, r, "confirmed", now);
    await goalNotice(env, ctx, before);
  }
  return json(await view(env.DB, (await byId(env.DB, r.id)) ?? r, now, stripe.stripeOn(env)));
}

/**
 * POST /api/reservation/cancel { token }. A deposit paid through Stripe is refunded automatically while
 * the price isn't paid in full; after that (parts may be bought) the admin refunds by hand, less parts.
 * What's left to do (the refund, telling the admin) is stored with the cancellation and done by finishCancel(), so
 * if this run dies half way, pressing Cancel again or the daily job finishes it.
 */
export async function cancel(env: Env, ctx: ExecutionContext, token: string, now: number): Promise<Response> {
  let r = await byToken(env.DB, token);
  if (!r) return badLink();
  for (let i = 0; i < 3 && r.status !== "cancelled"; i++) {
    const depositIn = ["deposit_paid", "balance_requested"].includes(r.status);
    const due: number = depositIn && r.deposit_pi && stripe.stripeOn(env) ? Math.max(0, r.deposit_cents - (r.refunded_cents ?? 0)) : 0;
    // only from the status just read: a payment recorded meanwhile changes what's due, so it's read again
    const done = await env.DB.prepare(`UPDATE preorders SET status = 'cancelled', cancelled_at = ?2, pay_state = '', refund_due = ?3, cancel_from = ?4
        WHERE id = ?1 AND status = ?5 AND pay_state = ?6`)
      .bind(r.id, now, due, !depositIn && r.pay_state === "processing" ? "processing" : r.status, r.status, r.pay_state).run();
    if (done.meta?.changes) await followLight(env.DB, r, "cancelled", now);
    r = (await byId(env.DB, r.id)) ?? r;
  }
  if (r.status !== "cancelled") return json({ error: "Your reservation is changing right now. Please try again in a minute." }, 409);
  // in the background too, so it's carried through when the page is closed before the answer
  const job = finishCancel(env, r);
  ctx.waitUntil(job);
  return json(await view(env.DB, await job, now, stripe.stripeOn(env)));
}

/** Stripe's code when the same request (the same idempotency key) is being carried out for another run right now. */
const IN_USE = "idempotency_key_in_use";

/** Does what a cancellation still has to do: refunds the deposit, then tells the admin. Safe to run again. */
async function finishCancel(env: Env, r: Row): Promise<Row> {
  let refunded = "";
  let by = "";
  let again = false;
  if (r.refund_due > 0 && r.deposit_pi && stripe.stripeOn(env)) {
    const back = r.refund_due;
    const x = await stripe.refund(env, r.deposit_pi, back, `cancel-${r.id}-${r.deposit_pi}`, r.refund_tries);
    // two at once (Cancel pressed twice, two tabs): the other run refunds it, records it and tells the admin
    if (!x.ok && x.code === IN_USE) return (await byId(env.DB, r.id)) ?? r;
    if (x.ok || x.code === "charge_already_refunded") {
      // counted once, however often this runs
      const done = await env.DB.prepare("UPDATE preorders SET refunded_cents = refunded_cents + ?2, refund_due = 0 WHERE id = ?1 AND refund_due = ?2").bind(r.id, back).run();
      if (!done.meta?.changes) return (await byId(env.DB, r.id)) ?? r;
      refunded = `The ${dollars(back)} deposit was refunded through Stripe automatically.`;
    } else {
      // no clear answer: it may have worked, so the daily job asks again with the same key. A refusal: the admin does it.
      again = !!x.unreachable;
      if (!again) await env.DB.prepare("UPDATE preorders SET refund_due = 0, refund_tries = refund_tries + 1 WHERE id = ?1").bind(r.id).run();
      by = again ? `Stripe gave no clear answer when the ${dollars(back)} deposit was to be refunded; it's tried again every day.`
        : `The automatic refund failed (${x.error}): refund ${dollars(back)} by hand in Stripe.`;
    }
  }
  if (r.cancel_from) {
    const p = PRODUCTS[r.product];
    const what = p?.name ?? r.product;
    const who = r.name ? `${r.name} (${r.email})` : r.email;
    const from = r.cancel_from;
    const depositIn = ["deposit_paid", "balance_requested"].includes(from);
    const paid = from === "paid" ? r.price_cents + (r.warranty_cents ?? 0) : depositIn ? r.deposit_cents : 0;
    const left = Math.max(0, paid - (r.refunded_cents ?? 0));
    const due = left > 0 && !refunded;
    const before = r.refunded_cents > 0 ? ` (${dollars(r.refunded_cents)} was refunded before)` : "";
    const x = await sendEmail(env, { label: "Driftwood pre-order",
      to: env.ADMIN_EMAIL,
      subject: `${what}: ${who} cancelled${due ? " (refund due)" : ""}`,
      text: paid && !left
        ? `${who} cancelled their ${what}${from === "paid" ? " after paying in full" : " reservation after paying the deposit"}. Everything they paid was already refunded: nothing left to do.`
        : from === "paid"
        ? `${who} cancelled their ${what} after paying in full. Refund ${dollars(left)}${before}${r.warranty_cents ? ` (including the ${dollars(r.warranty_cents)} 3-year add-on)` : ""}, less the cost of any parts already bought for their unit, from the Pre-orders section of ${env.SITE_URL}/admin (or in Stripe).`
        : depositIn
        ? `${who} cancelled their ${what} reservation after paying the deposit. ${refunded || by || `Refund ${dollars(left)}${before} in the payment provider.`}`
        : from === "processing"
        ? `${who} cancelled their ${what} reservation while a bank payment was clearing. If it clears, it's refunded automatically.`
        : `${who} cancelled their ${what} reservation${r.bundle === "light" ? " (and the Driftwood Buoy reserved with it)" : ""}. Nothing to refund.`,
    });
    // while the refund is still tried, how it ends is told too
    if (x.ok && !again) await env.DB.prepare("UPDATE preorders SET cancel_from = '' WHERE id = ?1 AND status = 'cancelled'").bind(r.id).run();
    if (!x.ok) console.error("cancel notice not sent", x.error);
  }
  return (await byId(env.DB, r.id)) ?? r;
}

/** GET /api/admin/preorders */
export async function list(env: Env, url: URL, now: number): Promise<Response> {
  const { results } = await env.DB.prepare(`SELECT ${COLS} FROM preorders ORDER BY product, COALESCE(confirmed_at, created_at)`).all<Row>();
  const n = await counts(env.DB);
  const { results: late } = await env.DB.prepare("SELECT pi, reservation, amount, refunded_at FROM late_refunds ORDER BY at").all<Late & { refunded_at: number | null }>();
  if (url.searchParams.get("format") === "csv") {
    const cols = ["id", "product", "status", "email", "name", "region", "car", "notes", "price_cents", "deposit_cents",
      "created_at", "confirmed_at", "deposit_requested_at", "paid_at", "balance_requested_at", "balance_paid_at", "cancelled_at", "bundle",
      "sig_name", "sig_at", "sig_version", "pay_state", "deposit_pi", "balance_pi", "refunded_cents", "batch", "warranty_cents"] as const;
    const cell = (v: unknown) => {
      let s = v === null || v === undefined ? "" : String(v);
      if (/^[=+\-@]/.test(s)) s = "'" + s; // no formulas when opened in a spreadsheet
      return /[",\n]/.test(s) ? `"${s.replace(/"/g, '""')}"` : s;
    };
    const iso = (v: number | null) => (v ? new Date(v).toISOString() : "");
    const lines = [cols.join(",")].concat(results.map((r) => cols.map((c) => cell(c.endsWith("_at") ? iso(r[c] as number | null) : r[c])).join(",")));
    return new Response(lines.join("\n") + "\n", {
      headers: plainHeaders({
        "Content-Type": "text/csv; charset=utf-8",
        "Content-Disposition": `attachment; filename="nova-preorders-${new Date(now).toISOString().slice(0, 10)}.csv"`,
      }),
    });
  }
  return json({
    products: Object.entries(PRODUCTS).map(([id, p]) => ({ id, name: p.name, price: tierPrice(p, Math.max(1, n[id] ?? 0)), deposit: p.deposit, goal: p.goal, reserved: n[id] ?? 0, interest: !!p.interest, retired: !!p.retired })),
    preorders: results.map((r) => ({
      id: r.id, product: r.product, status: r.status, email: r.email, name: r.name, region: r.region, car: r.car, notes: r.notes,
      price: current(r, n), deposit: r.deposit_cents, createdAt: r.created_at, confirmedAt: r.confirmed_at,
      depositRequestedAt: r.deposit_requested_at, paidAt: r.paid_at, cancelledAt: r.cancelled_at, bundle: r.bundle,
      signedName: r.sig_name, signedAt: r.sig_at, signedVersion: r.sig_version,
      balanceRequestedAt: r.balance_requested_at, balancePaidAt: r.balance_paid_at, batch: r.batch,
      payState: r.pay_state, depositPi: r.deposit_pi, balancePi: r.balance_pi, refunded: r.refunded_cents,
      warranty: r.warranty_cents ?? 0, warrantyIncluded: hasWarranty(r) && !(r.warranty_cents > 0), canAddWarranty: canAddWarranty(r),
      // payments that came in after a cancellation, and when each was given back (null: not yet)
      late: late.filter((l) => l.reservation === r.id).map((l) => ({ pi: l.pi, amount: l.amount, refundedAt: l.refunded_at })),
    })),
    stripe: stripe.stripeOn(env),
  });
}

/** The deposit emails' line about the price: a volume-priced product can still drop, a flat one can't. */
function priceLine(p: Product, r: Row): string {
  return p.tiers.length > 1
    ? `Your price is ${dollars(r.price_cents)} right now, and it still drops if more people reserve before I order the parts; you'll pay the batch's lowest price. `
    : `Your price is ${dollars(r.price_cents)}, the price you reserved at. `;
}

// EDIT: the payment request emails. `pay` is a pasted payment link, or null: they pay from their
// reservation page (`manage`) through Stripe.
function payEmail(kind: "deposit" | "balance", p: Product, r: Row, pay: string | null, manage: string): { subject: string; text: string } {
  const hi = r.name ? `Hi ${r.name},` : "Hi,";
  const sign = `Justice\nOcean Live LLC`;
  if (!pay) {
    const amount = kind === "deposit" ? r.deposit_cents : r.price_cents - r.deposit_cents;
    const how = `Pay it from your reservation page, by bank account or card:\n\n${manage}\n\n`;
    if (kind === "deposit") {
      return {
        subject: `Your ${p.name}: time for the deposit`,
        text:
          `${hi}\n\n${p.name} has reached ${p.goal} reservations. To keep your place, please pay the refundable ${dollars(amount)} deposit. ${how}` +
          priceLine(p, r) +
          `The rest is due right before I order the parts and start building your batch; I'll email you for it then. ` +
          `Until you've paid in full you can cancel on the same page, and the deposit comes straight back.\n\n${sign}`,
      };
    }
    return {
      subject: `Your ${p.name}: the rest of the price, before I order the parts`,
      text:
        `${hi}\n\nI'm ready to order the parts and build the ${p.name} batch. Your batch's final price is ${dollars(r.price_cents)}, ` +
        `so the rest is ${dollars(amount)}. ${how}` +
        `Once everyone has paid, I order the parts, and I'll email you when your unit is built and again when it ships.\n\n` +
        `As in the first-generation disclosure you signed: once you've paid in full and the parts are ordered, a cancellation is refunded less the cost of the parts already bought for your unit.\n\n${sign}`,
    };
  }
  if (kind === "deposit") {
    return {
      subject: `Your ${p.name}: time for the deposit`,
      text:
        `${hi}\n\n` +
        `${p.name} has reached ${p.goal} reservations. To keep your place, please pay the refundable ${dollars(r.deposit_cents)} deposit here:\n\n${pay}\n\n` +
        `Use the same email address (${r.email}) when you pay, so I can match it to your reservation. ` +
        priceLine(p, r) +
        `The rest is due right before I order the parts and start building your batch; I'll email you for it then. ` +
        `Until you've paid in full you can cancel and get the deposit back:\n\n${manage}\n\n${sign}`,
    };
  }
  return {
    subject: `Your ${p.name}: the rest of the price, before I order the parts`,
    text:
      `${hi}\n\n` +
      `I'm ready to order the parts and build the ${p.name} batch. Your batch's final price is ${dollars(r.price_cents)}. ` +
      `Please pay the rest, ${dollars(r.price_cents - r.deposit_cents)}, here:\n\n${pay}\n\n` +
      `Use the same email address (${r.email}) when you pay. Once everyone has paid, I order the parts, and I'll email you when your unit is built and again when it ships.\n\n` +
      (canAddWarranty(r)
        ? `You can add 3 years of hardware and support for ${dollars(WARRANTY_ADDON_CENTS)}: if a part fails in normal use, I repair or replace it, from delivery, or until Ocean Live LLC closes, if that's sooner. It isn't in the link above: reply to this email if you'd like it, and I'll add it.\n\n`
        : "") +
      `As in the first-generation disclosure you signed: once you've paid in full and the parts are ordered, a cancellation is refunded less the cost of the parts already bought for your unit.\n\n` +
      `Your reservation: ${manage}\n\n${sign}`,
  };
}

/** POST /api/admin/preorders/request { product, link, kind: "deposit" | "balance" }: emails the payment link
 * to everyone at the right step (deposit: confirmed, once the product has its goal; balance: deposit paid). */
export async function requestPayments(env: Env, body: Record<string, unknown>, now: number): Promise<Response> {
  const id = String(body.product ?? "");
  const p = PRODUCTS[id];
  if (!p) return json({ error: "Unknown product." }, 400);
  if (p.interest) return json({ error: `${p.name} is an interest list: nobody is asked to pay.` }, 409);
  const kind = body.kind === "balance" ? "balance" : "deposit";
  const pasted = String(body.link ?? "").trim();
  // With Stripe, everyone pays from their own reservation page; a pasted link is only needed without it.
  const pay = pasted || stripe.stripeOn(env) ? pasted || null : "";
  if (pay !== null) {
    let ok = false;
    try {
      ok = new URL(pay).protocol === "https:" && pay.length <= 500;
    } catch { /* not a URL */ }
    if (!ok) return json({ error: "Paste the payment link (https://…)." }, 400);
  }
  if (kind === "deposit" && ((await counts(env.DB))[id] ?? 0) < p.goal) {
    return json({ error: `${p.name} hasn't reached ${p.goal} confirmed reservations yet.` }, 409);
  }
  const from = kind === "deposit" ? "confirmed" : "deposit_paid";
  const to = kind === "deposit" ? "deposit_requested" : "balance_requested";
  const at = kind === "deposit" ? "deposit_requested_at" : "balance_requested_at";
  const all = (await env.DB.prepare(`SELECT ${COLS} FROM preorders WHERE product = ?1 AND status = ?2 ORDER BY confirmed_at`)
    .bind(id, from).all<Row>()).results;
  // Everyone pays their batch's current price; asking for the rest closes the batch at it, with a number. Both are
  // stored on the whole batch before the first email, so when some emails fail, asking again reaches exactly the ones
  // left over, in the same batch at the same price (and nobody of the next batch).
  const unsent = kind === "balance" ? all.filter((r) => r.batch !== null) : [];
  const results = unsent.length ? unsent : all;
  let batch: number | null = unsent.length ? unsent[0].batch : null;
  if (!unsent.length) {
    const n = await counts(env.DB);
    for (const r of results) r.price_cents = current(r, n);
    if (kind === "balance" && results.length) {
      const next = ((await env.DB.prepare("SELECT MAX(batch) AS b FROM preorders WHERE product = ?1").bind(id).first<{ b: number | null }>())?.b ?? 0) + 1;
      batch = next;
      await env.DB.batch(results.map((r) => env.DB.prepare("UPDATE preorders SET price_cents = ?2, batch = ?3 WHERE id = ?1 AND status = 'deposit_paid' AND batch IS NULL")
        .bind(r.id, r.price_cents, next)));
    }
  }
  let sent = 0;
  const failed: string[] = [];
  const unsure: string[] = []; // may have arrived: its link works, and asking again reaches them once more
  for (const r of results) {
    // a fresh manage link for each email (the person's old link stops working once they open it)
    const token = randomToken();
    const mail = await sendEmail(env, { label: "Driftwood pre-order", to: r.email, ...payEmail(kind, p, r, pay, link(env, token)) });
    if (!mayArrive(mail)) {
      failed.push(r.email);
      continue;
    }
    if (!mail.ok) {
      await env.DB.prepare(`UPDATE preorders SET ${newLink("?2")} WHERE id = ?1`).bind(r.id, await sha256(token)).run();
      unsure.push(r.email);
      continue;
    }
    // not if they cancelled in the meantime
    await env.DB.prepare(`UPDATE preorders SET status = ?4, ${at} = ?2, ${newLink("?3")}, pay_state = '' WHERE id = ?1 AND status = ?5`)
      .bind(r.id, now, await sha256(token), to, from).run();
    sent++;
  }
  // later: people of the next batch, not asked yet because this finished an earlier one
  return json({ ok: true, sent, failed, unsure, batch, later: all.length - results.length });
}

// Marked paid by hand: a Stripe payment stored while it was clearing isn't what paid it, so it's let go of (if it
// still clears, applySession tells the admin about it instead of taking it for this one).
const MARKS: Record<string, string> = {
  deposit_paid: "status = 'deposit_paid', deposit_pi = CASE WHEN paid_at IS NULL THEN NULL ELSE deposit_pi END, paid_at = ?2, pay_state = ''",
  paid: "status = 'paid', balance_pi = CASE WHEN balance_paid_at IS NULL THEN NULL ELSE balance_pi END, balance_paid_at = ?2, pay_state = ''",
  cancelled: "status = 'cancelled', cancelled_at = ?2, pay_state = ''",
  confirmed: `status = 'confirmed', confirmed_at = COALESCE(confirmed_at, ?2), paid_at = NULL, balance_paid_at = NULL, cancelled_at = NULL, ${FRESH_PAYMENTS}`,
};

/** POST /api/admin/preorders/mark { id, status }: record a payment, a cancellation, or undo one. */
export async function mark(env: Env, body: Record<string, unknown>, now: number): Promise<Response> {
  const id = Number(body.id);
  const set = MARKS[String(body.status ?? "")];
  if (!Number.isInteger(id) || !set) return json({ error: "Bad request." }, 400);
  const r = await byId(env.DB, id);
  if (!r) return json({ error: "No such reservation." }, 404);
  // paid outside Stripe with the 3-year add-on (the pasted-link fallback): recorded by hand
  const addon = body.warranty === true;
  if (addon && (body.status !== "paid" || !canAddWarranty(r))) return json({ error: "The 3-year add-on can't be added to this reservation." }, 400);
  // back to confirmed starts the payments over: money paid through Stripe is refunded first, so it isn't lost track of
  if (body.status === "confirmed" && unrefunded(r) > 0) {
    return json({ error: `Refund the ${dollars(unrefunded(r))} paid through Stripe first (Refund), then mark it confirmed.` }, 409);
  }
  await env.DB.batch([...(body.status === "confirmed" ? keepOld(env, "id = ?1", [id], now) : []),
    env.DB.prepare(`UPDATE preorders SET ${set}${addon ? ", warranty_cents = ?3" : ""} WHERE id = ?1`)
      .bind(...[id, now, ...(addon ? [WARRANTY_ADDON_CENTS] : [])])]);
  // a Light reserved with it goes along, as when they do it themselves
  if (body.status === "cancelled") await followLight(env.DB, r, "cancelled", now);
  if (body.status === "confirmed" && (r.status === "unconfirmed" || r.status === "cancelled")) await followLight(env.DB, r, "confirmed", now);
  return json({ ok: true });
}

/** POST /api/admin/preorders/delete { id }: deletes a reservation, with its signature. Never one that was paid on:
 * payment records are kept. */
export async function remove(env: Env, body: Record<string, unknown>): Promise<Response> {
  const id = Number(body.id);
  const r = Number.isInteger(id) ? await byId(env.DB, id) : null;
  if (!r) return json({ error: "No such reservation." }, 404);
  const done = await env.DB.prepare(`DELETE FROM preorders WHERE id = ?1 AND ${NEVER_PAID}`).bind(id).run();
  if (!done.meta?.changes) return json({ error: "Something was paid on this reservation (or a payment is clearing), so its record has to be kept. Cancel it instead." }, 409);
  return json({ ok: true });
}
// (a payment that came in after a cancellation is only in late_refunds)
const NEVER_PAID = "paid_at IS NULL AND balance_paid_at IS NULL AND deposit_pi IS NULL AND balance_pi IS NULL AND refund_due = 0 " +
  "AND id NOT IN (SELECT reservation FROM late_refunds)";

// ---- Stripe ----------------------------------------------------------------------------------------

/** POST /api/reservation/pay { token, method }: a Stripe Checkout page for what this reservation owes. */
export async function pay(env: Env, token: string, method: unknown, addWarranty: unknown = false): Promise<Response> {
  const r = await byToken(env.DB, token);
  if (!r) return badLink();
  if (!stripe.stripeOn(env)) return json({ error: "Online payment isn't set up yet. Use the link in your email." }, 503);
  const due = owed(r);
  if (!due) return json({ error: "There's nothing to pay on this reservation right now." }, 409);
  if (r.pay_state === "processing") {
    return json({ error: "Your bank payment is already on its way: bank payments take a few days to clear. Nothing more to do." }, 409);
  }
  // the 3-year add-on: only a yes or no from the page, only at the balance, only when it can be added
  const warranty = addWarranty === true;
  if (warranty && (due.kind !== "balance" || !canAddWarranty(r))) {
    return json({ error: hasWarranty(r) ? "3 years of hardware and support is already included." : "The 3-year add-on can only be added when you pay the rest." }, 400);
  }
  const extra = warranty ? WARRANTY_ADDON_CENTS : 0;
  // one payment page at a time: an earlier one for the same payment is closed first, so it can't be paid as well
  if (r.checkout_session) {
    const old = await stripe.session(env, r.checkout_session);
    if (!old.ok && old.status !== 404) return json({ error: "Couldn't start the payment. Please try again in a minute." }, 502);
    if (old.ok && old.data.metadata?.kind === due.kind) {
      if (old.data.status === "open") {
        const x = await stripe.expire(env, r.checkout_session);
        if (!x.ok) return json({ error: "Your earlier payment page may still be finishing. Please try again in a minute." }, 409);
      } else if (old.data.status === "complete" && !(await env.DB.prepare("SELECT 1 FROM spent_payments WHERE pi = ?1 AND why = 'failed'")
        .bind(String(old.data.payment_intent ?? "")).first())) {
        // (one whose bank payment bounced stays "complete" at Stripe, but nothing was paid on it)
        return json({ error: "You've already paid on an earlier payment page. It shows here as soon as Stripe confirms it." }, 409);
      }
    }
  }
  const p = PRODUCTS[r.product];
  const site = env.PREORDER_URL || env.SITE_URL;
  // The token never goes to Stripe: the page keeps it in sessionStorage and picks it up again on return.
  const s = await stripe.checkout(env, {
    amount: due.amount,
    email: r.email,
    name: `${p?.name ?? r.product} ${due.kind === "deposit" ? "deposit" : "balance"}`,
    description: due.kind === "deposit"
      ? "Refundable deposit for your pre-order"
      : `The rest of your batch's price${r.batch ? ` (batch ${r.batch})` : ""}`,
    method: method === "card" ? "card" : "bank",
    extras: warranty ? [{ name: "3 years of hardware and support", description: "If a part fails in normal use, we repair or replace it. From delivery, or until Ocean Live LLC closes, if that's sooner.", amount: extra }] : [],
    // amount: everything on the page (the webhook checks it); warranty: the add-on is on it
    metadata: { reservation: String(r.id), kind: due.kind, amount: String(due.amount + extra), product: r.product,
      ...(warranty ? { warranty: "1", warranty_cents: String(extra) } : {}) },
    successUrl: `${site}/reservation?paid=1&session={CHECKOUT_SESSION_ID}`,
    cancelUrl: `${site}/reservation?paid=0`,
  });
  if (!s.ok) return json({ error: s.status === 503 ? s.error : "Couldn't start the payment. Please try again in a minute." }, 502);
  // two pages asked for at the same moment: only the one stored first may be paid, the other is closed again
  const kept = await env.DB.prepare("UPDATE preorders SET checkout_session = ?2 WHERE id = ?1 AND checkout_session IS ?3 AND status = ?4")
    .bind(r.id, String(s.data.id ?? "") || null, r.checkout_session, r.status).run();
  if (!kept.meta?.changes) {
    const x = await stripe.expire(env, String(s.data.id ?? ""));
    if (!x.ok) console.error("second payment page not closed", x.error);
    return json({ error: "Your payment page is already being opened. Please try again in a minute." }, 409);
  }
  return json({ url: s.data.url });
}

const PI_COL: Record<Kind, string> = { deposit: "deposit_pi", balance: "balance_pi" };
const PAID_COL: Record<Kind, string> = { deposit: "paid_at", balance: "balance_paid_at" };
const PAID_SET: Record<Kind, string> = {
  deposit: "status = 'deposit_paid', paid_at = ?2",
  balance: "status = 'paid', balance_paid_at = ?2",
};
const AWAITING: Record<Kind, string> = { deposit: "deposit_requested", balance: "balance_requested" };

// EDIT: the email when a payment arrives, and when a bank payment fails.
function receivedEmail(kind: Kind, p: Product | undefined, r: Row, amount: number, warranty = 0): { subject: string; text: string } {
  const hi = r.name ? `Hi ${r.name},` : "Hi,";
  const name = p?.name ?? r.product;
  return kind === "deposit"
    ? { subject: `Your ${name}: deposit received`,
        text: `${hi}\n\nThanks, your ${dollars(amount)} deposit is in and your place in the batch is kept. ` +
          `I'll email you for the rest right before I order the parts. Until then you can cancel from your reservation page and the deposit comes straight back.\n\nJustice\nOcean Live LLC` }
    : { subject: `Your ${name}: paid in full`,
        text: `${hi}\n\nThanks, your ${dollars(amount)} payment is in: your ${name} is paid in full. ` +
          (warranty ? `It includes the ${dollars(warranty)} add-on for 3 years of hardware and support: if a part fails in normal use, I repair or replace it, from delivery, or until Ocean Live LLC closes, if that's sooner. ` : "") +
          `Once the batch is paid I order the parts, and you can follow each step of the build on your reservation page.\n\nJustice\nOcean Live LLC` };
}

/** A payment that came in after a cancellation (late_refunds). tries: how often Stripe refused to give it back. */
interface Late { pi: string; reservation: number; amount: number; tries: number }

/** Gives back a payment that came in after a cancellation, and counts it once. null: another run is doing that right now, or has
 * done it, and tells the admin. again: it isn't known whether it worked. */
async function giveBack(env: Env, l: Late, now: number): Promise<{ ok: true } | { ok: false; error: string; again: boolean } | null> {
  const x = await stripe.refund(env, l.pi, null, `late-${l.reservation}-${l.pi}`, l.tries);
  if (x.ok || x.code === "charge_already_refunded") {
    // counted (for the cancellation it came after) and closed together, by whichever run gets there first
    const [, closed] = await env.DB.batch([
      env.DB.prepare(`UPDATE preorders SET refunded_cents = refunded_cents + ?2, pay_state = '' WHERE id = ?1 AND status = 'cancelled'
        AND EXISTS (SELECT 1 FROM late_refunds WHERE pi = ?3 AND refunded_at IS NULL AND at >= preorders.cancelled_at)`).bind(l.reservation, l.amount, l.pi),
      env.DB.prepare("UPDATE late_refunds SET refunded_at = ?2 WHERE pi = ?1 AND refunded_at IS NULL").bind(l.pi, now),
    ]);
    return closed.meta?.changes ? { ok: true } : null;
  }
  if (x.code === IN_USE) return null;
  if (!x.unreachable) await env.DB.prepare("UPDATE late_refunds SET tries = tries + 1 WHERE pi = ?1").bind(l.pi).run();
  return { ok: false, error: x.error, again: !!x.unreachable };
}

/**
 * What a Checkout page's outcome means for its reservation: paid, clearing (a bank payment) or failed.
 * Used by the webhook and by the check when someone comes back from Stripe; safe to run twice.
 */
async function applySession(env: Env, ctx: ExecutionContext, type: string, s: Record<string, any>, now: number): Promise<void> {
  const meta = (s.metadata ?? {}) as Record<string, string>;
  const kind = meta.kind === "balance" ? "balance" : meta.kind === "deposit" ? "deposit" : null;
  const r = kind ? await byId(env.DB, Number(meta.reservation)) : null;
  const pi = typeof s.payment_intent === "string" ? s.payment_intent : null;
  const admin = (subject: string, text: string) =>
    ctx.waitUntil(sendEmail(env, { label: "Driftwood pre-order", to: env.ADMIN_EMAIL, subject, text })
      .then((x) => { if (!x.ok) console.error("stripe notice not sent", x.error); }));

  // Stripe keeps answering "paid" for an old page, also after the payment was refunded: a payment whose reservation
  // has started over since, or that was given back after a cancellation, never counts again
  const spent = pi ? (await env.DB.prepare(`SELECT why FROM spent_payments WHERE pi = ?1
      UNION ALL SELECT CASE WHEN refunded_at IS NULL THEN 'late' ELSE 'used' END FROM late_refunds WHERE pi = ?1`).bind(pi).all<{ why: string }>()).results.map((x) => x.why) : [];
  if (spent.includes("used")) return;
  // nor does one that came after a cancellation and isn't recorded as given back yet: it may have been, by hand in Stripe
  if (spent.includes("late") && r && r.status !== "cancelled") {
    if ((await bump(env.DB, `late-note:${pi}`, 30 * DAY, now)) === 1) {
      admin(`${PRODUCTS[r.product]?.name ?? r.product}: a payment from before ${r.email} reserved again`,
        `${dollars(Number(s.amount_total ?? 0))} (${pi}) arrived after they cancelled. They have reserved again since, and it doesn't count for the new reservation: if it hasn't been refunded yet, refund it in Stripe.`);
    }
    return;
  }
  // a bank payment that bounced: a late or repeated event about it changes nothing (only money that did arrive does)
  const bounced = () => env.DB.prepare("INSERT OR IGNORE INTO spent_payments (pi, reservation, why, at) VALUES (?1, ?2, 'failed', ?3)").bind(pi, r?.id ?? 0, now);
  if (spent.includes("failed") && s.payment_status !== "paid" && type !== "checkout.session.async_payment_succeeded") return;

  if (!r && kind && pi && (type === "checkout.session.async_payment_succeeded" || (type === "checkout.session.completed" && s.payment_status === "paid"))) {
    admin("A payment for a reservation that isn't there", `${dollars(Number(s.amount_total ?? 0))} for a ${kind} arrived, but reservation ${meta.reservation} was deleted. Refund it in Stripe (${pi}).`);
  }
  if (r && kind) {
    const p = PRODUCTS[r.product];
    const who = r.name ? `${r.name} (${r.email})` : r.email;
    const amount = Number(s.amount_total ?? 0);
    const settled = type === "checkout.session.async_payment_succeeded" ||
      (type === "checkout.session.completed" && s.payment_status === "paid");

    // already recorded: this payment marked the reservation paid (only matching the stored payment isn't enough:
    // a bank payment is stored while it clears, and may clear after a cancellation)
    const seen = !!pi && (r as unknown as Record<string, unknown>)[PI_COL[kind]] === pi &&
      (kind === "deposit" ? r.paid_at : r.balance_paid_at) !== null;
    if (type === "checkout.session.completed" && s.payment_status !== "paid") {
      // a bank payment: accepted, clearing for a few days
      if (r.status === AWAITING[kind]) {
        await env.DB.prepare(`UPDATE preorders SET pay_state = 'processing', ${PI_COL[kind]} = ?2 WHERE id = ?1`).bind(r.id, pi).run();
      }
    } else if (settled && seen && r.status !== AWAITING[kind]) {
      // already recorded (by the check when they came back from Stripe, or an earlier event)
    } else if (settled) {
      if (amount !== Number(meta.amount)) {
        admin(`${p?.name ?? r.product}: payment amount doesn't match`, `Stripe says ${who} paid ${dollars(amount)} for the ${kind}, but ${dollars(Number(meta.amount))} was asked. Check it in Stripe (${pi}).`);
      }
      // the 3-year add-on, when it was on the page (balance only, and only if it can still be added)
      const warranty = kind === "balance" && meta.warranty === "1" && canAddWarranty(r) ? Math.max(0, Number(meta.warranty_cents) || 0) : 0;
      const done = await env.DB.prepare(`UPDATE preorders SET ${PAID_SET[kind]}, ${PI_COL[kind]} = ?3, pay_state = ''${warranty ? ", warranty_cents = ?5" : ""} WHERE id = ?1 AND status = ?4`)
        .bind(...[r.id, now, pi, AWAITING[kind], ...(warranty ? [warranty] : [])]).run();
      if ((done.meta?.changes ?? 0) > 0) {
        ctx.waitUntil(sendEmail(env, { label: "Driftwood pre-order", to: r.email, ...receivedEmail(kind, p, r, amount, warranty) })
          .then((x) => { if (!x.ok) console.error("receipt not sent", x.error); }));
        admin(`${p?.name ?? r.product}: ${who} paid the ${kind}`, `${dollars(amount)} through Stripe (${pi})${warranty ? `, including the ${dollars(warranty)} 3-year warranty add-on` : ""}.`);
      } else if (r.status === "cancelled" && pi) {
        // they cancelled while a bank payment was clearing (or paid on a page left open): give it straight back,
        // once (the webhook and their return from Stripe both get here)
        // (a claim without refunded_at is one an earlier run didn't finish: carried on with here or by the daily job)
        await env.DB.prepare("INSERT OR IGNORE INTO late_refunds (pi, reservation, amount, at) VALUES (?1, ?2, ?3, ?4)")
          .bind(pi, r.id, amount, now).run();
        const claim = await env.DB.prepare("SELECT pi, reservation, amount, tries FROM late_refunds WHERE pi = ?1").bind(pi).first<Late>();
        const back = await giveBack(env, claim ?? { pi, reservation: r.id, amount, tries: 0 }, now);
        if (!back) return;
        admin(`${p?.name ?? r.product}: payment from ${who} after they cancelled`,
          back.ok ? `${dollars(amount)} arrived after the cancellation and was refunded automatically.`
          : back.again ? `${dollars(amount)} arrived after the cancellation. Stripe gave no clear answer to the refund (${back.error}): it's tried again every day, and you get an email when it's done (${pi}).`
          : `${dollars(amount)} arrived after the cancellation. The automatic refund failed (${back.error}): refund it in Stripe (${pi}). Until then it's tried again every day.`);
      } else {
        admin(`${p?.name ?? r.product}: unexpected payment from ${who}`, `${dollars(amount)} for the ${kind} arrived while the reservation is "${r.status}". Check it in Stripe (${pi}).`);
      }
    } else if (type === "checkout.session.async_payment_failed" &&
      !(r.status === AWAITING[kind] && [pi, null].includes((r as unknown as Record<string, string | null>)[PI_COL[kind]]))) {
      // paid another way meanwhile, cancelled, or not the payment this reservation is waiting for: nothing to ask
      // (none stored is the one it waits for: the event that it was on its way can come after this one)
      if (pi) {
        await env.DB.batch([bounced(), env.DB.prepare(`UPDATE preorders SET ${PI_COL[kind]} = NULL WHERE id = ?1 AND ${PI_COL[kind]} = ?2 AND ${PAID_COL[kind]} IS NULL`).bind(r.id, pi)]);
      }
      admin(`${p?.name ?? r.product}: bank payment from ${who} failed`, `The ${kind} (${dollars(amount)}, ${pi}) bounced while the reservation is "${r.status}". Nothing was asked of them.`);
    } else if (type === "checkout.session.async_payment_failed") {
      // the bank payment bounced: they can try again from their page (a fresh link, as with every email)
      const token = randomToken();
      // nothing was paid with it, so it isn't this reservation's payment any more
      await env.DB.batch([
        env.DB.prepare(`UPDATE preorders SET pay_state = 'failed', ${PI_COL[kind]} = NULL, ${newLink("?2")} WHERE id = ?1`).bind(r.id, await sha256(token)),
        ...(pi ? [bounced()] : []),
      ]);
      const hi = r.name ? `Hi ${r.name},` : "Hi,";
      ctx.waitUntil(sendEmail(env, { label: "Driftwood pre-order", to: r.email,
        subject: `Your ${p?.name ?? r.product}: the bank payment didn't go through`,
        text: `${hi}\n\nYour bank didn't complete the ${dollars(amount)} payment for your ${p?.name ?? r.product} ${kind}, so nothing was taken. ` +
          `Please try again from your reservation page, with another account or a card:\n\n${link(env, token)}\n\nJustice\nOcean Live LLC`,
      }).then((x) => { if (!x.ok) console.error("failed-payment email not sent", x.error); }));
      admin(`${p?.name ?? r.product}: bank payment from ${who} failed`, `The ${kind} (${dollars(amount)}) bounced; they've been asked to pay again.`);
    }
  }
}

/** POST /api/stripe/webhook: Stripe's events about the Checkout pages made by pay() and by the parts shop. */
export async function webhook(env: Env, ctx: ExecutionContext, req: Request, now: number): Promise<Response> {
  const body = await readText(req, 256 * 1024);
  if (body === null) return json({ error: "Too big." }, 413);
  if (!(await stripe.verifyWebhook(env.STRIPE_WEBHOOK_SECRET ?? "", req.headers.get("Stripe-Signature"), body, now))) {
    return json({ error: "Bad signature." }, 400);
  }
  let event: { id?: string; type?: string; data?: { object?: Record<string, any> } };
  try {
    event = JSON.parse(body);
  } catch {
    return json({ error: "Bad JSON." }, 400);
  }
  const id = String(event.id ?? "");
  if (!id) return json({ error: "No event id." }, 400);
  if (await env.DB.prepare("SELECT 1 FROM stripe_events WHERE id = ?1").bind(id).first()) return json({ ok: true, duplicate: true });

  const object = event.data?.object ?? {};
  // parts shop orders (shop.ts) carry metadata.kind "shop"; everything else is a reservation's payment
  if (object.metadata?.kind === "shop") await shop.applySession(env, ctx, String(event.type ?? ""), object, now);
  else await applySession(env, ctx, String(event.type ?? ""), object, now);
  await env.DB.prepare("INSERT OR IGNORE INTO stripe_events (id, at) VALUES (?1, ?2)").bind(id, now).run();
  return json({ ok: true });
}

/**
 * POST /api/admin/preorders/refund { id, amount? }: gives money back through Stripe, from the balance
 * payment first, then the deposit. Without an amount: everything not refunded yet.
 */
export async function refundAdmin(env: Env, body: Record<string, unknown>): Promise<Response> {
  if (!stripe.stripeOn(env)) return json({ error: "Stripe isn't set up: refund in the payment provider." }, 503);
  const r = await byId(env.DB, Number(body.id));
  if (!r) return json({ error: "No such reservation." }, 404);
  const dep = r.deposit_pi && r.paid_at !== null ? r.deposit_cents : 0;
  // the balance payment: the rest of the price, plus the 3-year add-on when it was bought with it
  const bal = r.balance_pi && r.balance_paid_at !== null ? r.price_cents - r.deposit_cents + (r.warranty_cents ?? 0) : 0;
  const done = r.refunded_cents ?? 0;
  const left = dep + bal - done;
  if (left <= 0) return json({ error: "Nothing paid through Stripe is left to refund." }, 409);
  const want = body.amount === undefined || body.amount === null || body.amount === "" ? left : Math.round(Number(body.amount));
  if (!Number.isInteger(want) || want <= 0 || want > left) return json({ error: `Refund between $0.01 and ${dollars(left)}.` }, 400);
  // balance first: what's been refunded so far came out of it first too
  const balLeft = Math.max(0, bal - done);
  const parts: [string, number][] = [];
  if (balLeft > 0) parts.push([r.balance_pi!, Math.min(want, balLeft)]);
  if (want > balLeft) parts.push([r.deposit_pi!, want - balLeft]);
  let given = 0;
  // the admin does it from here on: nothing is refunded by itself after this (refund_due)
  const record = (refused: boolean) => env.DB.prepare("UPDATE preorders SET refunded_cents = refunded_cents + ?2, refund_due = CASE WHEN ?2 > 0 THEN 0 ELSE refund_due END, refund_tries = refund_tries + ?3 WHERE id = ?1")
    .bind(r.id, given, refused ? 1 : 0).run();
  for (const [pi, amount] of parts) {
    const x = await stripe.refund(env, pi, amount, `admin-${r.id}-${done + given}-${amount}`, r.refund_tries);
    if (!x.ok) {
      await record(!x.unreachable);
      return json({ error: x.unreachable
        ? `${given ? `Refunded ${dollars(given)}. ` : ""}Stripe gave no clear answer about ${dollars(amount)} (${x.error}), so it may have been refunded all the same. Look at the payment in Stripe before you press Refund again.`
        : `Refunded ${dollars(given)}, then Stripe said: ${x.error}` }, 502);
    }
    given += amount;
  }
  await record(false);
  return json({ ok: true, refunded: given, total: done + given });
}

/** GET /api/admin/preorders/signature?id=: the drawn signature, as a PNG. */
export async function signatureImage(env: Env, url: URL): Promise<Response> {
  const r = await env.DB.prepare("SELECT sig_png FROM preorders WHERE id = ?1").bind(Number(url.searchParams.get("id")))
    .first<{ sig_png: ArrayBuffer | number[] | null }>();
  if (!r?.sig_png) return json({ error: "No signature." }, 404);
  // D1 hands BLOBs back as an array of numbers
  return new Response(new Uint8Array(r.sig_png as ArrayLike<number>), { headers: plainHeaders({ "Content-Type": "image/png", "Content-Security-Policy": "default-src 'none'" }) });
}

/** Daily: unconfirmed reservations older than a week are deleted, and cancelled ones nothing was ever paid on after
 * CANCELLED_DAYS (their signature with them); cancellations that weren't finished are, and payments that came in after a
 * cancellation and aren't given back yet are tried again (one the admin refunded in Stripe meanwhile is recorded). */
export async function cleanup(env: Env, now: number): Promise<void> {
  await env.DB.batch([
    env.DB.prepare("DELETE FROM preorders WHERE status = 'unconfirmed' AND created_at < ?1").bind(now - UNCONFIRMED_DAYS * DAY),
    env.DB.prepare(`DELETE FROM preorders WHERE status = 'cancelled' AND cancelled_at < ?1 AND ${NEVER_PAID}`).bind(now - CANCELLED_DAYS * DAY),
    env.DB.prepare("DELETE FROM stripe_events WHERE at < ?1").bind(now - EVENT_DAYS * DAY),
  ]);
  const { results } = await env.DB.prepare(`SELECT ${COLS} FROM preorders WHERE status = 'cancelled' AND (refund_due > 0 OR cancel_from != '') AND cancelled_at < ?1 LIMIT 50`)
    .bind(now - 10 * 60 * 1000).all<Row>();
  for (const r of results) await finishCancel(env, r);
  if (!stripe.stripeOn(env)) return;
  // not once they reserved again or the admin marked it paid: then the admin decides
  const { results: late } = await env.DB.prepare(`SELECT l.pi, l.reservation, l.amount, l.tries, p.product, p.email FROM late_refunds l JOIN preorders p ON p.id = l.reservation
      WHERE l.refunded_at IS NULL AND l.at < ?1 AND l.at > ?2 AND p.status = 'cancelled' AND l.at >= p.cancelled_at LIMIT 20`)
    .bind(now - 10 * 60 * 1000, now - 90 * DAY).all<Late & { product: string; email: string }>();
  for (const l of late) {
    if (!(await giveBack(env, l, now))?.ok) continue;
    const x = await sendEmail(env, { label: "Driftwood pre-order", to: env.ADMIN_EMAIL,
      subject: `${PRODUCTS[l.product]?.name ?? l.product}: payment from ${l.email} after they cancelled is refunded`,
      text: `The ${dollars(l.amount)} that arrived after the cancellation (${l.pi}) is refunded now: nothing left to do.` });
    if (!x.ok) console.error("late refund notice not sent", x.error);
  }
}
