/** The two things the bot does on Discord: show that it is typing, and reply to someone. */
const API = "https://discord.com/api/v10";

export const FOOTER = "-# AI answer, may be wrong";

/** A reply in the channel, for everyone to see, that starts with an @ of the person who asked and notifies only them. */
export function replyBody(messageId: string, authorId: string, answer: string) {
  return {
    content: `<@${authorId}> ${answer}\n${FOOTER}`,
    // If the question was deleted meanwhile, Discord refuses the reply instead of posting it on its own.
    message_reference: { message_id: messageId, fail_if_not_exists: true },
    // Only the person who asked can be notified, whatever the answer contains (@everyone, roles, other people).
    allowed_mentions: { parse: [], users: [authorId], replied_user: false },
    // 4 = no link previews, so answers stay short on the screen.
    flags: 4,
  };
}

export class Discord {
  constructor(
    private readonly token: string,
    private readonly send: typeof fetch = (...a) => fetch(...a),
  ) {}

  private post(path: string, body?: unknown): Promise<Response> {
    return this.send(API + path, {
      method: "POST",
      headers: {
        Authorization: `Bot ${this.token}`,
        "Content-Type": "application/json",
        "User-Agent": "DiscordBot (https://oceanlive.org, 1.0)",
      },
      body: body === undefined ? undefined : JSON.stringify(body),
    });
  }

  async typing(channelId: string): Promise<void> {
    await this.post(`/channels/${channelId}/typing`).catch(() => undefined);
  }

  /** Posts the reply. Waits once if Discord says to slow down. False: it wasn't posted. */
  async reply(channelId: string, messageId: string, authorId: string, answer: string): Promise<boolean> {
    const body = replyBody(messageId, authorId, answer);
    for (let attempt = 0; attempt < 2; attempt++) {
      const r = await this.post(`/channels/${channelId}/messages`, body);
      if (r.ok) return true;
      if (r.status !== 429 || attempt) {
        console.warn(`Discord refused the reply: ${r.status}`);
        return false;
      }
      const wait = Number(((await r.json().catch(() => ({}))) as { retry_after?: number }).retry_after) || 1;
      if (wait > 10) return false;
      await new Promise((done) => setTimeout(done, wait * 1000));
    }
    return false;
  }
}
