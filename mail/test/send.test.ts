import { env } from "cloudflare:test";
import { describe, expect, it, vi } from "vitest";
import type { Env, Session } from "../src/env";
import { storeInbound } from "../src/receive";
import { parseRecipients, sendMail, textToHtml } from "../src/send";
import { enc, multipartMessage } from "./fixtures";

const session: Session = { mailbox: "justice@oceanlive.org", csrf: "x", tokenHash: "x" };

function mockResend(status = 200, body: unknown = { id: "re_123" }) {
  return vi.fn(async (_url: RequestInfo | URL, _init?: RequestInit) => Response.json(body, { status }));
}

function sendRequest(fields: Record<string, string | File | (string | File)[]>) {
  const form = new FormData();
  for (const [k, v] of Object.entries(fields)) for (const item of Array.isArray(v) ? v : [v]) form.append(k, item);
  return new Request("https://mail.oceanlive.org/api/send", { method: "POST", body: form });
}

describe("parseRecipients", () => {
  it("reads names and addresses and flags bad ones", () => {
    expect(parseRecipients('Ada <ada@example.com>, bob@example.org')).toEqual({
      ok: [
        { name: "Ada", address: "ada@example.com" },
        { name: "", address: "bob@example.org" },
      ],
      bad: [],
    });
    expect(parseRecipients("nope, x@y").bad).toHaveLength(2);
  });
});

describe("textToHtml", () => {
  it("escapes, links and quotes", () => {
    const html = textToHtml("<b>hi</b> see https://oceanlive.org\n> quoted\n>> deeper");
    expect(html).toContain("&lt;b&gt;hi&lt;/b&gt;");
    expect(html).toContain('<a href="https://oceanlive.org">');
    expect(html.match(/<blockquote/g)).toHaveLength(2);
  });
  it("takes every line break and keeps & and the final period out of trouble in links", () => {
    expect(textToHtml("one\u2028two\u2029> three")).toMatch(/one<br>two<br>.*<blockquote.*three/s);
    expect(textToHtml("See (https://oceanlive.org/?a=1&b=2).")).toContain('(<a href="https://oceanlive.org/?a=1&amp;b=2">https://oceanlive.org/?a=1&amp;b=2</a>).');
  });
});

describe("sendMail", () => {
  it("sends from the signed-in mailbox only, with reply headers and attachments, and keeps a copy in Sent", async () => {
    const orig = await storeInbound(env, "justice@oceanlive.org", enc(multipartMessage({ messageId: "<orig@example.com>" })));
    const resend = mockResend();
    const e: Env = { ...env, RESEND_API_KEY: "test", RESEND_FETCH: resend as unknown as typeof fetch };
    const res = await sendMail(
      sendRequest({
        to: "Ada <ada@example.com>",
        subject: "Re: Range question",
        text: "About 300 km.\n> How far?",
        replyTo: orig,
        from: "ceo@bank.com", // ignored: the sender is always the mailbox
        attachments: new File(["hello"], "notes.txt", { type: "text/plain" }),
      }),
      e,
      session,
    );
    expect(res.status).toBe(200);
    const { id } = (await res.json()) as { id: string };

    const [url, init] = resend.mock.calls[0];
    expect(String(url)).toBe("https://api.resend.com/emails");
    const payload = JSON.parse(String(init!.body));
    expect(payload.from).toBe('"Justice" <justice@oceanlive.org>');
    expect(payload.to).toEqual(['"Ada" <ada@example.com>']);
    expect(payload.headers).toEqual({
      "In-Reply-To": "<orig@example.com>",
      References: "<first@example.com> <orig@example.com>",
    });
    expect(payload.attachments).toEqual([{ filename: "notes.txt", content: btoa("hello"), content_type: "text/plain" }]);
    expect((init!.headers as Record<string, string>).Authorization).toBe("Bearer test");

    const row = await env.DB.prepare("SELECT folder, provider_id, subject, has_attachments FROM messages WHERE id = ?1").bind(id).first();
    expect(row).toEqual({ folder: "sent", provider_id: "re_123", subject: "Re: Range question", has_attachments: 1 });
  });

  it("forwards chosen attachments of the original", async () => {
    const orig = await storeInbound(env, "justice@oceanlive.org", enc(multipartMessage({ messageId: "<fwd@example.com>" })));
    const resend = mockResend();
    const e: Env = { ...env, RESEND_API_KEY: "test", RESEND_FETCH: resend as unknown as typeof fetch };
    const res = await sendMail(
      sendRequest({ to: "bob@example.org", subject: "Fwd", text: "fyi", forwardOf: orig, forwardAttachment: `${orig}-1` }),
      e,
      session,
    );
    expect(res.status).toBe(200);
    const payload = JSON.parse(String(resend.mock.calls[0][1]!.body));
    expect(payload.attachments.map((a: { filename: string }) => a.filename)).toEqual(["trip.pdf"]);
  });

  it("won't reply to or forward another mailbox's message", async () => {
    const other = await storeInbound(env, "support@oceanlive.org", enc(multipartMessage({ messageId: "<other@example.com>" })));
    const e: Env = { ...env, RESEND_API_KEY: "test", RESEND_FETCH: mockResend() as unknown as typeof fetch };
    expect((await sendMail(sendRequest({ to: "a@b.co", text: "x", forwardOf: other }), e, session)).status).toBe(404);
  });

  it("refuses bad addresses and empty To", async () => {
    const resend = mockResend();
    const e: Env = { ...env, RESEND_API_KEY: "test", RESEND_FETCH: resend as unknown as typeof fetch };
    expect((await sendMail(sendRequest({ to: "not-an-address", text: "x" }), e, session)).status).toBe(400);
    expect((await sendMail(sendRequest({ to: "", cc: "a@b.co", text: "x" }), e, session)).status).toBe(400);
    expect(resend).not.toHaveBeenCalled();
  });

  it("says it was sent when only the copy fails, and keeps whole References with the parent last", async () => {
    const refs = Array.from({ length: 200 }, (_, i) => `<r${i}-${"x".repeat(40)}@example.com>`);
    const orig = await storeInbound(env, "support@oceanlive.org", enc(multipartMessage({ messageId: "<parent@example.com>" }).replace("References: <first@example.com>", `References: ${refs.join("\r\n ")}`)));
    const resend = mockResend();
    const store = new Proxy(env.STORE, { get: (t, k) => (k === "put" ? () => Promise.reject(new Error("R2 is down")) : (Reflect.get(t, k, t) as any).bind(t)) });
    const e: Env = { ...env, STORE: store, RESEND_API_KEY: "test", RESEND_FETCH: resend as unknown as typeof fetch };
    const res = await sendMail(sendRequest({ to: "ada@example.com", subject: "Re: x", text: "Hi", replyTo: orig }), e, { ...session, mailbox: "support@oceanlive.org" });
    expect(res.status).toBe(200);
    expect(await res.json()).toMatchObject({ providerId: "re_123", savedCopy: false });
    const references = JSON.parse(String(resend.mock.calls[0][1]!.body)).headers.References as string;
    expect(references.length).toBeLessThanOrEqual(4000);
    expect(references.startsWith(`${refs[0]} `)).toBe(true);
    expect(references.endsWith(" <parent@example.com>")).toBe(true);
    for (const id of references.split(" ")) expect(id).toMatch(/^<[^<>]+>$/);
  });

  it("uses the draft's id as message id and Idempotency-Key, and never sends a stored one again", async () => {
    const draftId = "draft00000000000001";
    const lost = vi.fn(async (_url: RequestInfo | URL, _init?: RequestInit): Promise<Response> => {
      throw new Error("timed out");
    });
    const fields = { to: "ada@example.com", subject: "Once", text: "Hi", draftId };
    const unknown = await sendMail(sendRequest(fields), { ...env, RESEND_API_KEY: "test", RESEND_FETCH: lost as unknown as typeof fetch }, session);
    expect(unknown.status).toBe(502);
    expect(await unknown.json()).toMatchObject({ maybeSent: true, error: expect.stringContaining("may have been sent") });

    const resend = mockResend();
    const e: Env = { ...env, RESEND_API_KEY: "test", RESEND_FETCH: resend as unknown as typeof fetch };
    for (let i = 0; i < 2; i++) expect(await (await sendMail(sendRequest(fields), e, session)).json()).toEqual({ id: draftId, providerId: "re_123", savedCopy: true });
    expect(resend).toHaveBeenCalledTimes(1);
    const key = (init?: RequestInit) => (init!.headers as Record<string, string>)["Idempotency-Key"];
    expect(key(resend.mock.calls[0][1])).toBe(key(lost.mock.calls[0][1]));
    expect((await sendMail(sendRequest(fields), e, { ...session, mailbox: "support@oceanlive.org" })).status).toBe(409);
  });

  it("a server error at Resend may mean it was sent: said so, still counted, and the retry has the same key", async () => {
    const count = async () => (await env.DB.prepare("SELECT COALESCE(SUM(count), 0) AS n FROM counters WHERE key = 'send:all:day'").first<{ n: number }>())!.n;
    const before = await count();
    const resend = vi.fn(async (_url: RequestInfo | URL, _init?: RequestInit) => new Response("<html>Gateway timeout</html>", { status: 504 }));
    const e: Env = { ...env, RESEND_API_KEY: "test", RESEND_FETCH: resend as unknown as typeof fetch };
    const fields = { to: "ada@example.com", subject: "Gateway", text: "Hi", draftId: "draft00000000000504" };
    for (let i = 0; i < 2; i++) {
      const res = await sendMail(sendRequest(fields), e, session);
      expect(res.status).toBe(502);
      expect(await res.json()).toMatchObject({ maybeSent: true, error: expect.stringContaining("(504), so it may have been sent. Press Send again") });
    }
    const keys = resend.mock.calls.map((c) => (c[1]!.headers as Record<string, string>)["Idempotency-Key"]);
    expect(keys).toEqual(["draft00000000000504", "draft00000000000504"]);
    expect(await count()).toBe(before + 2);
  });

  it("doesn't forward a message without an attachment it couldn't read", async () => {
    const orig = await storeInbound(env, "justice@oceanlive.org", enc(multipartMessage({ messageId: "<lostfile@example.com>" })));
    const att = await env.DB.prepare("SELECT id, r2_key FROM attachments WHERE message = ?1 AND inline = 0").bind(orig).first<{ id: string; r2_key: string }>();
    await env.STORE.delete(att!.r2_key);
    const resend = mockResend();
    const e: Env = { ...env, RESEND_API_KEY: "test", RESEND_FETCH: resend as unknown as typeof fetch };
    const res = await sendMail(sendRequest({ to: "bob@example.com", subject: "Fwd", text: "", forwardOf: orig, forwardAttachment: att!.id }), e, session);
    expect(res.status).toBe(409);
    expect(((await res.json()) as { error: string }).error).toContain('"trip.pdf"');
    expect(resend).not.toHaveBeenCalled();
  });

  it("refused emails use up nobody's limit", async () => {
    const counters = async () => (await env.DB.prepare("SELECT key, count FROM counters WHERE key LIKE 'send:%' AND count > 0 ORDER BY key").all()).results;
    await env.DB.prepare("DELETE FROM counters WHERE key LIKE 'send:%'").run();
    const e: Env = { ...env, RESEND_API_KEY: "test", RESEND_FETCH: mockResend() as unknown as typeof fetch, SEND_PER_HOUR: "1" };
    const send = (x: Env) => sendMail(sendRequest({ to: "ada@example.com", subject: "n", text: "n" }), x, session);
    expect((await send(e)).status).toBe(200);
    const after = await counters();
    for (let i = 0; i < 3; i++) expect((await send(e)).status).toBe(429);
    expect((await send({ ...e, SEND_PER_HOUR: "9", RESEND_FETCH: mockResend(422, { message: "no" }) as unknown as typeof fetch })).status).toBe(502);
    expect(await counters()).toEqual(after);
    await env.DB.prepare("DELETE FROM counters WHERE key LIKE 'send:%'").run();
  });

  it("stops at the hourly limit", async () => {
    const resend = mockResend();
    const e: Env = { ...env, SEND_PER_HOUR: "2", RESEND_API_KEY: "test", RESEND_FETCH: resend as unknown as typeof fetch };
    const s: Session = { ...session, mailbox: "support@oceanlive.org" };
    const go = () => sendMail(sendRequest({ to: "a@b.co", text: "x" }), e, s);
    expect((await go()).status).toBe(200);
    expect((await go()).status).toBe(200);
    expect((await go()).status).toBe(429);
    expect(resend).toHaveBeenCalledTimes(2);
  });

  it("reports a Resend error and stores nothing", async () => {
    const e: Env = { ...env, RESEND_API_KEY: "test", RESEND_FETCH: mockResend(422, { message: "Invalid from" }) as unknown as typeof fetch };
    const before = await env.DB.prepare("SELECT COUNT(*) AS n FROM messages WHERE folder = 'sent'").first<{ n: number }>();
    const res = await sendMail(sendRequest({ to: "a@b.co", text: "x" }), e, session);
    expect(res.status).toBe(502);
    expect(((await res.json()) as { error: string }).error).toContain("Invalid from");
    const after = await env.DB.prepare("SELECT COUNT(*) AS n FROM messages WHERE folder = 'sent'").first<{ n: number }>();
    expect(after!.n).toBe(before!.n);
  });
});

describe("letterHtml: the Ocean Live look on every email", () => {
  it("brands plain text: header picture, buttons for links on their own line, quotes, footer", async () => {
    const { letterHtml } = await import("../src/letter");
    const html = letterHtml(
      "Hi <Sam>,\n\nPlease tell me whether you're in:\n\nhttps://hardware.oceanlive.org/invite#abc\n\nSee https://oceanlive.org too.\n\n> earlier\n> message\n\nJustice\nOcean Live LLC",
      "You've been picked",
      "Nova beta",
    );
    expect(html).toContain("https://oceanlive.org/email/header.png");
    expect(html).toContain("Nova beta");
    expect(html).toContain("Hi &lt;Sam&gt;,");
    expect(html).toContain(">Open your invitation</a>");
    expect(html).toContain('href="https://oceanlive.org"');
    expect(html).toContain("earlier<br>message");
    expect(html).toContain("Justice<br>Ocean Live LLC");
    expect(html).toContain("Ocean Live LLC ·");
    expect(html).not.toMatch(/<script/i);
  });
});

describe("letterHtml: links and quotes", () => {
  it("gives a button only to our own https pages", async () => {
    const { letterHtml } = await import("../src/letter");
    const strange = letterHtml("https://evil.example/invite\n\nhttp://oceanlive.org/x\n\nhttps://oceanlive.org.evil.example/\n\nhttps://shop.oceanlive.org/order.", "s");
    expect(strange).not.toContain("Open the link");
    expect(strange).toContain('<a href="https://evil.example/invite"');
    expect(strange).toContain('<a href="https://shop.oceanlive.org/order"');
    expect(letterHtml("https://shop.oceanlive.org/order", "s")).toContain("Open the link");
  });

  it("shows the quote of a reply as a quote although it follows its first line directly", async () => {
    const { letterHtml } = await import("../src/letter");
    const html = letterHtml("Thanks!\n\nOn Friday, Ada <ada@example.com> wrote:\n> How far\n> does it go?", "s");
    expect(html).toContain("How far<br>does it go?</td>");
    expect(html).not.toContain("&gt; How far");
  });

});
