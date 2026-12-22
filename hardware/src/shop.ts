/**
 * The parts shop (/parts): spare cables and small parts for Fisker Ocean installs, paid on a Stripe
 * Checkout page, shipped from the US.
 *
 *   GET  /api/shop                   { open, shipping, freeFrom, items: [{ sku, name, description, price, max,
 *                                    orderable, note, guide, inStock, left }] }  left: exact only up to 10;
 *                                    price null: not set yet ("Price coming soon"), never orderable
 *   POST /api/shop/checkout          { items: [{ sku, qty }] } -> { url, order }  a Stripe Checkout page
 *   GET  /api/shop/order             ?id=&session=  the order, once Stripe has been asked how the payment
 *                                    went (only with the order's own Checkout page id)
 *   POST /api/stripe/webhook         sessions with metadata.kind "shop" come here (preorders.webhook)
 *
 * Admin (signed in):
 *   GET  /api/admin/shop             stock per SKU and the orders, newest first
 *   POST /api/admin/shop/stock       { sku, qty }
 *   POST /api/admin/shop/ship        { id, tracking? }  marks a paid order shipped and emails the buyer
 *
 * Prices live here only: the page sends SKUs and quantities, never amounts. Stock is in D1 (shop_stock);
 * a SKU without a row has none, so nothing sells until the admin sets stock in /admin. Stock is taken
 * when the payment arrives, not when the Checkout page is made; if two people buy the last one at once,
 * the order is kept and the admin email says which part ran short. No sales tax is collected.
 */
import type { Env } from "./env";
import { sendEmail } from "./mail";
import * as stripe from "./stripe";
import { bump, json } from "./util";

export interface Item {
  sku: string;
  name: string;
  /** One line, on the card and on Stripe's page. */
  description: string;
  /** US cents; null while the price isn't set (shown as "Price coming soon", never orderable). */
  price: number | null;
  /** Most of this item in one order. */
  max: number;
  /** false: shown with `note`, never sold. */
  orderable: boolean;
  note?: string;
  /** A link shown on the card, e.g. the do-it-yourself guide. */
  guide?: { href: string; text: string };
}

// EDIT: the parts, their prices (US cents) and the most per order. Keep a SKU once orders use it.
export const CATALOG: Item[] = [
  { sku: "hsd-z-05", name: "HSD video cable, Z-code, 0.5 m", description: "Replacement HSD video cable with Z-code connectors, 0.5 m long.", price: 3900, max: 4, orderable: true },
  { sku: "hsd-coupler", name: "HSD screen bypass coupler", description: "Z-code coupler: plugs the car's screen cable straight back into the ICC path.", price: 2900, max: 4, orderable: true },
  { sku: "lead-power", name: "Driftwood power lead", description: "Micro-Fit 2x3, wired 1:1, 30 cm.", price: 1900, max: 4, orderable: true },
  { sku: "lead-can", name: "Driftwood CAN lead", description: "JST GH 11-pin, wired 1:1, 20 cm, twisted pair.", price: 1500, max: 4, orderable: true },
  { sku: "lead-wake", name: "Video card wake lead", description: "JST GH 4-pin, wired 1:1, 50 cm.", price: 1200, max: 4, orderable: true },
  { sku: "fuse-5a-5", name: "5 A mini blade fuses", description: "Pack of 5.", price: 600, max: 4, orderable: true },
  {
    sku: "install-kit", name: "Driftwood Harbor install kit",
    description: "ICC connector board, power and CAN leads, wake leads and a fuse.",
    price: 9900, max: 1, orderable: false, note: "Coming soon: after it's been tested in a car",
  },
  {
    sku: "shell-key", name: "Driftwood Shell install key",
    description: "A ready-made USB key that installs Driftwood on the Ocean's center screen. Nothing to download or build.",
    price: 999, max: 2, orderable: true,
    guide: { href: "https://oceanlive.org/driftwood-shell", text: "Or make your own with the free Driftwood Shell guide" },
  },
];

// EDIT: shipping (US only): one flat rate, free from FREE_FROM up (US cents, before shipping).
export const SHIPPING = 700;
export const FREE_FROM = 7500;

const BY_SKU = new Map(CATALOG.map((i) => [i.sku, i]));
const LABEL = "Ocean Live parts";
const dollars = (cents: number) => `$${(cents / 100).toFixed(cents % 100 ? 2 : 0)}`;
const site = (env: Env) => env.PREORDER_URL || env.SITE_URL;

export const shippingFor = (subtotal: number) => (subtotal >= FREE_FROM ? 0 : SHIPPING);

interface Line { sku: string; name: string; qty: number; price: number }

interface Order {
  id: number;
  created_at: number;
  email: string;
  name: string;
  items: string;
  subtotal_cents: number;
  shipping_cents: number;
  total_cents: number;
  stripe_session: string | null;
  payment_intent: string | null;
  status: "pending" | "paid" | "shipped" | "cancelled";
  shipping_address: string | null;
  tracking: string;
  paid_at: number | null;
  shipped_at: number | null;
  stock_note: string;
  /** which emails about the payment went out: RECEIPT | NOTICE */
  notified: number;
}
const RECEIPT = 1, NOTICE = 2;
const DAY = 24 * 60 * 60 * 1000;

async function stock(db: D1Database): Promise<Map<string, number>> {
  const { results } = await db.prepare("SELECT sku, qty FROM shop_stock").all<{ sku: string; qty: number }>();
  return new Map(results.map((r) => [r.sku, r.qty]));
}

/** GET /api/shop: the catalog, and whether each part is in stock (exact counts only when 10 or fewer are left). */
export async function catalog(env: Env): Promise<Response> {
  const have = await stock(env.DB);
  return json({
    open: stripe.stripeOn(env),
    shipping: SHIPPING,
    freeFrom: FREE_FROM,
    items: CATALOG.map((i) => {
      const n = i.orderable ? (have.get(i.sku) ?? 0) : 0;
      return {
        sku: i.sku, name: i.name, description: i.description, price: i.price, max: i.max,
        orderable: i.orderable && i.price !== null, note: i.note ?? null, guide: i.guide ?? null,
        inStock: n > 0, left: n > 10 ? null : n,
      };
    }),
  });
}

/**
 * The cart as the page sent it, checked against the catalog and the stock: known SKU, orderable,
 * quantity 1..max, enough in stock. The same SKU twice counts as one line.
 */
export async function checkCart(db: D1Database, raw: unknown): Promise<{ ok: true; lines: Line[]; subtotal: number } | { ok: false; error: string; status: number }> {
  if (!Array.isArray(raw) || !raw.length) return { ok: false, error: "Your cart is empty.", status: 400 };
  if (raw.length > CATALOG.length * 2) return { ok: false, error: "That cart doesn't look right. Reload the page and try again.", status: 400 };
  const want = new Map<string, number>();
  for (const x of raw) {
    const sku = String((x as Record<string, unknown>)?.sku ?? "");
    const qty = Number((x as Record<string, unknown>)?.qty);
    const item = BY_SKU.get(sku);
    if (!item) return { ok: false, error: "One of those parts isn't sold here. Reload the page and try again.", status: 400 };
    if (!item.orderable || item.price === null) return { ok: false, error: `${item.name} can't be ordered yet.`, status: 400 };
    if (!Number.isInteger(qty) || qty < 1) return { ok: false, error: `Choose how many ${item.name} you want.`, status: 400 };
    want.set(sku, (want.get(sku) ?? 0) + qty);
  }
  const have = await stock(db);
  const lines: Line[] = [];
  for (const [sku, qty] of want) {
    const item = BY_SKU.get(sku)!;
    if (qty > item.max) return { ok: false, error: `You can order up to ${item.max} of the ${item.name} at a time.`, status: 400 };
    const left = have.get(sku) ?? 0;
    if (left < 1) return { ok: false, error: `${item.name} is out of stock.`, status: 409 };
    if (qty > left) return { ok: false, error: `Only ${left} of the ${item.name} left. Lower the number and try again.`, status: 409 };
    lines.push({ sku, name: item.name, qty, price: item.price ?? 0 });
  }
  return { ok: true, lines, subtotal: lines.reduce((a, l) => a + l.qty * l.price, 0) };
}

/** POST /api/shop/checkout { items }: a pending order, then a Stripe Checkout page for it. */
export async function checkout(env: Env, body: Record<string, unknown>, now: number): Promise<Response> {
  if (!stripe.stripeOn(env)) return json({ error: "Online checkout isn't open yet. Please check back soon, or write to support@oceanlive.org." }, 503);
  const cart = await checkCart(env.DB, body.items);
  if (!cart.ok) return json({ error: cart.error }, cart.status);
  const shipping = shippingFor(cart.subtotal);
  const total = cart.subtotal + shipping;
  const row = await env.DB.prepare(
    `INSERT INTO shop_orders (created_at, items, subtotal_cents, shipping_cents, total_cents, status)
     VALUES (?1, ?2, ?3, ?4, ?5, 'pending') RETURNING id`,
  ).bind(now, JSON.stringify(cart.lines), cart.subtotal, shipping, total).first<{ id: number }>();
  const id = row!.id;
  const metadata = { kind: "shop", order: String(id) };
  const s = await stripe.checkoutWith(env, {
    mode: "payment",
    payment_method_types: ["card"],
    line_items: cart.lines.map((l) => {
      const item = BY_SKU.get(l.sku)!;
      return { quantity: l.qty, price_data: { currency: "usd", unit_amount: l.price, product_data: { name: item.name, description: item.description } } };
    }),
    shipping_address_collection: { allowed_countries: ["US"] },
    shipping_options: [{
      shipping_rate_data: {
        type: "fixed_amount",
        display_name: shipping ? "Standard shipping (US)" : "Free shipping (US)",
        fixed_amount: { amount: shipping, currency: "usd" },
      },
    }],
    payment_intent_data: { description: `Ocean Live parts order ${id}`, metadata },
    metadata,
    success_url: `${site(env)}/parts?order=${id}&session={CHECKOUT_SESSION_ID}`,
    cancel_url: `${site(env)}/parts?order=${id}&cancelled=1`,
    // made when they press Checkout, so a short life is enough (Stripe's shortest is 30 minutes)
    expires_at: Math.floor(now / 1000) + 60 * 60,
  }, `shop-${id}`);
  if (!s.ok) {
    await env.DB.prepare("DELETE FROM shop_orders WHERE id = ?1 AND status = 'pending'").bind(id).run();
    return json({ error: s.status === 503 ? s.error : "Couldn't start the checkout. Please try again in a minute." }, 502);
  }
  await env.DB.prepare("UPDATE shop_orders SET stripe_session = ?2 WHERE id = ?1").bind(id, String(s.data.id ?? "")).run();
  return json({ url: s.data.url, order: id });
}

/** Stripe's shipping details: `collected_information.shipping_details` (newer API versions) or `shipping_details`. */
function shippingOf(s: Record<string, any>): { name: string; address: Record<string, string> } | null {
  const d = s.collected_information?.shipping_details ?? s.shipping_details ?? null;
  if (!d || typeof d !== "object") return null;
  return { name: String(d.name ?? ""), address: (d.address ?? {}) as Record<string, string> };
}

export function addressLines(a: Record<string, string> | null | undefined): string[] {
  if (!a) return [];
  return [a.line1, a.line2, [a.city, a.state, a.postal_code].filter(Boolean).join(" "), a.country && a.country !== "US" ? a.country : ""]
    .map((x) => String(x ?? "").trim()).filter(Boolean);
}

const itemLines = (lines: Line[]) => lines.map((l) => `  ${l.qty} x ${l.name} (${l.sku}): ${dollars(l.qty * l.price)}`).join("\n");

// EDIT: the emails about a parts order.
function receiptEmail(o: Order, lines: Line[], name: string, address: string[]): { subject: string; text: string } {
  const hi = name ? `Hi ${name.split(" ")[0]},` : "Hi,";
  return {
    subject: `Your Ocean Live parts order ${o.id}`,
    text: `${hi}\n\nThanks for your order. Here's what you bought:\n\n${itemLines(lines)}\n\n` +
      `Subtotal: ${dollars(o.subtotal_cents)}\nShipping: ${o.shipping_cents ? dollars(o.shipping_cents) : "free"}\nTotal paid: ${dollars(o.total_cents)}\n\n` +
      `It ships to:\n${[name, ...address].filter(Boolean).join("\n")}\n\n` +
      `I'll email you again when it's on its way. Questions: just reply, or write to support@oceanlive.org.\n\nJustice\nOcean Live LLC`,
  };
}

function shippedEmail(o: Order, lines: Line[], tracking: string): { subject: string; text: string } {
  const hi = o.name ? `Hi ${o.name.split(" ")[0]},` : "Hi,";
  return {
    subject: `Your Ocean Live parts order ${o.id} has shipped`,
    text: `${hi}\n\nYour parts are on their way:\n\n${itemLines(lines)}\n\n` +
      (tracking ? `Tracking: ${tracking}\n\n` : "") +
      `Questions: just reply, or write to support@oceanlive.org.\n\nJustice\nOcean Live LLC`,
  };
}

/**
 * What a Checkout page's outcome means for its order: paid, or expired (a pending order is cancelled). Used by the
 * webhook, by the check when the buyer comes back and by the daily job; safe to run twice.
 */
export async function applySession(env: Env, ctx: ExecutionContext, type: string, s: Record<string, any>, now: number): Promise<void> {
  const id = await settle(env, type, s, now);
  if (id) ctx.waitUntil(notify(env, id, now));
}

/** The database part of applySession: the order's id when it is paid (now or already), so notify() can follow. */
async function settle(env: Env, type: string, s: Record<string, any>, now: number): Promise<number | null> {
  const meta = (s.metadata ?? {}) as Record<string, string>;
  if (meta.kind !== "shop") return null;
  const o = await env.DB.prepare("SELECT * FROM shop_orders WHERE id = ?1").bind(Number(meta.order)).first<Order>();
  if (!o) return null;
  // only the order's own Checkout page counts
  if (o.stripe_session && s.id && s.id !== o.stripe_session) return null;

  if (type === "checkout.session.expired") {
    await env.DB.prepare("UPDATE shop_orders SET status = 'cancelled' WHERE id = ?1 AND status = 'pending'").bind(o.id).run();
    return null;
  }
  const paid = type === "checkout.session.async_payment_succeeded" || (type === "checkout.session.completed" && s.payment_status === "paid");
  if (!paid) return null;
  if (o.status === "paid") return o.id; // recorded already; an email about it may be missing
  if (o.status === "shipped") return null;
  if (o.status === "cancelled" && o.payment_intent) return null; // paid and given back (cleanup)

  const ship = shippingOf(s);
  const email = String(s.customer_details?.email ?? s.customer_email ?? "");
  const name = ship?.name || String(s.customer_details?.name ?? "");
  const pi = typeof s.payment_intent === "string" ? s.payment_intent : null;

  // the parts come out of stock, never below 0, and any that ran short are noted
  const lines = JSON.parse(o.items) as Line[];
  const have = await stock(env.DB);
  const short = lines.filter((l) => (have.get(l.sku) ?? 0) < l.qty)
    .map((l) => `${l.name} (${l.sku}): ordered ${l.qty}, had ${have.get(l.sku) ?? 0}`);
  const amount = Number(s.amount_total ?? o.total_cents);
  const notes = short.length ? [`Stock ran short: ${short.join("; ")}`] : [];
  // Stripe took the money, so the order counts, whatever happened to it here in the meantime
  if (o.status === "cancelled") notes.push("This order was cancelled here before Stripe reported the payment.");
  if (amount !== o.total_cents) notes.push(`Stripe says ${dollars(amount)} was paid, but the order comes to ${dollars(o.total_cents)}.`);
  // one transaction: the stock goes down exactly when the order turns paid, and only once
  await env.DB.batch([
    ...lines.map((l) => env.DB.prepare(
      `UPDATE shop_stock SET qty = MAX(qty - ?2, 0)
       WHERE sku = ?1 AND EXISTS (SELECT 1 FROM shop_orders WHERE id = ?3 AND status IN ('pending', 'cancelled'))`,
    ).bind(l.sku, l.qty, o.id)),
    env.DB.prepare(
      `UPDATE shop_orders SET status = 'paid', paid_at = ?2, payment_intent = ?3, email = ?4, name = ?5, shipping_address = ?6, stock_note = ?7
       WHERE id = ?1 AND status IN ('pending', 'cancelled')`,
    ).bind(o.id, now, pi, email, name, ship ? JSON.stringify(ship.address) : null, notes.join(" ")),
  ]);
  return o.id;
}

/**
 * The emails about a paid order: the buyer's receipt and the admin's notice. Which ones went out is kept on the order,
 * so whatever comes next (a repeated webhook, the daily job) sends only what is missing.
 */
async function notify(env: Env, id: number, now: number): Promise<void> {
  const claim = `shop-notice:${id}`; // one at a time: the webhook and the buyer's own page often arrive together
  if ((await bump(env.DB, claim, 10 * 60 * 1000, now)) > 1) return;
  const o = await env.DB.prepare("SELECT * FROM shop_orders WHERE id = ?1").bind(id).first<Order>();
  if (!o || o.status !== "paid" || !o.paid_at) return;
  const lines = JSON.parse(o.items) as Line[];
  const address = o.shipping_address ? addressLines(JSON.parse(o.shipping_address)) : [];
  const send = async (bit: number, to: string, m: { subject: string; text: string }) => {
    if (o.notified & bit) return;
    const r = to ? await sendEmail(env, { label: LABEL, to, ...m }) : { ok: true as const };
    // one that only may have gone out is sent again: a second copy is better than an order nobody hears about
    if (r.ok) await env.DB.prepare("UPDATE shop_orders SET notified = notified | ?2 WHERE id = ?1").bind(id, bit).run();
    else console.error(`parts order ${id}: email not sent`, r.error);
  };
  await send(NOTICE, env.ADMIN_EMAIL, {
    subject: `New parts order ${id}${o.stock_note.startsWith("Stock ran short") ? " (stock ran short)" : ""}: ${dollars(o.total_cents)}`,
    text: `${o.name || "(no name)"} <${o.email || "no email"}> paid through Stripe (${o.payment_intent ?? "no payment id"}). The order comes to ${dollars(o.total_cents)}.\n\n` +
      `${itemLines(lines)}\n\nShipping: ${o.shipping_cents ? dollars(o.shipping_cents) : "free"}\n\n` +
      `Ship to:\n${[o.name, ...address].filter(Boolean).join("\n") || "(no address from Stripe: check the payment)"}\n\n` +
      (o.stock_note ? `Check this: ${o.stock_note}\n\n` : "") +
      `Mark it shipped from the Parts shop section of ${env.SITE_URL}/admin.`,
  });
  await send(RECEIPT, o.email, receiptEmail(o, lines, o.name, address));
  await env.DB.prepare("DELETE FROM counters WHERE key = ?1").bind(claim).run();
}

const STATUS_LINE: Record<Order["status"], string> = {
  pending: "Waiting for the payment to go through.",
  paid: "Paid, thanks. Your parts will ship soon, and you'll get an email when they do.",
  shipped: "Shipped. It's on its way.",
  cancelled: "This checkout was cancelled. Nothing was charged.",
};

/**
 * An old checkout Stripe says was paid may have been refunded there by hand since: then it's no order to ship any more,
 * and is recorded as cancelled with its payment. True when it was, or when Stripe didn't say (ask again later).
 */
async function givenBack(env: Env, o: Order, s: Record<string, any>, now: number): Promise<boolean> {
  if (now - o.created_at < 2 * DAY || s.payment_status !== "paid" || typeof s.payment_intent !== "string") return false;
  const back = await stripe.refundedInFull(env, s.payment_intent);
  if (back) {
    await env.DB.prepare("UPDATE shop_orders SET status = 'cancelled', payment_intent = ?2, stock_note = 'Paid, and refunded in full in Stripe.' WHERE id = ?1 AND status IN ('pending', 'cancelled')")
      .bind(o.id, s.payment_intent).run();
  }
  return back !== false;
}

/**
 * GET /api/shop/order?id=&session=: the buyer back from Stripe. Only with the order's own Checkout page
 * id; Stripe is asked how the payment went first, so the page is right even before the webhook.
 */
export async function order(env: Env, ctx: ExecutionContext, url: URL, now: number): Promise<Response> {
  const id = Number(url.searchParams.get("id"));
  const session = String(url.searchParams.get("session") ?? "");
  const notFound = () => json({ error: "That order wasn't found. If you paid, your receipt email has the details." }, 404);
  if (!Number.isInteger(id) || id < 1 || !/^cs_(test|live)_[A-Za-z0-9]+$/.test(session)) return notFound();
  let o = await env.DB.prepare("SELECT * FROM shop_orders WHERE id = ?1").bind(id).first<Order>();
  if (!o || !o.stripe_session || o.stripe_session !== session) return notFound();
  if ((o.status === "pending" || o.status === "cancelled") && stripe.stripeOn(env)) {
    const s = await stripe.session(env, session);
    if (s.ok && s.data.metadata?.kind === "shop" && String(s.data.metadata?.order) === String(id)) {
      if (s.data.status === "complete") {
        if (!(await givenBack(env, o, s.data, now))) await applySession(env, ctx, "checkout.session.completed", { ...s.data, id: session }, now);
      } else if (s.data.status === "expired") await applySession(env, ctx, "checkout.session.expired", { ...s.data, id: session }, now);
      o = (await env.DB.prepare("SELECT * FROM shop_orders WHERE id = ?1").bind(id).first<Order>()) ?? o;
    }
  }
  return json({
    id: o.id, status: o.status, line: o.status === "cancelled" && o.payment_intent ? "This order was refunded." : STATUS_LINE[o.status],
    items: JSON.parse(o.items) as Line[],
    subtotal: o.subtotal_cents, shipping: o.shipping_cents, total: o.total_cents,
    tracking: o.status === "shipped" ? o.tracking : "", shippedAt: o.shipped_at,
  });
}

// ---- admin --------------------------------------------------------------------------------------

/** GET /api/admin/shop */
export async function adminList(env: Env): Promise<Response> {
  const have = await stock(env.DB);
  // every order that still has to be shipped, however old, and the newest 300 of the rest
  const { results } = await env.DB.prepare(
    "SELECT * FROM shop_orders WHERE status = 'paid' OR id IN (SELECT id FROM shop_orders ORDER BY id DESC LIMIT 300) ORDER BY id DESC",
  ).all<Order>();
  return json({
    stripe: stripe.stripeOn(env),
    items: CATALOG.map((i) => ({ sku: i.sku, name: i.name, price: i.price, max: i.max, orderable: i.orderable, stock: have.get(i.sku) ?? 0 })),
    orders: results.map((o) => ({
      id: o.id, createdAt: o.created_at, status: o.status, email: o.email, name: o.name,
      items: JSON.parse(o.items) as Line[], subtotal: o.subtotal_cents, shipping: o.shipping_cents, total: o.total_cents,
      address: o.shipping_address ? addressLines(JSON.parse(o.shipping_address)) : [],
      paymentIntent: o.payment_intent, tracking: o.tracking, paidAt: o.paid_at, shippedAt: o.shipped_at, stockNote: o.stock_note,
    })),
  });
}

/** POST /api/admin/shop/stock { sku, qty } */
export async function setStock(env: Env, body: Record<string, unknown>): Promise<Response> {
  const sku = String(body.sku ?? "");
  if (!BY_SKU.has(sku)) return json({ error: "No such part." }, 400);
  const qty = Number(body.qty);
  if (!Number.isInteger(qty) || qty < 0 || qty > 100000) return json({ error: "Stock is a whole number, 0 or more." }, 400);
  await env.DB.prepare("INSERT INTO shop_stock (sku, qty) VALUES (?1, ?2) ON CONFLICT(sku) DO UPDATE SET qty = excluded.qty").bind(sku, qty).run();
  return json({ ok: true, sku, qty });
}

/** POST /api/admin/shop/ship { id, tracking? }: a paid order is on its way; the buyer gets an email. */
export async function ship(env: Env, body: Record<string, unknown>, now: number): Promise<Response> {
  const id = Number(body.id);
  const tracking = String(body.tracking ?? "").replace(/\s+/g, " ").trim().slice(0, 300);
  const o = await env.DB.prepare("SELECT * FROM shop_orders WHERE id = ?1").bind(id).first<Order>();
  if (!o) return json({ error: "No such order." }, 404);
  if (o.status !== "paid") return json({ error: o.status === "shipped" ? "That order is already marked shipped." : "Only a paid order can be shipped." }, 409);
  await env.DB.prepare("UPDATE shop_orders SET status = 'shipped', tracking = ?2, shipped_at = ?3 WHERE id = ?1 AND status = 'paid'").bind(id, tracking, now).run();
  const r = o.email ? await sendEmail(env, { label: LABEL, to: o.email, ...shippedEmail(o, JSON.parse(o.items) as Line[], tracking) }) : { ok: false as const, error: "no email on the order" };
  if (!r.ok) console.error("shipped email not sent", r.error);
  return json({ ok: true, emailed: r.ok });
}

/**
 * Daily: a checkout left pending for two days (its event never came) is settled the way Stripe says it went, emails
 * about paid orders that didn't go out are tried again for a few days, and checkouts nobody paid go after 30 days.
 */
export async function cleanup(env: Env, now: number): Promise<void> {
  const { results: pending } = await env.DB.prepare(
    "SELECT * FROM shop_orders WHERE status = 'pending' AND created_at < ?1 ORDER BY id LIMIT 100",
  ).bind(now - 2 * DAY).all<Order>();
  for (const o of pending) {
    if (o.stripe_session) {
      if (!stripe.stripeOn(env)) break; // nobody to ask: they wait
      const s = await stripe.session(env, o.stripe_session);
      if (s.ok && s.data.status === "complete") {
        if (await givenBack(env, o, s.data, now)) continue; // no answer: tomorrow again
        const id = await settle(env, "checkout.session.completed", { ...s.data, id: o.stripe_session }, now);
        if (id) await notify(env, id, now);
        continue;
      }
      // still open (they end after an hour), or no answer from Stripe: tomorrow again. One it doesn't know is over.
      if (s.ok ? s.data.status !== "expired" : s.status !== 404) continue;
    }
    await env.DB.prepare("UPDATE shop_orders SET status = 'cancelled' WHERE id = ?1 AND status = 'pending'").bind(o.id).run();
  }
  const { results: silent } = await env.DB.prepare(
    "SELECT id FROM shop_orders WHERE status = 'paid' AND notified != ?1 AND paid_at > ?2 LIMIT 50",
  ).bind(RECEIPT | NOTICE, now - 4 * DAY).all<{ id: number }>();
  for (const o of silent) await notify(env, o.id, now);
  await env.DB.prepare("DELETE FROM shop_orders WHERE status = 'cancelled' AND payment_intent IS NULL AND created_at < ?1").bind(now - 30 * DAY).run();
}
