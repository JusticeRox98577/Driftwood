/**
 * Emails go out through the mail Worker (mail/, ocean-live-mail) over a service binding, so this
 * Worker needs no Resend key. They're sent from MAIL_FROM, a mailbox there, and a copy of each is
 * kept in that mailbox's Sent folder in webmail.
 */
import { type Env, num } from "./env";
import { bumpCapped, sha256 } from "./util";

const HOUR = 60 * 60 * 1000;
const DAY = 24 * HOUR;
/** How long to wait for the mail service: longer than it waits for Resend (15 s, mail/src/send.ts), so its own answer counts. */
const TIMEOUT_MS = 20_000;
/** Emails strangers can cause to one address in a day (reservations, status links). */
const PUBLIC_PER_ADDRESS = 5;

export interface Email {
  to: string;
  subject: string;
  /** Plain text, paragraphs separated by blank lines. Links are written out in full; a link alone on
   * its own line becomes a button in the branded HTML version the mail service adds. */
  text: string;
  /** The small tag at the top right of the branded email, e.g. "Driftwood beta". */
  label?: string;
}

/** maybeSent: nobody knows whether it went out, so it may still arrive. */
export type Sent = { ok: true } | { ok: false; error: string; maybeSent?: true };

/** Whether the link in an email has to work: it went out, or may have. */
export const mayArrive = (s: Sent): boolean => s.ok || s.maybeSent === true;

export async function sendEmail(env: Env, email: Email): Promise<Sent> {
  if (!env.MAIL) return { ok: false, error: "Email isn't set up: the MAIL service binding is missing." };
  let timer: ReturnType<typeof setTimeout> | null = null;
  let timedOut = false;
  try {
    const late = new Promise<never>((_, reject) => {
      timer = setTimeout(() => {
        timedOut = true;
        reject(new Error("no answer in time"));
      }, TIMEOUT_MS);
    });
    const r = await Promise.race([env.MAIL.send({ from: env.MAIL_FROM, ...email }), late]);
    if (r.ok) return { ok: true };
    return { ok: false, error: r.error || "The mail service didn't send it.", ...(r.maybeSent ? { maybeSent: true as const } : {}) };
  } catch (e) {
    console.error("mail service error", e instanceof Error ? e.message : e);
    if (timedOut) return { ok: false, error: "No answer from the mail service, so it may have been sent.", maybeSent: true };
    return { ok: false, error: "Couldn't reach the mail service. Nothing was sent; try again." };
  } finally {
    clearTimeout(timer);
  }
}

/**
 * Whether one more email caused by a public form may go out (and counts it): a few per address per day, and a cap
 * per hour and per day for all of them together. The mail Worker allows 30 an hour per mailbox and 150 a day
 * (mail/wrangler.jsonc); staying below that keeps room for the owner's sign-in links and for payment emails.
 * `to` null: an email to the owner about a form, which only counts towards the totals.
 */
export async function publicMail(env: Env, to: string | null, now: number): Promise<"ok" | "address" | "busy"> {
  const all = [
    { key: "public-mail:h", windowMs: HOUR, cap: num(env.PUBLIC_MAIL_PER_HOUR, 15) },
    { key: "public-mail:d", windowMs: DAY, cap: num(env.PUBLIC_MAIL_PER_DAY, 90) },
  ];
  const own = to ? [{ key: `public-mail:a:${await sha256(`hardware:${to}`)}`, windowMs: DAY, cap: PUBLIC_PER_ADDRESS }] : [];
  const over = await bumpCapped(env.DB, [...own, ...all], now);
  return over < 0 ? "ok" : over < own.length ? "address" : "busy";
}
