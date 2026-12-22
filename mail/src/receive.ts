/** Incoming mail from Cloudflare Email Routing: parse, store in R2 + D1, or reject unknown addresses. */
import PostalMime, { type Address, type Email } from "postal-mime";
import type { Env } from "./env";
import { MAX_INLINE_BYTES, purgeFiles } from "./messages";
import { cidReferences, EMBEDDABLE_IMAGE } from "./sanitize";
import { canonicalAddress, fitReferences, messageIds, oneLine, sha256, snippetOf } from "./util";

/** Cloudflare Email Routing accepts up to 25 MiB; refuse anything bigger outright. */
export const MAX_INBOUND = 25 * 1024 * 1024;

export interface Person {
  name: string;
  address: string;
}

export function flattenAddresses(list: Address[] | Address | undefined): Person[] {
  const arr = !list ? [] : Array.isArray(list) ? list : [list];
  const out: Person[] = [];
  for (const a of arr) {
    if ("group" in a && Array.isArray(a.group)) {
      for (const m of a.group) out.push({ name: oneLine(m.name, 200), address: oneLine(m.address, 254) });
    } else if ("address" in a) {
      out.push({ name: oneLine(a.name, 200), address: oneLine(a.address, 254) });
    }
  }
  return out.filter((p) => p.address || p.name);
}

/** The mailbox a message is for, or "" when it is not on our domain. */
export function mailboxFor(rcpt: string, domain: string): string {
  const a = canonicalAddress(rcpt);
  return a && a.endsWith(`@${domain.toLowerCase()}`) ? a : "";
}

/**
 * A short warning when the receiving server says the sender failed authentication. Only the first
 * Authentication-Results header counts, and only when Cloudflare wrote it: Email Routing puts its own on top, and
 * anything below it (or in an ARC header) can come from the sender.
 * https://developers.cloudflare.com/email-service/api/route-emails/email-handler/#authentication-results
 */
export function authWarning(email: Pick<Email, "headers">): string {
  const first = email.headers.find((h) => h.key === "authentication-results")?.value.toLowerCase() ?? "";
  if (!/^\s*mx\.cloudflare\.net(?=[\s;]|$)/.test(first)) return "";
  if (/\bdmarc=fail\b/.test(first)) return "The sender's domain says it did not send this (DMARC failed). It may be fake.";
  if (/\bspf=fail\b/.test(first) && !/\bdkim=pass\b/.test(first)) {
    return "This message could not be verified as coming from the sender's domain (SPF failed, no valid DKIM).";
  }
  return "";
}

function stripBrackets(id: string | undefined): string {
  return oneLine(id ?? "", 500);
}

export async function handleEmail(message: ForwardableEmailMessage, env: Env): Promise<void> {
  const mailbox = mailboxFor(message.to, env.MAIL_DOMAIN);
  const known = mailbox
    ? await env.DB.prepare("SELECT 1 FROM mailboxes WHERE address = ?1").bind(mailbox).first()
    : null;
  if (!known) {
    message.setReject("550 5.1.1 There is no mailbox with that address at this domain.");
    return;
  }
  if (message.rawSize > MAX_INBOUND) {
    message.setReject("552 5.3.4 Message too big for this mailbox (25 MB limit).");
    return;
  }
  const raw = new Uint8Array(await new Response(message.raw).arrayBuffer());
  await storeInbound(env, mailbox, raw);
}

/** 19 base36 characters from a hash: the same shape as newId(), so it works everywhere a message id does. */
async function hashId(parts: (string | Uint8Array)[]): Promise<string> {
  const hashes = await Promise.all(parts.map((p) => sha256(p)));
  const digest = new Uint8Array(await sha256(new Uint8Array(await new Blob(hashes).arrayBuffer())));
  let n = 0n;
  for (const b of digest) n = (n << 8n) | BigInt(b);
  return (n % 36n ** 19n).toString(36).padStart(19, "0");
}

/**
 * The id of an incoming message comes from what the sender sent, so a repeated delivery of the same message gets the
 * same id and is stored once, and a delivery that was cut off is written over the same files by the next try. The
 * Message-ID alone isn't enough: the sender picks it, and another message with a known one would be dropped. The
 * headers mail servers add on the way (Received, ARC) differ per try and aren't part of it. Without a Message-ID only
 * the same bytes count as the same message.
 */
async function inboundId(mailbox: string, raw: Uint8Array, email: Email | null): Promise<string> {
  const messageId = stripBrackets(email?.messageId);
  if (!email || !messageId) return hashId([mailbox, raw]);
  const head = [messageId, email.date ?? "", email.subject ?? "", email.from ?? null, email.to ?? null, email.cc ?? null];
  const parts: (string | Uint8Array)[] = [mailbox, JSON.stringify(head), email.text ?? "", email.html ?? ""];
  for (const a of email.attachments) parts.push(`${a.filename ?? ""}|${a.mimeType}`, attachmentBytes(a.content));
  return hashId(parts);
}

function attachmentBytes(content: ArrayBuffer | Uint8Array | string): Uint8Array {
  if (typeof content === "string") return new TextEncoder().encode(content);
  return content instanceof Uint8Array ? content : new Uint8Array(content);
}

/** Parse and store one message. Returns its id; the same message delivered twice is stored once. */
export async function storeInbound(env: Env, mailbox: string, raw: Uint8Array, now = Date.now()): Promise<string> {
  let email: Email | null = null;
  try {
    email = await PostalMime.parse(raw, { maxNestingDepth: 50 });
  } catch {
    email = null;
  }

  const id = await inboundId(mailbox, raw, email);
  const exists = () => env.DB.prepare("SELECT 1 AS ok FROM messages WHERE id = ?1").bind(id).first();
  if (await exists()) return id;
  try {
    await writeInbound(env, mailbox, id, raw, email, now);
  } catch (e) {
    // Another delivery of the same message got there first: its files stay.
    if (await exists()) return id;
    await purgeFiles(env, id).catch((x) => console.error("clean-up after a failed delivery", id, x instanceof Error ? x.message : x));
    throw e;
  }
  return id;
}

/** Works everything out first, then writes the files, then the rows. */
async function writeInbound(env: Env, mailbox: string, id: string, raw: Uint8Array, email: Email | null, now: number): Promise<void> {
  const prefix = `m/${id}`;
  const putRaw = () => env.STORE.put(`${prefix}/raw.eml`, raw, { httpMetadata: { contentType: "message/rfc822" } });
  if (!email) {
    await putRaw();
    await env.DB.prepare(
      `INSERT INTO messages (id, mailbox, folder, subject, snippet, date, created_at, size, has_text)
       VALUES (?1, ?2, 'inbox', ?3, ?4, ?5, ?5, ?6, 0)`,
    )
      .bind(id, mailbox, "(This message couldn't be read)", "Download the original to open it in another app.", now, raw.byteLength)
      .run();
    return;
  }

  const text = email.text ?? "";
  const html = email.html ?? "";
  const shown = cidReferences(html);
  const stmts: D1PreparedStatement[] = [];
  const files: { key: string; bytes: Uint8Array; contentType: string }[] = [];
  let visibleAttachments = 0;
  // What is left for pictures in the body: the same rule and order as messageBody().
  let inlineRoom = MAX_INLINE_BYTES;
  for (const [i, att] of email.attachments.entries()) {
    const key = `${prefix}/a/${i}`;
    const bytes = attachmentBytes(att.content);
    const size = bytes.byteLength;
    const contentType = oneLine(att.mimeType || "application/octet-stream", 200);
    files.push({ key, bytes, contentType });
    const cid = oneLine(att.contentId ?? "", 500).replace(/^<|>$/g, "").toLowerCase();
    // Inline means the body shows it. Anything else with a Content-ID (a PDF from Apple Mail, a picture the HTML
    // never uses, one that no longer fits) is listed as an attachment, or nobody would ever see it.
    const inline = cid && shown.has(cid) && EMBEDDABLE_IMAGE.test(contentType) && size <= inlineRoom ? 1 : 0;
    if (inline) inlineRoom -= size;
    else visibleAttachments++;
    stmts.push(
      env.DB.prepare(
        `INSERT INTO attachments (id, message, idx, filename, content_type, size, content_id, inline, r2_key)
         VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9)`,
      ).bind(`${id}-${i}`, id, i, oneLine(att.filename ?? "", 255) || `attachment-${i + 1}`, contentType, size, cid, inline, key),
    );
  }

  const from = flattenAddresses(email.from)[0] ?? { name: "", address: "" };
  const replyTo = flattenAddresses(email.replyTo)[0]?.address ?? "";
  const date = Date.parse(email.date ?? "") || now;
  stmts.unshift(
    env.DB.prepare(
      `INSERT INTO messages (id, mailbox, folder, message_id, in_reply_to, refs, from_addr, from_name, reply_to,
         to_json, cc_json, subject, snippet, date, created_at, has_html, has_text, has_attachments, size, auth_warning)
       VALUES (?1, ?2, 'inbox', ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, ?12, ?13, ?14, ?15, ?16, ?17, ?18, ?19)`,
    ).bind(
      id,
      mailbox,
      stripBrackets(email.messageId),
      stripBrackets(email.inReplyTo),
      fitReferences(messageIds(email.references ?? "")),
      from.address,
      from.name,
      replyTo,
      JSON.stringify(flattenAddresses(email.to)),
      JSON.stringify(flattenAddresses(email.cc)),
      oneLine(email.subject ?? "", 500),
      snippetOf(text, html),
      date,
      now,
      html ? 1 : 0,
      text ? 1 : 0,
      visibleAttachments ? 1 : 0,
      raw.byteLength,
      authWarning(email),
    ),
  );

  await putRaw();
  if (text) await env.STORE.put(`${prefix}/body.txt`, text, { httpMetadata: { contentType: "text/plain; charset=utf-8" } });
  if (html) await env.STORE.put(`${prefix}/body.html`, html, { httpMetadata: { contentType: "text/html; charset=utf-8" } });
  for (const f of files) await env.STORE.put(f.key, f.bytes, { httpMetadata: { contentType: f.contentType } });
  await env.DB.batch(stmts);
}
