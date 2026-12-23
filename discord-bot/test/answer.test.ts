import type Anthropic from "@anthropic-ai/sdk";
import { describe, expect, it } from "vitest";
import { ask, cost, MAX_ANSWER, question, read, RULES, shorten } from "../src/answer";
import { KNOWLEDGE } from "../src/knowledge";

const usage = { input_tokens: 100, output_tokens: 50, cache_creation_input_tokens: 0, cache_read_input_tokens: 25_000 };
function client(reply: object) {
  const calls: any[] = [];
  return { calls, api: { beta: { messages: { create: async (p: any) => (calls.push(p), { model: p.model, usage, stop_reason: "end_turn", content: [], ...reply }) } } } as unknown as Anthropic };
}
const text = (answer: unknown) => ({ content: [{ type: "text", text: JSON.stringify({ answer }) }] });

describe("answers", () => {
  it("returns the answer and what it cost", async () => {
    const c = client(text("Use a Driftwood Shell key."));
    const r = await ask(c.api, "claude-opus-5-6", [], "How do I install it?");
    expect(r.answer).toBe("Use a Driftwood Shell key.");
    expect(r.usd).toBeCloseTo((100 * 4 + 25_000 * 0.2 + 50 * 20) / 1e6, 8);
  });
  it("stays quiet when Claude says so, declines, or the reply is broken", async () => {
    for (const reply of [text(null), text("  "), { content: [] }, { ...text("x"), stop_reason: "refusal" }, { ...text("x"), stop_reason: "schema_enforcement_failed" }, { content: [{ type: "text", text: '{"answer": "cut o' }] }])
      expect((await ask(client(reply).api, "claude-opus-5-6", [], "?")).answer).toBeNull();
  });
  it("the cached part never changes, and strangers' text is only in the message", async () => {
    const c = client(text("a"));
    await ask(c.api, "claude-opus-5-6", [{ who: "person 1", text: "hello" }], "first?");
    await ask(c.api, "claude-opus-5-6", [], "second?", true);
    expect(c.calls[0].system).toEqual(c.calls[1].system);
    expect(c.calls[0].system[1].cache_control).toEqual({ type: "ephemeral" });
    expect(c.calls[0].messages[0].content).toBe("<earlier_messages>\nperson 1: hello\n</earlier_messages>\n\n<newest_message>\nfirst?\n</newest_message>");
    expect(c.calls[1].messages[0].content).toContain('<newest_message written_to="you">');
    expect(c.calls[0].tools).toBeUndefined();
  });
  it("Haiku is called without the server-side fallback it doesn't have", async () => {
    const c = client(text("a"));
    await ask(c.api, "claude-haiku-5-5", [], "?");
    await ask(c.api, "claude-opus-5-6", [], "?");
    expect(c.calls.map((p) => p.fallbacks)).toEqual([undefined, "default"]);
  });
  it("an unknown model is counted at the highest price", () => expect(cost("new-model", usage)).toBeGreaterThan(cost("claude-opus-5-6", usage)));
  it("long answers are cut at a sentence", () => {
    expect(shorten("Short.")).toBe("Short.");
    const long = shorten("This is a sentence. ".repeat(60));
    expect(long.length).toBeLessThanOrEqual(MAX_ANSWER);
    expect(long.endsWith("sentence.")).toBe(true);
    expect(shorten("x".repeat(900)).length).toBeLessThanOrEqual(MAX_ANSWER);
    expect(read(JSON.stringify({ answer: 5 }))).toBeNull();
  });
  it("the rules ask for short answers, and the knowledge is there and public", () => {
    expect(RULES).toContain("60 words at most");
    for (const s of ["Driftwood Shell", "Driftwood Buoy", "Driftwood Harbor", "Getting started", "Troubleshooting"]) expect(KNOWLEDGE).toContain(s);
    expect(KNOWLEDGE.length).toBeGreaterThan(50_000);
    expect(KNOWLEDGE).not.toMatch(/\[object Object\]|undefined/);
    // The website's guide (the released version), as plain text.
    expect(KNOWLEDGE).toContain("diagnostic USB port in the passenger footwell");
    expect(KNOWLEDGE).not.toMatch(/<\/?(p|li|td|tr|div|a|b|span|h[1-6])\b[^>]*>|&(amp|nbsp|rarr|quot|#\d+);/);
    expect(question([], "hi")).toContain("(none)");
  });
});
