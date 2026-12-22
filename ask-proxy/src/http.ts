/** Reading JSON requests and their text safely, and what an endpoint answers when something goes wrong. */

/** Something wrong with the request itself, answered as it says. Every other error is the server's (503). */
export class RequestError extends Error {
  constructor(
    readonly status: number,
    readonly code: string,
  ) {
    super(code);
  }
}

/** Largest body of the small JSON endpoints (sign-in, account, admin, reports, rewards). */
export const SMALL_BODY = 32 * 1024;

/** The body as text, read only up to [max] bytes; null when it is longer (a chunked body has no Content-Length). */
export async function readLimited(request: Request, max: number): Promise<string | null> {
  if (Number(request.headers.get("Content-Length") ?? "0") > max) return null;
  if (!request.body) return "";
  const reader = request.body.getReader();
  const parts: Uint8Array[] = [];
  let total = 0;
  for (;;) {
    const { done, value } = await reader.read();
    if (done) break;
    total += value.byteLength;
    if (total > max) {
      await reader.cancel().catch(() => {});
      return null;
    }
    parts.push(value);
  }
  const all = new Uint8Array(total);
  let at = 0;
  for (const p of parts) {
    all.set(p, at);
    at += p.byteLength;
  }
  return new TextDecoder().decode(all);
}

/** The JSON object in the body. Throws RequestError: 413 too_large, 400 bad_request. */
export async function readObject(request: Request, max = SMALL_BODY): Promise<Record<string, unknown>> {
  const raw = await readLimited(request, max);
  if (raw === null) throw new RequestError(413, "too_large");
  let v: unknown;
  try {
    v = JSON.parse(raw);
  } catch {
    throw new RequestError(400, "bad_request");
  }
  if (!v || typeof v !== "object" || Array.isArray(v)) throw new RequestError(400, "bad_request");
  return v as Record<string, unknown>;
}

/**
 * The answer for an error an endpoint didn't handle: what a RequestError says, else 503 unavailable, so the apps say
 * "try again" and not "wrong code". The log gets the error's name only; its message can quote the request.
 */
export function failure(e: unknown, where: string): Response {
  const [status, error] = e instanceof RequestError ? [e.status, e.code] : [503, "unavailable"];
  if (status === 503) console.error(JSON.stringify({ event: "error", where, error: e instanceof Error ? e.name : "unknown" }));
  return new Response(JSON.stringify({ error }), {
    status,
    headers: { "content-type": "application/json; charset=utf-8", "cache-control": "no-store" },
  });
}

/** At most `max` characters, never ending in half of a character made of two (an emoji): Anthropic refuses those. */
export function cut(s: string, max: number): string {
  const t = s.slice(0, max);
  return /[\ud800-\udbff]$/.test(t) ? t.slice(0, -1) : t;
}
