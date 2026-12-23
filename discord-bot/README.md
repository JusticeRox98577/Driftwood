# Driftwood helper (Discord bot)

Answers questions about Driftwood, the Driftwood Shell, Buoy and Harbor, and the Ocean Live app, in **one channel** of a
Discord server. It answers by itself when a message reads like a question about them, as a short reply in the channel
that starts with an @ of the person who asked, and stays quiet otherwise. It never sends DMs. Tag it or reply to it to ask directly.

It is a small Cloudflare Worker (free plan is enough) that asks Claude. It knows what is in
[`knowledge/suite.md`](knowledge/suite.md), the Driftwood guide and the Ocean guide in this repository, and is told to
say so when they don't cover something.

## Setting it up

You need: a Discord account, a Cloudflare account, a Claude API key (console.anthropic.com), and **someone with "Manage
Server" on that Discord server** to add the bot. Running a bot from a personal account is against Discord's rules.

1. **Make the bot.** On discord.com/developers/applications: New Application, name it, then open **Bot**.
   Turn on **Message Content Intent**, save, press **Reset Token** and keep the token somewhere safe. Don't share it.
2. **Deploy.** In the Cloudflare dashboard: Workers & Pages > Create > import this repository. Root directory
   `discord-bot`, build command `npm run cf:build`, deploy command `npx wrangler deploy`.
   (Or on a computer: `npm ci && npx wrangler deploy` in this folder.)
3. **Get the channel's ID.** In Discord: Settings > Advanced > Developer Mode on, then press and hold (or right-click)
   the channel > Copy Channel ID.
4. **Fill in the settings.** In the Worker's Settings > Variables and Secrets: `DISCORD_TOKEN` and `ANTHROPIC_API_KEY`
   as **Secret**, `CHANNEL_ID` as Text.
5. **Invite it.** Send the server's admin this link, with the Application ID (developer portal, General Information) in it:
   `https://discord.com/oauth2/authorize?client_id=APPLICATION_ID&scope=bot&permissions=68608`
   It asks for three permissions only: View Channels, Send Messages, Read Message History. For a private channel, or to
   keep it out of the others, the admin sets its permissions on the channels.

It connects within 5 minutes. `https://driftwood-helper.<your-subdomain>.workers.dev/health` shows whether it is
connected and what is missing.

**Turning it off:** the server's admin can kick it or take away Send Messages. You can delete `CHANNEL_ID`.

## Limits and cost

| Setting (`wrangler.toml`) | Default | What it does |
| --- | --- | --- |
| `MODEL` | `claude-opus-5-6` | The Claude model. `claude-haiku-5-5` costs far less and is less careful |
| `DAILY_BUDGET_USD` | 2 | Stops for the day (UTC) once this much is spent. One answer can go slightly over |
| `PER_USER_HOURLY` | 10 | Questions one person can ask an hour |

Every message that reads like a question costs a little, also when Claude decides to stay quiet.

## Privacy

* It reads only the one channel. When a message there reads like a question, that message and up to six before it go to
  Anthropic (Claude) to write the answer. Names and Discord IDs are left out; people become "person 1", "person 2".
  Anthropic keeps API requests for up to 30 days.
* The bot stores no messages. The last few are held in memory and lost on a restart. It stores the day's spending and
  counts only.
* Tell the members of the channel that an AI bot answers there. Each answer also says so.

## Development

`npm ci`, then `npm run check` and `npm test`. The tests use a pretend Discord and a pretend Claude.
