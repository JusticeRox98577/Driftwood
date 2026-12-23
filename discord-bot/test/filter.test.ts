import { describe, expect, it } from "vitest";
import { addressed, plain, worthAsking, type Message } from "../src/filter";

const msg = (content: string, more: Partial<Message> = {}): Message => ({ id: "1", channel_id: "c", content, author: { id: "u" }, ...more });
const ok = (m: Message) => worthAsking(m, "c", "bot");

describe("which messages are looked at", () => {
  it.each(["How do I install Driftwood?", "does it work on the ICC", "Driftwood keeps crashing when I open maps", "can’t get the shell key to show up, any ideas?", "stuck on the setup screen"])("a question or a problem: %s", (t) =>
    expect(ok(msg(t))).toBe(true));
  it.each(["lol nice", "I love Driftwood", "thanks!", "ok", "??", "installed it yesterday, looks great"])("not a question: %s", (t) => expect(ok(msg(t))).toBe(false));
  it("only the one channel, and no channel set means none", () => {
    expect(ok(msg("How do I install it?", { channel_id: "other" }))).toBe(false);
    expect(worthAsking(msg("How do I install it?", { channel_id: "" }), "", "bot")).toBe(false);
  });
  it("never bots, webhooks or system messages", () => {
    expect(ok(msg("How do I install it?", { author: { id: "x", bot: true } }))).toBe(false);
    expect(ok(msg("How do I install it?", { webhook_id: "w" }))).toBe(false);
    expect(ok(msg("How do I install it?", { type: 7 }))).toBe(false);
  });
  it("a reply to another person is left alone, a reply to the bot is not", () => {
    const reply = (id: string) => msg("and on the AI box", { type: 19, referenced_message: { id: "0", author: { id } } });
    expect(ok(reply("someone"))).toBe(false);
    expect(ok(reply("bot"))).toBe(true);
    expect(addressed(reply("bot"), "bot")).toBe(true);
  });
  it("a mention always counts, unless it is empty", () => {
    expect(ok(msg("<@bot> harbor price", { mentions: [{ id: "bot" }] }))).toBe(true);
    expect(ok(msg("<@123>", { mentions: [{ id: "bot" }] }))).toBe(false);
  });
  it("IDs and emoji codes are taken out", () =>
    expect(plain("<@123> hi <#45>  <:wave:99> <@&7>there")).toBe("hi :wave: there"));
});
