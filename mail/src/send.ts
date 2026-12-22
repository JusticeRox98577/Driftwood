/** Sending through Resend, always from the signed-in mailbox. Sent mail is stored in Sent. */
import { addressParser } from "postal-mime";
import { type Env, type Session, num } from "./env";
import { bump, giveBack } from "./limits";
import { type AttachmentRow, isListed, ownMessage } from "./messages";
import {
  escapeHtml,
  fail,
  fitReferences,
  isValidAddress,
  json,
  linkify,
  messageIds,
  newId,
  oneLine,
  snippetOf,
  splitLines,
  toBase64,
} from "./util";
import type { Person } from "./receive";
import { letterHtml } from "./letter";

/**
 * Attachments per email. Several copies are in memory while sending (the form, the bytes, base64, the request), and
 * a Worker has 128 MB, so this stays well under what Resend takes (40 MB after base64).
 */
export const MAX_SEND_BYTES = 15 * 1024 * 1024;
/** Longest wait for Resend's answer. */
const RESEND_TIMEOUT_MS = 15_000;
const HOUR_MS = 3600 * 1000;
const DAY_MS = 24 * HOUR_MS;

export function parseRecipients(input: unknown): { ok: Person[]; bad: string[] } {
  const s = String(input ?? "").trim();
  if (!s) return { ok: [], bad: [] };
  const parsed = addressParser(s, { flatten: true }) as { name?: string; address?: string }[];
  const ok: Person[] = [];
  const bad: string[] = [];
  for (const p of parsed) {
    const address = (p.address ?? "").trim();
    if (address && isValidAddress(address)) ok.push({ name: oneLine(p.name ?? "", 200), address: address.toLowerCase() });
    else bad.push(address || p.name || "?");
  }
  return { ok, bad };
}

export function formatPerson(p: Person): string {
  const name = p.name.replace(/["\\]/g, "").trim();
  return name ? `"${name}" <${p.address}>` : p.address;
}

/** Plain text to simple HTML: escaped, line breaks kept, links clickable, "> " quotes as blockquotes. */
export function textToHtml(text: string): string {
  let out = "";
  let depth = 0;
  for (const line of splitLines(text)) {
    const quote = /^(?:>\s?)*/.exec(line)?.[0] ?? "";
    const d = (quote.match(/>/g) ?? []).length;
    while (depth < d) {
      out += '<blockquote style="margin:0 0 0 .8ex;border-left:2px solid #9bb;padding-left:1ex;color:#455">';
      depth++;
    }
    while (depth > d) {
      out += "</blockquote>";
      depth--;
    }
    out += `${linkify(line.slice(quote.length), (u) => `<a href="${escapeHtml(u)}">${escapeHtml(u)}</a>`)}<br>`;
  }
  while (depth-- > 0) out += "</blockquote>";
  return `<div style="font-family:system-ui,-apple-system,'Segoe UI',sans-serif;font-size:15px;line-height:1.5">${out}</div>`;
}

/** Only for other Workers through Notify (src/notify.ts), never from the webmail form. */
export interface SendExtras {
  /** One address replies go to, already checked with isValidAddress. */
  replyTo?: string;
  /** Files to attach, already checked by sendNotice. Passed as bytes, not through the form, so a large
   * notice isn't copied into a FormData and parsed again. */
  files?: { filename: string; contentType: string; bytes: Uint8Array }[];
  /** Delete the copy in Sent this many days later. */
  copyDays?: number;
  /** The text kept in Sent, when it shouldn't be the one that went out (secret links taken out). */
  copyText?: string;
}

export async function sendMail(req: Request, env: Env, session: Session, now = Date.now(), extras: SendExtras = {}): Promise<Response> {
  if (!env.RESEND_API_KEY && !env.RESEND_FETCH) return fail(503, "Sending isn't set up yet: the RESEND_API_KEY secret is missing.");
  let form: FormData;
  try {
    form = await req.formData();
  } catch {
    return fail(400, "The message didn't arrive in one piece. Try again.");
  }

  const to = parseRecipients(form.get("to"));
  const cc = parseRecipients(form.get("cc"));
  const bcc = parseRecipients(form.get("bcc"));
  const bad = [...to.bad, ...cc.bad, ...bcc.bad];
  if (bad.length) return fail(400, `Check these addresses: ${bad.slice(0, 5).join(", ")}`, { field: "to" });
  if (!to.ok.length) return fail(400, "Add at least one address in To.", { field: "to" });
  const total = to.ok.length + cc.ok.length + bcc.ok.length;
  if (total > num(env.MAX_RECIPIENTS, 50)) return fail(400, `Too many recipients (most ${env.MAX_RECIPIENTS}).`, { field: "to" });

  // The page makes one id per draft and sends it again with a retry: it is the stored message's id and Resend's
  // Idempotency-Key, so an email whose answer got lost isn't delivered a second time.
  const draftId = String(form.get("draftId") ?? "");
  const retryable = /^[0-9a-z]{19}$/.test(draftId);
  const id = retryable ? draftId : newId(now);
  if (retryable) {
    const sent = await env.DB.prepare("SELECT mailbox, provider_id FROM messages WHERE id = ?1")
      .bind(id)
      .first<{ mailbox: string; provider_id: string | null }>();
    if (sent && sent.mailbox !== session.mailbox) return fail(409, "Write this message again: its draft id is taken.");
    if (sent) return json({ id, providerId: sent.provider_id ?? "", savedCopy: true });
  }

  const subject = oneLine(form.get("subject"), 500);
  const text = String(form.get("text") ?? "").slice(0, 500_000);

  // Reply or forward: the original must be in this mailbox.
  const headers: Record<string, string> = {};
  const replyToId = String(form.get("replyTo") ?? "");
  if (replyToId) {
    const orig = await ownMessage(env, session, replyToId);
    if (!orig) return fail(404, "The message you're replying to isn't here any more.");
    if (orig.message_id) {
      const mid = orig.message_id.startsWith("<") ? orig.message_id : `<${orig.message_id}>`;
      headers["In-Reply-To"] = mid;
      headers["References"] = fitReferences([...messageIds(orig.refs ?? "").filter((x) => x !== mid), mid]);
    }
  }

  type Out = { filename: string; contentType: string; bytes: Uint8Array };
  const files: Out[] = [];
  const forwardOf = String(form.get("forwardOf") ?? "");
  if (forwardOf) {
    const orig = await ownMessage(env, session, forwardOf);
    if (!orig) return fail(404, "The message you're forwarding isn't here any more.");
    const wanted = new Set(form.getAll("forwardAttachment").map(String));
    const { results } = await env.DB.prepare("SELECT * FROM attachments WHERE message = ?1 ORDER BY idx")
      .bind(forwardOf)
      .all<AttachmentRow>();
    for (const a of results) {
      if (!isListed(a) || !wanted.has(a.id)) continue;
      const obj = await env.STORE.get(a.r2_key);
      if (!obj) {
        return fail(409, `"${a.filename}" couldn't be read, so nothing was sent. Untick it to forward the message without it.`, { field: "attachments" });
      }
      files.push({ filename: a.filename, contentType: a.content_type, bytes: new Uint8Array(await obj.arrayBuffer()) });
    }
  }
  for (const f of extras.files ?? []) files.push(f);
  for (const f of form.getAll("attachments")) {
    if (typeof f === "string" || !f.size) continue;
    files.push({
      filename: oneLine(f.name, 255) || "attachment",
      contentType: oneLine(f.type, 200) || "application/octet-stream",
      bytes: new Uint8Array(await f.arrayBuffer()),
    });
  }
  const bytes = files.reduce((n, f) => n + f.bytes.byteLength, 0);
  if (bytes > MAX_SEND_BYTES) return fail(413, "Attachments are over 15 MB together. Remove some and try again.", { field: "attachments" });
  if (!subject && !text.trim() && !files.length) return fail(400, "The message is empty.", { field: "text" });

  // Limits: per mailbox per hour, all mailboxes per day. Only emails that go out count: a mailbox over its own limit
  // never uses up the day for the others.
  const hourKey = `send:${session.mailbox}:hour`;
  const dayKey = "send:all:day";
  const LIMIT = "Sending limit reached. Wait a while and try again.";
  const uncount = (...keys: string[]) => Promise.all(keys.map((k) => giveBack(env.DB, k, now))).catch(() => undefined);
  if ((await bump(env.DB, hourKey, HOUR_MS, now)) > num(env.SEND_PER_HOUR, 30)) {
    await uncount(hourKey);
    return fail(429, LIMIT);
  }
  if ((await bump(env.DB, dayKey, DAY_MS, now)) > num(env.SEND_PER_DAY, 150)) {
    await uncount(hourKey, dayKey);
    return fail(429, LIMIT);
  }

  const box = await env.DB.prepare("SELECT display_name FROM mailboxes WHERE address = ?1")
    .bind(session.mailbox)
    .first<{ display_name: string }>();
  const fromPerson: Person = { name: box?.display_name ?? "", address: session.mailbox };
  const payload = {
    from: formatPerson(fromPerson),
    to: to.ok.map(formatPerson),
    cc: cc.ok.length ? cc.ok.map(formatPerson) : undefined,
    bcc: bcc.ok.length ? bcc.ok.map(formatPerson) : undefined,
    subject: subject || "(no subject)",
    text,
    // every email from an oceanlive.org address gets the Ocean Live look (src/letter.ts)
    html: letterHtml(text, subject || "(no subject)", String(form.get("label") ?? "").slice(0, 40)),
    headers: Object.keys(headers).length ? headers : undefined,
    reply_to: extras.replyTo && isValidAddress(extras.replyTo) ? [extras.replyTo] : undefined,
    attachments: files.length
      ? files.map((f) => ({ filename: f.filename, content: toBase64(f.bytes), content_type: f.contentType }))
      : undefined,
  };

  const doFetch = env.RESEND_FETCH ?? fetch;
  const again = retryable ? " Press Send again: unchanged, it won't be delivered twice." : "";
  let providerId = "";
  try {
    const res = await doFetch("https://api.resend.com/emails", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${env.RESEND_API_KEY}`,
        "Content-Type": "application/json",
        "Idempotency-Key": id,
      },
      body: JSON.stringify(payload),
      signal: AbortSignal.timeout(RESEND_TIMEOUT_MS),
    });
    const out = (await res.json().catch(() => ({}))) as { id?: string; message?: string };
    if (res.status === 409) {
      // The same draft is being sent by an earlier request that got no answer yet.
      return fail(502, `Resend is still working on an earlier try of this message, so it may have been sent: ${oneLine(out.message ?? "", 300)}`, { maybeSent: true });
    }
    if (res.status >= 500) {
      // A server error can come after Resend took the email (a gateway that stopped waiting), so nothing is certain.
      return fail(502, `Resend had a problem (${res.status}), so it may have been sent.${again}`, { maybeSent: true });
    }
    if (!res.ok) {
      await uncount(hourKey, dayKey);
      return fail(502, `Resend didn't send it: ${oneLine(out.message ?? res.statusText, 300)}`);
    }
    providerId = out.id ?? "";
  } catch {
    // No answer: Resend may have taken it before the connection broke.
    return fail(
      502,
      `No answer from the email service (Resend), so it may have been sent.${again}`,
      { maybeSent: true },
    );
  }

  // Resend has it: from here on the answer is "sent", also when the copy for the Sent folder can't be written.
  try {
    const prefix = `m/${id}`;
    const copy = extras.copyText ?? text;
    if (copy) await env.STORE.put(`${prefix}/body.txt`, copy, { httpMetadata: { contentType: "text/plain; charset=utf-8" } });
    const stmts: D1PreparedStatement[] = [
      env.DB.prepare(
        `INSERT INTO messages (id, mailbox, folder, in_reply_to, refs, provider_id, from_addr, from_name, to_json, cc_json,
           subject, snippet, date, created_at, seen, has_text, has_attachments, size, expires_at)
         VALUES (?1, ?2, 'sent', ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, ?12, ?12, 1, ?13, ?14, ?15, ?16)`,
      ).bind(
        id,
        session.mailbox,
        headers["In-Reply-To"] ?? null,
        headers["References"] ?? null,
        providerId,
        session.mailbox,
        fromPerson.name,
        JSON.stringify(to.ok),
        JSON.stringify([...cc.ok, ...bcc.ok.map((p) => ({ ...p, bcc: true }))]),
        payload.subject,
        snippetOf(copy, ""),
        now,
        copy ? 1 : 0,
        files.length ? 1 : 0,
        copy.length + bytes,
        extras.copyDays ? now + extras.copyDays * DAY_MS : null,
      ),
    ];
    for (const [i, f] of files.entries()) {
      const key = `${prefix}/a/${i}`;
      await env.STORE.put(key, f.bytes, { httpMetadata: { contentType: f.contentType } });
      stmts.push(
        env.DB.prepare(
          `INSERT INTO attachments (id, message, idx, filename, content_type, size, content_id, inline, r2_key)
           VALUES (?1, ?2, ?3, ?4, ?5, ?6, '', 0, ?7)`,
        ).bind(`${id}-${i}`, id, i, f.filename, f.contentType, f.bytes.byteLength, key),
      );
    }
    await env.DB.batch(stmts);
  } catch (e) {
    console.error("sent, but the copy in Sent wasn't saved", id, e instanceof Error ? e.message : e);
    return json({ id, providerId, savedCopy: false });
  }
  return json({ id, providerId, savedCopy: true });
}
