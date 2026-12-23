/** The parts of a Discord message the bot looks at. */
export interface Message {
  id: string;
  channel_id: string;
  guild_id?: string;
  content: string;
  type?: number;
  author: { id: string; username?: string; bot?: boolean };
  webhook_id?: string;
  mentions?: { id: string }[];
  referenced_message?: { id: string; author?: { id: string } } | null;
}

/** Discord message types a person writes: a normal message (0) and a reply (19). */
const WRITTEN = new Set([0, 19]);

const QUESTION =
  /\?|^\s*(?:hey\s+|hi\s+|ok\s+|so\s+)?(?:how|what|whats|what's|why|when|where|which|who|can|could|does|do|did|is|are|will|would|should|has|have|any(?:one|body)?|help|cant|can't|doesnt|doesn't|wont|won't)\b|\b(?:not working|doesn'?t work|won'?t (?:open|install|start|load|connect|update)|can'?t (?:get|find|open|install|connect|update|see)|stuck|keeps? (?:crashing|closing|freezing)|crash(?:es|ed|ing)?|error|how (?:do|to|can))\b/i;

/** Whether the message was written to the bot: it is mentioned, or it is a reply to one of its answers. */
export function addressed(m: Message, botId: string): boolean {
  return (m.mentions ?? []).some((u) => u.id === botId) || m.referenced_message?.author?.id === botId;
}

/**
 * Cheap checks before anything is sent to Claude: the right channel, a person, and something that reads like a question
 * or a problem. Claude then decides whether it is about the Driftwood suite.
 */
export function worthAsking(m: Message, channelId: string, botId: string): boolean {
  if (!channelId || m.channel_id !== channelId) return false;
  if (m.author.bot || m.webhook_id || !WRITTEN.has(m.type ?? 0)) return false;
  const text = plain(m.content);
  if (addressed(m, botId)) return text.length > 0;
  // A reply to another person is their conversation.
  if (m.referenced_message?.author) return false;
  return text.length >= 8 && QUESTION.test(text);
}

/** The message as Claude reads it: no Discord IDs, no custom emoji codes, a sane length. */
export function plain(content: string): string {
  return content
    .replace(/<a?:(\w+):\d+>/g, ":$1:")
    .replace(/<(?:@[!&]?|#)\d+>/g, "")
    .replace(/\s+/g, " ")
    .trim()
    .slice(0, 1500);
}
