/**
 * Ocean Live accounts: sign in with Apple, Google or a 6-digit email code.
 *
 * The Worker checks the sign-in itself (Apple and Google identity tokens are verified against
 * their published keys; email codes are sent through Resend) and then issues its own random
 * session token. Only a SHA-256 hash of each token is stored. No passwords exist anywhere.
 *
 * The apps keep the token and send it as "Authorization: Bearer <token>". The web account page at
 * account.oceanlive.org never sees it: the Worker keeps it in a host-only, HttpOnly session cookie
 * (see WEB_COOKIE) and only accepts changes that come from that page's own origin.
 *
 * Tables: see migrations/0002_accounts.sql.
 */

import { badgesOf, balanceOf } from "./balance";
import { countAll, countWithin, periods, settleCounters, type Add } from "./counters";
import { emailLang, signInEmail } from "./email";
import { cut, failure, readObject } from "./http";
import { deleteAccountKnowledge, linkDeviceKnowledge, linkQuestionKnowledge } from "./knowledge";
import { deleteAccountRoadmap } from "./roadmap";

export interface AuthEnv {
  LOG_DB?: D1Database;
  /** The hardware Worker's `Trips` entrypoint: trips sent to the car are stored there, not here. */
  TRIPS?: { forget(accountId: string): Promise<unknown> };
  ASK_KV: KVNamespace;
  IP_SALT?: string;
  /** Comma-separated: the iPhone app's bundle ID(s) Apple identity tokens are issued for. */
  APPLE_AUDIENCES?: string;
  /** Google OAuth "Web application" client ID; Android signs in with it. */
  GOOGLE_WEB_CLIENT_ID?: string;
  /** Google OAuth "iOS" client ID; the iPhone app signs in with it. */
  GOOGLE_IOS_CLIENT_ID?: string;
  RESEND_API_KEY?: string;
  /** Sender for code emails, e.g. "Ocean Live <login@yourdomain.com>". */
  EMAIL_FROM?: string;
  /** Tests only: replaces fetch() for calls to Resend. */
  RESEND_FETCH?: typeof fetch;
  /** Sign-in codes emailed per UTC day, over everyone (their share of Resend's daily quota). Default 60. */
  SIGNIN_EMAILS_DAILY?: string;
  /**
   * Store review sign-in. With both set, a code requested for exactly REVIEW_EMAIL isn't emailed: the
   * pending code is REVIEW_CODE (a secret, 6 digits), so app reviewers can sign in. Either unset: that
   * address is like any other. The account of REVIEW_EMAIL never gets rewards or a balance.
   */
  REVIEW_EMAIL?: string;
  REVIEW_CODE?: string;
  /** Tests only: replaces fetch() for Apple's and Google's signing keys (nothing is cached then). */
  JWKS_FETCH?: typeof fetch;
  /** Free "Any questions?" questions per install per day; the web account page states it under the balance. Default 10. */
  DEVICE_DAILY_LIMIT?: string;
}

export interface Account {
  id: string;
  email: string | null;
  name: string | null;
  created: string;
}

const DAY = 86_400_000;
const SESSION_DAYS = 365;
/** Web sessions are shorter: the page is used now and then, sometimes on a shared computer. */
const WEB_SESSION_DAYS = 30;
/** Sent by the map gateway's trip planner sign-in: web rules (never create an account, web-length session). */
export const NO_CREATE_HEADER = "X-Ocean-No-Create";
const CODE_MINUTES = 10;
const CODE_ATTEMPTS = 5;
/**
 * Tries at one code, over everyone, that don't come from the device that asked for it (see emailVerify). More than
 * CODE_ATTEMPTS, so a stranger can't use up an owner's code; few enough that guessing one of a million codes is hopeless.
 */
export const CODE_STRANGER_ATTEMPTS = 50;
/**
 * Wrong guesses at the review address in a day (UTC), over all its code requests, before REVIEW_CODE stops
 * working for the rest of that day. A day, not months: the address is public, so anyone can trip the lock.
 * One network can only make REVIEW_NETWORK_FAILS of them.
 */
export const REVIEW_FAILS = 20;
export const REVIEW_NETWORK_FAILS = 5;
/**
 * Codes asked for per address and hour, per network and hour, and per network and day (an IPv6 /48 counts as one, too).
 * A day's worth is less than SIGNIN_EMAILS_DAILY, so one network can't use up everyone's.
 */
const CODES_PER_ADDRESS = 5;
const CODES_PER_NETWORK_HOUR = 20;
const CODES_PER_NETWORK_DAY = 40;
const CODES_PER_SITE_DAY = 40;
const DEFAULT_EMAILS_DAILY = 60;
/** Wrong codes, and Apple or Google sign-ins, per network and hour. */
const WRONG_CODES_PER_NETWORK = 30;
const TOKENS_PER_NETWORK = 60;
/** How long Resend, Apple and Google get to answer. */
const PROVIDER_TIMEOUT_MS = 10_000;
const MAX_NAME = 60;

/** The web account page. Its session cookie is only read on this host. */
export const WEB_HOST = "account.oceanlive.org";
export const WEB_ORIGIN = `https://${WEB_HOST}`;
/** "__Host-": Secure, Path=/ and no Domain, so the browser keeps it to account.oceanlive.org alone. */
export const WEB_COOKIE = "__Host-olaccount";

/**
 * Handles /auth/* and /account. Returns null for other paths.
 *
 * `web` is true for requests to account.oceanlive.org: the session comes from the cookie instead of a
 * bearer token, sign-ins set the cookie instead of returning the token, and anything other than GET
 * must carry that page's Origin (the CSRF guard; SameSite=Strict is the second one).
 */
export async function handleAuth(request: Request, env: AuthEnv, path: string, web = false): Promise<Response | null> {
  if (path !== "/account" && !path.startsWith("/auth/")) return null;
  if (web && request.method !== "GET" && request.method !== "HEAD" && request.headers.get("Origin") !== WEB_ORIGIN) {
    return json({ error: "origin" }, 403);
  }
  if (!env.LOG_DB) return json({ error: "accounts_unavailable" }, 503);
  const db = env.LOG_DB;
  // Android's HttpURLConnection can't send PATCH, so it sends POST with this header.
  const method = request.method === "POST" && request.headers.get("X-HTTP-Method-Override") === "PATCH" ? "PATCH" : request.method;
  const token = web ? cookieToken(request) : bearer(request);
  try {
    if (path === "/auth/config" && method === "GET") return json(web ? webConfig(env) : config(env));
    if (path === "/account") {
      const account = await sessionAccount(request, env, token);
      if (!account) return web && token ? clearCookie(json({ error: "signin_required" }, 401)) : json({ error: "signin_required" }, 401);
      // The web cookie is sent again on each use, so it lasts WEB_SESSION_DAYS from last use like the session row.
      const keep = (res: Response) => (web && token ? setCookie(res, token) : res);
      if (method === "GET") return keep(json(await accountInfo(db, account)));
      if (method === "PATCH") {
        const body = await readObject(request);
        const name = cleanName(body.name);
        await db.prepare("UPDATE accounts SET name = ? WHERE id = ?").bind(name, account.id).run();
        return keep(json(await accountInfo(db, { ...account, name })));
      }
      if (method === "DELETE") {
        await deleteAccount(env, account.id);
        return web ? clearCookie(json({ ok: true })) : json({ ok: true });
      }
      return json({ error: "method" }, 405);
    }
    if (method !== "POST") return json({ error: "method" }, 405);
    // Ends every session of the account, this one included: a lost phone or a shared computer is signed out too.
    if (path === "/auth/signout-all") {
      const account = await sessionAccount(request, env, token);
      if (!account) return web && token ? clearCookie(json({ error: "signin_required" }, 401)) : json({ error: "signin_required" }, 401);
      await db.prepare("DELETE FROM sessions WHERE account_id = ?").bind(account.id).run();
      return web ? clearCookie(json({ ok: true })) : json({ ok: true });
    }
    const body = await readObject(request);
    // The web page has no install whose questions could be linked.
    const device = !web && typeof body.device === "string" && /^[A-Za-z0-9-]{8,64}$/.test(body.device) ? body.device : null;
    // App sign-ins return the token; web sign-ins put it in the cookie and return only the account.
    // The web page never creates accounts (they are made in the apps): an unknown sign-in gets no_account,
    // so nobody signs in to a new empty account and deletes that one thinking it was theirs.
    const done = (s: { token: string; account: unknown } | null) =>
      !s ? json({ error: "no_account" }, 404) : web ? setCookie(json({ account: s.account }), s.token) : json(s);
    // Another Ocean Live page signing in through this server (the trip planner, via the map gateway) asks for the web
    // rules with this header: no new accounts and web-length sessions. It only ever takes rights away, so anyone may send it.
    const webRules = web || request.headers.get(NO_CREATE_HEADER) === "1";
    const days = webRules ? WEB_SESSION_DAYS : SESSION_DAYS;
    const create = !webRules;
    switch (path) {
      case "/auth/apple": {
        // Apple on the web needs a Services ID this server doesn't have.
        if (web) return json({ error: "method_unavailable" }, 503);
        const aud = list(env.APPLE_AUDIENCES);
        if (aud.length === 0) return json({ error: "method_unavailable" }, 503);
        if (!(await countToken(request, env))) return json({ error: "rate_limited" }, 429);
        const claims = await verifyJwt(String(body.identityToken ?? ""), APPLE_KEYS, ["https://appleid.apple.com"], aud, env.JWKS_FETCH);
        if (!claims || !(await nonceMatches(claims, body.nonce))) return json({ error: "invalid_token" }, 401);
        const verified = claims.email_verified === true || claims.email_verified === "true";
        return done(await signIn(env, "apple", String(claims.sub), verified ? str(claims.email) : null, cleanName(body.name), device, days, create));
      }
      case "/auth/google": {
        // The web page signs in with the web client ID only.
        const aud = web ? list(env.GOOGLE_WEB_CLIENT_ID) : googleAudiences(env);
        if (aud.length === 0) return json({ error: "method_unavailable" }, 503);
        if (!(await countToken(request, env))) return json({ error: "rate_limited" }, 429);
        const claims = await verifyJwt(String(body.idToken ?? ""), GOOGLE_KEYS, GOOGLE_ISSUERS, aud, env.JWKS_FETCH);
        if (!claims || !(await nonceMatches(claims, body.nonce))) return json({ error: "invalid_token" }, 401);
        const email = googleEmail(claims);
        // Google hasn't shown that this person still has the address (googleEmail): it never opens the account that
        // has it, and never makes one either (an email code would then make a second one). They sign in with an email
        // code instead. An account already made with this Google sign-in still opens.
        const unproven = email ? null : str(claims.email)?.trim().toLowerCase();
        if (unproven && !(await accountOf(db, "google", String(claims.sub), null))) {
          return json({ error: "email_code_required" }, 409);
        }
        return done(await signIn(env, "google", String(claims.sub), email, cleanName(claims.name), device, days, create));
      }
      case "/auth/email/start":
        return await emailStart(request, env, body.email);
      case "/auth/email/verify": {
        const r = await emailVerify(request, env, body, device, days, create);
        return r instanceof Response ? r : done(r);
      }
      case "/auth/signout": {
        if (token) await db.prepare("DELETE FROM sessions WHERE token_hash = ?").bind(await sha256Hex(token)).run();
        return web ? clearCookie(json({ ok: true })) : json({ ok: true });
      }
    }
    return json({ error: "not_found" }, 404);
  } catch (e) {
    // Apple's or Google's key server couldn't be reached: a retry may work, the request was fine.
    if (e instanceof Error && e.message === "jwks") return json({ error: "provider_unavailable" }, 502);
    // The request was wrong (400), or the database or something else here failed (503: the apps say "try again").
    return failure(e, path);
  }
}

/** Counts one Apple or Google sign-in try of this network (each can make this server fetch keys and check a signature). */
async function countToken(request: Request, env: AuthEnv): Promise<boolean> {
  const { hour, hourEnds } = periods(Date.now());
  return countWithin(env.LOG_DB!, [{ key: `e:sg:${await networkHash(env, clientNetwork(request))}:${hour}`, n: 1, expires: hourEnds, limit: TOKENS_PER_NETWORK }]);
}

/**
 * The address of a Google token when Google itself proves it: a Gmail address, or one of the Google Workspace that signed
 * the person in (`hd`). For any other address "email_verified" only means it was checked once, when the Google account
 * was made; the mailbox can have a new owner since, so it isn't used to find or label an account.
 * https://developers.google.com/identity/gsi/web/guides/verify-google-id-token
 */
export function googleEmail(claims: Record<string, unknown>): string | null {
  if (claims.email_verified !== true && claims.email_verified !== "true") return null;
  const email = str(claims.email)?.trim().toLowerCase();
  if (!email) return null;
  const domain = email.slice(email.lastIndexOf("@") + 1);
  const hd = str(claims.hd)?.trim().toLowerCase();
  return domain === "gmail.com" || domain === "googlemail.com" || (!!hd && hd === domain) ? email : null;
}

/**
 * When the app sent the nonce it asked Apple or Google to put in the token, the token must carry it:
 * either as sent (Google) or as its SHA-256 hex (Apple's usual pattern, where the app passes
 * sha256(nonce) to Apple). Without one (older app builds) there is nothing to compare.
 */
export async function nonceMatches(claims: Record<string, unknown>, sent: unknown): Promise<boolean> {
  if (sent === undefined || sent === null || sent === "") return true;
  if (typeof sent !== "string" || sent.length > 200) return false;
  const inToken = claims.nonce;
  if (typeof inToken !== "string") return false;
  return inToken === sent || inToken === (await sha256Hex(sent));
}

/** Which sign-in methods this server has been set up for, so the apps only show those. */
function config(env: AuthEnv) {
  return {
    apple: list(env.APPLE_AUDIENCES).length > 0,
    // Any Google client ID set. Each app also needs its own ID below: Android uses the web one,
    // the iPhone the iOS one, and hides Google when its ID is missing.
    google: googleAudiences(env).length > 0,
    email: !!env.RESEND_API_KEY && !!env.EMAIL_FROM,
    googleWebClientId: env.GOOGLE_WEB_CLIENT_ID?.trim() || null,
    googleIosClientId: env.GOOGLE_IOS_CLIENT_ID?.trim() || null,
  };
}

/** What the web page can offer: email codes and, with a web client ID, Google. Never Apple. */
function webConfig(env: AuthEnv) {
  const id = env.GOOGLE_WEB_CLIENT_ID?.trim() || null;
  const free = parseInt(env.DEVICE_DAILY_LIMIT ?? "", 10);
  return {
    apple: false,
    google: !!id,
    email: !!env.RESEND_API_KEY && !!env.EMAIL_FROM,
    googleWebClientId: id,
    // For the line under the balance: paid questions start after this many free ones a day.
    freeDailyQuestions: Number.isFinite(free) && free >= 0 ? free : 10,
  };
}

/** The account of the account page's session cookie (account.oceanlive.org only), or null. */
export async function webSessionAccount(request: Request, env: AuthEnv): Promise<Account | null> {
  return sessionAccount(request, env, cookieToken(request));
}

/**
 * The signed-in account for a session token, or null. Without `token`, the request's
 * "Authorization: Bearer <token>" is used (the apps).
 */
export async function sessionAccount(request: Request, env: AuthEnv, token: string | null = bearer(request)): Promise<Account | null> {
  if (!token || !env.LOG_DB) return null;
  const hash = await sha256Hex(token);
  const row = await env.LOG_DB.prepare(
    "SELECT a.id, a.email, a.name, a.created, s.expires, s.last_used FROM sessions s JOIN accounts a ON a.id = s.account_id WHERE s.token_hash = ?",
  ).bind(hash).first<{ id: string; email: string | null; name: string | null; created: string; expires: string; last_used: string }>();
  if (!row) return null;
  const now = Date.now();
  if (Date.parse(row.expires) < now) {
    await env.LOG_DB.prepare("DELETE FROM sessions WHERE token_hash = ?").bind(hash).run();
    return null;
  }
  // Rolling expiry, written at most once a day. A session keeps the length it started with
  // (expires - last_used): a year for the apps, WEB_SESSION_DAYS for the web page.
  if (now - Date.parse(row.last_used) > DAY) {
    const iso = new Date(now).toISOString();
    const life = Math.min(SESSION_DAYS * DAY, Math.max(DAY, Date.parse(row.expires) - Date.parse(row.last_used)));
    try {
      await env.LOG_DB.batch([
        env.LOG_DB.prepare("UPDATE sessions SET last_used = ?, expires = ? WHERE token_hash = ?").bind(iso, new Date(now + life).toISOString(), hash),
        env.LOG_DB.prepare("UPDATE accounts SET last_seen = ? WHERE id = ?").bind(iso, row.id),
      ]);
    } catch {
      // Only bookkeeping: the session is good, and the next request writes it.
    }
  }
  return { id: row.id, email: row.email, name: row.name, created: row.created };
}

/** The account of this identity, else the account that has this (proven) address, else null. */
async function accountOf(db: D1Database, provider: string, subject: string, mail: string | null): Promise<string | null> {
  const known = await db.prepare("SELECT account_id FROM identities WHERE provider = ? AND subject = ?").bind(provider, subject).first<{ account_id: string }>();
  if (known) return known.account_id;
  if (!mail) return null;
  return (await db.prepare("SELECT id FROM accounts WHERE email = ? ORDER BY created, id LIMIT 1").bind(mail).first<{ id: string }>())?.id ?? null;
}

/**
 * Finds or creates the account for a verified identity, links this install's past questions and starts a session.
 * With `create` false (the web page), an identity with no account gets null and nothing is written. `used` runs in the
 * same transaction as the new session (the email code that was used is deleted there, so a failure doesn't cost the
 * owner their code).
 */
async function signIn(
  env: AuthEnv,
  provider: string,
  subject: string,
  email: string | null,
  name: string | null,
  device: string | null,
  days = SESSION_DAYS,
  create = true,
  used: D1PreparedStatement[] = [],
) {
  const db = env.LOG_DB!;
  const now = new Date().toISOString();
  const mail = email?.trim().toLowerCase() || null;
  let accountId = await accountOf(db, provider, subject, mail);
  if (!accountId && !create) return null;
  if (!accountId) {
    // Two sign-ins at the same moment (a double tap, or two phones) must not make two accounts: the account is only
    // made while the identity and the address are still free, and then looked up again.
    const id = crypto.randomUUID();
    await db.batch([
      db
        .prepare(
          "INSERT INTO accounts (id, email, name, created, last_seen) SELECT ?, ?, ?, ?, ? " +
            "WHERE NOT EXISTS (SELECT 1 FROM identities WHERE provider = ? AND subject = ?) AND NOT EXISTS (SELECT 1 FROM accounts WHERE email = ?)",
        )
        .bind(id, mail, name, now, now, provider, subject, mail),
      db
        .prepare("INSERT OR IGNORE INTO identities (provider, subject, account_id, created) SELECT ?, ?, ?, ? WHERE EXISTS (SELECT 1 FROM accounts WHERE id = ?)")
        .bind(provider, subject, id, now, id),
    ]);
    accountId = await accountOf(db, provider, subject, mail);
    if (!accountId) throw new Error("account");
  }

  const bytes = crypto.getRandomValues(new Uint8Array(32));
  const token = base64url(bytes);
  await db.batch([
    // Fill in an email or name the account didn't have yet; never overwrite a name the owner chose.
    db.prepare("UPDATE accounts SET email = COALESCE(email, ?), name = COALESCE(name, ?), last_seen = ? WHERE id = ?").bind(mail, name, now, accountId),
    db.prepare("INSERT OR IGNORE INTO identities (provider, subject, account_id, created) VALUES (?, ?, ?, ?)").bind(provider, subject, accountId, now),
    ...(device
      ? [
          db.prepare("UPDATE questions SET account_id = ? WHERE device = ? AND account_id IS NULL").bind(accountId, device),
          ...linkDeviceKnowledge(db, accountId, device),
        ]
      : []),
    db.prepare("INSERT INTO sessions (token_hash, account_id, created, last_used, expires) VALUES (?, ?, ?, ?, ?)")
      .bind(await sha256Hex(token), accountId, now, now, new Date(Date.now() + days * DAY).toISOString()),
    ...used,
  ]);
  const account = await db.prepare("SELECT id, email, name, created FROM accounts WHERE id = ?").bind(accountId).first<Account>();
  if (!account) throw new Error("account");
  return { token, account: await accountInfo(db, account) };
}

async function accountInfo(db: D1Database, a: Account) {
  const ids = await db.prepare("SELECT provider FROM identities WHERE account_id = ? ORDER BY created").bind(a.id).all<{ provider: string }>();
  // A balance that can't be read is left out rather than shown as 0: the iPhone app keeps the one it has, the Android
  // app shows none until the next refresh.
  const [balanceCents, badges] = await Promise.all([balanceOf(db, a.id).catch(() => undefined), badgesOf(db, a.id)]);
  return { id: a.id, email: a.email, name: a.name, created: a.created, providers: ids.results.map((r) => r.provider), balanceCents, badges };
}

/**
 * Removes the account, its sign-ins, sessions, pending email codes, logged questions and their reports, balance, ledger, badges,
 * pending and rejected knowledge suggestions, app feedback, roadmap votes, Nova driver profile and any hand-set question limit. Only the hashed references of store rewards it claimed stay (reward_claims),
 * so the same store purchase can't be claimed again.
 *
 * The trips it sent to a car are on the hardware Worker: that one is asked to drop them. If it can't be reached the
 * account still goes, and the trips go within their 30 days (hardware/src/trip.ts KEEP_MS).
 */
async function deleteAccount(env: AuthEnv, id: string) {
  const db = env.LOG_DB!;
  // Its counters: "Any questions?" (index.ts), suggestions (knowledge.ts), votes (roadmap.ts), reports (reports.ts),
  // reward claims (rewards.ts), the copilot's questions, rounds and cost (copilot.ts copilotCounterKeys), speech to text
  // (stt.ts sttCounterKeys), speech (tts.ts ttsCounterKeys), Nova profile saves (profiles.ts profileCounterKeys) and
  // smart place searches (places.ts; under the account's ID until December 2026, under its hash since).
  const counters = [...["k", "g", "v", "rep", "rw", "q", "r", "m", "s", "t", "tc", "n", "p"].map((p) => `${p}:a:${id}:`), `p:a:${await placesAccount(env, id)}:`];
  await db.batch([
    // First, while the account and identity rows still exist: pending codes for every address of the account
    // (codes are keyed by the lower-cased address).
    db.prepare(
      "DELETE FROM email_codes WHERE email IN (" +
        "SELECT lower(email) FROM accounts WHERE id = ? AND email IS NOT NULL " +
        "UNION SELECT lower(subject) FROM identities WHERE account_id = ? AND provider = 'email')",
    ).bind(id, id),
    // Its pending and rejected knowledge suggestions and its app feedback, also those sent before the owner signed in,
    // with a question that is the account's now; approved notes stay, unlinked (knowledge.ts). Its roadmap votes, and
    // the link from a roadmap item to its feedback (before the feedback goes).
    ...linkQuestionKnowledge(db, id),
    ...deleteAccountRoadmap(db, id),
    ...deleteAccountKnowledge(db, id),
    // Reports go with their question, and the account's own reports on other questions with it.
    db.prepare("DELETE FROM reports WHERE account_id = ? OR question_id IN (SELECT id FROM questions WHERE account_id = ?)").bind(id, id),
    db.prepare("DELETE FROM questions WHERE account_id = ?").bind(id),
    // Nova's copilot log (copilot.ts).
    db.prepare("DELETE FROM copilot_log WHERE account_id = ?").bind(id),
    ...counters.map((prefix) => db.prepare("DELETE FROM copilot_counters WHERE key >= ? AND key < ?").bind(prefix, `${prefix}~`)),
    // Its Nova driver profile (profiles.ts).
    db.prepare("DELETE FROM nova_profiles WHERE account_id = ?").bind(id),
    db.prepare("DELETE FROM ledger WHERE account_id = ?").bind(id),
    db.prepare("DELETE FROM balances WHERE account_id = ?").bind(id),
    db.prepare("DELETE FROM badges WHERE account_id = ?").bind(id),
    // What admins did to this account (balance and badge changes) goes with it.
    db.prepare("DELETE FROM admin_log WHERE account_id = ?").bind(id),
    db.prepare("DELETE FROM sessions WHERE account_id = ?").bind(id),
    db.prepare("DELETE FROM identities WHERE account_id = ?").bind(id),
    db.prepare("DELETE FROM accounts WHERE id = ?").bind(id),
  ]);
  // The account is gone: a hand-set question limit that can't be deleted now is only a number under a random ID.
  await env.ASK_KV.delete(`limit:${id}`).catch(() => undefined);
  await env.TRIPS?.forget(id).catch((e) => console.error("trips of a deleted account not removed", e instanceof Error ? e.message : ""));
}

// ── Email codes ─────────────────────────────────────────────────

export const EMAIL = /^[^\s@]{1,64}@[^\s@]{1,190}\.[^\s@]{2,24}$/;

/** The networks a request counts for: its own (ipNetwork) and, for IPv6, the /48 around it, which one customer can have. */
function networksOf(request: Request): { net: string; site: string } {
  const net = clientNetwork(request);
  const m = /^([0-9a-f]+:[0-9a-f]+:[0-9a-f]+):[0-9a-f]+::\/64$/.exec(net);
  return { net, site: m ? `${m[1]}::/48` : net };
}

const networkHash = async (env: AuthEnv, network: string) => (await sha256Hex(`${env.IP_SALT ?? ""}|${network}`)).slice(0, 24);

/**
 * Emails a code. The answer holds a random `request` ID: whoever sends it back with the code (emailVerify) is the
 * device that asked for it. The code is stored only once Resend has taken the email, so a failed one doesn't replace
 * a code the owner already has.
 */
async function emailStart(request: Request, env: AuthEnv, raw: unknown): Promise<Response> {
  if (!env.RESEND_API_KEY || !env.EMAIL_FROM) return json({ error: "method_unavailable" }, 503);
  const email = typeof raw === "string" ? raw.trim().toLowerCase() : "";
  if (!EMAIL.test(email)) return json({ error: "bad_email" }, 400);
  const db = env.LOG_DB!;

  // The store reviewers' address: the fixed review code instead of an email (same expiry and tries,
  // plus a lock after REVIEW_FAILS wrong guesses in all, in emailVerify).
  const review = reviewCode(env, email);

  // Per network first: these stay counted whatever happens next.
  const { day, dayEnds, hour, hourEnds } = periods(Date.now());
  const { net, site } = networksOf(request);
  const netHash = await networkHash(env, net);
  const network = await countWithin(db, [
    { key: `e:ip:${netHash}:${hour}`, n: 1, expires: hourEnds, limit: CODES_PER_NETWORK_HOUR },
    { key: `e:ip:${netHash}:${day}`, n: 1, expires: dayEnds, limit: CODES_PER_NETWORK_DAY },
    { key: `e:site:${await networkHash(env, site)}:${day}`, n: 1, expires: dayEnds, limit: CODES_PER_SITE_DAY },
  ]);
  if (!network) return json({ error: "rate_limited" }, 429);

  const n = crypto.getRandomValues(new Uint32Array(1))[0] % 1_000_000;
  const code = review ?? String(n).padStart(6, "0");
  const id = base64url(crypto.getRandomValues(new Uint8Array(16)));
  const store = async () => {
    const expires = new Date(Date.now() + CODE_MINUTES * 60_000).toISOString();
    await db.prepare("INSERT OR REPLACE INTO email_codes (email, code_hash, expires, attempts, request_hash, strangers) VALUES (?, ?, ?, 0, ?, 0)")
      .bind(email, await codeHash(env, email, code), expires, await sha256Hex(id)).run();
    return json({ ok: true, request: id });
  };
  // Nothing is sent for the review address, so there is no address limit either: a stranger could use it up.
  if (review) return store();

  // Per address, and over everyone (Resend's daily quota is shared with the webmail). Given back when nothing was sent.
  const sent: (Add & { limit: number })[] = [
    { key: `e:to:${(await sha256Hex(`${env.IP_SALT ?? ""}|${email}`)).slice(0, 24)}:${hour}`, n: 1, expires: hourEnds, limit: CODES_PER_ADDRESS },
    { key: `e:all:${day}`, n: 1, expires: dayEnds, limit: emailsDaily(env) },
  ];
  const giveBack = () => settleCounters(db, sent.map((c) => ({ ...c, n: -1 })));
  const [toAddress, today] = await countAll(db, sent);
  if (toAddress > sent[0].limit) {
    await giveBack();
    return json({ error: "rate_limited" }, 429);
  }
  if (today > sent[1].limit) {
    if (today === sent[1].limit + 1) console.warn(`sign-in emails: the day's ${sent[1].limit} (SIGNIN_EMAILS_DAILY) are used up`);
    await giveBack();
    return json({ error: "email_failed", reason: "daily_limit" }, 503);
  }

  const mail = signInEmail(emailLang(request.headers.get("Accept-Language") ?? ""), code, CODE_MINUTES);
  let ok = false;
  try {
    const res = await (env.RESEND_FETCH ?? fetch)("https://api.resend.com/emails", {
      method: "POST",
      headers: { Authorization: `Bearer ${env.RESEND_API_KEY}`, "Content-Type": "application/json" },
      body: JSON.stringify({ from: env.EMAIL_FROM, to: [email], subject: mail.subject, text: mail.text, html: mail.html }),
      signal: AbortSignal.timeout(PROVIDER_TIMEOUT_MS),
    });
    ok = res.ok;
    if (!ok) console.error(JSON.stringify({ event: "signin_email_failed", status: res.status }));
    await res.body?.cancel().catch(() => undefined);
  } catch {
    console.error(JSON.stringify({ event: "signin_email_failed", status: 0 }));
  }
  if (!ok) {
    await giveBack();
    return json({ error: "email_failed" }, 502);
  }
  return store();
}

function emailsDaily(env: AuthEnv): number {
  const n = parseInt(env.SIGNIN_EMAILS_DAILY ?? "", 10);
  return Number.isFinite(n) && n >= 0 ? n : DEFAULT_EMAILS_DAILY;
}

/**
 * Checks a code. Every try is counted in one statement before the code is compared, so tries at the same moment can't
 * share a count. The device that asked for the code (it sends back the `request` ID) has CODE_ATTEMPTS tries of its
 * own, which nobody else can use up. Tries without that ID (every app build of December 2026, or a stranger) are
 * counted per network, CODE_ATTEMPTS each, and CODE_STRANGER_ATTEMPTS over all: for those apps a stranger with one
 * connection can't use up the owner's tries, one with many networks still can. A network here is an IPv4 address or an
 * IPv6 /48 (networksOf), as one customer can have a whole /48.
 */
async function emailVerify(request: Request, env: AuthEnv, body: Record<string, unknown>, device: string | null, days: number, create = true) {
  const email = typeof body.email === "string" ? body.email.trim().toLowerCase() : "";
  const code = typeof body.code === "string" ? body.code.replace(/\D/g, "") : "";
  const asked = typeof body.request === "string" && body.request.length <= 64 ? await sha256Hex(body.request) : null;
  const db = env.LOG_DB!;
  const now = new Date().toISOString();
  const { day, dayEnds, hour, hourEnds } = periods(Date.now());
  const net = await networkHash(env, networksOf(request).site);

  // Counted for the wrong codes only: given back when the code is right.
  const tries: (Add & { limit: number })[] = [{ key: `e:vf:${net}:${hour}`, n: 1, expires: hourEnds, limit: WRONG_CODES_PER_NETWORK }];
  if (!(await countWithin(db, tries))) return json({ error: "rate_limited" }, 429);
  const expired = async () => {
    await settleCounters(db, tries.map((c) => ({ ...c, n: -1 })));
    return json({ error: "code_expired" }, 401);
  };

  let row = asked
    ? await db
        .prepare("UPDATE email_codes SET attempts = attempts + 1 WHERE email = ? AND request_hash = ? AND expires > ? AND attempts < ? RETURNING code_hash")
        .bind(email, asked, now, CODE_ATTEMPTS)
        .first<{ code_hash: string }>()
    : null;
  if (!row) {
    const pending = await db.prepare("SELECT code_hash, request_hash FROM email_codes WHERE email = ? AND expires > ?").bind(email, now)
      .first<{ code_hash: string; request_hash: string | null }>();
    // Unknown address, expired, or the asking device has used up its tries.
    if (!pending || (asked && pending.request_hash === asked)) return expired();
    const own = { key: `e:vs:${(await sha256Hex(`${net}|${email}|${pending.code_hash}`)).slice(0, 24)}`, n: 1, expires: dayEnds, limit: CODE_ATTEMPTS };
    if (!(await countWithin(db, [own]))) return expired();
    row = await db
      .prepare("UPDATE email_codes SET strangers = strangers + 1 WHERE email = ? AND code_hash = ? AND expires > ? AND strangers < ? RETURNING code_hash")
      .bind(email, pending.code_hash, now, CODE_STRANGER_ATTEMPTS)
      .first<{ code_hash: string }>();
    if (!row) return expired();
    // Given back, too, when the code is right: the review code is the same all day, and so is its count.
    tries.push(own);
  }

  // The review code never changes, so wrong guesses at it add up across starts: after REVIEW_FAILS in a day
  // the review code stops working until the next day (UTC), or until the owner sets a new REVIEW_CODE (the
  // counter is per code). That keeps guessing to REVIEW_FAILS a day, and a stranger who trips the lock on
  // purpose (the address is public) shuts reviewers out for the rest of the day only, not for months. One network
  // is stopped after REVIEW_NETWORK_FAILS, so it takes several to trip it.
  const review = reviewCode(env, email);
  if (review) {
    const hash = (await codeHash(env, email, review)).slice(0, 24);
    const guesses = [
      { key: `e:rn:${hash}:${net}:${day}`, n: 1, expires: dayEnds, limit: REVIEW_NETWORK_FAILS },
      { key: `e:rv:${hash}:${day}`, n: 1, expires: dayEnds, limit: REVIEW_FAILS },
    ];
    if (!(await countWithin(db, guesses))) return expired();
    tries.push(...guesses);
  }
  if (code.length !== 6 || (await codeHash(env, email, code)) !== row.code_hash) {
    if (review) console.warn(`review sign-in: wrong code (locked for the day after ${REVIEW_FAILS})`);
    return json({ error: "wrong_code" }, 401);
  }
  const used = db.prepare("DELETE FROM email_codes WHERE email = ? AND code_hash = ?").bind(email, row.code_hash);
  const signedIn = await signIn(env, "email", email, email, null, device, days, create, [used]);
  // No account (the web page makes none): the code is used all the same.
  if (!signedIn) await used.run();
  await settleCounters(db, tries.map((c) => ({ ...c, n: -1 })));
  return signedIn;
}

/** The review address (lower case), or null when REVIEW_EMAIL isn't set. */
export function reviewEmail(env: AuthEnv): string | null {
  const e = env.REVIEW_EMAIL?.trim().toLowerCase();
  return e && EMAIL.test(e) ? e : null;
}

/** REVIEW_CODE when `email` is the review address and both are set (the code must be 6 digits), else null. */
function reviewCode(env: AuthEnv, email: string): string | null {
  const code = env.REVIEW_CODE?.trim() ?? "";
  return reviewEmail(env) === email && /^\d{6}$/.test(code) ? code : null;
}

/**
 * Is this the store reviewers' account (REVIEW_EMAIL is its email or one of its email sign-ins)? Such an
 * account never claims rewards, never has a balance and never gains any other rights.
 */
export async function isReviewAccount(db: D1Database, env: AuthEnv, account: Account): Promise<boolean> {
  const review = reviewEmail(env);
  if (!review) return false;
  if (account.email?.toLowerCase() === review) return true;
  const row = await db
    .prepare("SELECT 1 AS x FROM identities WHERE account_id = ? AND provider = 'email' AND lower(subject) = ?")
    .bind(account.id, review)
    .first();
  return !!row;
}

function codeHash(env: AuthEnv, email: string, code: string) {
  return sha256Hex(`${env.IP_SALT ?? ""}|${email}|${code}`);
}

// ── Identity token verification (RS256 JWTs) ────────────────────

const APPLE_KEYS = "https://appleid.apple.com/auth/keys";
export const GOOGLE_KEYS = "https://www.googleapis.com/oauth2/v3/certs";
export const GOOGLE_ISSUERS = ["https://accounts.google.com", "accounts.google.com"];
const keyCache = new Map<string, { at: number; keys: JsonWebKey[] }>();
/**
 * When each URL was last tried. The download itself is never shared between requests: it ends with the request that
 * started it (a phone that loses its signal), and everyone waiting for it would wait for nothing.
 */
const keyTried = new Map<string, number>();
/** A token can name any key ID, so an unknown one makes this server ask Apple or Google again at most this often. */
const KEY_REFRESH_MS = 60_000;

async function jwks(url: string, refresh = false, fetcher?: typeof fetch): Promise<JsonWebKey[]> {
  if (fetcher) {
    // Tests: their own keys, never cached.
    const res = await fetcher(url);
    const keys = ((await res.json()) as { keys: JsonWebKey[] }).keys;
    if (!Array.isArray(keys)) throw new Error("jwks");
    return keys;
  }
  const hit = keyCache.get(url);
  if (hit && !refresh && Date.now() - hit.at < 3_600_000) return hit.keys;
  if (hit && Date.now() - (keyTried.get(url) ?? 0) < KEY_REFRESH_MS) return hit.keys;
  keyTried.set(url, Date.now());
  try {
    return await fetchKeys(url);
  } catch {
    // Keep using keys we already have rather than failing every sign-in while the provider is down.
    if (hit) return hit.keys;
    throw new Error("jwks");
  }
}

async function fetchKeys(url: string): Promise<JsonWebKey[]> {
  const res = await fetch(url, { signal: AbortSignal.timeout(PROVIDER_TIMEOUT_MS) });
  if (!res.ok) throw new Error("jwks");
  const keys = ((await res.json()) as { keys: JsonWebKey[] }).keys;
  if (!Array.isArray(keys)) throw new Error("jwks");
  keyCache.set(url, { at: Date.now(), keys });
  return keys;
}

/** Verifies signature, issuer, audience and expiry. Returns the claims, or null. */
export async function verifyJwt(
  token: string,
  keysUrl: string,
  issuers: string[],
  audiences: string[],
  fetcher?: typeof fetch,
): Promise<Record<string, unknown> | null> {
  const parts = token.split(".");
  if (parts.length !== 3) return null;
  let header: { alg?: string; kid?: string };
  let claims: Record<string, unknown>;
  try {
    header = JSON.parse(new TextDecoder().decode(unbase64url(parts[0])));
    claims = JSON.parse(new TextDecoder().decode(unbase64url(parts[1])));
  } catch {
    return null;
  }
  if (header.alg !== "RS256" || !header.kid) return null;
  let jwk = (await jwks(keysUrl, false, fetcher)).find((k) => (k as { kid?: string }).kid === header.kid);
  if (!jwk) jwk = (await jwks(keysUrl, true, fetcher)).find((k) => (k as { kid?: string }).kid === header.kid);
  if (!jwk) return null;
  const key = await crypto.subtle.importKey("jwk", jwk, { name: "RSASSA-PKCS1-v1_5", hash: "SHA-256" }, false, ["verify"]);
  let signature: Uint8Array;
  try {
    signature = unbase64url(parts[2]);
  } catch {
    return null;
  }
  const ok = await crypto.subtle.verify("RSASSA-PKCS1-v1_5", key, signature, new TextEncoder().encode(`${parts[0]}.${parts[1]}`));
  if (!ok) return null;
  const now = Date.now() / 1000;
  const aud = Array.isArray(claims.aud) ? claims.aud : [claims.aud];
  if (!issuers.includes(String(claims.iss))) return null;
  if (!aud.some((a) => audiences.includes(String(a)))) return null;
  if (typeof claims.exp !== "number" || claims.exp < now - 60) return null;
  // Issued in the future (beyond clock skew): not a token we should trust.
  if (typeof claims.iat === "number" && claims.iat > now + 300) return null;
  if (typeof claims.sub !== "string" || !claims.sub) return null;
  return claims;
}

// ── Helpers ─────────────────────────────────────────────────────

export function bearer(request: Request): string | null {
  const h = request.headers.get("Authorization") ?? "";
  const m = /^Bearer ([A-Za-z0-9_-]{20,200})$/.exec(h);
  return m ? m[1] : null;
}

function cookieToken(request: Request): string | null {
  for (const part of (request.headers.get("Cookie") ?? "").split(";")) {
    const [k, v] = part.trim().split("=");
    if (k === WEB_COOKIE) return v && /^[A-Za-z0-9_-]{20,200}$/.test(v) ? v : null;
  }
  return null;
}

function setCookie(res: Response, token: string): Response {
  res.headers.append("Set-Cookie", `${WEB_COOKIE}=${token}; Path=/; Secure; HttpOnly; SameSite=Strict; Max-Age=${WEB_SESSION_DAYS * 86_400}`);
  return res;
}

function clearCookie(res: Response): Response {
  res.headers.append("Set-Cookie", `${WEB_COOKIE}=; Path=/; Secure; HttpOnly; SameSite=Strict; Max-Age=0`);
  return res;
}

function cleanName(v: unknown): string | null {
  if (typeof v !== "string") return null;
  const s = v.replace(/[\u0000-\u001f]/g, " ").replace(/\s+/g, " ").trim();
  return cut(s, MAX_NAME) || null;
}

function str(v: unknown): string | null {
  return typeof v === "string" && v ? v : null;
}

function googleAudiences(env: AuthEnv): string[] {
  return [env.GOOGLE_WEB_CLIENT_ID, env.GOOGLE_IOS_CLIENT_ID].map((s) => s?.trim() ?? "").filter(Boolean);
}

function list(v: string | undefined): string[] {
  return (v ?? "").split(",").map((s) => s.trim()).filter(Boolean);
}

/**
 * The client's network for per-network limits: an IPv4 address as it is, an IPv6 address cut to its /64.
 * One IPv6 host can pick a new address from its /64 for every request, so counting the full address
 * would let it slip past every limit. The same as ipNetwork in mail/src/list.ts.
 */
export function ipNetwork(ip: string): string {
  const s = ip.trim().toLowerCase().split("%")[0];
  if (!s.includes(":")) return s;
  let addr = s;
  const v4 = /^(.*:)(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})$/.exec(addr);
  if (v4) {
    const [a, b, c, d] = v4.slice(2).map(Number);
    if (/^(0{0,4}:){0,5}:?ffff:$/.test(v4[1]) || v4[1] === "::ffff:") return `${a}.${b}.${c}.${d}`;
    addr = `${v4[1]}${((a << 8) | b).toString(16)}:${((c << 8) | d).toString(16)}`;
  }
  const parts = addr.split("::");
  if (parts.length > 2) return s;
  const head = parts[0] ? parts[0].split(":") : [];
  const tail = parts.length === 2 && parts[1] ? parts[1].split(":") : [];
  const groups = parts.length === 2 ? [...head, ...Array(Math.max(0, 8 - head.length - tail.length)).fill("0"), ...tail] : head;
  if (groups.length !== 8 || !groups.every((g) => /^[0-9a-f]{1,4}$/.test(g))) return s;
  return `${groups
    .slice(0, 4)
    .map((g) => parseInt(g, 16).toString(16))
    .join(":")}::/64`;
}

/** The client's network (see ipNetwork) from CF-Connecting-IP, or "unknown". */
export function clientNetwork(request: Request): string {
  return ipNetwork(request.headers.get("CF-Connecting-IP") ?? "unknown");
}

/** How the smart place search (places.ts) names an account in its counters and its log line: a salted hash, never the ID. */
export async function placesAccount(env: AuthEnv, accountId: string): Promise<string> {
  return (await sha256Hex(`${env.IP_SALT ?? ""}|places|${accountId}`)).slice(0, 24);
}

/** How the voice (stt.ts, tts.ts) and driver profile (profiles.ts) log lines name an account: a salted hash, never the ID. */
export async function logAccount(env: AuthEnv, accountId: string): Promise<string> {
  return (await sha256Hex(`${env.IP_SALT ?? ""}|log|${accountId}`)).slice(0, 24);
}

export async function sha256Hex(s: string): Promise<string> {
  const d = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(s));
  return [...new Uint8Array(d)].map((b) => b.toString(16).padStart(2, "0")).join("");
}

function base64url(bytes: Uint8Array): string {
  let s = "";
  for (const b of bytes) s += String.fromCharCode(b);
  return btoa(s).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/, "");
}

function unbase64url(s: string): Uint8Array {
  const b = atob(s.replace(/-/g, "+").replace(/_/g, "/") + "===".slice((s.length + 3) % 4));
  const out = new Uint8Array(b.length);
  for (let i = 0; i < b.length; i++) out[i] = b.charCodeAt(i);
  return out;
}

function json(data: unknown, status = 200): Response {
  return new Response(JSON.stringify(data), {
    status,
    headers: { "content-type": "application/json; charset=utf-8", "cache-control": "no-store" },
  });
}
