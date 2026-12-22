// The Nova report form's rate limits and duplicate check (src/report.js), in one Durable Object
// (ReportLimits, bound as REPORT_LIMITS, one instance named "nova-reports", SQLite storage).
//
// Why a Durable Object: one instance handles one request at a time, and every count below is a single
// synchronous SQL statement (INSERT ... ON CONFLICT ... RETURNING), so requests sent all at once can't
// all read the same old count and slip under the limit, as a read-then-write counter in R2 could.
//
// The network (IPv4 address, or IPv6 /64 and the /48 around it) is only ever kept as a SHA-256 hash with a random salt that
// this object makes on first use and keeps in its own storage: the salt never leaves it, and it isn't
// any other secret. Counters are deleted when their window ends (on the next request, and by the daily
// alarm below).
//
// Emails that didn't go out: the table unsent holds the numbers (nothing else) of stored reports whose email
// failed, was over the day's limit, or was cut off half-way. The alarm sends them again (resend), at most half
// of a day's emails so new reports still get theirs, and names the rest in one email a day.
//
// Retention, without a cron (the account's free cron triggers are all used): every call to this object
// makes sure a Durable Object alarm is set (ensureAlarm). The alarm runs once a day at about 05:17 UTC
// (nextRun): it deletes ended counters and tokens, then the Driftwood reports in R2 older than 365 days
// (cleanReports in src/report.js, through this object's own DOWNLOADS binding), and sets the next alarm.
// The R2 clean-up is bounded; when it stops early it saves where it got to (meta "clean_after") and the
// next alarm comes 5 minutes later to carry on. An alarm that fails is retried an hour later. So a report
// is deleted at most about a day after it turns 365 days old.
//
// Ops (POST JSON to the stub, see call() in src/report.js), every limit given by the caller:
//   network is the /64 or IPv4 address; wide is the IPv6 /48 around it ("" for IPv4), which gets twice the
//   network's limits, so one person's /48 (65,536 networks) can't use up the day.
//   {op:"check", network, wide, token, now, tryMax, ipMax, ipDayMax, dayMax}
//       before the body is read: counts the attempt (every POST, valid or not) for the network, and
//       looks at the report counts without adding to them. A token seen before (a retry) answers its
//       number even when the report limits are reached. -> {duplicate} or {limited: "" | "network" | "network_day" | "day"}
//   {op:"report", network, wide, token, number, now, ipMax, ipDayMax, dayMax, email, emailMax}
//       a valid report about to be stored: a token seen before answers {duplicate: "<its number>", email};
//       else counts the report (network per hour and per day, all per UTC day), keeps the token for a day,
//       and, when email is true, counts the email and remembers the report as not emailed yet (table
//       unsent). -> {limited} or {ok:true, email:true|false}
//   {op:"sent", number}       its email went out: nothing left to do for it.
//   {op:"unsent", number, now}
//       its email didn't go out: the alarm tries again, first in 15 minutes. Also remembers a number the alarm
//       had forgotten because the first try was never stored (a retry has stored it since).
//   {op:"release", token, number, network, wide, counted, now}
//       the report couldn't be stored: forget the token so a retry stores it, and give back what the report
//       op counted. Only when the token was kept for that number, or, for a report without a token, when the
//       caller knows it was counted (counted: true).
//   {op:"clean", now}         delete ended counters and tokens. -> {deleted}
//   {op:"wake"}               nothing but the alarm check every call makes. -> {ok:true}

import { caps, canEmail, cleanReports, resendReport, sendDigest, REPORT_RETENTION_DAYS } from "./report.js";

const HOUR_MS = 3600 * 1000;
const DAY_MS = 24 * HOUR_MS;
const MINUTE_MS = 60 * 1000;
// The daily clean-up's time of day (UTC), in minutes after midnight: 05:17.
const CLEAN_AT_MIN = 5 * 60 + 17;
const CONTINUE_MS = 5 * MINUTE_MS; // after a clean-up that stopped early
const RETRY_MS = HOUR_MS; // after a clean-up that failed, or an email that still didn't go out
const RESEND_MS = 15 * MINUTE_MS; // after an email that didn't go out the first time
const SETTLE_MS = 10 * MINUTE_MS; // a report younger than this may still be on its way
const MAX_SENDS = 24; // then a report is only named in the daily summary, once
const WIDE = 2; // a /48 gets this many times one network's limits

/** The next daily clean-up time after `now` (05:17 UTC today if still ahead, else tomorrow). */
export function nextRun(now) {
  const d = new Date(now);
  const today = Date.UTC(d.getUTCFullYear(), d.getUTCMonth(), d.getUTCDate()) + CLEAN_AT_MIN * MINUTE_MS;
  return today > now ? today : today + DAY_MS;
}

const SCHEMA = [
  "CREATE TABLE IF NOT EXISTS counters (key TEXT PRIMARY KEY, count INTEGER NOT NULL, reset_at INTEGER NOT NULL)",
  "CREATE TABLE IF NOT EXISTS tokens (token TEXT PRIMARY KEY, number TEXT NOT NULL, expires_at INTEGER NOT NULL)",
  "CREATE TABLE IF NOT EXISTS meta (k TEXT PRIMARY KEY, v TEXT NOT NULL)",
  // counted: 1 while its email has one of the day's emails (REPORT_EMAILS_PER_DAY).
  "CREATE TABLE IF NOT EXISTS unsent (number TEXT PRIMARY KEY, created INTEGER NOT NULL, counted INTEGER NOT NULL, tries INTEGER NOT NULL DEFAULT 0)",
];

async function sha256hex(s) {
  const d = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(s));
  return [...new Uint8Array(d)].map((x) => x.toString(16).padStart(2, "0")).join("");
}

const rows = (cursor) => [...cursor];
const dayOf = (now) => new Date(now).toISOString().slice(0, 10);

export class ReportLimits {
  constructor(ctx, env) {
    this.storage = ctx.storage;
    this.env = env || {};
    this.cleanOptions = {}; // cleanReports budget overrides (the tests use smaller ones)
    this.sql = ctx.storage.sql;
    for (const q of SCHEMA) this.sql.exec(q);
  }

  /** Sets the daily clean-up alarm when none is set. */
  async ensureAlarm(now = Date.now()) {
    if (typeof this.storage.getAlarm !== "function") return;
    if ((await this.storage.getAlarm()) == null) await this.storage.setAlarm(nextRun(now));
  }

  meta(k) {
    const row = rows(this.sql.exec("SELECT v FROM meta WHERE k = ?", k))[0];
    return row ? row.v : undefined;
  }

  /** Brings the alarm forward to `at` when it is later than that. */
  async alarmBy(at) {
    if (typeof this.storage.getAlarm !== "function") return;
    const set = await this.storage.getAlarm();
    if (set == null || set > at) await this.storage.setAlarm(at);
  }

  /**
   * The daily clean-up (Durable Object alarm): ended counters and tokens, reports older than a year, then the
   * emails that didn't go out. Also comes sooner after a failed email (op "unsent").
   */
  async alarm() {
    const now = Date.now();
    let next = nextRun(now);
    try {
      const counters = this.clean(now);
      const r = await cleanReports(this.env.DOWNLOADS, { ...this.cleanOptions, now, startAfter: this.meta("clean_after") });
      if (r.done) {
        this.sql.exec("DELETE FROM meta WHERE k = 'clean_after'");
      } else {
        this.sql.exec("INSERT OR REPLACE INTO meta (k, v) VALUES ('clean_after', ?)", r.startAfter || "");
        next = now + CONTINUE_MS;
      }
      console.log(`nova reports clean-up: ${r.deleted} report object(s), ${counters} counter(s) deleted${r.done ? "" : ", continuing"}`);
    } catch (e) {
      console.error("nova reports clean-up failed", e instanceof Error ? e.message : e);
      next = now + RETRY_MS;
    }
    try {
      if (!(await this.resend(now))) next = Math.min(next, now + RETRY_MS);
    } catch (e) {
      console.error("nova report emails not sent again", e instanceof Error ? e.message : e);
      next = Math.min(next, now + RETRY_MS);
    }
    await this.storage.setAlarm(next);
  }

  /** Sends the emails that didn't go out. False when the mail service still doesn't take them (try again in an hour). */
  async resend(now) {
    if (!canEmail(this.env)) return true;
    const { emailMax } = caps(this.env);
    const due = () => rows(this.sql.exec("SELECT number, counted, tries FROM unsent WHERE created <= ? ORDER BY tries, created", now - SETTLE_MS));
    let budget = Math.max(1, Math.floor(emailMax / 2)); // the rest is for the day's new reports
    for (const { number, counted, tries } of due()) {
      if (tries >= MAX_SENDS || budget <= 0 || (!counted && !this.takeEmail(now, emailMax))) break;
      this.sql.exec("UPDATE unsent SET counted = 1 WHERE number = ?", number);
      const status = await resendReport(this.env, number);
      if (status === "sent") {
        this.sql.exec("DELETE FROM unsent WHERE number = ?", number);
        budget--;
      } else {
        if (!counted) this.lower(`email:${dayOf(now)}`, now);
        if (status !== "gone") {
          this.sql.exec("UPDATE unsent SET counted = 0, tries = tries + 1 WHERE number = ?", number);
          return false;
        }
        this.sql.exec("DELETE FROM unsent WHERE number = ?", number); // never stored, or deleted since
      }
    }
    // More than today's share: one email a day says which reports are only in the bucket so far.
    const left = due();
    if (!left.length || this.meta("digest") === dayOf(now) || !this.takeEmail(now, emailMax)) return true;
    if (await sendDigest(this.env, left.map((r) => r.number))) {
      this.sql.exec("INSERT OR REPLACE INTO meta (k, v) VALUES ('digest', ?)", dayOf(now));
      this.sql.exec("DELETE FROM unsent WHERE tries >= ?", MAX_SENDS);
      return true;
    }
    this.lower(`email:${dayOf(now)}`, now);
    return false;
  }

  async fetch(request) {
    let req;
    try {
      req = await request.json();
    } catch {
      return Response.json({ error: "bad request" }, { status: 400 });
    }
    try {
      const out = await this.run(req);
      // After the op, so the counting above stays one synchronous run with no await in between. The op is
      // done by now: an alarm that can't be set must not turn its answer into an error (the next call tries again).
      try {
        if (req.op === "unsent") await this.alarmBy(Date.now() + RESEND_MS);
        else await this.ensureAlarm();
      } catch (e) {
        console.error("nova reports alarm not set", e instanceof Error ? e.message : e);
      }
      return Response.json(out);
    } catch (e) {
      return Response.json({ error: e instanceof Error ? e.message : String(e) }, { status: 500 });
    }
  }

  salt() {
    const row = rows(this.sql.exec("SELECT v FROM meta WHERE k = 'salt'"))[0];
    if (row) return row.v;
    const v = [...crypto.getRandomValues(new Uint8Array(32))].map((x) => x.toString(16).padStart(2, "0")).join("");
    this.sql.exec("INSERT OR IGNORE INTO meta (k, v) VALUES ('salt', ?)", v);
    return rows(this.sql.exec("SELECT v FROM meta WHERE k = 'salt'"))[0].v;
  }

  /** Adds one to a fixed-window counter and returns the new count (one statement: atomic). */
  bump(key, windowMs, now) {
    return rows(this.sql.exec(
      `INSERT INTO counters (key, count, reset_at) VALUES (?, 1, ?)
       ON CONFLICT(key) DO UPDATE SET
         count = CASE WHEN reset_at <= ? THEN 1 ELSE count + 1 END,
         reset_at = CASE WHEN reset_at <= ? THEN excluded.reset_at ELSE reset_at END
       RETURNING count`,
      key, now + windowMs, now, now,
    ))[0].count;
  }

  peek(key, now) {
    const row = rows(this.sql.exec("SELECT count FROM counters WHERE key = ? AND reset_at > ?", key, now))[0];
    return row ? row.count : 0;
  }

  /** Takes one off a counter whose window is still open (never below 0). */
  lower(key, now) {
    this.sql.exec("UPDATE counters SET count = count - 1 WHERE key = ? AND reset_at > ? AND count > 0", key, now);
  }

  /** Counts one of the UTC day's emails; false when they are used up. */
  takeEmail(now, max) {
    const key = `email:${dayOf(now)}`;
    if (this.peek(key, now) >= max) return false;
    this.bump(key, 2 * DAY_MS, now);
    return true;
  }

  clean(now) {
    this.sql.exec("DELETE FROM unsent WHERE created <= ?", now - REPORT_RETENTION_DAYS * DAY_MS); // the report itself is gone
    const a = rows(this.sql.exec("DELETE FROM counters WHERE reset_at <= ? RETURNING key", now)).length;
    const b = rows(this.sql.exec("DELETE FROM tokens WHERE expires_at <= ? RETURNING token", now)).length;
    return a + b;
  }

  async run(req) {
    const now = Number(req.now) || Date.now();
    const limit = (v, fallback) => (Number.isFinite(Number(v)) && Number(v) > 0 ? Number(v) : fallback);
    // The only awaits: the hashes. Everything after them is synchronous, so no other request runs in between.
    const nets = []; // [hash, how many times one network's limits it gets]
    for (const [name, times] of [[req.network, 1], [req.wide, WIDE]]) {
      if (name) nets.push([(await sha256hex(`report-ip:${this.salt()}:${name}`)).slice(0, 32), times]);
    }
    const day = `day:${dayOf(now)}`;
    const token = typeof req.token === "string" ? req.token : "";
    const number = String(req.number || "");
    const seen = () => (token ? rows(this.sql.exec("SELECT number FROM tokens WHERE token = ? AND expires_at > ?", token, now))[0] : undefined);
    // Which report limit is reached already, or "".
    const reached = () => {
      if (nets.some(([net, times]) => this.peek(`ip:${net}`, now) >= limit(req.ipMax, 5) * times)) return "network";
      if (nets.some(([net, times]) => this.peek(`ipday:${net}`, now) >= limit(req.ipDayMax, 10) * times)) return "network_day";
      return this.peek(day, now) >= limit(req.dayMax, 100) ? "day" : "";
    };

    if (req.op === "clean") return { deleted: this.clean(now) };
    if (req.op === "wake") return { ok: true };
    this.clean(now);

    if (req.op === "check") {
      const tries = nets.map(([net, times]) => this.bump(`try:${net}`, HOUR_MS, now) > limit(req.tryMax, 20) * times);
      if (tries.includes(true)) return { limited: "network" };
      const before = seen();
      return before ? { duplicate: before.number } : { limited: reached() };
    }

    if (req.op === "report") {
      const before = seen();
      if (before) {
        const waiting = rows(this.sql.exec("SELECT counted FROM unsent WHERE number = ?", before.number))[0];
        return { duplicate: before.number, email: !!(waiting && waiting.counted) };
      }
      const full = reached();
      if (full) return { limited: full };
      for (const [net] of nets) {
        this.bump(`ip:${net}`, HOUR_MS, now);
        this.bump(`ipday:${net}`, DAY_MS, now);
      }
      this.bump(day, 2 * DAY_MS, now);
      if (token) this.sql.exec("INSERT OR REPLACE INTO tokens (token, number, expires_at) VALUES (?, ?, ?)", token, number, now + DAY_MS);
      if (!req.email) return { ok: true, email: false };
      const email = this.takeEmail(now, limit(req.emailMax, 20));
      this.sql.exec("INSERT OR REPLACE INTO unsent (number, created, counted) VALUES (?, ?, ?)", number, now, email ? 1 : 0);
      return { ok: true, email };
    }

    if (req.op === "sent") {
      this.sql.exec("DELETE FROM unsent WHERE number = ?", number);
      return { ok: true };
    }

    if (req.op === "unsent" || req.op === "release") {
      const counted = rows(this.sql.exec("SELECT number FROM unsent WHERE number = ? AND counted = 1", number)).length > 0;
      if (req.op === "unsent") {
        if (counted) this.lower(`email:${dayOf(now)}`, now);
        this.sql.exec(
          `INSERT INTO unsent (number, created, counted, tries) VALUES (?, ?, 0, 1)
           ON CONFLICT(number) DO UPDATE SET counted = 0, tries = tries + 1`,
          number, now,
        );
        return { ok: true };
      }
      const kept = token ? rows(this.sql.exec("DELETE FROM tokens WHERE token = ? AND number = ? RETURNING number", token, number)).length > 0 : !!req.counted;
      if (!kept) return { ok: true };
      for (const [net] of nets) {
        this.lower(`ip:${net}`, now);
        this.lower(`ipday:${net}`, now);
      }
      this.lower(day, now);
      if (counted) this.lower(`email:${dayOf(now)}`, now);
      this.sql.exec("DELETE FROM unsent WHERE number = ?", number);
      return { ok: true };
    }

    return { error: "unknown op" };
  }
}
