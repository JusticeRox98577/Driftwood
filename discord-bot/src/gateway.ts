/**
 * The one connection to Discord (Gateway v10, JSON): hello, identify, heartbeats, resume and reconnect.
 * https://docs.discord.com/developers/events/gateway
 */
import type { Message } from "./filter";

export const GATEWAY = "wss://gateway.discord.gg";
/** GUILDS, GUILD_MESSAGES and MESSAGE_CONTENT (the last one has to be switched on in the developer portal). */
export const INTENTS = (1 << 0) | (1 << 9) | (1 << 15);

/** Closing codes that mean the settings are wrong. Trying again can't help, and too many tries reset the token. */
export const FATAL: Record<number, string> = {
  4004: "The bot token is wrong.",
  4010: "Invalid shard.",
  4011: "Sharding required.",
  4012: "Invalid gateway version.",
  4013: "Invalid intents.",
  4014: "Message Content Intent is off. Turn it on in the Discord developer portal, under Bot.",
};
/** These end the session, so the next connection has to identify again. */
const NEW_SESSION = new Set([1000, 1001, 4007, 4009]);

export interface Socket {
  send(data: string): void;
  close(code?: number, reason?: string): void;
  addEventListener(type: "message", fn: (e: { data: unknown }) => void): void;
  addEventListener(type: "close", fn: (e: { code: number }) => void): void;
  addEventListener(type: "error", fn: (e: unknown) => void): void;
}

export interface Hooks {
  open(url: string): Promise<Socket>;
  onMessage(m: Message, botId: string): void;
  /** Asked before every identify (Discord allows 1000 a day). False: don't connect now. */
  mayIdentify(): Promise<boolean>;
}

interface Payload {
  op: number;
  d: any;
  s: number | null;
  t: string | null;
}

export class Gateway {
  state: "off" | "connecting" | "ready" | "fatal" = "off";
  problem = "";
  botId = "";
  private socket: Socket | null = null;
  private session: { id: string; url: string } | null = null;
  private seq: number | null = null;
  private acked = true;
  private beat: ReturnType<typeof setTimeout> | undefined;
  private retry: ReturnType<typeof setTimeout> | undefined;
  private tries = 0;
  private since = 0;

  constructor(
    private readonly token: string,
    private readonly hooks: Hooks,
    private readonly random: () => number = Math.random,
  ) {}

  /** Connects unless it already is, or is about to. A connection that never got ready within a minute is dropped. */
  start(now = Date.now()): void {
    if (this.state === "connecting" && this.socket && now - this.since > 60_000) return this.drop(4000);
    if (this.state !== "off" || this.retry !== undefined) return;
    void this.connect();
  }

  private async connect(): Promise<void> {
    this.state = "connecting";
    this.since = Date.now();
    const resuming = this.session !== null && this.seq !== null;
    let socket: Socket;
    try {
      if (!resuming && !(await this.hooks.mayIdentify())) {
        this.state = "off";
        this.problem = "Too many connections to Discord today. It tries again tomorrow.";
        return;
      }
      socket = await this.hooks.open(`${this.session?.url ?? GATEWAY}/?v=10&encoding=json`);
    } catch (e) {
      console.warn("connect failed", e instanceof Error ? e.message : e);
      this.state = "off";
      this.again();
      return;
    }
    this.socket = socket;
    this.acked = true;
    socket.addEventListener("message", (e) => {
      if (this.socket === socket) this.receive(String(e.data));
    });
    socket.addEventListener("close", (e) => this.closed(socket, e.code));
    socket.addEventListener("error", () => this.closed(socket, 1006));
  }

  private send(op: number, d: unknown): void {
    this.socket?.send(JSON.stringify({ op, d }));
  }

  private receive(raw: string): void {
    let p: Payload;
    try {
      p = JSON.parse(raw) as Payload;
    } catch {
      return;
    }
    if (typeof p.s === "number") this.seq = p.s;
    switch (p.op) {
      case 10: // hello
        this.heartbeats(Number(p.d?.heartbeat_interval) || 41_250);
        if (this.session && this.seq !== null) this.send(6, { token: this.token, session_id: this.session.id, seq: this.seq });
        else
          this.send(2, {
            token: this.token,
            intents: INTENTS,
            properties: { os: "cloudflare", browser: "driftwood-helper", device: "driftwood-helper" },
          });
        break;
      case 1: // Discord asks for a heartbeat now
        this.send(1, this.seq);
        break;
      case 11:
        this.acked = true;
        break;
      case 7: // reconnect, then resume
        this.drop(4000);
        break;
      case 9: // invalid session: resume only if Discord says it can be
        if (p.d !== true) this.forget();
        this.drop(4000);
        break;
      case 0:
        this.event(p.t, p.d);
        break;
    }
  }

  private event(type: string | null, d: any): void {
    if (type === "READY") {
      this.session = { id: d.session_id, url: d.resume_gateway_url || GATEWAY };
      this.botId = d.user?.id ?? "";
    }
    if (type === "READY" || type === "RESUMED") {
      this.state = "ready";
      this.problem = "";
      this.tries = 0;
    }
    if (type === "MESSAGE_CREATE" && this.botId) this.hooks.onMessage(d as Message, this.botId);
  }

  private heartbeats(interval: number): void {
    clearTimeout(this.beat);
    const tick = () => {
      // No answer to the last one: the connection is dead although it looks open.
      if (!this.acked) return this.drop(4000);
      this.acked = false;
      this.send(1, this.seq);
      this.beat = setTimeout(tick, interval);
    };
    this.beat = setTimeout(tick, interval * this.random());
  }

  private forget(): void {
    this.session = null;
    this.seq = null;
  }

  /** Closes from this side with a code that keeps the session, and reconnects. */
  private drop(code: number): void {
    const socket = this.socket;
    if (!socket) return;
    try {
      socket.close(code);
    } catch {
      // Already closed.
    }
    this.closed(socket, code);
  }

  private closed(socket: Socket, code: number): void {
    if (this.socket !== socket) return;
    this.socket = null;
    clearTimeout(this.beat);
    if (FATAL[code]) {
      this.state = "fatal";
      this.problem = FATAL[code];
      console.error(`Discord closed the connection (${code}): ${this.problem}`);
      return;
    }
    if (NEW_SESSION.has(code)) this.forget();
    this.state = "off";
    this.again();
  }

  /** Waits 1, 2, 4 ... up to 60 seconds, plus up to a second at random, and connects again. */
  private again(): void {
    const wait = Math.min(60_000, 1000 * 2 ** this.tries++) + this.random() * 1000;
    clearTimeout(this.retry);
    this.retry = setTimeout(() => {
      this.retry = undefined;
      void this.connect();
    }, wait);
  }
}
