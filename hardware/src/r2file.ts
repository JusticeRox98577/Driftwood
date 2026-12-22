/**
 * R2 files over HTTP: downloads a dropped connection can resume, and uploads that never sit in memory whole (an
 * isolate has 128 MB, an APK can be bigger).
 */
import { hex } from "./dev";
import { json, plainHeaders } from "./util";

/** The object as a download: one Range (with If-Range), an ETag and HEAD; null when there is no such object. */
export async function objectResponse(R: R2Bucket, key: string, req: Request, extra: Record<string, string>): Promise<Response | null> {
  const head = await R.head(key);
  if (!head) return null;
  const base = { ...extra, "Accept-Ranges": "bytes", ETag: head.httpEtag };
  const m = /^bytes=(\d*)-(\d*)$/.exec(req.headers.get("Range") ?? "");
  const same = req.headers.get("If-Range"); // a resumed download of a file that has changed since starts over
  let start = 0, end = head.size - 1, partial = false;
  if (m && (m[1] || m[2]) && (!same || same === head.httpEtag)) {
    if (m[1]) { start = Number(m[1]); if (m[2]) end = Math.min(Number(m[2]), head.size - 1); }
    else { start = Math.max(0, head.size - Number(m[2])); }
    if (start > end || start >= head.size) {
      return new Response(null, { status: 416, headers: plainHeaders({ "Content-Range": `bytes */${head.size}` }) });
    }
    partial = true;
  }
  const len = end - start + 1;
  const headers = plainHeaders({ ...base, "Content-Length": String(len),
    ...(partial ? { "Content-Range": `bytes ${start}-${end}/${head.size}` } : {}) });
  if (req.method === "HEAD") return new Response(null, { status: partial ? 206 : 200, headers });
  const obj = await R.get(key, partial ? { range: { offset: start, length: len } } : undefined);
  return obj && new Response(obj.body, { status: partial ? 206 : 200, headers });
}

export interface Stored { tmp: string; size: number; sha256: string }

/**
 * Streams a request body into a temporary object, hashing it on the way. It must start with `magic` (checked before
 * anything is stored) and be what Content-Length said. keepAs() gives it its name. A Response is the refusal.
 */
export async function storeUpload(R: R2Bucket, req: Request, max: number, magic: number[], notThat: string): Promise<Stored | Response> {
  const size = Number(req.headers.get("Content-Length") ?? "");
  if (!Number.isInteger(size) || size <= 0) return json({ error: "Empty, or sent without a Content-Length." }, 411);
  if (size > max) return json({ error: `Too big: ${Math.floor(max / 1048576)} MB at most here.` }, 413);
  if (!req.body) return json({ error: "Empty." }, 400);
  const reader = req.body.getReader();
  let first = new Uint8Array(0);
  while (first.length < magic.length) {
    const { done, value } = await reader.read();
    if (done) break;
    const joined = new Uint8Array(first.length + value.length);
    joined.set(first);
    joined.set(value, first.length);
    first = joined;
  }
  if (first.length < magic.length || magic.some((b, i) => first[i] !== b)) {
    await reader.cancel().catch(() => {});
    return json({ error: notThat }, 400);
  }
  const tmp = `upload-tmp/${hex(crypto.getRandomValues(new Uint8Array(16)))}`;
  const digest = new crypto.DigestStream("SHA-256");
  const body = new FixedLengthStream(size); // R2 wants the length up front; a body of any other length fails here
  const put = R.put(tmp, body.readable);
  put.catch(() => {}); // awaited below
  try {
    const out = body.writable.getWriter(), sum = digest.getWriter();
    for (let chunk: Uint8Array | undefined = first; chunk; ) {
      await Promise.all([out.write(chunk), sum.write(chunk)]);
      const { done, value } = await reader.read();
      chunk = done ? undefined : value;
    }
    await Promise.all([out.close(), sum.close()]);
    await put;
    return { tmp, size, sha256: hex(new Uint8Array(await digest.digest)) };
  } catch (e) {
    console.error("upload not stored", e instanceof Error ? e.message : String(e));
    await reader.cancel().catch(() => {});
    await R.delete(tmp).catch(() => {});
    return json({ error: "The upload didn't arrive whole. Try again." }, 400);
  }
}

/** Gives a stored upload its real name. */
export async function keepAs(R: R2Bucket, s: Stored, key: string, opts?: R2PutOptions): Promise<void> {
  const obj = await R.get(s.tmp);
  if (!obj) throw new Error("the stored upload is gone");
  await R.put(key, obj.body, opts);
  await R.delete(s.tmp).catch(() => {});
}

/** Every key under a prefix whose object was stored before `before` (ms), and that `also` accepts. */
export async function oldKeys(R: R2Bucket, prefix: string, before: number, also: (key: string) => boolean = () => true): Promise<string[]> {
  const old: string[] = [];
  let cursor: string | undefined;
  do {
    const res = await R.list({ prefix, ...(cursor ? { cursor } : {}) });
    for (const o of res.objects) if (o.uploaded.getTime() < before && also(o.key)) old.push(o.key);
    cursor = res.truncated ? res.cursor : undefined;
  } while (cursor);
  return old;
}

export async function deleteAll(R: R2Bucket, keys: string[]): Promise<void> {
  for (let i = 0; i < keys.length; i += 1000) await R.delete(keys.slice(i, i + 1000));
}
