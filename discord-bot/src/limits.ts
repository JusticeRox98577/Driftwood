/** Limits kept in memory: answers per person per hour, and messages seen (Discord can send one twice after a resume). */
export class People {
  private readonly times = new Map<string, number[]>();
  constructor(private readonly hourly: number) {}

  /** Counts this question for the person, unless they reached the limit. */
  allow(id: string, now = Date.now()): boolean {
    for (const [who, t] of this.times) if (now - t[t.length - 1] > 3_600_000) this.times.delete(who);
    const recent = (this.times.get(id) ?? []).filter((t) => now - t < 3_600_000);
    if (recent.length >= this.hourly) return false;
    recent.push(now);
    this.times.set(id, recent);
    return true;
  }
}

export class Seen {
  private readonly ids = new Set<string>();
  /** True the first time an ID comes by. */
  first(id: string): boolean {
    if (this.ids.has(id)) return false;
    this.ids.add(id);
    if (this.ids.size > 500) this.ids.delete(this.ids.values().next().value!);
    return true;
  }
}

/** A setting as a number of zero or more; anything else is the default. */
export function setting(value: string | undefined, fallback: number): number {
  const n = Number(value);
  return value?.trim() && Number.isFinite(n) && n >= 0 ? n : fallback;
}
