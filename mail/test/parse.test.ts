import { env } from "cloudflare:test";
import { describe, expect, it, vi } from "vitest";
import type { Env } from "../src/env";
import { messageBody } from "../src/messages";
import { authWarning, handleEmail, mailboxFor, storeInbound } from "../src/receive";
import { canonicalAddress, fitReferences, htmlToText, linkify, snippetOf, splitLines, trimUrl } from "../src/util";
import { enc, multipartMessage, PNG_B64 } from "./fixtures";

describe("addresses", () => {
  it("canonicalises recipients and drops +tags", () => {
    expect(canonicalAddress(" Justice+cars@OceanLive.org ")).toBe("justice@oceanlive.org");
    expect(canonicalAddress("not an address")).toBe("");
    expect(canonicalAddress("a@b@c.org")).toBe("");
  });
  it("only accepts our domain", () => {
    expect(mailboxFor("support@oceanlive.org", "oceanlive.org")).toBe("support@oceanlive.org");
    expect(mailboxFor("support@oceanlive.org.evil.com", "oceanlive.org")).toBe("");
    expect(mailboxFor("x@notoceanlive.org", "oceanlive.org")).toBe("");
  });
});

describe("authWarning", () => {
  it("warns on DMARC fail and on SPF fail without DKIM", () => {
    const h = (v: string) => ({ headers: [{ key: "authentication-results", originalKey: "Authentication-Results", value: v }] });
    expect(authWarning(h("mx.cloudflare.net; dmarc=fail header.from=bank.com"))).toMatch(/DMARC/);
    expect(authWarning(h("mx.cloudflare.net; spf=fail; dkim=none"))).toMatch(/SPF/);
    expect(authWarning(h("mx.cloudflare.net; spf=fail; dkim=pass"))).toBe("");
    expect(authWarning(h("mx.cloudflare.net; spf=pass; dkim=pass; dmarc=pass"))).toBe("");
  });
  it("believes only the top header, and only when Cloudflare wrote it", () => {
    const h = (...v: [string, string][]) => ({ headers: v.map(([key, value]) => ({ key, originalKey: key, value })) });
    // The sender adds a header that would clear (or cause) the warning: ours stands above it.
    expect(authWarning(h(["authentication-results", "mx.cloudflare.net; spf=fail; dkim=none"], ["authentication-results", "mx.cloudflare.net; dkim=pass"]))).toMatch(/SPF/);
    expect(authWarning(h(["authentication-results", "mx.cloudflare.net; dmarc=pass"], ["authentication-results", "x; dmarc=fail"]))).toBe("");
    expect(authWarning(h(["arc-authentication-results", "i=1; mx.cloudflare.net; dmarc=fail"], ["authentication-results", "mx.cloudflare.net; dmarc=pass"]))).toBe("");
    expect(authWarning(h(["authentication-results", "mx.cloudflare.net.evil.example; dmarc=fail"]))).toBe("");
  });
  it("reads the headers of a real message from the top", async () => {
    const forged = "Authentication-Results: mx.cloudflare.net; dkim=pass; spf=pass; dmarc=pass\r\n";
    const raw = `Authentication-Results: mx.cloudflare.net;\r\n dkim=none; dmarc=fail header.from=bank.com\r\n${forged}${multipartMessage({ messageId: "<forged@example.com>" })}`;
    const id = await storeInbound(env, "justice@oceanlive.org", enc(raw));
    const row = await env.DB.prepare("SELECT auth_warning FROM messages WHERE id = ?1").bind(id).first<{ auth_warning: string }>();
    expect(row!.auth_warning).toMatch(/DMARC/);
  });
});

describe("storeInbound", () => {
  it("parses a multipart message into D1 and R2", async () => {
    const id = await storeInbound(env, "justice@oceanlive.org", enc(multipartMessage()));
    const row = await env.DB.prepare("SELECT * FROM messages WHERE id = ?1").bind(id).first<Record<string, unknown>>();
    expect(row).toMatchObject({
      mailbox: "justice@oceanlive.org",
      folder: "inbox",
      from_addr: "ada@example.com",
      from_name: "Ada Driver",
      subject: "Range question — winter",
      message_id: "<abc123@example.com>",
      in_reply_to: "<first@example.com>",
      has_html: 1,
      has_text: 1,
      has_attachments: 1,
      seen: 0,
    });
    expect(row!.snippet).toBe("Hi! How far does the Ocean go in winter?");
    expect(JSON.parse(String(row!.to_json))).toEqual([{ name: "Justice", address: "justice@oceanlive.org" }]);
    expect(JSON.parse(String(row!.cc_json))).toEqual([{ name: "", address: "support@oceanlive.org" }]);
    expect(row!.date).toBe(Date.parse("2026-11-13T10:00:00Z"));

    const { results: atts } = await env.DB.prepare("SELECT * FROM attachments WHERE message = ?1 ORDER BY idx").bind(id).all<Record<string, unknown>>();
    expect(atts).toHaveLength(2);
    expect(atts[0]).toMatchObject({ content_type: "image/png", content_id: "logo@ex", inline: 1 });
    expect(atts[1]).toMatchObject({ filename: "trip.pdf", content_type: "application/pdf", inline: 0 });
    expect(await (await env.STORE.get(String(atts[1].r2_key)))!.text()).toBe("%PDF-1.4 fake");
    expect(await (await env.STORE.get(`m/${id}/body.txt`))!.text()).toContain("winter");
    expect(await env.STORE.head(`m/${id}/raw.eml`)).not.toBeNull();
  });

  it("stores a duplicate delivery only once", async () => {
    const raw = enc(multipartMessage({ messageId: "<dup@example.com>" }));
    const a = await storeInbound(env, "justice@oceanlive.org", raw);
    const b = await storeInbound(env, "justice@oceanlive.org", raw);
    expect(b).toBe(a);
  });

  it("stores a different message that reuses a known Message-ID", async () => {
    const a = await storeInbound(env, "justice@oceanlive.org", enc(multipartMessage({ messageId: "<reused@example.com>" })));
    const other = multipartMessage({ messageId: "<reused@example.com>" }).replace("How far does the Ocean go", "How much is the Buoy");
    const b = await storeInbound(env, "justice@oceanlive.org", enc(other));
    expect(b).not.toBe(a);
    // The same one again, through another mail server (more Received headers): still one message.
    const again = `Received: from relay.example by mx.cloudflare.net; Fri, 13 Nov 2026 10:05:00 +0000\r\n${multipartMessage({ messageId: "<reused@example.com>" })}`;
    expect(await storeInbound(env, "justice@oceanlive.org", enc(again))).toBe(a);
  });

  it("deletes the files again when the message can't be stored, and the next try works", async () => {
    const raw = enc(multipartMessage({ messageId: "<cutoff@example.com>" }));
    const before = (await env.STORE.list({ prefix: "m/" })).objects.length;
    let puts = 0;
    const store = new Proxy(env.STORE, {
      get: (t, k) => {
        const v = Reflect.get(t, k, t) as unknown;
        if (k === "put") return async (...a: Parameters<R2Bucket["put"]>) => (++puts > 3 ? Promise.reject(new Error("R2 is down")) : t.put(...a));
        return typeof v === "function" ? v.bind(t) : v;
      },
    });
    await expect(storeInbound({ ...env, STORE: store } as Env, "justice@oceanlive.org", raw)).rejects.toThrow("R2 is down");
    expect((await env.STORE.list({ prefix: "m/" })).objects.length).toBe(before);
    const id = await storeInbound(env, "justice@oceanlive.org", raw);
    expect(await env.STORE.head(`m/${id}/raw.eml`)).not.toBeNull();
  });

  it("lists attachments that only carry a Content-ID, and hides only pictures the HTML shows", async () => {
    const part = (type: string, cid: string, name: string) =>
      ["--b", `Content-Type: ${type}; name="${name}"`, `Content-ID: <${cid}>`, "Content-Disposition: inline", "Content-Transfer-Encoding: base64", "", PNG_B64].join("\r\n");
    const raw = [
      "From: ada@example.com",
      "To: justice@oceanlive.org",
      "Subject: From a phone",
      "Message-ID: <apple@example.com>",
      'Content-Type: multipart/related; boundary="b"',
      "",
      "--b",
      "Content-Type: text/html; charset=utf-8",
      "",
      '<p>Hi <img src="cid:shown@x"> <img src="cid:50%off@x"> <a href="cid:doc@x">doc</a></p>',
      part("image/png", "shown@x", "shown.png"),
      part("image/png", "50%off@x", "percent.png"),
      part("image/png", "unused@x", "photo.png"),
      part("application/pdf", "doc@x", "contract.pdf"),
      "--b--",
      "",
    ].join("\r\n");
    const id = await storeInbound(env, "justice@oceanlive.org", enc(raw));
    const { results } = await env.DB.prepare("SELECT filename, inline FROM attachments WHERE message = ?1 ORDER BY idx").bind(id).all();
    expect(results).toEqual([
      { filename: "shown.png", inline: 1 },
      { filename: "percent.png", inline: 1 },
      { filename: "photo.png", inline: 0 },
      { filename: "contract.pdf", inline: 0 },
    ]);
    expect(await env.DB.prepare("SELECT has_attachments FROM messages WHERE id = ?1").bind(id).first()).toEqual({ has_attachments: 1 });
  });

  it("lists the pictures that no longer fit into the body", async () => {
    const big = `${"A".repeat(76)}\r\n`.repeat(73_000); // 4.2 MB of zeros in base64: two fit into the 10 MB of a body, three don't
    const raw = [
      "From: ada@example.com",
      "To: justice@oceanlive.org",
      "Subject: Three photos",
      "Message-ID: <three@example.com>",
      'Content-Type: multipart/related; boundary="b"',
      "",
      "--b",
      "Content-Type: text/html; charset=utf-8",
      "",
      '<p><img src="cid:p1@x"><img src="cid:p2@x"><img src="cid:p3@x"></p>',
      ...[0, 1, 2, 3].map((i) => ["--b", `Content-Type: image/png; name="p${i}.png"`, `Content-ID: <p${i}@x>`, "Content-Transfer-Encoding: base64", "", big].join("\r\n")),
      "--b--",
      "",
    ].join("\r\n");
    const id = await storeInbound(env, "justice@oceanlive.org", enc(raw));
    const { results } = await env.DB.prepare("SELECT filename, inline FROM attachments WHERE message = ?1 ORDER BY idx").bind(id).all();
    // p0 isn't in the HTML, so it takes no room from the ones that are; p3 no longer fits.
    expect(results).toEqual([
      { filename: "p0.png", inline: 0 },
      { filename: "p1.png", inline: 1 },
      { filename: "p2.png", inline: 1 },
      { filename: "p3.png", inline: 0 },
    ]);
    const body = await (await messageBody(new URL("https://x/"), env, { mailbox: "justice@oceanlive.org", csrf: "", tokenHash: "" }, id)).text();
    expect(body.match(/data:image\/png/g)).toHaveLength(2);
  }, 20_000);

  it("keeps a message it can't parse as a downloadable original", async () => {
    const id = await storeInbound(env, "justice@oceanlive.org", enc("not really mime\r\n\r\n"));
    const row = await env.DB.prepare("SELECT folder FROM messages WHERE id = ?1").bind(id).first();
    expect(row).toMatchObject({ folder: "inbox" });
  });
});

describe("handleEmail", () => {
  function fakeMessage(to: string, raw: string, rawSize = raw.length) {
    return {
      from: "ada@example.com",
      to,
      raw: new Response(raw).body!,
      rawSize,
      headers: new Headers(),
      setReject: vi.fn(),
      forward: vi.fn(),
      reply: vi.fn(),
    } as unknown as ForwardableEmailMessage & { setReject: ReturnType<typeof vi.fn> };
  }

  it("rejects addresses that are not mailboxes", async () => {
    const msg = fakeMessage("nobody@oceanlive.org", multipartMessage());
    await handleEmail(msg, env);
    expect(msg.setReject).toHaveBeenCalledOnce();
  });

  it("rejects oversized mail", async () => {
    const msg = fakeMessage("justice@oceanlive.org", "x", 30 * 1024 * 1024);
    await handleEmail(msg, env);
    expect(msg.setReject).toHaveBeenCalledOnce();
  });

  it("stores mail for a mailbox, +tags included", async () => {
    const msg = fakeMessage("Support+fsk@oceanlive.org", multipartMessage({ messageId: "<tag@example.com>" }));
    await handleEmail(msg, env);
    expect(msg.setReject).not.toHaveBeenCalled();
    const row = await env.DB.prepare("SELECT mailbox FROM messages WHERE message_id = '<tag@example.com>'").first();
    expect(row).toEqual({ mailbox: "support@oceanlive.org" });
  });
});

describe("text helpers", () => {
  it("splits lines on every kind of line break", () => {
    expect(splitLines("a\r\nb\rc\nd\u2028e\u2029f")).toEqual(["a", "b", "c", "d", "e", "f"]);
  });

  it("ends a link before the punctuation of the sentence", () => {
    expect(trimUrl("https://oceanlive.org/a.")).toBe("https://oceanlive.org/a");
    expect(trimUrl("https://oceanlive.org/a?b=1).")).toBe("https://oceanlive.org/a?b=1");
    expect(trimUrl("https://en.wikipedia.org/wiki/Ocean_(car)")).toBe("https://en.wikipedia.org/wiki/Ocean_(car)");
    expect(linkify("<b> (see https://x.org/?a=1&b=2).", (u) => `[${u}]`)).toBe("&lt;b&gt; (see [https://x.org/?a=1&b=2]).");
  });

  it("keeps whole Message-IDs: the first, the newest that fit, and always the last", () => {
    expect(fitReferences([])).toBe("");
    expect(fitReferences(["<1@x>", "<2@x>", "<3@x>"], 100)).toBe("<1@x> <2@x> <3@x>");
    expect(fitReferences(["<1@x>", "<2@x>", "<3@x>", "<4@x>"], 17)).toBe("<1@x> <3@x> <4@x>");
    const many = Array.from({ length: 300 }, (_, i) => `<${i}-${"a".repeat(30)}@example.com>`);
    const fit = fitReferences(many);
    expect(fit.length).toBeLessThanOrEqual(4000);
    expect(fit.startsWith(`${many[0]} `)).toBe(true);
    expect(fit.endsWith(` ${many[299]}`)).toBe(true);
  });

  it("reads the words of an HTML email", () => {
    const html = "<head><title>x</title><style>p{}</style></head><!-- no --><p>Hello&nbsp;Ada,</p><p>5 &lt; 6 &amp;lt; <b>bold</b><br>next</p><script>alert(1)</script>";
    expect(htmlToText(html)).toBe("Hello Ada,\n\n5 < 6 &lt; bold\nnext");
    expect(snippetOf("", html)).toBe("Hello Ada, 5 < 6 &lt; bold next");
    expect(htmlToText("a < b <style>never closed")).toBe("a < b never closed");
  });

  it("decodes the named characters emails use, and leaves unknown ones", () => {
    expect(htmlToText("&euro;12.50 &ndash; f&uuml;r Sie&hellip; it&rsquo;s &copy; 2026 &Uuml;&szlig;&ouml;")).toBe("€12.50 – für Sie… it’s © 2026 Üßö");
    expect(htmlToText("soft&shy;ly&zwnj; &nosuch; &valueOf; AT&T; &AMP;&amp;")).toBe("softly &nosuch; &valueOf; AT&T; &&");
  });

  it("keeps the address of a link when asked, once", () => {
    const html =
      '<p><a class="b" href="https://shop.example/track?a=1&amp;b=2">Track your parcel</a> or see <a href=\'https://shop.example/\'>shop.example</a></p>' +
      '<a href="https://x.example/p"><img src="x"></a><a href="mailto:a@b.co">Write</a> <a href="javascript:alert(1)">No</a>';
    expect(htmlToText(html, undefined, true)).toBe("Track your parcel <https://shop.example/track?a=1&b=2> or see shop.example\nWrite No");
    expect(htmlToText(html)).toBe("Track your parcel or see shop.example\nWrite No");
  });

  it("stays quick on hostile markup", () => {
    const started = performance.now();
    for (const piece of ["<", "<!--", "<style", "<style>", "</", "&", " ", "\n", "<a ", "<a href=", '<a href="http://a.b">x</a>']) htmlToText(piece.repeat(400_000), undefined, true);
    snippetOf(" ".repeat(2_000_000), "");
    linkify("https://".repeat(100_000), (u) => u);
    trimUrl(`https://x${")".repeat(500_000)}`);
    expect(performance.now() - started).toBeLessThan(5000);
  });
});
