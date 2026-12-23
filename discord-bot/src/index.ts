/**
 * Driftwood helper: a Discord bot that answers questions about Driftwood and Ocean Live in one channel.
 *
 * One Durable Object keeps the connection to Discord open (Cloudflare keeps an object running while it has an outgoing
 * WebSocket). A cron trigger starts it again after a deploy or an outage. Messages are held in memory only, for the last
 * few lines of context; what is stored is the day's spending and the number of connections.
 */
import Anthropic from "@anthropic-ai/sdk";
import { DurableObject } from "cloudflare:workers";
import { ask, type Turn } from "./answer";
import { Discord } from "./discord";
import { addressed, plain, worthAsking, type Message } from "./filter";
import { Gateway, type Socket } from "./gateway";
import { People, Seen, setting } from "./limits";

export interface Env {
  BOT: DurableObjectNamespace<Bot>;
  DISCORD_TOKEN?: string;
  ANTHROPIC_API_KEY?: string;
  CHANNEL_ID?: string;
  MODEL?: string;
  DAILY_BUDGET_USD?: string;
  PER_USER_HOURLY?: string;
}

const CONTEXT = 6;
/** Questions waiting for an answer; past this, new ones are skipped. */
const MAX_WAITING = 5;
/** Far under Discord's 1000 a day, after which it resets the token. */
const MAX_IDENTIFIES = 200;

interface Day {
  date: string;
  usd: number;
  answers: number;
  identifies: number;
}

export class Bot extends DurableObject<Env> {
  private readonly channel = this.env.CHANNEL_ID?.trim() ?? "";
  private readonly discord = new Discord(this.env.DISCORD_TOKEN ?? "");
  private readonly claude = new Anthropic({ apiKey: this.env.ANTHROPIC_API_KEY ?? "", timeout: 60_000, maxRetries: 1 });
  private readonly people = new People(setting(this.env.PER_USER_HOURLY, 10));
  private readonly seen = new Seen();
  private readonly numbers = new Map<string, string>();
  private history: Turn[] = [];
  private work: Promise<void> = Promise.resolve();
  private waiting = 0;
  private readonly gateway = new Gateway(this.env.DISCORD_TOKEN ?? "", {
    open: async (url) => {
      const r = await fetch(url.replace(/^wss:/, "https:"), { headers: { Upgrade: "websocket" } });
      if (!r.webSocket) throw new Error(`no WebSocket (${r.status})`);
      r.webSocket.accept();
      return r.webSocket as unknown as Socket;
    },
    mayIdentify: async () => {
      const day = await this.day();
      if (day.identifies >= MAX_IDENTIFIES) return false;
      await this.save({ ...day, identifies: day.identifies + 1 });
      return true;
    },
    onMessage: (m, botId) => this.message(m, botId),
  });

  /** Called by the cron trigger: connects if it isn't connected. */
  async wake(): Promise<void> {
    if (!this.missing()) this.gateway.start();
  }

  async status() {
    const day = await this.day();
    const missing = this.missing();
    return { state: missing ? "off" : this.gateway.state, problem: missing || this.gateway.problem, answersToday: day.answers };
  }

  private missing(): string {
    if (!this.env.DISCORD_TOKEN) return "DISCORD_TOKEN isn't set.";
    if (!this.env.ANTHROPIC_API_KEY) return "ANTHROPIC_API_KEY isn't set.";
    return this.channel ? "" : "CHANNEL_ID isn't set.";
  }

  private message(m: Message, botId: string): void {
    if (m.channel_id !== this.channel || !this.seen.first(m.id)) return;
    const text = plain(m.content);
    const before = this.history.slice(-CONTEXT);
    if (text) this.history = [...before, { who: this.who(m.author.id, botId), text: text.slice(0, 400) }];
    if (!worthAsking(m, this.channel, botId) || this.waiting >= MAX_WAITING || !this.people.allow(m.author.id)) return;
    this.waiting++;
    this.work = this.work
      .then(() => this.respond(m, before, text, addressed(m, botId)))
      // One failed answer must not stop the next. The error's message holds no question text.
      .catch((e) => console.error("answer failed", e instanceof Anthropic.APIError ? e.status : e instanceof Error ? e.name : "unknown"))
      .finally(() => void this.waiting--);
  }

  private async respond(m: Message, before: Turn[], text: string, direct: boolean): Promise<void> {
    if ((await this.day()).usd >= setting(this.env.DAILY_BUDGET_USD, 2)) return;
    if (direct) await this.discord.typing(this.channel);
    const { answer, usd } = await ask(this.claude, this.env.MODEL || "claude-opus-5-6", before, text, direct);
    const posted = answer !== null && (await this.discord.reply(this.channel, m.id, m.author.id, answer));
    const day = await this.day();
    await this.save({ ...day, usd: day.usd + usd, answers: day.answers + (posted ? 1 : 0) });
  }

  /** People are numbers to Claude, never names or IDs. */
  private who(id: string, botId: string): string {
    if (id === botId) return "you";
    if (!this.numbers.has(id)) {
      if (this.numbers.size > 1000) this.numbers.clear();
      this.numbers.set(id, `person ${this.numbers.size + 1}`);
    }
    return this.numbers.get(id)!;
  }

  private async day(): Promise<Day> {
    const date = new Date().toISOString().slice(0, 10);
    const saved = await this.ctx.storage.get<Day>("day");
    return saved?.date === date ? saved : { date, usd: 0, answers: 0, identifies: 0 };
  }

  private async save(day: Day): Promise<void> {
    await this.ctx.storage.put("day", day);
  }
}

export default {
  async fetch(request: Request, env: Env): Promise<Response> {
    if (new URL(request.url).pathname !== "/health") return new Response("Not found", { status: 404 });
    return Response.json(await env.BOT.getByName("bot").status());
  },
  async scheduled(_event: ScheduledController, env: Env): Promise<void> {
    await env.BOT.getByName("bot").wake();
  },
} satisfies ExportedHandler<Env>;
