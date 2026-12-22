/**
 * The public lists (GET /roadmap, GET /knowledge) are the same for everyone and need no sign-in, so without a cache
 * anyone could make D1 read them as often as they like. Their JSON is kept in the data centre's cache for as long as
 * the answer's own max-age. A change made here drops the entry in the data centre that made it; others follow when
 * theirs expires.
 */

const keyOf = (name: string) => `https://api.oceanlive.org/_cache/${name}`;

/** The text made by `build`, from the cache when it is there. A cache that doesn't work is a miss. */
export async function cachedText(name: string, seconds: number, ctx: ExecutionContext | undefined, build: () => Promise<string>): Promise<string> {
  try {
    const hit = await caches.default.match(keyOf(name));
    if (hit) return await hit.text();
  } catch {
    // Build it.
  }
  const text = await build();
  const put = async () => {
    try {
      await caches.default.put(keyOf(name), new Response(text, { headers: { "cache-control": `public, max-age=${seconds}` } }));
    } catch {
      // Built again next time.
    }
  };
  if (ctx) ctx.waitUntil(put());
  else await put();
  return text;
}

export async function dropCached(name: string): Promise<void> {
  try {
    await caches.default.delete(keyOf(name));
  } catch {
    // It expires by itself.
  }
}
