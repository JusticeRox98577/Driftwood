import { env } from "cloudflare:test";
import { afterEach, describe, expect, it, vi } from "vitest";
import type { MailService } from "../src/env";
import { mayArrive, sendEmail } from "../src/mail";

const email = { to: "a@example.com", subject: "x", text: "y" };
const send = (service: MailService["send"]) => sendEmail({ ...env, MAIL: { send: service } }, email);

afterEach(() => vi.useRealTimers());

describe("sendEmail", () => {
  it("waits longer than the mail service waits for Resend (15 s), then says it may have been sent", async () => {
    vi.useFakeTimers();
    let done: Awaited<ReturnType<typeof sendEmail>> | null = null;
    const p = send(() => new Promise(() => undefined)).then((r) => (done = r));
    await vi.advanceTimersByTimeAsync(16_000);
    expect(done).toBeNull();
    await vi.advanceTimersByTimeAsync(5_000);
    await p;
    expect(done).toMatchObject({ ok: false, maybeSent: true, error: expect.stringContaining("may have been sent") });
  });

  it("passes on an unclear answer, and tells it from a refusal", async () => {
    const unclear = await send(async () => ({ ok: false, error: "so it may have been sent", maybeSent: true }));
    expect(unclear).toEqual({ ok: false, error: "so it may have been sent", maybeSent: true });
    const refused = await send(async () => ({ ok: false, error: "no" }));
    expect(refused).toEqual({ ok: false, error: "no" });
    const down = await send(async () => { throw new Error("down"); });
    expect([{ ok: true } as const, unclear, refused, down].map(mayArrive)).toEqual([true, true, false, false]);
  });
});
