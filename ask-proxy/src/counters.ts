/**
 * Limits counted in D1 (table copilot_counters, migrations/0009_copilot.sql), shared by the endpoints that used to
 * count in KV. KV is read, then written: requests at the same moment all read the same number and slip past a limit
 * together, and KV refuses more than one write a second to a key. One D1 upsert adds and returns the new total, so
 * the pattern is: count first, refuse (and give the count back) when the new total is over the limit.
 *
 * Expired rows are deleted by the daily cron (index.ts). Keys that hold an account ID are deleted with the account
 * (deleteAccount in auth.ts).
 */

export const COUNTER_SQL =
  "INSERT INTO copilot_counters (key, n, expires) VALUES (?, ?, ?) ON CONFLICT(key) DO UPDATE SET n = n + excluded.n RETURNING n";

export interface Add {
  key: string;
  /** How much to add; negative gives back. */
  n: number;
  /** ISO time after which the row may be deleted. */
  expires: string;
}

/** Adds to all of them in one transaction and returns the new totals, in order. Throws when D1 can't be written. */
export async function countAll(db: D1Database, adds: Add[]): Promise<number[]> {
  const rows = await db.batch<{ n: number }>(adds.map((a) => db.prepare(COUNTER_SQL).bind(a.key, a.n, a.expires)));
  return rows.map((r) => {
    const n = r.results?.[0]?.n;
    if (typeof n !== "number") throw new Error("counter");
    return n;
  });
}

/** The same without the totals, for giving back and settling. Best effort: a failed write never fails the request. */
export async function settleCounters(db: D1Database, adds: Add[]): Promise<void> {
  const some = adds.filter((a) => a.n !== 0);
  if (!some.length) return;
  try {
    await db.batch(some.map((a) => db.prepare(COUNTER_SQL).bind(a.key, a.n, a.expires)));
  } catch {
    // The count stays as it was until it expires.
  }
}

/** The current totals (0 without a row), in order. */
export async function readCounters(db: D1Database, keys: string[]): Promise<number[]> {
  const rows = await db.batch<{ n: number }>(keys.map((k) => db.prepare("SELECT n FROM copilot_counters WHERE key = ?").bind(k)));
  return rows.map((r) => r.results?.[0]?.n ?? 0);
}

const DAY = 86_400_000;

/** UTC periods of a time, each with when its counters may go. */
export function periods(now: number) {
  const iso = new Date(now).toISOString();
  const day = iso.slice(0, 10);
  const from = Date.parse(`${day}T00:00:00Z`);
  return {
    day,
    // Of no use once the day is over: the cleanup that night deletes them, as PRIVACY.md says.
    dayEnds: new Date(from + DAY).toISOString(),
    month: day.slice(0, 7),
    monthEnds: new Date(from + 40 * DAY).toISOString(),
    /** "2026-12-22T09" */
    hour: iso.slice(0, 13),
    hourEnds: new Date(now + 2 * 3_600_000).toISOString(),
  };
}

/**
 * What "Any questions?" cost in a month (UTC), in micro-dollars: all of it, the part of questions without an account,
 * and the KV key that held it before the counters moved to D1 (read, so the month of that change isn't undercounted).
 */
export const spendKeys = (month: string) => ({ spend: `k:m:${month}`, anonSpend: `k:mn:${month}`, oldSpend: `spend:${month}` });

/** Counts one against each limit; true when all of them still allow it. Refused: nothing stays counted. */
export async function countWithin(db: D1Database, adds: (Add & { limit: number })[]): Promise<boolean> {
  const totals = await countAll(db, adds);
  if (totals.every((n, i) => n <= adds[i].limit)) return true;
  await settleCounters(db, adds.map((a) => ({ ...a, n: -a.n })));
  return false;
}
