import { createExecutionContext, env, waitOnExecutionContext } from "cloudflare:test";
import { beforeAll, describe, expect, it, vi } from "vitest";
import { CODE_STRANGER_ATTEMPTS, googleEmail, REVIEW_NETWORK_FAILS, verifyJwt } from "../src/auth";
import worker, { type Env } from "../src/index";

// Signing in: codes that can't be guessed or used up by strangers, one account per person, and sign out everywhere.

const API = "https://api.oceanlive.org";
const WEB = "https://account.oceanlive.org";
const CLIENT_ID = "test-web-client.apps.googleusercontent.com";
const db = () => env.LOG_DB!;
const count = async (sql: string, ...args: unknown[]) => (await db().prepare(`SELECT COUNT(*) AS n FROM ${sql}`).bind(...args).first<{ n: number }>())!.n;

let n = 0;
const uniq = () => `${Date.now().toString(36)}${++n}`;
const ip = () => `198.51.100.${(++n % 250) + 1}-${uniq()}`;
const address = () => `signin-${uniq()}@example.org`;

let keys: CryptoKeyPair;
let jwk: JsonWebKey;
const KID = "signin-kid";
beforeAll(async () => {
  keys = (await crypto.subtle.generateKey(
    { name: "RSASSA-PKCS1-v1_5", modulusLength: 2048, publicExponent: new Uint8Array([1, 0, 1]), hash: "SHA-256" },
    true,
    ["sign", "verify"],
  )) as CryptoKeyPair;
  jwk = { ...((await crypto.subtle.exportKey("jwk", keys.publicKey)) as JsonWebKey), kid: KID, alg: "RS256", use: "sig" } as JsonWebKey;
});
const b64url = (bytes: Uint8Array | string) => {
  const b = typeof bytes === "string" ? new TextEncoder().encode(bytes) : bytes;
  let s = "";
  for (const x of b) s += String.fromCharCode(x);
  return btoa(s).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/, "");
};
async function idToken(claims: Record<string, unknown>) {
  const now = Math.floor(Date.now() / 1000);
  const head = b64url(JSON.stringify({ alg: "RS256", kid: KID, typ: "JWT" }));
  const body = b64url(JSON.stringify({ iss: "https://accounts.google.com", aud: CLIENT_ID, email_verified: true, iat: now, exp: now + 3600, ...claims }));
  const sig = await crypto.subtle.sign("RSASSA-PKCS1-v1_5", keys.privateKey, new TextEncoder().encode(`${head}.${body}`));
  return `${head}.${body}.${b64url(new Uint8Array(sig))}`;
}

function server(vars: Partial<Env> = {}) {
  const codes = new Map<string, string>();
  const resend = vi.fn(async (_url: RequestInfo | URL, init?: RequestInit) => {
    const body = JSON.parse(String(init?.body)) as { to: string[]; subject: string };
    codes.set(body.to[0], /^(\d{6}) /.exec(body.subject)![1]);
    return Response.json({ id: "re_1" });
  });
  const e: Env = {
    ...env,
    RESEND_API_KEY: "test",
    RESEND_FETCH: resend as unknown as typeof fetch,
    JWKS_FETCH: (async () => Response.json({ keys: [jwk] })) as unknown as typeof fetch,
    GOOGLE_WEB_CLIENT_ID: CLIENT_ID,
    SIGNIN_EMAILS_DAILY: "100000",
    ...vars,
  };
  const call = async (url: string, body?: unknown, headers: Record<string, string> = {}, method = "POST") => {
    const ctx = createExecutionContext();
    const init = method === "GET" ? { headers } : { method, headers: { "Content-Type": "application/json", ...headers }, body: JSON.stringify(body ?? {}) };
    const res = await worker.fetch(new Request(url, init), e, ctx);
    await waitOnExecutionContext(ctx);
    return res;
  };
  const start = async (email: string, net = ip()) => {
    const res = await call(`${API}/auth/email/start`, { email }, { "CF-Connecting-IP": net });
    return { status: res.status, body: (await res.json()) as { ok?: boolean; request?: string; error?: string; reason?: string } };
  };
  const verify = async (email: string, code: string, o: { request?: string; net?: string; headers?: Record<string, string> } = {}) => {
    const res = await call(`${API}/auth/email/verify`, { email, code, request: o.request }, { "CF-Connecting-IP": o.net ?? ip(), ...(o.headers ?? {}) });
    return { status: res.status, body: (await res.json()) as { token?: string; account?: { id: string; email: string }; error?: string } };
  };
  return { call, codes, resend, start, verify };
}
const wrong = (code: string) => (code === "111111" ? "222222" : "111111");

describe("email codes", () => {
  it("five wrong tries, also when they come at the same moment", async () => {
    const s = server();
    const email = address();
    const { body } = await s.start(email);
    const code = s.codes.get(email)!;
    const net = ip();
    const all = await Promise.all(Array.from({ length: 12 }, () => s.verify(email, wrong(code), { request: body.request, net })));
    expect(all.filter((r) => r.body.error === "wrong_code")).toHaveLength(5);
    expect(all.filter((r) => r.body.error === "code_expired")).toHaveLength(7);
    expect((await s.verify(email, code, { request: body.request, net })).body.error).toBe("code_expired");
  });

  it("strangers' wrong guesses don't use up the tries of the device that asked", async () => {
    const s = server();
    const email = address();
    const { body } = await s.start(email);
    const code = s.codes.get(email)!;
    // Each network has 5 tries, all of them together CODE_STRANGER_ATTEMPTS.
    for (let i = 0; i < CODE_STRANGER_ATTEMPTS / 5; i++) {
      const net = ip();
      for (let k = 0; k < 5; k++) expect((await s.verify(email, wrong(code), { net })).body.error).toBe("wrong_code");
      expect((await s.verify(email, wrong(code), { net })).body.error).toBe("code_expired");
    }
    expect((await s.verify(email, code)).body.error).toBe("code_expired");
    expect((await s.verify(email, code, { request: "made-up" })).body.error).toBe("code_expired");
    expect((await s.verify(email, code, { request: body.request })).status).toBe(200);
  });

  it("older apps that don't send the request ID still sign in, and a code works once", async () => {
    const s = server();
    const email = address();
    await s.start(email);
    const code = s.codes.get(email)!;
    expect((await s.verify(email, code)).status).toBe(200);
    expect((await s.verify(email, code)).body.error).toBe("code_expired");
  });

  it("one IPv6 customer (a /48) has five tries at a code, however many of its networks it uses", async () => {
    const s = server();
    const email = address();
    await s.start(email);
    const code = s.codes.get(email)!;
    const site = `2001:db8:${(++n).toString(16)}`;
    const all: (string | undefined)[] = [];
    for (let i = 1; i <= 12; i++) for (let k = 0; k < 5; k++) all.push((await s.verify(email, wrong(code), { net: `${site}:${i.toString(16)}::${k + 1}` })).body.error);
    expect(all.filter((e) => e === "wrong_code")).toHaveLength(5);
    // The owner's app sends no request ID, and its code still works.
    expect((await s.verify(email, code)).status).toBe(200);
  });

  it("the review code works as often as reviewers need it; only wrong ones are counted", async () => {
    const email = address();
    const s = server({ REVIEW_EMAIL: email, REVIEW_CODE: "135790" });
    const net = ip();
    for (let i = 0; i < 8; i++) {
      await s.start(email, net);
      expect((await s.verify(email, "135790", { net })).status).toBe(200);
    }
    const quiet = vi.spyOn(console, "warn").mockImplementation(() => undefined);
    await s.start(email, net);
    for (let i = 0; i < REVIEW_NETWORK_FAILS; i++) expect((await s.verify(email, "111111", { net })).body.error).toBe("wrong_code");
    expect((await s.verify(email, "135790", { net })).body.error).toBe("code_expired");
    quiet.mockRestore();
    expect((await s.verify(email, "135790")).status).toBe(200);
  });

  it("an email Resend doesn't take keeps the code the owner has, and counts nowhere", async () => {
    const s = server();
    const email = address();
    const { body } = await s.start(email);
    const code = s.codes.get(email)!;
    const quiet = vi.spyOn(console, "error").mockImplementation(() => undefined);
    const broken = server({ RESEND_FETCH: (async () => new Response("no", { status: 500 })) as unknown as typeof fetch });
    for (let i = 0; i < 8; i++) expect(await broken.start(email)).toEqual({ status: 502, body: { error: "email_failed" } });
    expect(JSON.stringify(quiet.mock.calls)).not.toContain(email);
    quiet.mockRestore();
    expect((await s.verify(email, code, { request: body.request })).status).toBe(200);
  });

  it("5 an hour for one address, and SIGNIN_EMAILS_DAILY for everyone", async () => {
    const s = server();
    const email = address();
    for (let i = 0; i < 5; i++) expect((await s.start(email)).status).toBe(200);
    expect(await s.start(email)).toEqual({ status: 429, body: { error: "rate_limited" } });
    expect(s.resend).toHaveBeenCalledTimes(5);
    const full = server({ SIGNIN_EMAILS_DAILY: "0" });
    const quiet = vi.spyOn(console, "warn").mockImplementation(() => undefined);
    expect(await full.start(address())).toEqual({ status: 503, body: { error: "email_failed", reason: "daily_limit" } });
    quiet.mockRestore();
    expect(full.resend).not.toHaveBeenCalled();
  });

  it("two sign-ins at the same moment make one account", async () => {
    const s = server();
    const email = address();
    const google = { sub: `g-${email}`, email, hd: "example.org" };
    const token = await idToken(google);
    const res = await Promise.all(Array.from({ length: 4 }, () => s.call(`${API}/auth/google`, { idToken: token }, { "CF-Connecting-IP": ip() })));
    expect(res.map((r) => r.status)).toEqual([200, 200, 200, 200]);
    const ids = new Set(await Promise.all(res.map(async (r) => ((await r.json()) as { account: { id: string } }).account.id)));
    expect(ids.size).toBe(1);
    expect(await count("accounts WHERE email = ?", email)).toBe(1);
  });
});

describe("Google's and Apple's keys", () => {
  it("a download that never ends (its request is gone) holds up nobody else", async () => {
    const url = `https://keys.example/${uniq()}`;
    let calls = 0;
    const fetches = vi.spyOn(globalThis, "fetch").mockImplementation((async () => {
      if (++calls === 1) return new Promise<Response>(() => undefined);
      return Response.json({ keys: [jwk] });
    }) as typeof fetch);
    try {
      const token = await idToken({ sub: "s" });
      const check = () => verifyJwt(token, url, ["https://accounts.google.com"], [CLIENT_ID]);
      void check();
      await vi.waitFor(() => expect(calls).toBe(1));
      expect(await check()).toMatchObject({ sub: "s" });
      // Cached from here on.
      expect(await check()).toMatchObject({ sub: "s" });
      expect(calls).toBe(2);
    } finally {
      fetches.mockRestore();
    }
  });
});

describe("Google addresses", () => {
  it("only Gmail and Google Workspace addresses are proven by Google", () => {
    const c = (email: string, more = {}) => googleEmail({ email, email_verified: true, ...more });
    expect(c("Someone@Gmail.com")).toBe("someone@gmail.com");
    expect(c("someone@example.org", { hd: "example.org" })).toBe("someone@example.org");
    expect(c("someone@example.org")).toBeNull();
    expect(c("someone@example.org", { hd: "example.com" })).toBeNull();
    expect(googleEmail({ email: "someone@gmail.com", email_verified: false })).toBeNull();
  });

  it("an unproven one never opens or makes an account; the person is asked for an email code", async () => {
    const s = server();
    const email = address();
    await s.start(email);
    await s.verify(email, s.codes.get(email)!);
    const google = { idToken: await idToken({ sub: `g-${uniq()}`, email }) };
    const res = await s.call(`${API}/auth/google`, google, { "CF-Connecting-IP": ip() });
    expect(res.status).toBe(409);
    expect(await res.json()).toEqual({ error: "email_code_required" });
    // Someone new with such an address too: an account made here would be a second one after an email code.
    const fresh = address();
    const sub = `g-${fresh}`;
    const made = await s.call(`${API}/auth/google`, { idToken: await idToken({ sub, email: fresh }) }, { "CF-Connecting-IP": ip() });
    expect(made.status).toBe(409);
    expect(await made.json()).toEqual({ error: "email_code_required" });
    // An account made with this Google sign-in earlier still opens.
    const signIn = async (claims: Record<string, unknown>) => {
      const r = await s.call(`${API}/auth/google`, { idToken: await idToken(claims) }, { "CF-Connecting-IP": ip() });
      expect(r.status).toBe(200);
      return ((await r.json()) as { account: { id: string } }).account.id;
    };
    const earlier = await signIn({ sub, email: `${uniq()}@gmail.com` });
    expect(await signIn({ sub, email: fresh })).toBe(earlier);
  });
});

describe("sign out everywhere", () => {
  it("ends every session of the account, and only that account's", async () => {
    const s = server();
    const email = address();
    const tokens: string[] = [];
    for (let i = 0; i < 2; i++) {
      await s.start(email);
      tokens.push((await s.verify(email, s.codes.get(email)!)).body.token!);
    }
    const other = address();
    await s.start(other);
    const stranger = (await s.verify(other, s.codes.get(other)!)).body.token!;
    const me = (t: string) => s.call(`${API}/account`, undefined, { Authorization: `Bearer ${t}` }, "GET").then((r) => r.status);
    expect(await Promise.all(tokens.map(me))).toEqual([200, 200]);
    expect((await s.call(`${API}/auth/signout-all`, {})).status).toBe(401);
    expect((await s.call(`${API}/auth/signout-all`, {}, { Authorization: `Bearer ${tokens[0]}` })).status).toBe(200);
    expect(await Promise.all(tokens.map(me))).toEqual([401, 401]);
    expect(await me(stranger)).toBe(200);
  });

  it("works from the account page, with its Origin check, and clears the cookie", async () => {
    const s = server();
    const email = address();
    await s.start(email);
    expect((await s.verify(email, s.codes.get(email)!)).status).toBe(200);
    await s.start(email);
    const res = await s.call(`${WEB}/auth/email/verify`, { email, code: s.codes.get(email) }, { Origin: WEB, "CF-Connecting-IP": ip() });
    const cookie = res.headers.get("Set-Cookie")!.split(";")[0];
    expect((await s.call(`${WEB}/auth/signout-all`, {}, { Cookie: cookie, Origin: "https://evil.example" })).status).toBe(403);
    const out = await s.call(`${WEB}/auth/signout-all`, {}, { Cookie: cookie, Origin: WEB });
    expect(out.status).toBe(200);
    expect(out.headers.get("Set-Cookie")).toMatch(/Max-Age=0/);
    expect((await s.call(`${WEB}/account`, undefined, { Cookie: cookie }, "GET")).status).toBe(401);
  });
});
