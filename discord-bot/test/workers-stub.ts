/** Just enough of Cloudflare's runtime to construct the bot in a test. */
export class DurableObject<E> {
  constructor(
    protected ctx: unknown,
    protected env: E,
  ) {}
}
