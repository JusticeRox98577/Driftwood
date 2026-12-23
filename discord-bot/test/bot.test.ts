import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { Discord, replyBody } from "../src/discord";
import { Bot, type Env } from "../src/index";
import { People, Seen, setting } from "../src/limits";

let posts: { url: string; body: any }[], answer: string | null, tokens: number, asked: any[];
function bot(env: Partial<Env> = {}) {
  const store = new Map<string, unknown>();
  const ctx = { storage: { get: async (k: string) => store.get(k), put: async (k: string, v: unknown) => void store.set(k, v) } };
  const b = new Bot(ctx as any, { DISCORD_TOKEN: "T", ANTHROPIC_API_KEY: "K", CHANNEL_ID: "c", ...env } as Env) as any;
  b.claude = { beta: { messages: { create: async (p: any) => (asked.push(p), { model: p.model, stop_reason: "end_turn", usage: { input_tokens: tokens, output_tokens: 0 }, content: [{ type: "text", text: JSON.stringify({ answer }) }] }) } } };
  let id = 0;
  return { b, say: async (content: string, author = "u", more = {}) => { b.message({ id: String(++id), channel_id: "c", content, author: { id: author }, ...more }, "bot"); await b.work; } };
}
beforeEach(() => {
  posts = []; asked = []; answer = "In Park, plug in the key."; tokens = 0;
  vi.stubGlobal("fetch", async (url: string, init: any) => (posts.push({ url, body: init.body && JSON.parse(init.body) }), new Response("{}")));
});
afterEach(() => vi.unstubAllGlobals());

describe("the bot", () => {
  it("answers in the channel, with an @ of the person who asked and nobody else", async () => {
    const { say, b } = bot();
    await say("How do I install Driftwood?", "u7");
    expect(posts).toHaveLength(1);
    expect(posts[0].url).toBe("https://discord.com/api/v10/channels/c/messages");
    expect(posts[0].body.message_reference).toEqual({ message_id: "1", fail_if_not_exists: true });
    expect(posts[0].body.allowed_mentions).toEqual({ parse: [], users: ["u7"], replied_user: false });
    expect(posts[0].body.content).toMatch(/^<@u7> In Park, plug in the key\.\n-# AI answer/);
    expect((await b.status()).answersToday).toBe(1);
  });
  it("posts nothing when there is nothing to answer, in another channel, or twice for one message", async () => {
    const { say, b } = bot();
    answer = null; await say("Anyone up for a meet this weekend?");
    answer = "x"; await say("How do I install it?", "u", { channel_id: "other" });
    expect(posts).toHaveLength(0);
    await say("How do I install it?", "u", { id: "same" }); await say("How do I install it?", "u", { id: "same" });
    expect(posts).toHaveLength(1);
  });
  it("gives Claude the last few lines without names or IDs", async () => {
    const { say } = bot();
    await say("I have an AI box", "12345678"); await say("How do I install it there?", "12345678");
    const sent = asked[0].messages[0].content as string;
    expect(sent).toContain("person 1: I have an AI box");
    expect(JSON.stringify(asked[0])).not.toContain("12345678");
  });
  it("stops for the day at the budget, and at a person's hourly limit", async () => {
    const cheap = bot({ DAILY_BUDGET_USD: "0.5" });
    tokens = 100_000; // 0.40 USD each
    for (const u of ["a", "b", "c"]) await cheap.say("How do I install it?", u);
    expect(asked).toHaveLength(2);
    const few = bot({ PER_USER_HOURLY: "1" });
    await few.say("How do I install it?"); await few.say("How do I update it?");
    expect(asked).toHaveLength(3);
  });
  it("carries on after an error", async () => {
    vi.spyOn(console, "error").mockImplementation(() => {});
    const { say, b } = bot(); const good = b.claude;
    b.claude = { beta: { messages: { create: async () => { throw new Error("down"); } } } };
    await say("How do I install it?"); b.claude = good; await say("How do I update it?");
    expect(posts).toHaveLength(1);
  });
  it("says what is missing", async () => {
    expect((await bot({ DISCORD_TOKEN: "" }).b.status()).problem).toContain("DISCORD_TOKEN");
    expect((await bot({ CHANNEL_ID: "" }).b.status()).state).toBe("off");
  });
});

describe("small parts", () => {
  it("waits once when Discord says to slow down", async () => {
    vi.useFakeTimers();
    const codes = [429, 200];
    const d = new Discord("T", (async () => new Response('{"retry_after":0.5}', { status: codes.shift() })) as unknown as typeof fetch);
    const done = d.reply("c", "m", "u", "a");
    await vi.advanceTimersByTimeAsync(600);
    expect(await done).toBe(true);
    vi.useRealTimers();
  });
  it("an answer can't notify everyone", () => expect(replyBody("m", "u", "@everyone").allowed_mentions.parse).toEqual([]));
  it("limits and settings", () => {
    const p = new People(2);
    expect([p.allow("a", 0), p.allow("a", 1), p.allow("a", 2), p.allow("b", 3), p.allow("a", 3_600_005)]).toEqual([true, true, false, true, true]);
    const s = new Seen();
    expect([s.first("1"), s.first("1"), s.first("2")]).toEqual([true, false, true]);
    expect([setting("0", 5), setting("", 5), setting("x", 5), setting(undefined, 5), setting("2.5", 5)]).toEqual([0, 5, 5, 5, 2.5]);
  });
});
